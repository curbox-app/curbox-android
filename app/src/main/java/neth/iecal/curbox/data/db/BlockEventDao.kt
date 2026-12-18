package neth.iecal.curbox.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BlockEventDao {
    @Insert
    suspend fun insert(event: BlockEventEntity)

    @Query("SELECT * FROM block_events WHERE timestamp >= :since ORDER BY timestamp DESC LIMIT :limit")
    fun getSince(since: Long, limit: Int): Flow<List<BlockEventEntity>>

    @Query("SELECT COUNT(*) FROM block_events WHERE timestamp >= :since")
    fun countSince(since: Long): Flow<Int>

    @Query(
        "SELECT packageName, COUNT(*) AS count FROM block_events WHERE timestamp >= :since " +
            "GROUP BY packageName ORDER BY count DESC LIMIT :limit"
    )
    fun topAppsSince(since: Long, limit: Int): Flow<List<BlockedAppCount>>

    @Query("DELETE FROM block_events")
    suspend fun deleteAll()
}

data class BlockedAppCount(val packageName: String, val count: Int)
