package com.ainucleus.studio.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "evolution_log",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId"), Index("eventType")])
data class EvolutionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val eventType: String, val title: String, val description: String,
    val metadata: String? = null, val severity: String = "info",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "weaknesses",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId"), Index("status")])
data class WeaknessEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val category: String, val description: String,
    val sampleQuestion: String? = null, val expectedAnswer: String? = null,
    val actualAnswer: String? = null, val status: String = "open",
    val createdAt: Long = System.currentTimeMillis()
)
