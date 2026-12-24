package com.ainucleus.studio.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "trades",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId"), Index("status")])
data class TradeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val symbol: String, val timeframe: String,
    val entryTime: Long, val exitTime: Long? = null,
    val entryPrice: Float, val exitPrice: Float? = null,
    val direction: String, val size: Float, val pnl: Float = 0f,
    val balanceAfter: Float, val status: String = "OPEN",
    val entryReason: String? = null, val exitReason: String? = null,
    val aiEvaluation: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "trade_memory",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId")])
data class TradeMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val pattern: String, val action: String,
    val outcome: String, val lesson: String,
    val embedding: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)
