package id.shofyan.searchengine.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.Locale

@Database(
    entities = [DatasetEntity::class, DynamicColumnEntity::class, RecordEntity::class],
    version = 3,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun searchDao(): SearchDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        /**
         * Convert legacy US MM/DD/YY(YY) values to Indonesian DD/MM/YY(YY).
         * The conversion only updates entryDate and never deletes records.
         */
        private fun migrateLegacyDates(db: SupportSQLiteDatabase) {
            db.query("SELECT id, entryDate FROM records").use { cursor ->
                val updates = mutableListOf<Pair<Long, String>>()
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val raw = cursor.getString(1)?.trim().orEmpty()
                    val match = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2}|\\d{4})$").matchEntire(raw)
                        ?: continue
                    val month = match.groupValues[1].toIntOrNull() ?: continue
                    val day = match.groupValues[2].toIntOrNull() ?: continue
                    val year = match.groupValues[3]
                    if (month !in 1..12 || day !in 1..31) continue
                    val converted = String.format(Locale.ROOT, "%02d/%02d/%s", day, month, year)
                    if (converted != raw) updates += id to converted
                }
                updates.forEach { (id, date) ->
                    db.execSQL("UPDATE records SET entryDate = ? WHERE id = ?", arrayOf(date, id))
                }
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = migrateLegacyDates(db)
        }

        // Version 2 shipped with an incorrectly escaped date regex; rerun conversion
        // for those installations without touching any other fields.
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = migrateLegacyDates(db)
        }

        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "search_engine.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
