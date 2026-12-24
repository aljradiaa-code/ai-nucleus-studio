package com.ainucleus.studio.data.download

data class DownloadState(val modelId: Long, val downloadedBytes: Long, val totalBytes: Long, val speedBytesPerSec: Long, val remainingBytes: Long, val isPaused: Boolean, val isCompleted: Boolean, val isVerifying: Boolean, val isVerified: Boolean, val errorMessage: String? = null) {
    val progress: Float get() = if (totalBytes > 0) downloadedBytes.toFloat() / totalBytes else 0f
    val progressPercent: Int get() = (progress * 100).toInt().coerceIn(0, 100)
}
