package com.ainucleus.studio.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.ainucleus.studio.data.db.dao.*
import com.ainucleus.studio.data.db.entity.*

@Database(entities = [ModelEntity::class, DocumentEntity::class, ChunkEntity::class, DatasetEntity::class, TrainingExampleEntity::class, EvaluationEntity::class, ModelVersionEntity::class, EvolutionLogEntity::class, WeaknessEntity::class, TradeEntity::class, TradeMemoryEntity::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun trainingDao(): TrainingDao
    abstract fun evalDao(): EvalDao
    abstract fun evolutionDao(): EvolutionDao
    abstract fun versionDao(): VersionDao
    abstract fun tradeDao(): TradeDao
    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null
        fun getInstance(context: Context): AppDatabase = INSTANCE ?: synchronized(this) { INSTANCE ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "ainucleus.db").fallbackToDestructiveMigration().build().also { INSTANCE = it } }
        fun inMemory(context: Context): AppDatabase = Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java).allowMainThreadQueries().build()
    }
}
