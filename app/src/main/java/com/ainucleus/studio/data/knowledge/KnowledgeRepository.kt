package com.ainucleus.studio.data.knowledge

import android.net.Uri
import androidx.room.withTransaction
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.DocumentEntity
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class KnowledgeRepository(private val app: AIApplication) {
    data class ImportResult(val documentId: Long, val chunks: Int, val pages: Int, val warning: String?)
    private val dao get() = app.database.knowledgeDao()
    private val extractor = TextExtractor(app)
    private val chunker = SemanticChunker()
    fun observeDocuments(modelId: Long) = dao.observeDocuments(modelId)
    fun observeChunkCount(modelId: Long) = dao.observeChunkCount(modelId)

    suspend fun importDocument(modelId: Long, uri: Uri, fileName: String): ImportResult = withContext(Dispatchers.IO) {
        val ext = fileName.substringAfterLast('.', "txt").lowercase()
        val result = extractor.extract(uri, fileName, ext)
        if (result.pages.isEmpty()) {
            throw IllegalStateException(result.warning ?: "لم يُستخرج أي نص من الملف")
        }
        val doc = DocumentEntity(
            modelId = modelId, fileName = fileName, fileType = ext,
            fileSize = try { app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L } catch (_: Exception) { 0L },
            sourceUri = uri.toString(), title = result.title, pageCount = result.pages.size,
            totalChunks = 0, status = "extracted"
        )
        val docId = dao.insertDocument(doc)
        val chunks = chunker.chunk(result.pages, modelId, docId, result.title)
        if (chunks.isEmpty()) {
            dao.deleteDocument(doc.copy(id = docId))
            throw IllegalStateException(result.warning ?: "لم يُنتج الملف أي مقاطع قابلة للفهرسة")
        }
        dao.insertChunks(chunks)
        dao.updateDocument(doc.copy(id = docId, totalChunks = chunks.size, status = "extracted", processedAt = System.currentTimeMillis()))
        val desc = buildString {
            append("النوع: $ext، الصفحات: ${result.pages.size}، المقاطع: ${chunks.size}")
            if (result.warning != null) append(" — تحذير: ${result.warning}")
        }
        app.database.evolutionDao().insert(EvolutionLogEntity(modelId = modelId, eventType = "file_added", title = "إضافة مستند: $fileName", description = desc))
        ImportResult(docId, chunks.size, result.pages.size, result.warning)
    }

    suspend fun getChunks(modelId: Long) = dao.getChunks(modelId)
    suspend fun getChunksOf(docId: Long) = dao.getChunksOf(docId)
    suspend fun search(modelId: Long, query: String, limit: Int = 20) = dao.searchChunks(modelId, query, limit)
    suspend fun approveChunk(id: Long, v: Boolean) = dao.setChunkApproved(id, v)
    /** يحذف المستند ومقاطعه معاً في معاملة واحدة ويعيد عدد المقاطع المحذوفة. */
    suspend fun deleteDocument(doc: DocumentEntity): Int = withContext(Dispatchers.IO) {
        app.database.withTransaction {
            val chunkCount = dao.getChunksOf(doc.id).size
            dao.deleteChunksOf(doc.id)
            dao.deleteDocument(doc)
            chunkCount
        }
    }
    suspend fun approveDocument(docId: Long) = withContext(Dispatchers.IO) { dao.updateDocStatus(docId, "approved") }
}
