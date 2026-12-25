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
    private val dao get() = app.database.knowledgeDao()
    private val extractor = TextExtractor(app)
    private val chunker = SemanticChunker()
    fun observeDocuments(modelId: Long) = dao.observeDocuments(modelId)
    fun observeChunkCount(modelId: Long) = dao.observeChunkCount(modelId)
    suspend fun importDocument(modelId: Long, uri: Uri, fileName: String): Long = withContext(Dispatchers.IO) {
        val ext = fileName.substringAfterLast('.', "txt").lowercase()
        val result = extractor.extract(uri, fileName, ext)
        val doc = DocumentEntity(modelId = modelId, fileName = fileName, fileType = ext, fileSize = try { app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L } catch (_: Exception) { 0L }, sourceUri = uri.toString(), title = result.title, pageCount = result.pages.size, totalChunks = 0, status = "extracted")
        val docId = dao.insertDocument(doc)
        val chunks = chunker.chunk(result.pages, modelId, docId, result.title)
        dao.insertChunks(chunks)
        dao.updateDocument(doc.copy(id = docId, totalChunks = chunks.size, status = "extracted", processedAt = System.currentTimeMillis()))
        app.database.evolutionDao().insert(EvolutionLogEntity(modelId = modelId, eventType = "file_added", title = "إضافة مستند: $fileName", description = "النوع: $ext، الصفحات: ${result.pages.size}، المقاطع: ${chunks.size}"))
        docId
    }
    suspend fun getChunks(modelId: Long) = dao.getChunks(modelId)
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
