package com.ainucleus.studio.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "documents", foreignKeys = [ForeignKey(entity = ModelEntity::class, parentColumns = ["id"], childColumns = ["modelId"], onDelete = ForeignKey.CASCADE)], indices = [Index("modelId")])
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: Long, val fileName: String, val fileType: String, val fileSize: Long,
    val sourceUri: String, val title: String? = null, val author: String? = null,
    val pageCount: Int = 0, val totalChunks: Int = 0, val status: String = "pending",
    val importedAt: Long = System.currentTimeMillis(), val processedAt: Long? = null,
    val sha256: String? = null
)

// ChunkEntity معرّفة في ChunkEntity.kt (كانت مكررة هنا — سبب فشل التجميع)
