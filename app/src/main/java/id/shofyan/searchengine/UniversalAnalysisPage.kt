package id.shofyan.searchengine

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import id.shofyan.searchengine.data.CalculationOperation
import id.shofyan.searchengine.data.DatasetEntity
import id.shofyan.searchengine.data.DetectedColumnType
import id.shofyan.searchengine.data.DynamicColumnEntity
import id.shofyan.searchengine.data.GroupCalculation
import id.shofyan.searchengine.data.UniversalCalculationResult
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun UniversalAnalysisPage(
    loadDatasets: suspend () -> List<DatasetEntity>,
    loadColumns: suspend (Long?) -> List<DynamicColumnEntity>,
    calculate: suspend (String, Long?, String, CalculationOperation?) -> UniversalCalculationResult,
    calculateGrouped: suspend (String, String, Long?, String, CalculationOperation) -> List<GroupCalculation>
) {
    val scope = rememberCoroutineScope()
    var datasets by remember { mutableStateOf<List<DatasetEntity>>(emptyList()) }
    var columns by remember { mutableStateOf<List<DynamicColumnEntity>>(emptyList()) }
    var selectedDatasetId by remember { mutableStateOf<Long?>(null) }
    var selectedColumn by remember { mutableStateOf("qty") }
    var searchTerm by remember { mutableStateOf("") }
    var selectedOperation by remember { mutableStateOf<CalculationOperation?>(null) }
    var result by remember { mutableStateOf<UniversalCalculationResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var datasetMenu by remember { mutableStateOf(false) }
    var columnMenu by remember { mutableStateOf(false) }
    var operationMenu by remember { mutableStateOf(false) }
    var groupMenu by remember { mutableStateOf(false) }
    var groupColumn by remember { mutableStateOf("") }
    var groupedResults by remember { mutableStateOf<List<GroupCalculation>>(emptyList()) }
    var groupBusy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        datasets = runCatching { loadDatasets() }.getOrDefault(emptyList())
        columns = runCatching { loadColumns(null) }.getOrDefault(emptyList())
    }
    LaunchedEffect(selectedDatasetId) {
        columns = runCatching { loadColumns(selectedDatasetId) }.getOrDefault(emptyList())
        result = null
    }

    val availableColumns = remember(columns) {
        (listOf("Kode Barang", "Nama Barang", "IMEI", "Tanggal Masuk") + columns.map { it.columnName })
            .distinctBy { it.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "") }
    }
    LaunchedEffect(availableColumns) {
        if (selectedColumn !in availableColumns) selectedColumn = availableColumns.firstOrNull().orEmpty()
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Universal Analysis", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Hitung kolom dari seluruh database atau dari hasil pencarian. Kolom dinamis dibaca langsung dari data tersimpan.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.secondary
        )

        Column {
            Text("Dataset", style = MaterialTheme.typography.labelLarge)
            OutlinedButton(onClick = { datasetMenu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(datasets.firstOrNull { it.id == selectedDatasetId }?.name ?: "Semua dataset")
            }
            DropdownMenu(expanded = datasetMenu, onDismissRequest = { datasetMenu = false }) {
                DropdownMenuItem(text = { Text("Semua dataset") }, onClick = { selectedDatasetId = null; datasetMenu = false })
                datasets.forEach { dataset ->
                    DropdownMenuItem(text = { Text(dataset.name) }, onClick = { selectedDatasetId = dataset.id; datasetMenu = false })
                }
            }
        }

        Column {
            Text("Kolom yang dihitung", style = MaterialTheme.typography.labelLarge)
            OutlinedButton(onClick = { columnMenu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selectedColumn.ifBlank { "Pilih kolom" })
            }
            DropdownMenu(expanded = columnMenu, onDismissRequest = { columnMenu = false }) {
                availableColumns.forEach { column ->
                    DropdownMenuItem(text = { Text(column) }, onClick = { selectedColumn = column; columnMenu = false; result = null })
                }
            }
        }

        OutlinedTextField(
            value = searchTerm,
            onValueChange = { searchTerm = it; result = null },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Filter pencarian (opsional)") },
            supportingText = { Text("Kosong = seluruh baris. Contoh: qty > 10, harga >= 50000, nama contains samsung, qty between 10 and 20.") },
            singleLine = true
        )

        Column {
            Text("Metode kalkulasi", style = MaterialTheme.typography.labelLarge)
            OutlinedButton(onClick = { operationMenu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selectedOperation?.label ?: "Otomatis berdasarkan tipe kolom")
            }
            DropdownMenu(expanded = operationMenu, onDismissRequest = { operationMenu = false }) {
                DropdownMenuItem(
                    text = { Text("Otomatis berdasarkan tipe kolom") },
                    onClick = { selectedOperation = null; operationMenu = false; result = null }
                )
                CalculationOperation.values().forEach { operation ->
                    DropdownMenuItem(
                        text = { Text(operation.label) },
                        onClick = { selectedOperation = operation; operationMenu = false; result = null }
                    )
                }
            }
        }

        Button(
            onClick = {
                scope.launch {
                    busy = true
                    error = null
                    result = null
                    runCatching { calculate(selectedColumn, selectedDatasetId, searchTerm.trim(), selectedOperation) }
                        .onSuccess { result = it }
                        .onFailure { error = it.message ?: "Perhitungan gagal." }
                    busy = false
                }
            },
            enabled = !busy && selectedColumn.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Calculate, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (busy) "Menghitung..." else "Hitung data")
        }

        if (busy || groupBusy) androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        error?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(it, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        Column {
            Text("Pengelompokan (GROUP BY)", style = MaterialTheme.typography.labelLarge)
            OutlinedButton(onClick = { groupMenu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(groupColumn.ifBlank { "Tidak dikelompokkan" })
            }
            DropdownMenu(expanded = groupMenu, onDismissRequest = { groupMenu = false }) {
                DropdownMenuItem(text = { Text("Tidak dikelompokkan") }, onClick = { groupColumn = ""; groupedResults = emptyList(); groupMenu = false })
                availableColumns.forEach { column ->
                    DropdownMenuItem(text = { Text(column) }, onClick = { groupColumn = column; groupedResults = emptyList(); groupMenu = false })
                }
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        groupBusy = true
                        runCatching {
                            calculateGrouped(groupColumn, selectedColumn, selectedDatasetId, searchTerm.trim(), selectedOperation ?: CalculationOperation.SUM)
                        }.onSuccess { groupedResults = it }
                            .onFailure { error = it.message ?: "Pengelompokan gagal." }
                        groupBusy = false
                    }
                },
                enabled = !groupBusy && groupColumn.isNotBlank() && selectedColumn.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Hitung per kelompok") }
        }
        if (groupedResults.isNotEmpty()) {
            Text("Hasil GROUP BY", style = MaterialTheme.typography.titleLarge)
            Text("Maksimal 200 kelompok ditampilkan, diurutkan dari jumlah baris terbanyak.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            groupedResults.forEach { group ->
                CalculationResultCard(group.groupValue, group.result, Color(0xFFF1F0FF), Color(0xFF493D8F))
            }
        }

        result?.let { data ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF2FF))
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("HASIL ANALISIS", style = MaterialTheme.typography.labelMedium, color = Color(0xFF2455A6))
                    Text(data.columnName, style = MaterialTheme.typography.titleLarge, color = Color(0xFF173B70))
                    Text(
                        "Tipe terdeteksi: " + when (data.detectedType) {
                            DetectedColumnType.NUMBER -> "Angka"
                            DetectedColumnType.TEXT -> "Teks / campuran"
                            DetectedColumnType.EMPTY -> "Belum ada nilai"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF2455A6)
                    )
                    Text(
                        "Metode: " + (selectedOperation?.label ?: "Otomatis (" + data.automaticOperation.label + ")"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF2455A6)
                    )
                }
            }
            CalculationResultCard("Seluruh data", data.allData, Color(0xFFEAF2FF), Color(0xFF173B70))
            CalculationResultCard("Hasil pencarian / filter", data.filteredData, Color(0xFFE6F7F3), Color(0xFF126653))
            Text(
                "Seluruh data mengabaikan kata filter. Hasil filter hanya menghitung baris yang cocok. Pilihan dataset tetap berlaku untuk keduanya.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

@Composable
private fun CalculationResultCard(
    title: String,
    data: id.shofyan.searchengine.data.ScopeCalculation,
    background: Color,
    foreground: Color
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = background)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = foreground)
            Text(
                if (data.supported) formatValue(data.value, data.operation)
                else "Tidak dapat dihitung: nilai kolom bukan angka murni.",
                style = MaterialTheme.typography.headlineMedium,
                color = foreground
            )
            Text(
                "Baris cocok: " + data.matchedRows + " • Nilai terisi: " + data.nonEmptyCount,
                style = MaterialTheme.typography.bodySmall,
                color = foreground
            )
        }
    }
}

private val CalculationOperation.label: String
    get() = when (this) {
        CalculationOperation.SUM -> "SUM • Total"
        CalculationOperation.COUNT -> "COUNT • Jumlah nilai"
        CalculationOperation.AVERAGE -> "AVERAGE • Rata-rata"
        CalculationOperation.MIN -> "MIN • Nilai terkecil"
        CalculationOperation.MAX -> "MAX • Nilai terbesar"
    }

private fun formatValue(value: Double?, operation: CalculationOperation): String {
    if (value == null) return "—"
    val formatter = NumberFormat.getNumberInstance(Locale("id", "ID"))
    formatter.maximumFractionDigits = if (operation == CalculationOperation.COUNT) 0 else 2
    formatter.minimumFractionDigits = 0
    return formatter.format(value)
}
