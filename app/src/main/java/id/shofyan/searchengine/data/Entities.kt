package id.shofyan.searchengine.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "datasets")
data class DatasetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val mode: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "dynamic_columns",
    indices = [Index("datasetId")]
)
data class DynamicColumnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val datasetId: Long,
    val columnName: String,
    val normalizedName: String,
    val position: Int
)

@Entity(
    tableName = "records",
    indices = [
        Index("datasetId"),
        Index("code"),
        Index("name"),
        Index("imei")
    ]
)
data class RecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val datasetId: Long,
    val code: String = "",
    val name: String = "",
    val imei: String = "",
    val entryDate: String = "",
    // Holds values for columns that are not part of the fixed schema.
    val extraJson: String = "{}"
)
