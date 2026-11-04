package com.dextral.fileshare.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.dextral.fileshare.transfer.session.HistoryRecord
import com.dextral.fileshare.transfer.session.HistorySink
import com.dextral.fileshare.transfer.session.TransferDirection
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "history")
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** [TransferDirection] name. */
    val direction: String,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val uri: String?,
    val peer: String?,
    val channel: String,
    val success: Boolean,
    val timestampMs: Long,
) {
    val isReceived: Boolean get() = direction == TransferDirection.RECEIVED.name
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY timestampMs DESC")
    fun observeAll(): Flow<List<HistoryEntity>>

    @Insert
    suspend fun insert(entity: HistoryEntity): Long

    @Query("DELETE FROM history")
    suspend fun clearAll()
}

@Database(entities = [HistoryEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "fileshare.db").build()
    }
}

class HistoryRepository(private val dao: HistoryDao) : HistorySink {
    val history: Flow<List<HistoryEntity>> = dao.observeAll()

    override suspend fun record(record: HistoryRecord) {
        dao.insert(
            HistoryEntity(
                direction = record.direction.name,
                fileName = record.fileName,
                sizeBytes = record.sizeBytes,
                mimeType = record.mimeType,
                uri = record.uri,
                peer = record.peer,
                channel = record.channel,
                success = record.success,
                timestampMs = record.timestampMs,
            )
        )
    }

    suspend fun clear() = dao.clearAll()
}
