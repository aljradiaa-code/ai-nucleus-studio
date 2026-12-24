package com.ainucleus.studio.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ainucleus.studio.data.db.entity.TradeEntity
import com.ainucleus.studio.data.db.entity.TradeMemoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TradeDao {

    // Trades
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrade(trade: TradeEntity): Long

    @Update
    suspend fun updateTrade(trade: TradeEntity)

    @Query("SELECT * FROM trades WHERE modelId = :modelId AND status = 'OPEN' LIMIT 1")
    suspend fun getOpenTrade(modelId: Long): TradeEntity?

    @Query("SELECT * FROM trades WHERE modelId = :modelId ORDER BY entryTime DESC")
    fun observeTrades(modelId: Long): Flow<List<TradeEntity>>

    @Query("SELECT * FROM trades WHERE modelId = :modelId AND status = 'OPEN' LIMIT 1")
    fun observeOpenTrade(modelId: Long): Flow<TradeEntity?>

    @Query("SELECT * FROM trades WHERE modelId = :modelId ORDER BY entryTime DESC")
    suspend fun getTrades(modelId: Long): List<TradeEntity>

    @Query("SELECT COUNT(*) FROM trades WHERE modelId = :modelId")
    suspend fun countTrades(modelId: Long): Int

    @Query("SELECT * FROM trades WHERE id = :id")
    suspend fun getTradeById(id: Long): TradeEntity?

    // Memory
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemory(memory: TradeMemoryEntity): Long

    @Query("SELECT * FROM trade_memory WHERE modelId = :modelId ORDER BY createdAt DESC")
    fun observeMemories(modelId: Long): Flow<List<TradeMemoryEntity>>

    @Query("SELECT * FROM trade_memory WHERE modelId = :modelId ORDER BY createdAt DESC")
    suspend fun getMemories(modelId: Long): List<TradeMemoryEntity>

    @Query("SELECT * FROM trade_memory WHERE modelId = :modelId AND (pattern LIKE '%' || :query || '%' OR lesson LIKE '%' || :query || '%') ORDER BY createdAt DESC LIMIT :limit")
    suspend fun searchMemories(modelId: Long, query: String, limit: Int = 10): List<TradeMemoryEntity>
}
