package id.shofyan.searchengine.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Gemini helper is optional; all local search and storage remains offline-capable. */
class GeminiImportAssistant {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    fun mapDocument(apiKey: String, model: String, documentText: String): String {
        require(apiKey.isNotBlank()) { "API key Gemini belum diisi." }
        require(model.startsWith("gemini-")) { "Model Gemini tidak valid." }
        val prompt = """
            Ubah data dokumen berikut menjadi JSON valid saja.
            Format: {"columns":["nama kolom"],"rows":[["nilai sesuai urutan kolom"]]}.
            Pertahankan semua baris dan kolom, jangan mengarang nilai.
            Jika dokumen bukan tabel, buat kolom yang masuk akal dan pisahkan entri.
            Dokumen:
            ${documentText.take(120000)}
        """.trimIndent()
        val body = JSONObject()
            .put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            ))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("Gemini API gagal (${response.code}): ${payload.take(500)}")
            val root = JSONObject(payload)
            return root.getJSONArray("candidates")
                .getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getString("text")
        }
    }
}
