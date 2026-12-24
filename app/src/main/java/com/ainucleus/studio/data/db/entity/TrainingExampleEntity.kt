package com.ainucleus.studio.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "training_examples",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId"), Index("datasetId"), Index("category")])
data class TrainingExampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val datasetId: Long, val category: String,
    val prompt: String, val response: String, val sourceRef: String? = null,
    val teacherModel: String? = null, val isApproved: Boolean = false,
    val isDuplicate: Boolean = false, val qualityScore: Float = 0.0f,
    val createdAt: Long = System.currentTimeMillis(),
    // إضافات v3.0: أثر المصدر، بوابة الجودة، تقسيم train/val
    val sourceChunkId: Long? = null,
    val sourceDocId: Long? = null,
    val grounded: Boolean = true,
    val qualityFlags: String? = null,
    val split: String = "train",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "datasets",
    foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("modelId")])
data class DatasetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val name: String, val specialization: String,
    val format: String = "jsonl", val exampleCount: Int = 0,
    val exportPath: String? = null, val createdAt: Long = System.currentTimeMillis(),
    // إضافات v3.0: إحصاءات الاعتماد والتقسيم وحالة المجموعة
    val approvedCount: Int = 0,
    val trainCount: Int = 0,
    val valCount: Int = 0,
    val status: String = "draft",
    val notes: String? = null,
    val synthetic: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)
