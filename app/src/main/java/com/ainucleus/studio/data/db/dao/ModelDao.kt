package com.ainucleus.studio.data.db.dao

import androidx.room.*
import com.ainucleus.studio.data.db.entity.ModelEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ModelEntity>>
    @Query("SELECT * FROM models ORDER BY updatedAt DESC")
    suspend fun getAll(): List<ModelEntity>
    @Query("SELECT COUNT(*) FROM models")
    suspend fun countAll(): Int
    @Query("SELECT COUNT(*) FROM models WHERE status = 'verified'")
    suspend fun countVerified(): Int
    @Query("SELECT * FROM models WHERE id = :id")
    suspend fun getById(id: Long): ModelEntity?
    @Query("SELECT * FROM models WHERE isActive = 1 LIMIT 1")
    suspend fun getActive(): ModelEntity?
    @Query("SELECT * FROM models WHERE isActive = 1 LIMIT 1")
    fun observeActive(): Flow<ModelEntity?>
    @Query("UPDATE models SET isActive = 0")
    suspend fun deactivateAll()
    @Query("UPDATE models SET isActive = 1 WHERE id = :id")
    suspend fun activate(id: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: ModelEntity): Long
    @Update suspend fun update(model: ModelEntity)
    @Query("UPDATE models SET downloadedBytes = :bytes, status = :status, updatedAt = :ts WHERE id = :id")
    suspend fun updateProgress(id: Long, bytes: Long, status: String, ts: Long = System.currentTimeMillis())
    @Query("UPDATE models SET status = :status, sha256Actual = :sha, errorMessage = :err, updatedAt = :ts WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, sha: String? = null, err: String? = null, ts: Long = System.currentTimeMillis())
    @Delete suspend fun delete(model: ModelEntity)
    @Query("SELECT COUNT(*) FROM models WHERE downloadUrl = :url AND status = 'verified'")
    suspend fun countVerifiedByUrl(url: String): Int
}
