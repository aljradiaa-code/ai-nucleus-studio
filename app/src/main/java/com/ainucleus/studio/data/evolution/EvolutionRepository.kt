package com.ainucleus.studio.data.evolution

import android.net.Uri
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import com.ainucleus.studio.data.db.entity.ModelEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class EvolutionRepository(private val app: AIApplication) {
    private val dao get() = app.database.evolutionDao()
    fun observe(modelId: Long): Flow<List<EvolutionLogEntity>> = dao.observe(modelId)
    fun observeWeaknesses(modelId: Long) = dao.observeWeaknesses(modelId)
    suspend fun log(modelId: Long, eventType: String, title: String, description: String, severity: String = "info") = withContext(Dispatchers.IO) { dao.insert(EvolutionLogEntity(modelId = modelId, eventType = eventType, title = title, description = description, severity = severity)) }
    suspend fun setWeaknessStatus(id: Long, status: String) = dao.setWeaknessStatus(id, status)
    suspend fun backup(model: ModelEntity, targetUri: Uri? = null): File = withContext(Dispatchers.IO) {
        val dir = File(app.filesDir, "backups").apply { mkdirs() }; val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()); val file = File(dir, "backup_${model.id}_$ts.json")
        val chunks = app.database.knowledgeDao().getChunks(model.id)
        val root = JSONObject().apply { put("model", JSONObject().apply { put("id", model.id); put("name", model.name); put("version", model.version) }); put("chunks_count", chunks.size); val arr = JSONArray(); for (c in chunks.take(5000)) arr.put(JSONObject().apply { put("content", c.content); put("page", c.pageNumber); put("heading", c.heading) }); put("chunks", arr) }
        file.writeText(root.toString(2)); file
    }
}
