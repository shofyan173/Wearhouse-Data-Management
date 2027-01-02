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
    val columns: Int,
    val skippedDuplicates: Int = 0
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
        val records = rows.drop(1).filter { row -> row.any { it.isNotBlank() } }.map { row ->
            val values = headers.indices.associate { index ->
                val header = headers[index].ifBlank { "Kolom ${index + 1}" }
                header to normalizeImportedValue(header, row.getOrElse(index) { "" })
            }
            fun value(vararg names: String): String {
                val index = normalized.indexOfFirst { it in names }
                return if (index >= 0) row.getOrElse(index) { "" }.trim() else ""
            }
            // Keep every source column in the dynamic payload as well as mapping
            // familiar fields to the legacy searchable columns. This prevents custom
            // columns from being discarded by the hybrid schema.
            val extras = JSONObject()
            values.forEach { (key, value) -> extras.put(key, value) }
            RecordEntity(
                datasetId = 0L,
                code = value("kodebarang", "kode"),
                name = value("namabarang", "nama"),
                imei = value("imei"),
                entryDate = normalizeDate(value("tanggalmasuk", "tanggal")),
                extraJson = extras.toString()
            )
        }
        val (newRecords, skipped) = removeExistingDuplicates(records)
        saveDataset(datasetName, headers, newRecords)
        return CsvImportResult(datasetName, newRecords.size, headers.size, skipped)
    }

    /** Parse any delimited table without requiring inventory-specific headers. */
    fun previewExtractedText(text: String): Pair<List<String>, List<List<String>>> {
        val source = text.removePrefix("\uFEFF").trim()
        require(source.isNotBlank()) { "Dokumen tidak memiliki isi." }
        val candidates = listOf('\t', ';', ',', '|')
        val lines = source.lineSequence().toList()
        val sample = lines.filter { it.isNotBlank() }.take(12)
        val delimiter = candidates.maxByOrNull { d ->
            sample.sumOf { line -> countOutsideQuotes(line, d) }
        } ?: '\t'
        val parsed = parseDelimited(source, delimiter)
            .filter { row -> row.any { it.isNotBlank() } }
        require(parsed.size >= 2) { "File harus memiliki header dan minimal satu baris data." }
        val width = parsed.maxOf { it.size }
        require(width >= 1) { "Kolom tidak ditemukan." }
        val headers = (0 until width).map { index ->
            parsed.first().getOrElse(index) { "" }.trim().ifBlank { "Kolom ${index + 1}" }
        }
        val rows = parsed.drop(1).map { row ->
            (0 until width).map { index -> row.getOrElse(index) { "" } }
        }.filter { row -> row.any { it.isNotBlank() } }
        require(rows.isNotEmpty()) { "Tidak ada baris data setelah header." }
        return headers to rows
    }

    private fun countOutsideQuotes(line: String, delimiter: Char): Int {
        var quoted = false
        var count = 0
        var i = 0
        while (i < line.length) {
            when {
                line[i] == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> i++
                line[i] == '"' -> quoted = !quoted
                line[i] == delimiter && !quoted -> count++
            }
            i++
        }
        return count
    }

    private fun parseDelimited(source: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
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
                    rows.add(row.toList()); row.clear()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString()); rows.add(row.toList())
        }
        return rows
    }

    suspend fun importExtractedText(text: String, datasetName: String, onProgress: (Int) -> Unit = {}): CsvImportResult {
        val (headers, data) = previewExtractedText(text)
        val normalized = headers.map(::normalize)
        val records = data.map { row ->
            fun value(vararg keys: String): String {
                val idx = normalized.indexOfFirst { it in keys }
                return if (idx >= 0) row.getOrElse(idx) { "" }.trim() else ""
            }
            val extras = JSONObject()
            headers.forEachIndexed { idx, header ->
                extras.put(header, normalizeImportedValue(header, row.getOrElse(idx) { "" }))
            }
            RecordEntity(
                datasetId = 0L,
                code = value("kodebarang", "kode"),
                name = value("namabarang", "nama"),
                imei = value("imei"),
                entryDate = normalizeDate(value("tanggalmasuk", "tanggal")),
                extraJson = extras.toString()
            )
        }
        onProgress(10)
        val (newRecords, skipped) = removeExistingDuplicates(records)
        saveDataset(datasetName, headers, newRecords, onProgress)
        return CsvImportResult(datasetName, newRecords.size, headers.size, skipped)
    }

    /** Saves a Gemini-mapped table without losing any source columns. */
    suspend fun importStructured(
        datasetName: String,
        headers: List<String>,
        rows: List<List<String>>,
        onProgress: (Int) -> Unit = {}
    ): CsvImportResult {
        require(headers.isNotEmpty() && headers.any { it.isNotBlank() }) { "Kolom hasil pemetaan kosong." }
        require(rows.isNotEmpty()) { "Tidak ada baris data untuk disimpan." }
        val cleanHeaders = headers.mapIndexed { index, value -> value.trim().ifBlank { "Kolom ${index + 1}" } }
        val normalized = cleanHeaders.map(::normalize)
        val records = rows.filter { row -> row.any { it.isNotBlank() } }.map { row ->
            fun value(vararg keys: String): String {
                val index = normalized.indexOfFirst { it in keys }
                return if (index >= 0) row.getOrElse(index) { "" }.trim() else ""
            }
            // Preserve the complete imported row, including any additional columns.
            val extras = JSONObject()
            cleanHeaders.forEachIndexed { index, header ->
                extras.put(header, normalizeImportedValue(header, row.getOrElse(index) { "" }))
            }
            RecordEntity(
                datasetId = 0L,
                code = value("kodebarang", "kode"),
                name = value("namabarang", "nama"),
                imei = value("imei"),
                entryDate = normalizeDate(value("tanggalmasuk", "tanggal")),
                extraJson = extras.toString()
            )
        }
        require(records.isNotEmpty()) { "Tidak ada baris data valid." }
        onProgress(10)
        val (newRecords, skipped) = removeExistingDuplicates(records)
        saveDataset(datasetName, cleanHeaders, newRecords, onProgress)
        return CsvImportResult(datasetName, newRecords.size, cleanHeaders.size, skipped)
    }

    /**
     * Compare complete row contents across every dataset. Header order and JSON key order
     * do not affect equality. Existing records are never modified.
     */
    private suspend fun removeExistingDuplicates(
        incoming: List<RecordEntity>
    ): Pair<List<RecordEntity>, Int> {
        // Read existing records in bounded pages instead of materializing the whole database.
        val known = HashSet<String>()
        var afterId = 0L
        while (true) {
            val page = dao.getRecordsAfterId(datasetId = null, afterId = afterId, limit = 500)
            if (page.isEmpty()) break
            page.forEach { known.add(fingerprint(it)) }
            afterId = page.last().id
            if (page.size < 500) break
        }

        val uniqueIncoming = mutableListOf<RecordEntity>()
        var skipped = 0
        incoming.forEach { record ->
            if (known.add(fingerprint(record))) uniqueIncoming += record else skipped++
        }
        return uniqueIncoming to skipped
    }

    private fun fingerprint(record: RecordEntity): String {
        // JSON encoding avoids delimiter collisions when user data contains '=', '|', or
        // control characters. Sorting keys makes equivalent JSON objects deterministic.
        val sourceExtras = runCatching { JSONObject(record.extraJson) }.getOrDefault(JSONObject())
        val canonicalExtras = JSONObject()
        sourceExtras.keys().asSequence()
            .sortedBy { it.trim().lowercase(Locale.ROOT) }
            .forEach { key ->
                canonicalExtras.put(key.trim().lowercase(Locale.ROOT), sourceExtras.opt(key))
            }

        return JSONObject()
            .put("code", record.code.trim())
            .put("name", record.name.trim())
            .put("imei", record.imei.trim())
            .put("entryDate", record.entryDate.trim())
            .put("extras", canonicalExtras)
            .toString()
    }

    private suspend fun saveDataset(
        datasetName: String,
        headers: List<String>,
        records: List<RecordEntity>,
        onProgress: (Int) -> Unit = {}
    ) {
        if (records.isEmpty()) {
            onProgress(100)
            return
        }
        database.withTransaction {
            val datasetId = dao.insertDataset(DatasetEntity(name = datasetName, mode = "HYBRID"))
            require(datasetId > 0) { "Dataset gagal dibuat." }
            dao.insertColumns(headers.mapIndexed { index, header ->
                DynamicColumnEntity(
                    datasetId = datasetId,
                    columnName = header.ifBlank { "Kolom ${index + 1}" },
                    normalizedName = normalize(header),
                    position = index
                )
            })
            val chunks = records.chunked(500)
            chunks.forEachIndexed { index, chunk ->
                dao.insertRecords(chunk.map { it.copy(datasetId = datasetId) })
                onProgress(10 + (((index + 1) * 90f) / chunks.size).toInt())
            }
        }
    }


    /** Shared display formatter for import preview; does not modify staged source rows. */
    fun formatPreviewValue(header: String, source: String): String = normalizeImportedValue(header, source)

    /** Convert Excel date serials and format price columns for Indonesian display. */
    private fun normalizeImportedValue(header: String, source: String): String {
        val raw = source.trim()
        if (raw.isEmpty()) return raw
        val key = normalize(header)
        val isDate = key.contains("tanggal") || key.contains("date") || key.contains("tgl") || key.contains("waktu")
        if (isDate) {
            normalizeDate(raw).takeIf { it != raw }?.let { return it }
            val serial = raw.toDoubleOrNull()
            if (serial != null && serial >= 1.0 && serial <= 2_958_465.0) {
                return runCatching {
                    java.time.LocalDate.of(1899, 12, 30).plusDays(kotlin.math.floor(serial).toLong())
                        .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale("id", "ID")))
                }.getOrDefault(raw)
            }
            return raw
        }
        val isPrice = key.contains("harga") || key.contains("price") || key.contains("modal") ||
            key.contains("jual") || key.contains("biaya") || key.contains("nominal") ||
            key.contains("total") || key.contains("amount") || key.contains("hpp")
        if (!isPrice) return raw
        val number = parseLocalizedNumber(raw) ?: return raw
        val formatter = java.text.NumberFormat.getNumberInstance(Locale("id", "ID"))
        formatter.maximumFractionDigits = 0
        formatter.minimumFractionDigits = 0
        formatter.roundingMode = java.math.RoundingMode.HALF_UP
        formatter.isGroupingUsed = true
        return formatter.format(number)
    }

    private fun parseLocalizedNumber(source: String): Double? {
        var value = source.trim().replace("Rp", "", ignoreCase = true)
            .replace("IDR", "", ignoreCase = true).replace(Regex("\\s+"), "")
        if (!Regex("^[+-]?[0-9][0-9,.]*$").matches(value)) return null
        val comma = value.lastIndexOf(',')
        val dot = value.lastIndexOf('.')
        value = when {
            comma >= 0 && dot >= 0 -> if (comma > dot) value.replace(".", "").replace(',', '.') else value.replace(",", "")
            comma >= 0 -> value.replace(',', '.')
            dot >= 0 && value.length - dot - 1 == 3 -> value.replace(".", "")
            else -> value
        }
        return value.toDoubleOrNull()
    }

    /**
     * Store slash-separated US dates as Indonesian DD/MM/YYYY.
     * Values that do not match an unambiguous supported pattern are preserved.
     */
    private fun normalizeDate(value: String): String {
        val raw = value.trim()
        val us = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2}|\\d{4})$").matchEntire(raw)
        if (us != null) {
            val month = us.groupValues[1].toIntOrNull() ?: return raw
            val day = us.groupValues[2].toIntOrNull() ?: return raw
            val year = us.groupValues[3]
            if (month !in 1..12 || day !in 1..31) return raw
            return "%02d/%02d/%s".format(Locale.ROOT, day, month, year)
        }
        val iso = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").matchEntire(raw)
        if (iso != null) {
            val year = iso.groupValues[1]
            val month = iso.groupValues[2].toIntOrNull() ?: return raw
            val day = iso.groupValues[3].toIntOrNull() ?: return raw
            if (month !in 1..12 || day !in 1..31) return raw
            return "%02d/%02d/%s".format(Locale.ROOT, day, month, year)
        }
        val serial = raw.toDoubleOrNull()
        if (serial != null && serial >= 1.0 && serial <= 2_958_465.0) {
            return runCatching {
                java.time.LocalDate.of(1899, 12, 30).plusDays(kotlin.math.floor(serial).toLong())
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale("id", "ID")))
            }.getOrDefault(raw)
        }
        return raw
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
