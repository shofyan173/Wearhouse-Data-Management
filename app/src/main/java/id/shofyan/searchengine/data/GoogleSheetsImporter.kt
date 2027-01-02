package id.shofyan.searchengine.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

class GoogleSheetsImporter(private val importer: CsvImporter) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    data class SheetAddress(val spreadsheetId: String, val gid: String)

    fun parseLink(link: String): SheetAddress {
        val uri = runCatching { URI(link.trim()) }.getOrElse { error("Link Google Sheets tidak valid.") }
        require(uri.scheme == "https" && (uri.host == "docs.google.com" || uri.host == "drive.google.com")) {
            "Gunakan link Google Sheets dari docs.google.com."
        }
        val path = uri.path.orEmpty()
        val match = Regex("/spreadsheets/d/([a-zA-Z0-9_-]+)").find(path)
            ?: error("ID spreadsheet tidak ditemukan pada link.")
        val queryGid = uri.rawQuery.orEmpty().split("&").firstOrNull { it.startsWith("gid=") }?.substringAfter("=")
        val fragmentGid = uri.fragment.orEmpty().split("&").firstOrNull { it.startsWith("gid=") }?.substringAfter("=")
        return SheetAddress(match.groupValues[1], queryGid ?: fragmentGid ?: "0")
    }

    fun fetchCsv(link: String): String {
        val address = parseLink(link)
        val url = "https://docs.google.com/spreadsheets/d/${address.spreadsheetId}/export?format=csv&gid=${address.gid}"
        val request = Request.Builder().url(url).header("Accept", "text/csv,*/*").build()
        client.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) error("Spreadsheet privat. Ubah akses menjadi Siapa saja yang memiliki link — Viewer.")
            if (!response.isSuccessful) error("Google Sheets tidak dapat diakses (HTTP ${response.code}). Periksa link dan izin akses.")
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) error("Sheet kosong atau tab tidak ditemukan.")
            if (body.trimStart().startsWith("<")) error("Google mengembalikan halaman akses, bukan CSV. Pastikan spreadsheet publik untuk siapa saja yang memiliki link.")
            return body
        }
    }

    fun preview(link: String): Pair<List<String>, List<List<String>>> =
        importer.previewExtractedText(fetchCsv(link))

    suspend fun sync(link: String, datasetName: String): CsvImportResult {
        val (headers, rows) = preview(link)
        return importer.importStructured(datasetName, headers, rows)
    }
}
