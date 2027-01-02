package id.shofyan.searchengine.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class GoogleSheetsSyncScheduler(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("google_sheets_sync", Context.MODE_PRIVATE)

    data class SavedSource(val link: String, val datasetName: String, val enabled: Boolean, val lastUpdated: String)

    fun saveSource(link: String, datasetName: String, enabled: Boolean) {
        prefs.edit().putString("link", link).putString("dataset", datasetName)
            .putBoolean("enabled", enabled).apply()
        if (enabled) schedule() else WorkManager.getInstance(appContext).cancelUniqueWork(WORK_NAME)
    }

    fun loadSource(): SavedSource? {
        val link = prefs.getString("link", null)?.takeIf { it.isNotBlank() } ?: return null
        return SavedSource(link, prefs.getString("dataset", "Google Sheets") ?: "Google Sheets",
            prefs.getBoolean("enabled", true), prefs.getString("last_updated", "") ?: "")
    }

    fun markUpdated() {
        val stamp = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("id", "ID")).format(Date())
        prefs.edit().putString("last_updated", stamp).apply()
    }

    private fun schedule() {
        val request = PeriodicWorkRequestBuilder<GoogleSheetsSyncWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    companion object { const val WORK_NAME = "google_sheets_daily_sync" }
}
