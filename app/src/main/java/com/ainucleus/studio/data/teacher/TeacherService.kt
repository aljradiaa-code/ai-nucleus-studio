package com.ainucleus.studio.data.teacher

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.DatasetEntity
import com.ainucleus.studio.data.db.entity.DocumentEntity
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import com.ainucleus.studio.data.db.entity.TrainingExampleEntity
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.training.ArabicText
import com.ainucleus.studio.data.training.DistillPrompts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TeacherService(private val app: AIApplication, private val settings: SettingsRepository) {
    // تعطيل followRedirects لتجنب "Too many follow-up requests"
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** ميزانية طلبات الجلسة — تكفي للتقطير (كانت 10 فقط) */
    var maxRequestsPerSession: Int = 200
    private val requestCount = AtomicInteger(0)
    fun canAutoRequest(): Boolean = requestCount.get() < maxRequestsPerSession
    fun remainingRequests(): Int = (maxRequestsPerSession - requestCount.get()).coerceAtLeast(0)
    fun usedRequests(): Int = requestCount.get()
    fun resetRequestCount() = requestCount.set(0)

    private fun tryConsumeRequest(): Boolean {
        while (true) {
            val cur = requestCount.get()
            if (cur >= maxRequestsPerSession) return false
            if (requestCount.compareAndSet(cur, cur + 1)) return true
        }
    }

    data class ChatMessage(val role: String, val content: String)

    private fun buildApiUrl(): String {
        var url = settings.teacherApiUrl.trim().trimEnd('/')
        if (!url.endsWith("/chat/completions")) {
            url = "$url/chat/completions"
        }
        return url
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        try { Result.success(chat(listOf(ChatMessage("user", "قل: متصل")))) }
        catch (e: Exception) { Log.e(TAG, "connection failed", e); Result.failure(e) }
    }

    suspend fun chat(
        messages: List<ChatMessage>,
        temperature: Double = 0.7,
        maxTokens: Int? = null
    ): String = withContext(Dispatchers.IO) {
        val key = settings.teacherApiKey
        require(key.isNotBlank()) { "مفتاح API غير مُعد." }
        if (!tryConsumeRequest()) {
            throw IOException("تم استهلاك ميزانية طلبات المعلم لهذه الجلسة (${maxRequestsPerSession}). أعد فتح التطبيق أو اضغط «تصفير العدّاد».")
        }

        val apiUrl = buildApiUrl()
        val body = JSONObject().apply {
            put("model", settings.teacherModel)
            put("messages", JSONArray().apply {
                for (m in messages) put(JSONObject().put("role", m.role).put("content", m.content))
            })
            put("temperature", temperature)
            if (maxTokens != null) put("max_tokens", maxTokens)
        }.toString()

        var lastError: IOException? = null
        for (attempt in 0..2) {
            try {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("Authorization", "Bearer $key")
                    .header("Content-Type", "application/json")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string() ?: ""
                    if (resp.isSuccessful) {
                        return@withContext try {
                            JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not parse OpenAI format, returning raw: ${raw.take(200)}")
                            raw.take(800)
                        }
                    }
                    val retryable = resp.code == 429 || resp.code >= 500
                    val err = IOException("API ${resp.code}: ${raw.take(300)}")
                    if (!retryable || attempt == 2) throw err
                    lastError = err
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull()?.times(1000L) ?: (700L shl attempt)
                    Log.w(TAG, "API error ${resp.code}, retry in ${retryAfter}ms")
                    try { Thread.sleep(retryAfter.coerceAtMost(5000L)) } catch (_: InterruptedException) { throw err }
                }
            } catch (e: IOException) {
                // لا نعيد المحاولة في أخطاء 4xx (مفتاح/نموذج خاطئ) أو عند انتهاء المحاولات
                val em = e.message ?: ""
                if (attempt == 2 || (em.contains("API 4") && !em.contains("429"))) throw e
                lastError = e
                if (attempt < 2) try { Thread.sleep(800L shl attempt) } catch (_: InterruptedException) { throw e }
            }
        }
        throw lastError ?: IOException("فشل الاتصال بالمعلم")
    }

    /** توليد أمثلة تعليمية عامة (بدون مصدر) — يُستخدم في تبويب المعلم */
    suspend fun generateExamples(topic: String, subTopics: List<String>, count: Int, category: String, profile: SpecializationProfile): List<TrainingExampleEntity> = withContext(Dispatchers.IO) {
        val prompt = DistillPrompts.topicExamples(topic, count, profile, category)
        val reply = chat(
            listOf(ChatMessage("system", DistillPrompts.systemPrompt(profile)), ChatMessage("user", prompt)),
            temperature = 0.6
        )
        val parsed = com.ainucleus.studio.data.training.DistillParser.parse(reply)
        parsed.map {
            TrainingExampleEntity(
                modelId = profile.modelId, datasetId = 0L, category = it.category ?: category,
                prompt = it.prompt, response = it.response, sourceRef = it.sourceRef,
                teacherModel = settings.teacherModel, isApproved = false, qualityScore = 0.5f
            )
        }
    }

    suspend fun saveDataset(modelId: Long, name: String, specialization: String, examples: List<TrainingExampleEntity>): Long = withContext(Dispatchers.IO) {
        val dao = app.database.trainingDao()
        val dsId = dao.insertDataset(DatasetEntity(modelId = modelId, name = name, specialization = specialization, exampleCount = 0, status = "draft"))
        val seenNormalized = mutableListOf<String>()
        val seenResponses = mutableSetOf<String>()
        val cleaned = examples.map { e ->
            val normPrompt = ArabicText.normalize(e.prompt)
            val normResp = ArabicText.normalize(e.response)
            val dup = normPrompt.isBlank() || normPrompt in seenNormalized || (normResp.isNotBlank() && !seenResponses.add(normResp))
            if (!dup) seenNormalized.add(normPrompt)
            e.copy(
                datasetId = dsId,
                isDuplicate = dup,
                isApproved = !dup && e.response.isNotBlank(),
                updatedAt = System.currentTimeMillis()
            )
        }
        // تقسيم علمي حتمي حسب وحدة المصدر (مقطع/مستند) وليس حسب السؤال وحده
        val approvedIdx = cleaned.indices.filter { cleaned[it].isApproved }
        val keys = approvedIdx.map { idx ->
            val ex = cleaned[idx]
            com.ainucleus.studio.data.training.ScientificSplit.sourceGroupKey(ex.sourceChunkId, ex.sourceDocId, ex.prompt, ex.category)
        }
        val splits = com.ainucleus.studio.data.training.ScientificSplit.assign(
            keys, valRatio = 0.1f,
            minVal = if (approvedIdx.size >= 5) 1 else 0,
            minTrain = if (approvedIdx.size >= 5) 1 else approvedIdx.size
        )
        val splitByIndex = approvedIdx.mapIndexed { k, idx -> idx to splits.getOrElse(k) { "train" } }.toMap()
        val finalExamples = cleaned.mapIndexed { idx, e ->
            e.copy(split = splitByIndex[idx] ?: e.split)
        }
        dao.insertExamples(finalExamples)
        refreshCounts(dsId, status = "ready")
        app.database.evolutionDao().insert(
            EvolutionLogEntity(modelId = modelId, eventType = "dataset_created", title = "Dataset: $name", description = "${cleaned.count { !it.isDuplicate }} مثال")
        )
        dsId
    }

    private suspend fun refreshCounts(dsId: Long, status: String? = null) {
        val dao = app.database.trainingDao()
        val total = dao.countExamples(dsId)
        val approved = dao.countApproved(dsId)
        val train = dao.countTrain(dsId)
        val valC = dao.countVal(dsId)
        dao.updateDatasetCounts(dsId, total, approved, train, valC, status ?: "draft")
    }

    /**
     * المعلم كمصدر تغذية معرفية محلية (RAG):
     * يجلب استراتيجيات/معرفة من المعلم الخارجي → تُقطّع وتُخزَّن في قاعدة معرفة النموذج المحلي.
     */
    suspend fun fetchKnowledge(modelId: Long, topic: String, count: Int = 3): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val prompt = """أنت خبير تداول ومحلل مالي. اكتب $count فقرات معرفية عملية ومركزة حول: "$topic".
كل فقرة يجب أن تكون درساً أو استراتيجية قابلة للتطبيق (قواعد الدخول/الخروج/إدارة المخاطر/نمط سلوك السعر).
افصل بين الفقرات بالسطر --- وحده.
اكتب بالعربية الفصحى الموجزة، بدون مقدمات، بدون ماركداون، مباشرة المحتوى."""
            val reply = chat(listOf(ChatMessage("user", prompt)))
            if (reply.isBlank()) return@withContext Result.failure(IllegalStateException("رد فارغ من المعلم"))
            val knowledgeDao = app.database.knowledgeDao()
            var stored = 0
            for ((idx, part) in reply.split("---").map { it.trim() }.filter { it.length > 60 }.withIndex()) {
                val doc = DocumentEntity(
                    modelId = modelId, fileName = "معرفة المعلم ${idx + 1}: ${topic.take(40)}",
                    fileType = "teacher", fileSize = part.length.toLong(), sourceUri = "teacher://${settings.teacherModel}",
                    title = topic.take(80), pageCount = 1, totalChunks = 0, status = "extracted"
                )
                val docId = knowledgeDao.insertDocument(doc)
                val pieces = chunkText(part)
                val chunks = pieces.mapIndexed { i, p ->
                    com.ainucleus.studio.data.db.entity.ChunkEntity(
                        modelId = modelId, documentId = docId, chunkIndex = i, content = p,
                        heading = topic.take(60), pageNumber = 1, tokenCount = (p.length / 4) + 1,
                        qualityScore = 1.0f, isApproved = true
                    )
                }
                knowledgeDao.insertChunks(chunks)
                knowledgeDao.updateDocument(doc.copy(id = docId, totalChunks = chunks.size, status = "extracted", processedAt = System.currentTimeMillis()))
                stored++
            }
            app.database.evolutionDao().insert(EvolutionLogEntity(modelId = modelId, eventType = "teacher_knowledge", title = "تغذية من المعلم: ${topic.take(50)}", description = "خُزّنت $stored وحدة معرفية في قاعدة المعرفة المحلية"))
            Result.success(stored)
        } catch (e: Exception) {
            Log.e(TAG, "fetchKnowledge failed", e)
            Result.failure(e)
        }
    }

    private fun chunkText(text: String, target: Int = 900): List<String> {
        if (text.length <= target) return listOf(text)
        val out = mutableListOf<String>(); val sb = StringBuilder()
        for (word in text.split(" ")) {
            sb.append(word).append(' ')
            if (sb.length >= target) { out.add(sb.toString().trim()); sb.clear() }
        }
        if (sb.isNotBlank()) out.add(sb.toString().trim())
        return out
    }

    companion object { private const val TAG = "TeacherService" }
}
