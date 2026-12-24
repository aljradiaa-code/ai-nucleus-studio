package com.ainucleus.studio.data.db.dao

import androidx.room.*
import com.ainucleus.studio.data.db.entity.ChunkEntity
import com.ainucleus.studio.data.db.entity.DocumentEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM documents WHERE modelId = :modelId ORDER BY importedAt DESC")
    fun observeDocuments(modelId: Long): Flow<List<DocumentEntity>>
    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun getDocument(id: Long): DocumentEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(doc: DocumentEntity): Long
    @Update suspend fun updateDocument(doc: DocumentEntity)
    @Query("UPDATE documents SET status = :status, processedAt = :ts WHERE id = :id")
    suspend fun updateDocStatus(id: Long, status: String, ts: Long = System.currentTimeMillis())
    @Delete suspend fun deleteDocument(doc: DocumentEntity)
    @Query("DELETE FROM chunks WHERE documentId = :docId")
    suspend fun deleteChunksOf(docId: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<ChunkEntity>): List<Long>
    @Query("SELECT * FROM chunks WHERE modelId = :modelId AND isApproved = 1 ORDER BY documentId, chunkIndex")
    suspend fun getChunks(modelId: Long): List<ChunkEntity>
    @Query("SELECT * FROM chunks WHERE documentId = :docId ORDER BY chunkIndex")
    suspend fun getChunksOf(docId: Long): List<ChunkEntity>
    @Query("SELECT * FROM chunks WHERE modelId = :modelId AND content LIKE '%' || :query || '%' AND isApproved = 1 LIMIT :limit")
    suspend fun searchChunks(modelId: Long, query: String, limit: Int = 20): List<ChunkEntity>
    @Query("UPDATE chunks SET isApproved = :approved WHERE id = :id")
    suspend fun setChunkApproved(id: Long, approved: Boolean)
    @Query("UPDATE chunks SET embedding = :emb WHERE id = :id")
    suspend fun setEmbedding(id: Long, emb: String)
    @Query("SELECT COUNT(*) FROM chunks WHERE modelId = :modelId AND isApproved = 1")
    fun observeChunkCount(modelId: Long): Flow<Int>
    @Query("SELECT COUNT(*) FROM chunks WHERE modelId = :modelId AND embedding IS NOT NULL AND embedding != ''")
    suspend fun countIndexed(modelId: Long): Int
    @Query("SELECT COUNT(*) FROM chunks WHERE modelId = :modelId AND isApproved = 1")
    suspend fun countChunks(modelId: Long): Int
}
