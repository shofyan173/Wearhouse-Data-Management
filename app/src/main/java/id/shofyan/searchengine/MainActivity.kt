package id.shofyan.searchengine

import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.room.withTransaction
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
import id.shofyan.searchengine.data.DynamicColumnEntity
import id.shofyan.searchengine.data.CalculationOperation
import id.shofyan.searchengine.data.UniversalCalculationEngine
import id.shofyan.searchengine.data.UniversalCalculationResult
import id.shofyan.searchengine.ai.GeminiImportAssistant
import id.shofyan.searchengine.security.ApiKeyStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import id.shofyan.searchengine.data.GoogleSheetsImporter
import id.shofyan.searchengine.data.GoogleSheetsSyncScheduler
import org.json.JSONObject
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        val database = AppDatabase.get(this)
        val keyStore = ApiKeyStore(this)
        val importer = CsvImporter(this, database)
        val sheetsImporter = GoogleSheetsImporter(importer)
        val sheetsScheduler = GoogleSheetsSyncScheduler(this)
        val calculationEngine = UniversalCalculationEngine(database.searchDao())
        val extractor = DocumentTextExtractor(this)
        val gemini = GeminiImportAssistant()
        setContent {
            val themePreferences = getSharedPreferences("app_ui_preferences", MODE_PRIVATE)
            var darkTheme by remember { mutableStateOf(themePreferences.getBoolean("dark_theme", false)) }
            val colors = if (darkTheme) darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFFB7C8FF), surface = androidx.compose.ui.graphics.Color(0xFF111827), background = androidx.compose.ui.graphics.Color(0xFF0B1220)) else lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF2457C5), surface = androidx.compose.ui.graphics.Color(0xFFFFFFFF), background = androidx.compose.ui.graphics.Color(0xFFF6F7FB))
            MaterialTheme(colorScheme = colors) {
                SearchEngineApp(
                    search = { term, datasetId -> database.searchDao().search(term, datasetId) },
                    dynamicColumns = { datasetId -> database.searchDao().getDynamicColumns(datasetId) },
                    recordCount = { datasetId -> database.searchDao().recordCount(datasetId) },
                    datasets = { database.searchDao().getDatasets() },
                    calculate = { column, datasetId, term, operation -> calculationEngine.calculateBoth(column, datasetId, term, operation) },
                    calculateGrouped = { groupColumn, valueColumn, datasetId, term, operation -> calculationEngine.calculateGrouped(groupColumn, valueColumn, datasetId, term, operation) },
                    datasetRecordCount = { id -> database.searchDao().countDatasetRecords(id) },
                    deleteDataset = { id -> withContext(Dispatchers.IO) { database.withTransaction { database.searchDao().deleteDatasetRecords(id); database.searchDao().deleteDatasetColumns(id); database.searchDao().deleteDataset(id) } } },
                    importDocument = { uri, datasetName, onProgress ->
                        val fileName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                            ?: "dokumen.txt"
                        withContext(Dispatchers.IO) {
                            onProgress(5)
                            val text = extractor.extract(uri, fileName)
                            onProgress(10)
                            onProgress(100)
                            importer.previewExtractedText(text)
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
                            val response = gemini.mapDocument(apiKey, "gemini-3.5-flash-lite", text)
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
                    apiKeyStore = keyStore,
                    formatPreviewValue = { header, value -> importer.formatPreviewValue(header, value) },
                    importGoogleSheet = { link, name -> withContext(Dispatchers.IO) { sheetsImporter.preview(link) } },
                    saveGoogleSheetSource = { link, name, enabled -> sheetsScheduler.saveSource(link, name, enabled) },
                    loadGoogleSheetSource = { sheetsScheduler.loadSource() },
                    updateGoogleSheet = { link, name -> withContext(Dispatchers.IO) { sheetsImporter.sync(link, name).also { sheetsScheduler.markUpdated() } } },
                    darkTheme = darkTheme,
                    onDarkThemeChange = { enabled ->
                        darkTheme = enabled
                        themePreferences.edit().putBoolean("dark_theme", enabled).apply()
                    }
                )
            }
        }
    }
}

private enum class AppPage { SEARCH, ANALYSIS, IMPORT, SETTINGS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchEngineApp(
    search: suspend (String, Long?) -> List<RecordEntity>,
    dynamicColumns: suspend (Long?) -> List<DynamicColumnEntity>,
    recordCount: suspend (Long?) -> Long,
    datasets: suspend () -> List<DatasetEntity>,
    calculate: suspend (String, Long?, String, CalculationOperation?) -> UniversalCalculationResult,
    calculateGrouped: suspend (String, String, Long?, String, CalculationOperation) -> List<id.shofyan.searchengine.data.GroupCalculation>,
    importDocument: suspend (Uri, String, (Int) -> Unit) -> Pair<List<String>, List<List<String>>>,
    mapWithGemini: suspend (Uri) -> Pair<List<String>, List<List<String>>>,
    saveMapped: suspend (String, List<String>, List<List<String>>, (Int) -> Unit) -> CsvImportResult,
    apiKeyStore: ApiKeyStore,
    datasetRecordCount: suspend (Long) -> Long,
    deleteDataset: suspend (Long) -> Unit,
    formatPreviewValue: (String, String) -> String,
    importGoogleSheet: suspend (String, String) -> Pair<List<String>, List<List<String>>>,
    saveGoogleSheetSource: (String, String, Boolean) -> Unit,
    loadGoogleSheetSource: () -> GoogleSheetsSyncScheduler.SavedSource?,
    updateGoogleSheet: suspend (String, String) -> CsvImportResult,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit
) {
    var page by remember { mutableStateOf(AppPage.SEARCH) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        Text("Search Engine", style = MaterialTheme.typography.titleLarge)
                        Text("Universal Data Workspace", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 4.dp) {
                NavigationBarItem(page == AppPage.SEARCH, { page = AppPage.SEARCH },
                    icon = { Icon(Icons.Default.Search, null) }, label = { Text("Cari") })
                NavigationBarItem(page == AppPage.ANALYSIS, { page = AppPage.ANALYSIS },
                    icon = { Icon(Icons.Default.Calculate, null) }, label = { Text("Analisis") })
                NavigationBarItem(page == AppPage.IMPORT, { page = AppPage.IMPORT },
                    icon = { Icon(Icons.Default.CloudUpload, null) }, label = { Text("Import") })
                NavigationBarItem(page == AppPage.SETTINGS, { page = AppPage.SETTINGS },
                    icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Pengaturan") })
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (page) {
                AppPage.SEARCH -> SearchPage(search, dynamicColumns, recordCount, datasets)
                AppPage.ANALYSIS -> UniversalAnalysisPage(datasets, dynamicColumns, calculate, calculateGrouped)
                AppPage.IMPORT -> ImportPage(importDocument, mapWithGemini, saveMapped, datasets, datasetRecordCount, deleteDataset, formatPreviewValue, importGoogleSheet, saveGoogleSheetSource, loadGoogleSheetSource, updateGoogleSheet)
                AppPage.SETTINGS -> SettingsPage(apiKeyStore, darkTheme, onDarkThemeChange)
            }
        }
    }
}

@Composable
private fun SearchPage(
    search: suspend (String, Long?) -> List<RecordEntity>,
    loadDynamicColumns: suspend (Long?) -> List<DynamicColumnEntity>,
    recordCount: suspend (Long?) -> Long,
    loadDatasets: suspend () -> List<DatasetEntity>
) {
    var term by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RecordEntity>>(emptyList()) }
    var total by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(false) }
    var datasets by remember { mutableStateOf<List<DatasetEntity>>(emptyList()) }
    var columns by remember { mutableStateOf<List<DynamicColumnEntity>>(emptyList()) }
    var selectedDatasetId by remember { mutableStateOf<Long?>(null) }
    var datasetMenuExpanded by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("search_display_preferences", android.content.Context.MODE_PRIVATE) }
    var horizontalDisplay by remember { mutableStateOf(preferences.getBoolean("horizontal_display", false)) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var visibleColumnNames by remember { mutableStateOf<Set<String>?>(null) }
    val barcodeOptions = remember {
        GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .enableAutoZoom()
            .build()
    }
    LaunchedEffect(Unit) {
        datasets = runCatching { loadDatasets() }.getOrDefault(emptyList())
    }
    LaunchedEffect(selectedDatasetId) {
        columns = runCatching { loadDynamicColumns(selectedDatasetId) }.getOrDefault(emptyList())
    }
    LaunchedEffect(term, selectedDatasetId) {
        loading = true
        delay(180)
        results = runCatching { search(term.trim(), selectedDatasetId) }.getOrDefault(emptyList())
        total = runCatching { recordCount(selectedDatasetId) }.getOrDefault(0L)
        loading = false
    }
    fun cellValue(record: RecordEntity, column: DynamicColumnEntity): String {
        val normalized = column.normalizedName
        return when (normalized) {
            "kodebarang", "kode" -> record.code
            "namabarang", "nama" -> record.name
            "imei" -> record.imei
            "tanggalmasuk", "tanggal" -> record.entryDate
            else -> runCatching {
                val json = JSONObject(record.extraJson)
                val keys = json.keys().asSequence().toList()
                val matching = keys.firstOrNull {
                    it.lowercase().replace(Regex("[^a-z0-9]"), "") == normalized
                }
                if (matching != null) json.optString(matching, "") else ""
            }.getOrDefault("")
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Temukan data", style = MaterialTheme.typography.headlineMedium)
        Text("Cari, saring, dan kelola seluruh kolom dataset secara lokal.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(14.dp))
        Box {
            TextButton(onClick = { datasetMenuExpanded = true }) {
                Text("Dataset: " + (datasets.firstOrNull { it.id == selectedDatasetId }?.name ?: "Semua dataset"))
            }
            DropdownMenu(expanded = datasetMenuExpanded, onDismissRequest = { datasetMenuExpanded = false }) {
                DropdownMenuItem(text = { Text("Semua dataset") }, onClick = {
                    selectedDatasetId = null
                    datasetMenuExpanded = false
                })
                datasets.forEach { dataset ->
                    DropdownMenuItem(text = { Text(dataset.name) }, onClick = {
                        selectedDatasetId = dataset.id
                        datasetMenuExpanded = false
                    })
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Tampilan", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(8.dp))
            SingleChoiceSegmentedButtonRow {
                SegmentedButton(
                    selected = !horizontalDisplay,
                    onClick = { horizontalDisplay = false; preferences.edit().putBoolean("horizontal_display", false).apply() },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                ) { Text("Vertikal") }
                SegmentedButton(
                    selected = horizontalDisplay,
                    onClick = { horizontalDisplay = true; preferences.edit().putBoolean("horizontal_display", true).apply() },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                ) { Text("Horizontal") }
            }
            Spacer(Modifier.width(4.dp))
            Box {
                TextButton(onClick = { filterMenuExpanded = true }) { Text("Filter") }
                DropdownMenu(expanded = filterMenuExpanded, onDismissRequest = { filterMenuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Tampilkan semua kolom") },
                        onClick = { visibleColumnNames = null }
                    )
                    HorizontalDivider()
                    columns.sortedBy { it.position }.forEach { column ->
                        val isVisible = visibleColumnNames?.contains(column.columnName) ?: true
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(checked = isVisible, onCheckedChange = { checked ->
                                        val current = visibleColumnNames ?: columns.map { it.columnName }.toSet()
                                        visibleColumnNames = if (checked) current + column.columnName else current - column.columnName
                                    })
                                    Spacer(Modifier.width(6.dp))
                                    Text(column.columnName)
                                }
                            },
                            onClick = {
                                val current = visibleColumnNames ?: columns.map { it.columnName }.toSet()
                                visibleColumnNames = if (isVisible) current - column.columnName else current + column.columnName
                            }
                        )
                    }
                }
            }
        }
        OutlinedTextField(
            value = term, onValueChange = { term = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Cari di semua kolom dataset") },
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
            Text(if (term.isBlank()) "Belum ada data. Impor file untuk memulai." else "Data tidak ditemukan.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { it.id }) { item ->
                val rowColumns = columns
                    .filter { it.datasetId == item.datasetId }
                    .filter { visibleColumnNames?.contains(it.columnName) ?: true }
                    .sortedBy { it.position }
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            datasets.firstOrNull { it.id == item.datasetId }?.name ?: "Dataset",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        if (rowColumns.isNotEmpty()) {
                            if (horizontalDisplay) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowColumns.forEach { column ->
                                        Column(Modifier.widthIn(min = 140.dp, max = 220.dp)) {
                                            Text(
                                                column.columnName,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                cellValue(item, column).ifBlank { "—" },
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowColumns.forEach { column ->
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(
                                                column.columnName,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                cellValue(item, column).ifBlank { "—" },
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                        if (column != rowColumns.last()) HorizontalDivider()
                                    }
                                }
                            }
                        } else {
                            Text(item.name.ifBlank { item.code.ifBlank { item.imei.ifBlank { "Data" } } })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportPage(
    importDocument: suspend (Uri, String, (Int) -> Unit) -> Pair<List<String>, List<List<String>>>,
    mapWithGemini: suspend (Uri) -> Pair<List<String>, List<List<String>>>,
    saveMapped: suspend (String, List<String>, List<List<String>>, (Int) -> Unit) -> CsvImportResult,
    loadDatasets: suspend () -> List<DatasetEntity>,
    datasetRecordCount: suspend (Long) -> Long,
    deleteDataset: suspend (Long) -> Unit,
    formatPreviewValue: (String, String) -> String,
    importGoogleSheet: suspend (String, String) -> Pair<List<String>, List<List<String>>>,
    saveGoogleSheetSource: (String, String, Boolean) -> Unit,
    loadGoogleSheetSource: () -> GoogleSheetsSyncScheduler.SavedSource?,
    updateGoogleSheet: suspend (String, String) -> CsvImportResult
) {
    val scope = rememberCoroutineScope()
    var datasetName by remember { mutableStateOf("Data baru") }
    var sheetLink by remember { mutableStateOf("") }
    var sheetAutoUpdate by remember { mutableStateOf(true) }
    var sheetSource by remember { mutableStateOf<GoogleSheetsSyncScheduler.SavedSource?>(null) }
    var isGoogleSheetPreview by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Pilih XLS, XLSX, CSV, PDF, DOC, DOCX, atau TXT. Format tabel memerlukan baris header.") }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var mappedColumns by remember { mutableStateOf<List<String>>(emptyList()) }
    var mappedRows by remember { mutableStateOf<List<List<String>>>(emptyList()) }
    var savedDatasets by remember { mutableStateOf<List<DatasetEntity>>(emptyList()) }
    var selectedForDeletion by remember { mutableStateOf<DatasetEntity?>(null) }
    var datasetCounts by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    suspend fun refreshSavedDatasets() {
        savedDatasets = runCatching { loadDatasets() }.getOrDefault(emptyList())
        val counts = mutableMapOf<Long, Long>()
        for (dataset in savedDatasets) {
            counts[dataset.id] = runCatching { datasetRecordCount(dataset.id) }.getOrDefault(0L)
        }
        datasetCounts = counts
    }
    LaunchedEffect(Unit) { refreshSavedDatasets(); sheetSource = loadGoogleSheetSource(); sheetLink = sheetSource?.link.orEmpty(); datasetName = sheetSource?.datasetName ?: datasetName }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedUri = uri
            mappedColumns = emptyList()
            mappedRows = emptyList()
            status = "Dokumen dipilih. Pilih import langsung atau petakan dengan Gemini."
        }
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(20.dp).padding(bottom = if (mappedColumns.isNotEmpty()) 76.dp else 0.dp).verticalScroll(rememberScrollState())) {
        Text("Import Data", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = datasetName, onValueChange = { datasetName = it },
            modifier = Modifier.fillMaxWidth(), label = { Text("Nama dataset") }, singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Import data universal", style = MaterialTheme.typography.titleMedium)
                Text("Tidak ada kolom wajib. Semua header dan nilai mengikuti struktur file yang dipilih.")
                Spacer(Modifier.height(6.dp))
                Text("Kolom tambahan, nama kolom bebas, dan jumlah kolom berbeda akan disimpan sebagai data dinamis.")
            }
        }
        Spacer(Modifier.height(16.dp))
        Spacer(Modifier.height(16.dp))
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("Google Sheets", style = MaterialTheme.typography.titleMedium)
                Text("Link harus memiliki akses Siapa saja yang memiliki link — Viewer.")
                OutlinedTextField(value = sheetLink, onValueChange = { sheetLink = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Link Google Sheets") }, singleLine = true)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = sheetAutoUpdate, onCheckedChange = { sheetAutoUpdate = it })
                    Text("Update otomatis setiap hari")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            busy = true; status = "Membaca Google Sheets..."
                            runCatching { importGoogleSheet(sheetLink.trim(), datasetName.trim().ifBlank { "Google Sheets" }) }
                                .onSuccess { (columns, rows) ->
                                    mappedColumns = columns; mappedRows = rows
                                    isGoogleSheetPreview = true
                                    status = "Preview siap: ${rows.size} baris, ${columns.size} kolom. Konfirmasi untuk menyimpan."
                                }.onFailure { status = "Gagal membaca Google Sheets: ${it.message ?: "Periksa link dan izin akses."}" }
                            busy = false
                        }
                    }, enabled = !busy && sheetLink.isNotBlank()) { Text("Baca Sheet") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            busy = true; status = "Memperbarui data..."
                            runCatching { updateGoogleSheet(sheetLink.trim(), datasetName.trim().ifBlank { "Google Sheets" }) }
                                .onSuccess { status = "Update selesai: ${it.importedRows} baru; ${it.skippedDuplicates} duplikat dilewati."; saveGoogleSheetSource(sheetLink.trim(), datasetName.trim().ifBlank { "Google Sheets" }, sheetAutoUpdate); sheetSource = loadGoogleSheetSource(); refreshSavedDatasets() }
                                .onFailure { status = "Update gagal: ${it.message ?: "Periksa koneksi dan izin akses."}" }
                            busy = false
                        }
                    }, enabled = !busy && sheetLink.isNotBlank()) { Text("Update") }
                }
                sheetSource?.let { Text("Terakhir diperbarui: ${it.lastUpdated.ifBlank { "Belum pernah" }}", style = MaterialTheme.typography.bodySmall) }
            }
        }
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
                status = "Membaca dokumen dan menyiapkan preview offline..."
                val result = runCatching { importDocument(uri, datasetName.trim().ifBlank { "Data baru" }) { progress = it.coerceIn(0, 100) } }
                result.onSuccess { (columns, rows) ->
                    mappedColumns = columns
                    mappedRows = rows
                    isGoogleSheetPreview = false
                    status = "Preview offline siap: ${rows.size} baris dan ${columns.size} kolom. Belum ada data yang disimpan."
                }.onFailure { status = "Gagal membaca dokumen: ${it.message ?: "format file tidak valid"}" }
                busy = false
            }
        }, enabled = !busy && selectedUri != null) { Text("Preview import offline") }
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
                    isGoogleSheetPreview = false
                    status = "Preview Gemini siap: ${rows.size} baris dan ${columns.size} kolom. Belum ada data yang disimpan."
                }.onFailure { status = "Pemetaan Gemini gagal: ${it.message ?: "kesalahan tidak diketahui"}" }
                busy = false
            } else status = "Pilih dokumen terlebih dahulu."
        }, enabled = !busy && selectedUri != null) { Text("Petakan dengan Gemini") }
        if (mappedColumns.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("Preview data sebelum disimpan", style = MaterialTheme.typography.titleMedium)
            Text("Menampilkan maksimal 5 baris dari ${mappedRows.size} baris • ${mappedColumns.size} kolom.")
            Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    mappedColumns.forEach { header ->
                        Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(header, modifier = Modifier.widthIn(min = 120.dp).padding(8.dp), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                mappedRows.take(5).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        mappedColumns.indices.forEach { col ->
                            Text(formatPreviewValue(mappedColumns[col], row.getOrElse(col) { "" }), modifier = Modifier.widthIn(min = 120.dp).padding(8.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (mappedRows.size > 5) Text("Dan ${mappedRows.size - 5} baris lainnya akan ikut diproses.")
        }
        if (busy) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text("$progress%", style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))
        Text(status)
        Spacer(Modifier.height(20.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Text("Data import tersimpan", style = MaterialTheme.typography.titleMedium)
        if (savedDatasets.isEmpty()) {
            Text("Belum ada dataset yang tersimpan.", style = MaterialTheme.typography.bodySmall)
        } else {
            savedDatasets.forEach { dataset ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(dataset.name, style = MaterialTheme.typography.titleSmall)
                            Text("${datasetCounts[dataset.id] ?: 0L} baris", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { selectedForDeletion = dataset }, enabled = !busy) {
                            Text("Hapus", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        if (selectedForDeletion != null) {
            AlertDialog(
                onDismissRequest = { selectedForDeletion = null },
                title = { Text("Hapus dataset?") },
                text = { Text("Dataset '${selectedForDeletion?.name}' beserta seluruh baris dan struktur kolomnya akan dihapus permanen. Dataset lain tidak terpengaruh.") },
                confirmButton = {
                    TextButton(onClick = {
                        val target = selectedForDeletion ?: return@TextButton
                        scope.launch {
                            busy = true
                            runCatching { deleteDataset(target.id) }
                                .onSuccess { status = "Dataset '${target.name}' berhasil dihapus."; refreshSavedDatasets() }
                                .onFailure { status = "Gagal menghapus dataset: ${it.message ?: "kesalahan database"}" }
                            selectedForDeletion = null
                            busy = false
                        }
                    }) { Text("Hapus permanen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { selectedForDeletion = null }) { Text("Batal") } }
            )
        }
        Spacer(Modifier.height(12.dp))
        Text("Parser lokal tersedia untuk XLS/XLSX, PDF berbasis teks, DOC, DOCX, CSV, dan TXT. PDF hasil scan memerlukan OCR. Periksa hasil setelah impor.")
    }
    if (mappedColumns.isNotEmpty()) {
        Surface(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).fillMaxWidth(), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surface) {
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        progress = 0
                        status = "Menyimpan hasil pemetaan..."
                        val result = runCatching { saveMapped(datasetName.trim().ifBlank { "Data baru" }, mappedColumns, mappedRows) { progress = it.coerceIn(0, 100) } }
                        status = result.fold(
                            { "Import selesai: ${it.importedRows} baris baru disimpan; ${it.skippedDuplicates} baris duplikat dilewati. Dataset '${it.datasetName}'." },
                            { "Gagal menyimpan: ${it.message ?: "kesalahan tidak diketahui"}" }
                        )
                        if (result.isSuccess) { if (isGoogleSheetPreview) { saveGoogleSheetSource(sheetLink.trim(), datasetName.trim().ifBlank { "Google Sheets" }, sheetAutoUpdate); sheetSource = loadGoogleSheetSource() }; mappedColumns = emptyList(); mappedRows = emptyList(); selectedUri = null; isGoogleSheetPreview = false; refreshSavedDatasets() }
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
            ) { Text(if (busy) "Memproses..." else "Konfirmasi & Simpan") }
        }
    }
    }
}

@Composable
private fun SettingsPage(
    apiKeyStore: ApiKeyStore,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit
) {
    var key by remember { mutableStateOf(apiKeyStore.read().orEmpty()) }
    var message by remember { mutableStateOf("API key disimpan terenkripsi menggunakan Android Keystore.") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Pengaturan", style = MaterialTheme.typography.headlineMedium)
        Text("Atur tampilan dan layanan tambahan aplikasi.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        ElevatedCard(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tema gelap", style = MaterialTheme.typography.titleMedium)
                    Text(if (darkTheme) "Tema gelap aktif" else "Tema terang aktif", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = darkTheme, onCheckedChange = onDarkThemeChange)
            }
        }
        Text("Gemini API", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(2.dp))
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

