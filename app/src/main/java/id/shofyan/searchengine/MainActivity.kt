package id.shofyan.searchengine

import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.shofyan.searchengine.data.AppDatabase
import id.shofyan.searchengine.data.CsvImporter
import id.shofyan.searchengine.data.CsvImportResult
import id.shofyan.searchengine.data.DocumentTextExtractor
import id.shofyan.searchengine.data.RecordEntity
import id.shofyan.searchengine.data.DatasetEntity
import id.shofyan.searchengine.ai.GeminiImportAssistant
import id.shofyan.searchengine.security.ApiKeyStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = AppDatabase.get(this)
        val keyStore = ApiKeyStore(this)
        val importer = CsvImporter(this, database)
        val extractor = DocumentTextExtractor(this)
        val gemini = GeminiImportAssistant()
        setContent {
            MaterialTheme {
                SearchEngineApp(
                    search = { term, datasetId -> database.searchDao().search(term, datasetId) },
                    recordCount = { datasetId -> database.searchDao().recordCount(datasetId) },
                    datasets = { database.searchDao().getDatasets() },
                    importDocument = { uri, datasetName, onProgress ->
                        val fileName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                            ?: "dokumen.txt"
                        withContext(Dispatchers.IO) {
                            onProgress(5)
                            val text = extractor.extract(uri, fileName)
                            onProgress(10)
                            importer.importExtractedText(text, datasetName, onProgress)
                        }
                    },
                    mapWithGemini = { uri ->
                        val apiKey = keyStore.read().orEmpty()
                        require(apiKey.isNotBlank()) { "Simpan Gemini API Key terlebih dahulu di Pengaturan." }
                        withContext(Dispatchers.IO) {
                            val fileName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                                ?: "dokumen.txt"
                            val text = extractor.extract(uri, fileName)
                            val response = gemini.mapDocument(apiKey, "gemini-2.5-flash", text)
                            val jsonText = response.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                            val json = JSONObject(jsonText)
                            val columnsJson = json.getJSONArray("columns")
                            val rowsJson = json.getJSONArray("rows")
                            val columns = (0 until columnsJson.length()).map { columnsJson.getString(it) }
                            val rows = (0 until rowsJson.length()).map { rowIndex ->
                                val row = rowsJson.getJSONArray(rowIndex)
                                (0 until columns.size).map { colIndex -> if (colIndex < row.length()) row.optString(colIndex, "") else "" }
                            }
                            require(columns.isNotEmpty() && rows.isNotEmpty()) { "Gemini tidak menemukan tabel yang dapat diimpor." }
                            columns to rows
                        }
                    },
                    saveMapped = { name, columns, rows, onProgress ->
                        withContext(Dispatchers.IO) { importer.importStructured(name, columns, rows, onProgress) }
                    },
                    apiKeyStore = keyStore
                )
            }
        }
    }
}

private enum class AppPage { SEARCH, IMPORT, SETTINGS }

@Composable
private fun SearchEngineApp(
    search: suspend (String, Long?) -> List<RecordEntity>,
    recordCount: suspend (Long?) -> Long,
    datasets: suspend () -> List<DatasetEntity>,
    importDocument: suspend (Uri, String, (Int) -> Unit) -> CsvImportResult,
    mapWithGemini: suspend (Uri) -> Pair<List<String>, List<List<String>>>,
    saveMapped: suspend (String, List<String>, List<List<String>>, (Int) -> Unit) -> CsvImportResult,
    apiKeyStore: ApiKeyStore
) {
    var page by remember { mutableStateOf(AppPage.SEARCH) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(page == AppPage.SEARCH, { page = AppPage.SEARCH },
                    icon = { Icon(Icons.Default.Search, null) }, label = { Text("Cari") })
                NavigationBarItem(page == AppPage.IMPORT, { page = AppPage.IMPORT },
                    icon = { Icon(Icons.Default.CloudUpload, null) }, label = { Text("Import") })
                NavigationBarItem(page == AppPage.SETTINGS, { page = AppPage.SETTINGS },
                    icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Pengaturan") })
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (page) {
                AppPage.SEARCH -> SearchPage(search, recordCount, datasets)
                AppPage.IMPORT -> ImportPage(importDocument, mapWithGemini, saveMapped)
                AppPage.SETTINGS -> SettingsPage(apiKeyStore)
            }
        }
    }
}

@Composable
private fun SearchPage(
    search: suspend (String, Long?) -> List<RecordEntity>,
    recordCount: suspend (Long?) -> Long,
    loadDatasets: suspend () -> List<DatasetEntity>
) {
    var term by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RecordEntity>>(emptyList()) }
    var total by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(false) }
    var datasets by remember { mutableStateOf<List<DatasetEntity>>(emptyList()) }
    var selectedDatasetId by remember { mutableStateOf<Long?>(null) }
    var datasetMenuExpanded by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val barcodeOptions = remember {
        GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .enableAutoZoom()
            .build()
    }
    LaunchedEffect(Unit) {
        datasets = runCatching { loadDatasets() }.getOrDefault(emptyList())
    }
    LaunchedEffect(term, selectedDatasetId) {
        loading = true
        delay(180)
        results = runCatching { search(term.trim(), selectedDatasetId) }.getOrDefault(emptyList())
        total = runCatching { recordCount(selectedDatasetId) }.getOrDefault(0L)
        loading = false
    }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Search Engine", style = MaterialTheme.typography.headlineMedium)
        Text("Pencarian lokal • tetap bekerja tanpa internet", color = MaterialTheme.colorScheme.secondary)
        Spacer(Modifier.height(18.dp))
        Box {
            TextButton(onClick = { datasetMenuExpanded = true }) {
                Text("Dataset: " + (datasets.firstOrNull { it.id == selectedDatasetId }?.name ?: "Semua dataset"))
            }
            DropdownMenu(
                expanded = datasetMenuExpanded,
                onDismissRequest = { datasetMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Semua dataset") },
                    onClick = { selectedDatasetId = null; datasetMenuExpanded = false }
                )
                datasets.forEach { dataset ->
                    DropdownMenuItem(
                        text = { Text(dataset.name) },
                        onClick = { selectedDatasetId = dataset.id; datasetMenuExpanded = false }
                    )
                }
            }
        }
        OutlinedTextField(
            value = term, onValueChange = { term = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Cari IMEI, kode, nama, atau kolom lainnya") },
            singleLine = true,
            trailingIcon = {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, contentDescription = "Cari")
                    IconButton(onClick = {
                        scanMessage = "Membuka pemindai barcode..."
                        GmsBarcodeScanning.getClient(context, barcodeOptions).startScan()
                            .addOnSuccessListener { barcode ->
                                val value = barcode.rawValue?.trim().orEmpty()
                                if (value.isNotEmpty()) {
                                    term = value
                                    scanMessage = "Kode terbaca. Pencarian otomatis dijalankan."
                                } else {
                                    scanMessage = "Barcode tidak berisi teks yang dapat dicari."
                                }
                            }
                            .addOnCanceledListener { scanMessage = null }
                            .addOnFailureListener { error ->
                                scanMessage = "Pemindai gagal: ${error.localizedMessage ?: "coba lagi"}"
                            }
                    }) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = "Pindai barcode atau QR Code")
                    }
                }
            }
        )
        if (scanMessage != null) {
            Text(scanMessage!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        Spacer(Modifier.height(10.dp))
        Text("Total data tersimpan: $total")
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (results.isEmpty() && !loading) {
            Spacer(Modifier.height(24.dp))
            Text(if (term.isBlank()) "Belum ada data. Impor file CSV untuk memulai." else "Data tidak ditemukan.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { it.id }) { item ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(item.name.ifBlank { item.code.ifBlank { "Data barang" } }, style = MaterialTheme.typography.titleMedium)
                        if (item.imei.isNotBlank()) Text("IMEI: " + item.imei)
                        if (item.code.isNotBlank()) Text("Kode Barang: " + item.code)
                        if (item.entryDate.isNotBlank()) Text("Tanggal Masuk: " + item.entryDate)
                        val dynamicValues = runCatching {
                            val json = JSONObject(item.extraJson)
                            json.keys().asSequence().map { key -> key to json.optString(key) }.toList()
                        }.getOrDefault(emptyList())
                        dynamicValues.forEach { (column, value) ->
                            Text("$column: $value")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportPage(
    importDocument: suspend (Uri, String, (Int) -> Unit) -> CsvImportResult,
    mapWithGemini: suspend (Uri) -> Pair<List<String>, List<List<String>>>,
    saveMapped: suspend (String, List<String>, List<List<String>>, (Int) -> Unit) -> CsvImportResult
) {
    val scope = rememberCoroutineScope()
    var datasetName by remember { mutableStateOf("Data baru") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Pilih XLS, XLSX, CSV, PDF, DOC, DOCX, atau TXT. Format tabel memerlukan baris header.") }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var mappedColumns by remember { mutableStateOf<List<String>>(emptyList()) }
    var mappedRows by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedUri = uri
            mappedColumns = emptyList()
            mappedRows = emptyList()
            status = "Dokumen dipilih. Pilih import langsung atau petakan dengan Gemini."
        }
    }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Import Data", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = datasetName, onValueChange = { datasetName = it },
            modifier = Modifier.fillMaxWidth(), label = { Text("Nama dataset") }, singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Database hybrid", style = MaterialTheme.typography.titleMedium)
                Text("Kolom tetap: Kode Barang, Nama Barang, IMEI, Tanggal Masuk.")
                Spacer(Modifier.height(6.dp))
                Text("Kolom lain tetap disimpan sebagai data dinamis sesuai header CSV.")
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = { picker.launch(arrayOf("text/csv", "text/plain", "application/pdf", "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) }, enabled = !busy) {
            Icon(Icons.Default.CloudUpload, null)
            Spacer(Modifier.width(8.dp))
            Text("Pilih dokumen")
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            val uri = selectedUri
            if (uri != null) scope.launch {
                busy = true
                progress = 0
                status = "Membaca dan menyimpan data secara lokal..."
                val result = runCatching { importDocument(uri, datasetName.trim().ifBlank { "Data baru" }) { progress = it.coerceIn(0, 100) } }
                status = result.fold(
                    { "Import selesai: ${it.importedRows} baris baru disimpan; ${it.skippedDuplicates} baris duplikat dilewati. Dataset '${it.datasetName}'." },
                    { "Import gagal: ${it.message ?: "format file tidak valid"}" }
                )
                if (result.isSuccess) selectedUri = null
                busy = false
            }
        }, enabled = !busy && selectedUri != null) { Text("Import langsung (offline)") }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = {
            val uri = selectedUri
            if (uri != null) scope.launch {
                busy = true
                status = "Gemini sedang membaca dan memetakan kolom..."
                val result = runCatching { mapWithGemini(uri) }
                result.onSuccess { (columns, rows) ->
                    mappedColumns = columns
                    mappedRows = rows
                    status = "Preview siap: ${rows.size} baris dan ${columns.size} kolom. Periksa sebelum menyimpan."
                }.onFailure { status = "Pemetaan Gemini gagal: ${it.message ?: "kesalahan tidak diketahui"}" }
                busy = false
            } else status = "Pilih dokumen terlebih dahulu."
        }, enabled = !busy && selectedUri != null) { Text("Petakan dengan Gemini") }
        if (mappedColumns.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("Preview hasil pemetaan", style = MaterialTheme.typography.titleMedium)
            Text("Kolom: ${mappedColumns.joinToString(" • ")}")
            mappedRows.take(5).forEachIndexed { index, row ->
                Text("${index + 1}. " + mappedColumns.indices.joinToString(" | ") { col ->
                    "${mappedColumns[col]}: ${row.getOrElse(col) { "" }}"
                }, style = MaterialTheme.typography.bodySmall)
            }
            if (mappedRows.size > 5) Text("...dan ${mappedRows.size - 5} baris lainnya")
            Button(onClick = {
                scope.launch {
                    busy = true
                    progress = 0
                    status = "Menyimpan hasil pemetaan..."
                    val result = runCatching { saveMapped(datasetName.trim().ifBlank { "Data baru" }, mappedColumns, mappedRows) { progress = it.coerceIn(0, 100) } }
                    status = result.fold(
                        { "Import selesai: ${it.importedRows} baris baru disimpan; ${it.skippedDuplicates} baris duplikat dilewati. Dataset '${it.datasetName}'." },
                        { "Gagal menyimpan: ${it.message ?: "kesalahan tidak diketahui"}" }
                    )
                    if (result.isSuccess) { mappedColumns = emptyList(); mappedRows = emptyList(); selectedUri = null }
                    busy = false
                }
            }, enabled = !busy) { Text("Konfirmasi & Simpan") }
        }
        if (busy) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text("$progress%", style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))
        Text(status)
        Spacer(Modifier.height(12.dp))
        Text("Parser lokal tersedia untuk XLS/XLSX, PDF berbasis teks, DOC, DOCX, CSV, dan TXT. PDF hasil scan memerlukan OCR. Periksa hasil setelah impor.")
    }
}

@Composable
private fun SettingsPage(apiKeyStore: ApiKeyStore) {
    var key by remember { mutableStateOf(apiKeyStore.read().orEmpty()) }
    var message by remember { mutableStateOf("API key disimpan terenkripsi menggunakan Android Keystore.") }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Pengaturan Gemini", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = key, onValueChange = { key = it },
            modifier = Modifier.fillMaxWidth(), label = { Text("Gemini API Key") }, singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            apiKeyStore.save(key.trim())
            message = if (key.isBlank()) "API key dihapus." else "API key tersimpan terenkripsi."
        }) { Text("Simpan API Key") }
        Spacer(Modifier.height(12.dp))
        Text(message, color = MaterialTheme.colorScheme.secondary)
        Spacer(Modifier.height(16.dp))
        Text("Pencarian dan import CSV berjalan offline. Gemini opsional untuk membantu pemetaan dokumen. Hasilnya ditampilkan sebagai preview dan hanya disimpan setelah dikonfirmasi.")
    }
}
