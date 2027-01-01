package id.shofyan.searchengine.data

import org.json.JSONObject
import java.util.Locale

enum class CalculationOperation { SUM, COUNT, AVERAGE, MIN, MAX }
enum class DetectedColumnType { NUMBER, TEXT, EMPTY }

data class ScopeCalculation(
    val operation: CalculationOperation,
    val value: Double?,
    val nonEmptyCount: Long,
    val numericCount: Long,
    val matchedRows: Long,
    val supported: Boolean
)


data class GroupCalculation(
    val groupValue: String,
    val result: ScopeCalculation
)
\ndata class UniversalCalculationResult(
    val columnName: String,
    val detectedType: DetectedColumnType,
    val automaticOperation: CalculationOperation,
    val allData: ScopeCalculation,
    val filteredData: ScopeCalculation
)

/**
 * Streams records in small pages so calculations do not load the entire database
 * into memory. Existing fixed columns and extraJson columns use the same interface.
 *
 * A datasetId of null means all datasets. The allData scope ignores searchTerm;
 * filteredData applies it while keeping the same dataset selection.
 */
class UniversalCalculationEngine(
    private val dao: SearchDao,
    private val pageSize: Int = 400
) {
    suspend fun calculateBoth(
        columnName: String,
        datasetId: Long? = null,
        searchTerm: String = "",
        manualOperation: CalculationOperation? = null
    ): UniversalCalculationResult {
        require(columnName.isNotBlank()) { "Pilih kolom yang akan dihitung." }

        val all = MutableAggregate()
        val filtered = MutableAggregate()
        var lastId = 0L

        while (true) {
            val page = dao.getRecordsAfterId(datasetId, lastId, pageSize)
            if (page.isEmpty()) break

            page.forEach { record ->
                val raw = readColumn(record, columnName)
                all.add(raw)
                if (searchTerm.isBlank() || matches(record, searchTerm)) {
                    filtered.add(raw)
                }
            }

            lastId = page.last().id
            if (page.size < pageSize) break
        }

        val detected = when {
            all.nonEmptyCount == 0L -> DetectedColumnType.EMPTY
            all.numericCount == all.nonEmptyCount -> DetectedColumnType.NUMBER
            else -> DetectedColumnType.TEXT
        }
        val automatic = if (detected == DetectedColumnType.NUMBER) {
            CalculationOperation.SUM
        } else {
            CalculationOperation.COUNT
        }
        val operation = manualOperation ?: automatic

        return UniversalCalculationResult(
            columnName = columnName,
            detectedType = detected,
            automaticOperation = automatic,
            allData = all.toResult(operation),
            filteredData = filtered.toResult(operation)
        )
    }

    /**
     * Groups rows by a selected column and calculates an aggregate for another column.
     * Results are capped to protect the UI from rendering an unbounded number of groups.
     */
    suspend fun calculateGrouped(
        groupColumn: String,
        valueColumn: String,
        datasetId: Long? = null,
        searchTerm: String = "",
        operation: CalculationOperation = CalculationOperation.SUM,
        limit: Int = 200
    ): List<GroupCalculation> {
        require(groupColumn.isNotBlank()) { "Pilih kolom pengelompokan." }
        require(valueColumn.isNotBlank()) { "Pilih kolom yang dihitung." }
        val groups = linkedMapOf<String, MutableAggregate>()
        var lastId = 0L
        while (true) {
            val page = dao.getRecordsAfterId(datasetId, lastId, pageSize)
            if (page.isEmpty()) break
            page.forEach { record ->
                if (searchTerm.isNotBlank() && !matches(record, searchTerm)) return@forEach
                val key = readColumn(record, groupColumn).ifBlank { "(Kosong)" }
                groups.getOrPut(key) { MutableAggregate() }.add(readColumn(record, valueColumn))
            }
            lastId = page.last().id
            if (page.size < pageSize) break
        }
        return groups.entries
            .sortedByDescending { it.value.matchedRows }
            .take(limit.coerceIn(1, 500))
            .map { GroupCalculation(it.key, it.value.toResult(operation)) }
    }

    private fun readColumn(record: RecordEntity, requestedName: String): String {
        val normalized = normalize(requestedName)
        val fixed = when (normalized) {
            "kode", "kodebarang" -> record.code
            "nama", "namabarang" -> record.name
            "imei" -> record.imei
            "tanggal", "tanggalmasuk", "entrydate" -> record.entryDate
            else -> null
        }
        if (fixed != null) return fixed.trim()

        val extras = runCatching { JSONObject(record.extraJson) }.getOrDefault(JSONObject())
        val key = extras.keys().asSequence().firstOrNull { normalize(it) == normalized }
        return key?.let { extras.optString(it, "").trim() }.orEmpty()
    }

    private fun matches(record: RecordEntity, term: String): Boolean {
        val query = term.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return true
        if (record.code.contains(query, true) ||
            record.name.contains(query, true) ||
            record.imei.contains(query, true) ||
            record.entryDate.contains(query, true) ||
            record.extraJson.contains(query, true)
        ) return true
        return false
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    private class MutableAggregate {
        var matchedRows: Long = 0
            private set
        var nonEmptyCount: Long = 0
            private set
        var numericCount: Long = 0
            private set
        private var sum = 0.0
        private var min = Double.POSITIVE_INFINITY
        private var max = Double.NEGATIVE_INFINITY

        fun add(raw: String) {
            matchedRows++
            if (raw.isBlank()) return
            nonEmptyCount++
            val number = parseNumber(raw) ?: return
            numericCount++
            sum += number
            if (number < min) min = number
            if (number > max) max = number
        }

        fun toResult(operation: CalculationOperation): ScopeCalculation {
            val numericOnly = numericCount == nonEmptyCount
            val supported = operation == CalculationOperation.COUNT ||
                (numericOnly && numericCount > 0)
            val value = when {
                !supported -> null
                operation == CalculationOperation.COUNT -> nonEmptyCount.toDouble()
                numericCount == 0L -> null
                operation == CalculationOperation.SUM -> sum
                operation == CalculationOperation.AVERAGE -> sum / numericCount
                operation == CalculationOperation.MIN -> min
                operation == CalculationOperation.MAX -> max
                else -> null
            }
            return ScopeCalculation(
                operation = operation,
                value = value,
                nonEmptyCount = nonEmptyCount,
                numericCount = numericCount,
                matchedRows = matchedRows,
                supported = supported
            )
        }

        private fun parseNumber(source: String): Double? {
            var value = source.trim()
                .replace("Rp", "", ignoreCase = true)
                .replace("IDR", "", ignoreCase = true)
                .replace("$", "")
                .replace("€", "")
                .replace("£", "")
                .replace("¥", "")
                .replace(Regex("\\s+"), "")
            if (value.isBlank()) return null

            val negativeByParentheses = value.startsWith("(") && value.endsWith(")")
            value = value.removePrefix("(").removeSuffix(")")
            if (!Regex("^[+-]?[0-9][0-9,.]*$").matches(value)) return null
            val comma = value.lastIndexOf(',')
            val dot = value.lastIndexOf('.')
            value = when {
                comma >= 0 && dot >= 0 -> {
                    if (comma > dot) value.replace(".", "").replace(',', '.')
                    else value.replace(",", "")
                }
                comma >= 0 -> value.replace(',', '.')
                dot >= 0 -> {
                    val decimals = value.length - dot - 1
                    if (decimals == 3) value.replace(".", "") else value
                }
                else -> value
            }
            val parsed = value.toDoubleOrNull() ?: return null
            return if (negativeByParentheses) -kotlin.math.abs(parsed) else parsed
        }
    }
}
