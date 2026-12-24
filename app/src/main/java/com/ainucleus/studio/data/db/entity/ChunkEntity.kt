package com.ainucleus.studio.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "chunks",
    foreignKeys = [
        ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId"), Index("modelId"), Index("topic")])
data class ChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val documentId: Long, val chunkIndex: Int,
    val content: String, val heading: String? = null, val chapter: String? = null,
    val pageNumber: Int = 0, val topic: String? = null, val subTopic: String? = null,
    val embedding: String? = null, val tokenCount: Int = 0,
    val qualityScore: Float = 1.0f, val isApproved: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)
