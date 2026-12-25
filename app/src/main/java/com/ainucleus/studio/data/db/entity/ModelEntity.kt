package com.ainucleus.studio.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String, val version: String, val filePath: String,
    val downloadUrl: String, val expectedSizeBytes: Long,
    val downloadedBytes: Long = 0, val sha256Expected: String? = null,
    val sha256Actual: String? = null, val status: String = "not_downloaded",
    val quantization: String = "Q4_K_M", val format: String = "GGUF",
    val isActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val errorMessage: String? = null,
    /** آخر فحص سلامة عميق ناجح/منفّذ (0 = لم يُفحص بعد). */
    @ColumnInfo(defaultValue = "0") val lastVerifiedAt: Long = 0L
)
