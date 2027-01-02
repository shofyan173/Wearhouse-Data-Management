package id.shofyan.searchengine.data

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.hwpf.HWPFDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.zip.ZipInputStream

/** Offline text/table extraction for common office documents and PDF. */
class DocumentTextExtractor(private val context: Context) {
    fun extract(uri: Uri, displayName: String): String {
        PDFBoxResourceLoader.init(context)
        val stream = context.contentResolver.openInputStream(uri)
            ?: error("File tidak dapat dibuka.")
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return stream.use {
            when (ext) {
                "xlsx" -> extractXlsx(it)
                "xls" -> error("Format .XLS lama belum didukung. Simpan ulang sebagai .XLSX lalu impor kembali.")
                "docx" -> XWPFDocument(it).use { doc ->
                    buildString {
                        doc.paragraphs.forEach { appendLine(it.text) }
                        doc.tables.forEach { table ->
                            table.rows.forEach { row ->
                                appendLine(row.tableCells.joinToString("\t") { cell -> cell.text })
                            }
                        }
                    }
                }
                "doc" -> HWPFDocument(it).use { doc -> doc.range.text() }
                "pdf" -> PDDocument.load(it).use { doc -> PDFTextStripper().getText(doc) }
                "csv", "txt" -> BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText().removePrefix("\uFEFF")
                else -> error("Format tidak didukung: .$ext")
            }
        }.also { require(it.isNotBlank()) { "Dokumen tidak memiliki teks yang dapat diekstrak." } }
    }

    /**
     * Minimal XLSX reader built only on Android XmlPullParser + ZIP APIs.
     * It deliberately avoids POI/AWT and StAX implementations unavailable on Android.
     */
    private fun extractXlsx(input: InputStream): String {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    zip.copyTo(out)
                    entries[entry.name] = out.toByteArray()
                }
                zip.closeEntry()
            }
        }
        val workbookBytes = entries["xl/workbook.xml"] ?: error("File XLSX tidak valid: workbook.xml tidak ditemukan.")
        val relBytes = entries["xl/_rels/workbook.xml.rels"]
        val sheetRelId = findFirstSheetRelationship(workbookBytes)
            ?: error("Workbook tidak memiliki sheet.")
        val sheetPath = resolveSheetPath(relBytes, sheetRelId)
            ?: error("Lokasi worksheet tidak ditemukan.")
        val sheetBytes = entries[sheetPath] ?: error("Isi worksheet tidak ditemukan: $sheetPath")
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::readSharedStrings).orEmpty()
        val rows = readWorksheet(sheetBytes, sharedStrings)
        if (rows.isEmpty()) error("Workbook tidak memiliki data.")
        return rows.joinToString("\n") { row -> row.joinToString("\t") { it.replace("\t", " ").replace("\r", " ").replace("\n", " ") } }
    }

    private fun parser(bytes: ByteArray): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(ByteArrayInputStream(bytes), "UTF-8")
    }

    private fun findFirstSheetRelationship(bytes: ByteArray): String? {
        val p = parser(bytes)
        var inSheets = false
        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "sheets") inSheets = true
            else if (p.eventType == XmlPullParser.END_TAG && p.name == "sheets") inSheets = false
            else if (inSheets && p.eventType == XmlPullParser.START_TAG && p.name == "sheet") {
                for (i in 0 until p.attributeCount) {
                    if (p.getAttributeName(i) == "id") return p.getAttributeValue(i)
                }
            }
            p.next()
        }
        return null
    }

    private fun resolveSheetPath(bytes: ByteArray?, relId: String): String? {
        if (bytes == null) return "xl/worksheets/sheet1.xml"
        val p = parser(bytes)
        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "Relationship") {
                var id: String? = null
                var target: String? = null
                for (i in 0 until p.attributeCount) {
                    when (p.getAttributeName(i)) {
                        "Id" -> id = p.getAttributeValue(i)
                        "Target" -> target = p.getAttributeValue(i)
                    }
                }
                if (id == relId && target != null) {
                    val normalized = target.replace(92.toChar(), '/').removePrefix("/")
                    return if (normalized.startsWith("xl/")) normalized else "xl/$normalized"
                }
            }
            p.next()
        }
        return null
    }

    private fun readSharedStrings(bytes: ByteArray): List<String> {
        val result = ArrayList<String>()
        val p = parser(bytes)
        var inItem = false
        val current = StringBuilder()
        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            when {
                p.eventType == XmlPullParser.START_TAG && p.name == "si" -> {
                    inItem = true
                    current.setLength(0)
                }
                inItem && p.eventType == XmlPullParser.START_TAG && p.name == "t" -> current.append(p.nextText())
                p.eventType == XmlPullParser.END_TAG && p.name == "si" -> {
                    result.add(current.toString())
                    inItem = false
                }
            }
            p.next()
        }
        return result
    }

    private fun readWorksheet(bytes: ByteArray, shared: List<String>): List<List<String>> {
        val output = ArrayList<List<String>>()
        val p = parser(bytes)
        var rowCells: MutableMap<Int, String>? = null
        var maxColumn = -1
        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "row") {
                rowCells = sortedMapOf()
                maxColumn = -1
            } else if (p.eventType == XmlPullParser.START_TAG && p.name == "c" && rowCells != null) {
                val ref = (0 until p.attributeCount).firstNotNullOfOrNull { i ->
                    if (p.getAttributeName(i) == "r") p.getAttributeValue(i) else null
                }
                val type = (0 until p.attributeCount).firstNotNullOfOrNull { i ->
                    if (p.getAttributeName(i) == "t") p.getAttributeValue(i) else null
                }
                val col = ref?.let(::columnIndex) ?: (maxColumn + 1)
                val value = readCellValue(p, type, shared)
                rowCells[col] = value
                if (col > maxColumn) maxColumn = col
            } else if (p.eventType == XmlPullParser.END_TAG && p.name == "row" && rowCells != null) {
                val width = (maxColumn + 1).coerceAtLeast((rowCells.keys.maxOrNull() ?: -1) + 1)
                output.add((0 until width).map { rowCells[it].orEmpty() })
                rowCells = null
            }
            p.next()
        }
        return output
    }

    private fun readCellValue(p: XmlPullParser, type: String?, shared: List<String>): String {
        val cellDepth = p.depth
        var raw = ""
        val inline = StringBuilder()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "v" -> raw = p.nextText()
                    "t" -> inline.append(p.nextText())
                }
            } else if (p.eventType == XmlPullParser.END_TAG && p.name == "c" && p.depth == cellDepth) break
        }
        return when (type) {
            "s" -> raw.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
            "inlineStr", "str" -> if (inline.isNotEmpty()) inline.toString() else raw
            "b" -> if (raw == "1") "TRUE" else if (raw == "0") "FALSE" else raw
            else -> raw
        }
    }

    private fun columnIndex(cellRef: String): Int {
        var value = 0
        for (ch in cellRef) {
            if (ch !in 'A'..'Z' && ch !in 'a'..'z') break
            value = value * 26 + (ch.uppercaseChar() - 'A' + 1)
        }
        return (value - 1).coerceAtLeast(0)
    }
}
