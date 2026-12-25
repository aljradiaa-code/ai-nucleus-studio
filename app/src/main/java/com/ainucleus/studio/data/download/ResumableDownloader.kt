package com.ainucleus.studio.data.download

import android.content.Context
import android.util.Log
import com.ainucleus.studio.data.db.dao.ModelDao
import com.ainucleus.studio.data.integrity.GgufInspector
import com.ainucleus.studio.data.db.entity.ModelEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ResumableDownloader(private val context: Context, private val modelDao: ModelDao) {
    private val client = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).followRedirects(true).build()
    private val states = mutableMapOf<Long, MutableStateFlow<DownloadState>>()
    private val cancelTokens = mutableMapOf<Long, AtomicBoolean>()
    private val pauseTokens = mutableMapOf<Long, AtomicBoolean>()
    @Synchronized fun observe(modelId: Long): StateFlow<DownloadState> = states.getOrPut(modelId) { MutableStateFlow(DownloadState(modelId, 0, 0, 0, 0, false, false, false, false)) }.asStateFlow()
    @Synchronized private fun setState(modelId: Long, state: DownloadState) { (states.getOrPut(modelId) { MutableStateFlow(state) }).value = state }
    fun isPaused(modelId: Long): Boolean = pauseTokens[modelId]?.get() == true

    suspend fun startDownload(modelId: Long, scope: CoroutineScope): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val model = modelDao.getById(modelId) ?: return@withContext Result.failure(IllegalStateException("النموذج غير موجود"))
            if (modelDao.countVerifiedByUrl(model.downloadUrl) > 0 && model.status == "verified") { setState(modelId, DownloadState(modelId, model.expectedSizeBytes, model.expectedSizeBytes, 0, 0, false, true, false, true)); return@withContext Result.success(Unit) }
            val cancelToken = AtomicBoolean(false).also { cancelTokens[modelId] = it }; val pauseToken = AtomicBoolean(false).also { pauseTokens[modelId] = it }
            val modelDir = File(context.filesDir, "models").apply { mkdirs() }; val partFile = File(modelDir, "${model.id}.gguf.part"); val finalFile = File(modelDir, "${model.id}.gguf")
            var startBytes = if (partFile.exists()) partFile.length() else 0L
            val totalSize = fetchTotalSize(model.downloadUrl, model.expectedSizeBytes)
            modelDao.updateProgress(modelId, startBytes, "downloading"); setState(modelId, DownloadState(modelId, startBytes, totalSize, 0, totalSize - startBytes, false, false, false, false))
            val builder = Request.Builder().url(model.downloadUrl); if (startBytes > 0) builder.header("Range", "bytes=$startBytes-")
            val response = client.newCall(builder.build()).execute()
            if (!response.isSuccessful && response.code != 206) { val msg = "فشل التنزيل: HTTP ${response.code}"; modelDao.updateStatus(modelId, "error", err = msg); return@withContext Result.failure(IOException(msg)) }
            val body = response.body ?: throw IOException("استجابة فارغة"); val contentLength = body.contentLength()
            val actualTotal = if (response.code == 206 && startBytes > 0) startBytes + (if (contentLength > 0) contentLength else 0) else if (contentLength > 0) contentLength else totalSize
            val raf = RandomAccessFile(partFile, "rw"); raf.seek(startBytes); val source = body.source(); val buffer = okio.Buffer()
            var lastSpeedAt = System.currentTimeMillis(); var lastBytes = startBytes; var speed = 0L
            try { while (true) {
                if (cancelToken.get() || pauseToken.get()) { raf.close(); response.close(); modelDao.updateProgress(modelId, partFile.length(), "paused"); setState(modelId, observe(modelId).value.copy(isPaused = true, downloadedBytes = partFile.length())); return@withContext Result.success(Unit) }
                val read = source.read(buffer, 64 * 1024L); if (read == -1L) break
                raf.write(buffer.readByteArray()); startBytes += read
                val now = System.currentTimeMillis()
                if (now - lastSpeedAt >= 500) { speed = ((startBytes - lastBytes) * 1000) / (now - lastSpeedAt).coerceAtLeast(1); lastBytes = startBytes; lastSpeedAt = now }
                setState(modelId, DownloadState(modelId, startBytes, actualTotal, speed, (actualTotal - startBytes).coerceAtLeast(0), false, false, false, false))
                if (startBytes % (256 * 1024) < read) modelDao.updateProgress(modelId, startBytes, "downloading")
            } } finally { try { raf.close() } catch (_: Exception) {}; response.close() }
            modelDao.updateStatus(modelId, "downloaded"); setState(modelId, observe(modelId).value.copy(isCompleted = true, downloadedBytes = actualTotal, totalBytes = actualTotal))
            val sha = sha256(partFile)
            val hashOk = model.sha256Expected == null || sha.equals(model.sha256Expected, ignoreCase = true)
            val gguf = GgufInspector.inspect(partFile)
            if (hashOk && gguf.ok) {
                if (finalFile.exists()) finalFile.delete()
                partFile.renameTo(finalFile)
                modelDao.update(model.copy(filePath = finalFile.absolutePath, downloadedBytes = actualTotal, expectedSizeBytes = actualTotal, sha256Actual = sha, status = "verified", errorMessage = null, updatedAt = System.currentTimeMillis()))
                setState(modelId, DownloadState(modelId, actualTotal, actualTotal, 0, 0, false, true, false, true))
                Result.success(Unit)
            } else {
                val msg = if (!hashOk) "بصمة SHA-256 غير مطابقة" else "ملف GGUF غير صالح: ${gguf.messageAr ?: "بنية تالفة"}"
                try { partFile.delete() } catch (_: Exception) {}
                modelDao.updateProgress(modelId, 0, "error")
                modelDao.updateStatus(modelId, "error", sha, msg)
                setState(modelId, observe(modelId).value.copy(isCompleted = false, isPaused = false, downloadedBytes = 0, totalBytes = actualTotal))
                Result.failure(IOException(msg))
            }
        } catch (e: Exception) { Log.e(TAG, "download failed", e); try { modelDao.updateStatus(modelId, "error", err = e.message ?: "خطأ") } catch (_: Exception) {}; Result.failure(e) }
    }
    fun pause(modelId: Long) { pauseTokens[modelId]?.set(true) }
    fun cancel(modelId: Long) { cancelTokens[modelId]?.set(true) }
    @Synchronized fun resume(modelId: Long) { pauseTokens[modelId]?.set(false) }
    private fun fetchTotalSize(url: String, fallback: Long): Long = try { val req = Request.Builder().url(url).head().build(); client.newCall(req).execute().use { it.header("Content-Length")?.toLongOrNull() ?: fallback } } catch (_: Exception) { fallback }
    private fun sha256(file: File): String { val md = MessageDigest.getInstance("SHA-256"); file.inputStream().use { fis -> val buf = ByteArray(64 * 1024); while (true) { val n = fis.read(buf); if (n <= 0) break; md.update(buf, 0, n) } }; return md.digest().joinToString("") { "%02x".format(it) } }
    suspend fun deleteModel(model: ModelEntity) = withContext(Dispatchers.IO) { val dir = File(context.filesDir, "models"); File(dir, "${model.id}.gguf").delete(); File(dir, "${model.id}.gguf.part").delete(); modelDao.delete(model) }
    companion object { private const val TAG = "Downloader" }
}
