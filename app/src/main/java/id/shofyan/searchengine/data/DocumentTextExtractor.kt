package id.shofyan.searchengine.data

import android.content.Context
import android.net.Uri
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.hwpf.HWPFDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

/** Offline text/table extraction for common office documents and PDF. */
class DocumentTextExtractor(private val context: Context) {
    fun extract(uri: Uri, displayName: String): String {
        PDFBoxResourceLoader.init(context)
        val stream = context.contentResolver.openInputStream(uri)
            ?: error("File tidak dapat dibuka.")
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return stream.use {
            when (ext) {
                "xlsx", "xls" -> WorkbookFactory.create(it).use { workbook ->
                    buildString {
                        for (sheet in workbook) {
                            appendLine("# ${sheet.sheetName}")
                            for (row in sheet) {
                                val cells = row.map { cell ->
                                    cell.toString().replace("\t", " ").replace("\n", " ").trim()
                                }
                                appendLine(cells.joinToString("\t"))
                            }
                        }
                    }
                }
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
                "doc" -> HWPFDocument(it).use { doc ->
                    doc.range.text()
                }
                "pdf" -> PDDocument.load(it).use { doc ->
                    PDFTextStripper().getText(doc)
                }
                "csv", "txt" -> BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
                    .removePrefix("\uFEFF")
                else -> error("Format tidak didukung: .$ext")
            }
        }.also { require(it.isNotBlank()) { "Dokumen tidak memiliki teks yang dapat diekstrak." } }
    }
}
