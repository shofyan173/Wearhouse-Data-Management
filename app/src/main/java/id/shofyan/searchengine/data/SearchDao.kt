package id.shofyan.searchengine.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SearchDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDataset(dataset: DatasetEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertColumns(columns: List<DynamicColumnEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecords(records: List<RecordEntity>)

    @Query("""
        SELECT * FROM records
        WHERE :term = ''
           OR code LIKE '%' || :term || '%'
           OR name LIKE '%' || :term || '%'
           OR imei LIKE '%' || :term || '%'
           OR entryDate LIKE '%' || :term || '%'
           OR extraJson LIKE '%' || :term || '%'
        ORDER BY
            CASE
                WHEN :term != '' AND lower(code) = lower(:term) THEN 0
                WHEN :term != '' AND lower(imei) = lower(:term) THEN 0
                WHEN :term != '' AND lower(name) = lower(:term) THEN 0
                WHEN :term != '' AND lower(entryDate) = lower(:term) THEN 1
                ELSE 2
            END,
            id DESC
        LIMIT 100
    """)
    suspend fun search(term: String): List<RecordEntity>

    @Query("SELECT COUNT(*) FROM records")
    suspend fun recordCount(): Long

    @Query("SELECT * FROM datasets ORDER BY createdAt DESC")
    suspend fun getDatasets(): List<DatasetEntity>
}
