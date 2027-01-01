package id.shofyan.searchengine

import android.net.Uri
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.shofyan.searchengine.data.AppDatabase
import id.shofyan.searchengine.data.CsvImporter
import id.shofyan.searchengine.data.CsvImportResult
import id.shofyan.searchengine.data.RecordEntity
import id.shofyan.searchengine.security.ApiKeyStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = AppDatabase.get(this)
        val keyStore = ApiKeyStore(this)
        val importer = CsvImporter(this, database.searchDao())
        setContent {
            MaterialTheme {
                SearchEngineApp(
                    search = { database.searchDao().search(it) },
                    recordCount = { database.searchDao().recordCount() },
                    importCsv = { uri, name -> importer.importCsv(uri, name) },
                    apiKeyStore = keyStore
                )
            }
        }
    }
}

private enum class AppPage { SEARCH, IMPORT, SETTINGS }

@Composable
private fun SearchEngineApp(
    search: suspend (String) -> List<RecordEntity>,
    recordCount: suspend () -> Long,
    importCsv: suspend (Uri, String) -> CsvImportResult,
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
                AppPage.SEARCH -> SearchPage(search, recordCount)
                AppPage.IMPORT -> ImportPage(importCsv)
                AppPage.SETTINGS -> SettingsPage(apiKeyStore)
            }
        }
    }
}

@Composable
private fun SearchPage(
    search: suspend (String) -> List<RecordEntity>,
    recordCount: suspend () -> Long
) {
    var term by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RecordEntity>>(emptyList()) }
    var total by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(term) {
        loading = true
        delay(180)
        results = runCatching { search(term.trim()) }.getOrDefault(emptyList())
        total = runCatching { recordCount() }.getOrDefault(0L)
        loading = false
    }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Search Engine", style = MaterialTheme.typography.headlineMedium)
        Text("Pencarian lokal • tetap bekerja tanpa internet", color = MaterialTheme.colorScheme.secondary)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = term, onValueChange = { term = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Cari IMEI, kode, nama, atau kolom lainnya") },
            singleLine = true,
            trailingIcon = { Icon(Icons.Default.Search, "Cari") }
        )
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
                        Text(item.name.ifBlank { "Data barang" }, style = MaterialTheme.typography.titleMedium)
                        Text("IMEI: " + item.imei.ifBlank { "-" })
                        Text("Kode: " + item.code.ifBlank { "-" })
                        Text("Tanggal masuk: " + item.entryDate.ifBlank { "-" })
                        if (item.extraJson != "{}") Text("Data tambahan: " + item.extraJson)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportPage(importCsv: suspend (Uri, String) -> CsvImportResult) {
    val scope = rememberCoroutineScope()
    var datasetName by remember { mutableStateOf("Data baru") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Pilih file CSV UTF-8. Baris pertama harus berisi nama kolom.") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                status = "Membaca dan menyimpan data..."
                val result = runCatching { importCsv(uri, datasetName.trim().ifBlank { "Data baru" }) }
                status = result.fold(
                    { "Berhasil: ${it.importedRows} baris, ${it.columns} kolom masuk ke dataset '${it.datasetName}'." },
                    { "Import gagal: ${it.message ?: "format file tidak valid"}" }
                )
                busy = false
            }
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
        Button(onClick = { picker.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/csv")) }, enabled = !busy) {
            Icon(Icons.Default.CloudUpload, null)
            Spacer(Modifier.width(8.dp))
            Text("Pilih file CSV")
        }
        if (busy) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
        Text(status)
        Spacer(Modifier.height(12.dp))
        Text("Tahap ini mengaktifkan import CSV offline. Parser Excel XLS/XLSX, PDF, Word, preview dan bantuan Gemini masih dalam pengembangan.")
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
        Text("Pencarian dan import CSV berjalan offline. Gemini akan digunakan sebagai asisten pemetaan dokumen pada tahap integrasi API.")
    }
}
