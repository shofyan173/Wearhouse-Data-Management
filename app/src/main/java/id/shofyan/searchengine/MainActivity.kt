package id.shofyan.searchengine

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import id.shofyan.searchengine.data.RecordEntity
import id.shofyan.searchengine.security.ApiKeyStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = AppDatabase.get(this)
        val keyStore = ApiKeyStore(this)
        setContent {
            MaterialTheme {
                SearchEngineApp(
                    search: suspend (String) -> List<RecordEntity> = { database.searchDao().search(it) },
                    recordCount: suspend () -> Long = { database.searchDao().recordCount() },
                    apiKeyStore = keyStore
                )
            }
        }
    }
}

private enum class AppPage(val label: String) {
    SEARCH("Cari"), IMPORT("Import"), SETTINGS("API Gemini")
}

@Composable
private fun SearchEngineApp(
    search: suspend (String) -> List<RecordEntity>,
    recordCount: suspend () -> Long,
    apiKeyStore: ApiKeyStore
) {
    var page by remember { mutableStateOf(AppPage.SEARCH) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = page == AppPage.SEARCH,
                    onClick = { page = AppPage.SEARCH },
                    icon = { Icon(Icons.Default.Search, contentDescription = null) },
                    label = { Text("Cari") }
                )
                NavigationBarItem(
                    selected = page == AppPage.IMPORT,
                    onClick = { page = AppPage.IMPORT },
                    icon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
                    label = { Text("Import") }
                )
                NavigationBarItem(
                    selected = page == AppPage.SETTINGS,
                    onClick = { page = AppPage.SETTINGS },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Pengaturan") }
                )
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (page) {
                AppPage.SEARCH -> SearchPage(search, recordCount)
                AppPage.IMPORT -> ImportPage()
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
        Text("Pencarian lokal • dapat digunakan tanpa internet", color = MaterialTheme.colorScheme.secondary)
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = term,
            onValueChange = { term = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Cari IMEI, kode, nama, atau data lain") },
            singleLine = true,
            trailingIcon = { Icon(Icons.Default.Search, contentDescription = "Cari") }
        )
        Spacer(Modifier.height(12.dp))
        Text("Total data tersimpan: $total")
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (results.isEmpty() && !loading) {
            Spacer(Modifier.height(28.dp))
            Text(if (term.isBlank()) "Belum ada data. Buka halaman Import untuk menambahkan data." else "Data tidak ditemukan.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { it.id }) { item ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(item.name.ifBlank { "Tanpa nama" }, style = MaterialTheme.typography.titleMedium)
                        Text("IMEI: " + item.imei.ifBlank { "-" })
                        Text("Kode: " + item.code.ifBlank { "- " } + "  •  Tanggal: " + item.entryDate.ifBlank { "-" })
                        Text("Dataset ID: " + item.datasetId, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportPage() {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Import Data", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text("Format sasaran: Excel (.xlsx/.xls), PDF, dan Word (.docx/.doc).")
        Spacer(Modifier.height(16.dp))
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Dua mode database", style = MaterialTheme.typography.titleMedium)
                Text("Tetap: Kode Barang, Nama Barang, IMEI, Tanggal Masuk.")
                Spacer(Modifier.height(8.dp))
                Text("Dinamis: kolom tambahan mengikuti struktur dokumen yang diimpor.")
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Fondasi database dan pemetaan kolom sudah disiapkan. Parser dokumen, preview, deteksi duplikat, dan proses import bertahap menjadi pekerjaan tahap berikutnya.")
    }
}

@Composable
private fun SettingsPage(apiKeyStore: ApiKeyStore) {
    var key by remember { mutableStateOf(apiKeyStore.read().orEmpty()) }
    var message by remember { mutableStateOf("API key disimpan terenkripsi di Android Keystore.") }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Pengaturan Gemini", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Gemini API Key") },
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                apiKeyStore.save(key.trim())
                message = if (key.isBlank()) "API key dihapus." else "API key tersimpan dengan enkripsi perangkat."
            }
        ) { Text("Simpan API Key") }
        Spacer(Modifier.height(12.dp))
        Text(message, color = MaterialTheme.colorScheme.secondary)
        Spacer(Modifier.height(16.dp))
        Text("Koneksi internet dan API hanya diperlukan untuk bantuan AI saat import. Pencarian lokal tidak bergantung pada Gemini.")
        Text("Pemilihan model dan tes koneksi Gemini belum diaktifkan pada fondasi awal.")
    }
}
