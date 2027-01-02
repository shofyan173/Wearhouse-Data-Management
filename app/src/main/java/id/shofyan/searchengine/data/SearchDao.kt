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

    @Query("SELECT * FROM records")
    suspend fun getAllRecordsForDuplicateCheck(): List<RecordEntity>

    @Query("""
        SELECT * FROM records
        WHERE (:datasetId IS NULL OR datasetId = :datasetId)
          AND (
               :term = ''
               OR code LIKE '%' || :term || '%'
               OR name LIKE '%' || :term || '%'
               OR imei LIKE '%' || :term || '%'
               OR entryDate LIKE '%' || :term || '%'
               OR extraJson LIKE '%' || :term || '%'
          )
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
    suspend fun search(term: String, datasetId: Long? = null): List<RecordEntity>

    @Query("SELECT COUNT(*) FROM records WHERE (:datasetId IS NULL OR datasetId = :datasetId)")
    suspend fun recordCount(datasetId: Long? = null): Long

    @Query("SELECT * FROM datasets ORDER BY createdAt DESC")
    suspend fun getDatasets(): List<DatasetEntity>

    @Query("SELECT * FROM dynamic_columns WHERE (:datasetId IS NULL OR datasetId = :datasetId) ORDER BY datasetId, position")
    suspend fun getDynamicColumns(datasetId: Long? = null): List<DynamicColumnEntity>

    @Query("SELECT COUNT(*) FROM records WHERE datasetId = :datasetId")
    suspend fun countDatasetRecords(datasetId: Long): Long

    @Query("SELECT * FROM records WHERE id > :afterId AND (:datasetId IS NULL OR datasetId = :datasetId) ORDER BY id ASC LIMIT :limit")
    suspend fun getRecordsAfterId(datasetId: Long?, afterId: Long, limit: Int): List<RecordEntity>

    @Query("DELETE FROM records WHERE datasetId = :datasetId")
    suspend fun deleteDatasetRecords(datasetId: Long)

    @Query("DELETE FROM dynamic_columns WHERE datasetId = :datasetId")
    suspend fun deleteDatasetColumns(datasetId: Long)

    @Query("DELETE FROM datasets WHERE id = :datasetId")
    suspend fun deleteDataset(datasetId: Long)
}
