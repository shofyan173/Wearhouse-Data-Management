package id.shofyan.searchengine.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class GoogleSheetsSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("google_sheets_sync", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", true)) return Result.success()
        val link = prefs.getString("link", null) ?: return Result.success()
        val name = prefs.getString("dataset", "Google Sheets") ?: "Google Sheets"
        return try {
            val database = AppDatabase.get(applicationContext)
            val importer = CsvImporter(applicationContext, database)
            GoogleSheetsImporter(importer).sync(link, name)
            GoogleSheetsSyncScheduler(applicationContext).markUpdated()
            Result.success()
        } catch (error: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
