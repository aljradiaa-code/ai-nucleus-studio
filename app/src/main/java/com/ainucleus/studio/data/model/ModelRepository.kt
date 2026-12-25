package com.ainucleus.studio.data.model

import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.download.DownloadService
import com.ainucleus.studio.data.download.ResumableDownloader
import kotlinx.coroutines.flow.Flow

class ModelRepository(private val app: AIApplication) {
    private val dao get() = app.database.modelDao()
    val downloader = ResumableDownloader(app, dao)
    fun observeAll() = dao.observeAll()
    suspend fun getAll(): List<ModelEntity> = dao.getAll()
    fun observeActive() = dao.observeActive()
    suspend fun getActive(): ModelEntity? = dao.getActive()
    suspend fun getById(id: Long): ModelEntity? = dao.getById(id)
    suspend fun addModel(name: String, version: String, url: String, sizeBytes: Long, sha256: String? = null, quantization: String = "Q4_K_M"): Long = dao.upsert(ModelEntity(name = name, version = version, filePath = "", downloadUrl = url, expectedSizeBytes = sizeBytes, sha256Expected = sha256, quantization = quantization, status = "not_downloaded"))
    suspend fun setActive(id: Long) { dao.deactivateAll(); dao.activate(id) }
    fun startDownload(id: Long) = DownloadService.start(app, id)
    fun pauseDownload(id: Long) = DownloadService.pause(app, id)
    fun resumeDownload(id: Long) = DownloadService.resume(app, id)
    fun cancelDownload(id: Long) = DownloadService.cancel(app, id)
    fun observeDownload(id: Long) = downloader.observe(id)
    suspend fun deleteModel(model: ModelEntity) = downloader.deleteModel(model)

    suspend fun updateModelPath(modelId: Long, filePath: String, sizeBytes: Long) {
        val model = dao.getById(modelId) ?: return
        dao.update(model.copy(filePath = filePath, downloadedBytes = sizeBytes, expectedSizeBytes = sizeBytes, status = "verified", updatedAt = System.currentTimeMillis()))
    }

    companion object {
        val DEFAULT_MODELS = listOf(
            ModelPreset("TinyLlama-1.1B-Chat", "v1.0 Q4_K_M", "https://huggingface.co/TinyLlama/TinyLlama-1.1B-Chat-v1.0-GGUF/resolve/main/tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf", 637_565_136L, null, "Q4_K_M", "نموذج TinyLlama 1.1B بكمّية Q4_K_M، يتجاوز 600 ميجابايت. مثالي للهواتف بذاكرة 4GB+."),
            ModelPreset("Qwen2.5-0.5B-Instruct", "Q4_K_M", "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf", 421_000_000L, null, "Q4_K_M", "نموذج Qwen2.5 0.5B خفيف (400MB)، يعمل على أغلب الهواتف. أسرع لكن أقل دقة."),
            ModelPreset("Llama-3.2-1B-Instruct", "Q4_K_M", "https://huggingface.co/lmstudio-community/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf", 924_000_000L, null, "Q4_K_M", "نموذج Llama 3.2 1B (~900MB)، جودة أعلى. يتطلب هاتفاً بذاكرة 6GB+."),
            ModelPreset("Phi-3.5-mini-instruct", "Q4_K_M", "https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF/resolve/main/Phi-3.5-mini-instruct-Q4_K_M.gguf", 2_100_000_000L, null, "Q4_K_M", "نموذج Phi-3.5 mini 3.8B (~2.1GB)، جودة عالية لكن يحتاج هاتفاً قوياً بذاكرة 8GB+.")
        )
    }
}

data class ModelPreset(val name: String, val version: String, val url: String, val sizeBytes: Long, val sha256: String?, val quantization: String, val description: String)
