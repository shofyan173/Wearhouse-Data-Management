package id.shofyan.searchengine.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

data class CsvImportResult(
    val datasetName: String,
    val importedRows: Int,
    val columns: Int
)

/**
 * Offline CSV importer. It keeps the original column names in dynamic metadata
 * and maps familiar inventory headers into the fixed fields when present.
 */
class CsvImporter(private val context: Context, private val database: AppDatabase) {
    private val dao get() = database.searchDao()
    suspend fun importCsv(uri: Uri, datasetName: String): CsvImportResult {
        val input = context.contentResolver.openInputStream(uri)
            ?: error("File tidak dapat dibuka.")
        val rows = input.use { stream ->
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                parseCsv(reader.readText().removePrefix("\uFEFF"))
            }
        }
        require(rows.size >= 2) { "File harus memiliki header dan minimal satu baris data." }
        val headers = rows.first().map { it.trim() }
        require(headers.any { it.isNotBlank() }) { "Header kolom tidak ditemukan." }
        val normalized = headers.map(::normalize)
        val datasetId = dao.insertDataset(DatasetEntity(name = datasetName, mode = "HYBRID"))
        require(datasetId > 0) { "Dataset gagal dibuat." }
        dao.insertColumns(headers.mapIndexed { index, header ->
            DynamicColumnEntity(
                datasetId = datasetId,
                columnName = header.ifBlank { "Kolom ${index + 1}" },
                normalizedName = normalized[index],
                position = index
            )
        })

        val records = rows.drop(1).filter { row -> row.any { it.isNotBlank() } }.map { row ->
            val values = headers.indices.associate { index ->
                headers[index].ifBlank { "Kolom ${index + 1}" } to row.getOrElse(index) { "" }.trim()
            }
            fun value(vararg names: String): String {
                val index = normalized.indexOfFirst { it in names }
                return if (index >= 0) row.getOrElse(index) { "" }.trim() else ""
            }
            val fixedKeys = setOf("kodebarang", "kode", "namabarang", "nama", "imei", "tanggalmasuk", "tanggal")
            val extras = JSONObject()
            values.forEach { (key, value) ->
                if (normalize(key) !in fixedKeys) extras.put(key, value)
            }
            RecordEntity(
                datasetId = datasetId,
                code = value("kodebarang", "kode"),
                name = value("namabarang", "nama"),
                imei = value("imei"),
                entryDate = value("tanggalmasuk", "tanggal"),
                extraJson = extras.toString()
            )
        }
        records.chunked(500).forEach { dao.insertRecords(it) }
        return CsvImportResult(datasetName, records.size, headers.size)
    }

    suspend fun importExtractedText(text: String, datasetName: String): CsvImportResult {
        val lines = text.lineSequence().map { it.trimEnd() }
            .filter { it.isNotBlank() && !it.trimStart().startsWith("# ") }.toList()
        require(lines.size >= 2) { "Dokumen harus memiliki header dan minimal satu baris data." }
        val delimiter = listOf('\t', ';', ',').maxByOrNull { d -> lines.first().count { it == d } } ?: '\t'
        fun split(line: String): List<String> = if (delimiter == '\t') line.split('\t') else {
            val out = mutableListOf<String>(); val cell = StringBuilder(); var quoted = false; var i = 0
            while (i < line.length) {
                val ch = line[i]
                when {
                    ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { cell.append('"'); i++ }
                    ch == '"' -> quoted = !quoted
                    ch == delimiter && !quoted -> { out.add(cell.toString().trim()); cell.setLength(0) }
                    else -> cell.append(ch)
                }
                i++
            }
            out.add(cell.toString().trim()); out
        }
        val rows = lines.map(::split)
        val headers = rows.first().mapIndexed { i, value -> value.trim().ifBlank { "Kolom ${i + 1}" } }
        require(headers.size >= 2 && headers.any { it.isNotBlank() }) {
            "Tabel tidak terdeteksi. Gunakan file spreadsheet atau pemetaan Gemini untuk dokumen teks."
        }
        val data = rows.drop(1).filter { it.any(String::isNotBlank) }
        require(data.isNotEmpty()) { "Tidak ada baris data setelah header." }
        val datasetId = dao.insertDataset(DatasetEntity(name = datasetName, mode = "HYBRID"))
        require(datasetId > 0) { "Dataset gagal dibuat." }
        dao.insertColumns(headers.mapIndexed { index, header ->
            DynamicColumnEntity(datasetId = datasetId, columnName = header,
                normalizedName = normalize(header), position = index)
        })
        val normalized = headers.map(::normalize)
        val fixedKeys = setOf("kodebarang", "kode", "namabarang", "nama", "imei", "tanggalmasuk", "tanggal")
        val records = data.map { row ->
            fun value(vararg keys: String): String {
                val idx = normalized.indexOfFirst { it in keys }
                return if (idx >= 0) row.getOrElse(idx) { "" }.trim() else ""
            }
            val extras = JSONObject()
            headers.forEachIndexed { idx, header ->
                if (normalized[idx] !in fixedKeys) extras.put(header, row.getOrElse(idx) { "" }.trim())
            }
            RecordEntity(datasetId = datasetId, code = value("kodebarang", "kode"),
                name = value("namabarang", "nama"), imei = value("imei"),
                entryDate = value("tanggalmasuk", "tanggal"), extraJson = extras.toString())
        }
        records.chunked(500).forEach { dao.insertRecords(it) }
        return CsvImportResult(datasetName, records.size, headers.size)
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    private fun parseCsv(source: String): List<List<String>> {
        val delimiter = source.lineSequence().firstOrNull()?.let { line ->
            if (line.count { it == ';' } > line.count { it == ',' }) ';' else ','
        } ?: ','
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < source.length) {
            val ch = source[i]
            when {
                ch == '"' && quoted && i + 1 < source.length && source[i + 1] == '"' -> {
                    cell.append('"'); i++
                }
                ch == '"' -> quoted = !quoted
                ch == delimiter && !quoted -> {
                    row.add(cell.toString()); cell.setLength(0)
                }
                (ch == '\n' || ch == '\r') && !quoted -> {
                    if (ch == '\r' && i + 1 < source.length && source[i + 1] == '\n') i++
                    row.add(cell.toString()); cell.setLength(0)
                    rows.add(row); row = mutableListOf()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString()); rows.add(row)
        }
        return rows
    }
}
