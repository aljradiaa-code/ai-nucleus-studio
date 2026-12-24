package com.ainucleus.studio.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "evaluations",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId")])
data class EvaluationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val modelVersion: String, val evalType: String,
    val totalQuestions: Int, val correctAnswers: Int, val accuracy: Float,
    val avgLatencyMs: Long = 0, val notes: String? = null, val passed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "model_versions",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId")])
data class ModelVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val versionLabel: String, val versionCode: Int,
    val parentVersion: Int? = null, val trainingMethod: String? = null,
    val datasetId: Long? = null, val filePath: String? = null,
    val sha256: String? = null, val status: String = "current",
    val notes: String? = null, val createdAt: Long = System.currentTimeMillis()
)
