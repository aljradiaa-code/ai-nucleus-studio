package com.ainucleus.studio.data.db.dao

import androidx.room.*
import com.ainucleus.studio.data.db.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface TrainingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertDataset(d: DatasetEntity): Long
    @Update suspend fun updateDataset(d: DatasetEntity)
    @Query("SELECT * FROM datasets WHERE modelId = :modelId ORDER BY createdAt DESC")
    fun observeDatasets(modelId: Long): Flow<List<DatasetEntity>>
    @Query("SELECT * FROM datasets WHERE modelId = :modelId ORDER BY createdAt DESC")
    suspend fun getDatasets(modelId: Long): List<DatasetEntity>
    @Query("SELECT * FROM datasets WHERE id = :id") suspend fun getDataset(id: Long): DatasetEntity?
    @Query("DELETE FROM datasets WHERE id = :id") suspend fun deleteDataset(id: Long)
    @Query("UPDATE datasets SET exampleCount = :total, approvedCount = :approved, trainCount = :train, valCount = :valCount, status = :status, updatedAt = :ts WHERE id = :id")
    suspend fun updateDatasetCounts(id: Long, total: Int, approved: Int, train: Int, valCount: Int, status: String, ts: Long = System.currentTimeMillis())
    @Query("UPDATE datasets SET status = :status, updatedAt = :ts WHERE id = :id")
    suspend fun setDatasetStatus(id: Long, status: String, ts: Long = System.currentTimeMillis())

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertExamples(ex: List<TrainingExampleEntity>): List<Long>
    @Query("SELECT * FROM training_examples WHERE datasetId = :dsId ORDER BY id")
    fun observeExamples(dsId: Long): Flow<List<TrainingExampleEntity>>
    @Query("SELECT * FROM training_examples WHERE datasetId = :dsId ORDER BY qualityScore DESC, id LIMIT :limit")
    suspend fun getExamples(dsId: Long, limit: Int = 500): List<TrainingExampleEntity>
    @Query("SELECT * FROM training_examples WHERE datasetId = :dsId AND isApproved = 1 AND isDuplicate = 0 ORDER BY id")
    suspend fun getApprovedExamples(dsId: Long): List<TrainingExampleEntity>
    @Query("SELECT * FROM training_examples WHERE datasetId = :dsId AND isApproved = 1 AND isDuplicate = 0 AND split = :split ORDER BY id")
    suspend fun getApprovedBySplit(dsId: Long, split: String): List<TrainingExampleEntity>
    @Query("SELECT * FROM training_examples WHERE datasetId = :dsId AND split = :split ORDER BY id")
    suspend fun getAllBySplit(dsId: Long, split: String): List<TrainingExampleEntity>
    @Query("UPDATE training_examples SET isApproved = :v, updatedAt = :ts WHERE id = :id")
    suspend fun approve(id: Long, v: Boolean, ts: Long = System.currentTimeMillis())
    @Query("UPDATE training_examples SET isApproved = :v, updatedAt = :ts WHERE datasetId = :dsId AND isDuplicate = 0")
    suspend fun approveAll(dsId: Long, v: Boolean, ts: Long = System.currentTimeMillis())
    @Query("UPDATE training_examples SET split = :split, updatedAt = :ts WHERE id = :id")
    suspend fun setSplit(id: Long, split: String, ts: Long = System.currentTimeMillis())
    @Query("DELETE FROM training_examples WHERE id = :id") suspend fun deleteExample(id: Long)
    @Query("DELETE FROM training_examples WHERE datasetId = :dsId") suspend fun deleteExamples(dsId: Long)
    @Query("SELECT COUNT(*) FROM training_examples WHERE datasetId = :dsId") suspend fun countExamples(dsId: Long): Int
    @Query("SELECT COUNT(*) FROM training_examples WHERE datasetId = :dsId AND isApproved = 1 AND isDuplicate = 0") suspend fun countApproved(dsId: Long): Int
    @Query("SELECT COUNT(*) FROM training_examples WHERE datasetId = :dsId AND isApproved = 1 AND isDuplicate = 0 AND split = 'train'") suspend fun countTrain(dsId: Long): Int
    @Query("SELECT COUNT(*) FROM training_examples WHERE datasetId = :dsId AND isApproved = 1 AND isDuplicate = 0 AND split = 'val'") suspend fun countVal(dsId: Long): Int
    @Query("SELECT COUNT(*) FROM datasets") suspend fun countAllDatasets(): Int
    @Query("SELECT COUNT(*) FROM training_examples") suspend fun countAllExamples(): Int
}

@Dao
interface EvalDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(e: EvaluationEntity): Long
    @Query("SELECT * FROM evaluations WHERE modelId = :modelId ORDER BY createdAt DESC")
    fun observe(modelId: Long): Flow<List<EvaluationEntity>>
    @Query("SELECT * FROM evaluations WHERE modelId = :modelId ORDER BY createdAt DESC LIMIT 1")
    suspend fun latest(modelId: Long): EvaluationEntity?
    @Query("SELECT * FROM evaluations WHERE modelId = :modelId AND evalType = :type ORDER BY createdAt DESC LIMIT 1")
    suspend fun latestOfType(modelId: Long, type: String): EvaluationEntity?
    @Query("SELECT COUNT(*) FROM evaluations")
    suspend fun countAll(): Int
}

@Dao
interface EvolutionDao {
    @Insert suspend fun insert(log: EvolutionLogEntity): Long
    @Query("SELECT * FROM evolution_log WHERE modelId = :modelId ORDER BY createdAt DESC")
    fun observe(modelId: Long): Flow<List<EvolutionLogEntity>>
    @Query("SELECT * FROM evolution_log WHERE modelId = :modelId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recent(modelId: Long, limit: Int): List<EvolutionLogEntity>
    @Insert suspend fun insertWeakness(w: WeaknessEntity): Long
    @Query("SELECT * FROM weaknesses WHERE modelId = :modelId ORDER BY createdAt DESC")
    fun observeWeaknesses(modelId: Long): Flow<List<WeaknessEntity>>
    @Query("SELECT * FROM weaknesses WHERE modelId = :modelId AND status = :status ORDER BY createdAt DESC")
    suspend fun weaknessesByStatus(modelId: Long, status: String): List<WeaknessEntity>
    @Query("SELECT * FROM weaknesses WHERE id = :id") suspend fun getWeakness(id: Long): WeaknessEntity?
    @Query("UPDATE weaknesses SET status = :s WHERE id = :id") suspend fun setWeaknessStatus(id: Long, s: String)
    @Query("UPDATE weaknesses SET status = :s WHERE modelId = :modelId AND status = 'open'") suspend fun setAllWeaknessStatus(modelId: Long, s: String)
    @Query("SELECT COUNT(*) FROM evolution_log") suspend fun countAll(): Int
    @Query("SELECT COUNT(*) FROM weaknesses WHERE status = 'open'") suspend fun countOpenWeaknesses(): Int
}

@Dao
interface VersionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(v: ModelVersionEntity): Long
    @Update suspend fun update(v: ModelVersionEntity)
    @Query("SELECT * FROM model_versions WHERE modelId = :modelId ORDER BY versionCode DESC")
    fun observe(modelId: Long): Flow<List<ModelVersionEntity>>
    @Query("SELECT * FROM model_versions")
    suspend fun getAll(): List<ModelVersionEntity>
    @Query("SELECT COUNT(*) FROM model_versions WHERE status = 'candidate'")
    suspend fun countCandidates(): Int
    @Query("SELECT * FROM model_versions WHERE modelId = :modelId ORDER BY versionCode DESC LIMIT 1")
    suspend fun latest(modelId: Long): ModelVersionEntity?
    @Query("SELECT * FROM model_versions WHERE id = :id") suspend fun getById(id: Long): ModelVersionEntity?
    @Query("SELECT * FROM model_versions WHERE modelId = :modelId AND status = 'current' ORDER BY versionCode DESC LIMIT 1")
    suspend fun getCurrent(modelId: Long): ModelVersionEntity?
    @Query("UPDATE model_versions SET status = :status WHERE id = :id")
    suspend fun setStatus(id: Long, status: String)
    @Query("UPDATE model_versions SET status = 'superseded' WHERE modelId = :modelId AND id != :keepId")
    suspend fun supersedeOthers(modelId: Long, keepId: Long)
}
