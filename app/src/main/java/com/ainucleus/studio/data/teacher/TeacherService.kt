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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** خطأ HTTP من المعلم برسالة عربية جاهزة للعرض دون كشف جسم الاستجابة الخام. */
class TeacherApiException(
    val statusCode: Int,
    val retryable: Boolean,
    val serverMessage: String? = null
) : IOException(TeacherErrorMessages.forStatus(statusCode))

object TeacherErrorMessages {
    fun forStatus(code: Int): String = when (code) {
        400 -> "طلب غير صالح لخدمة المعلم (HTTP 400). تحقق من اسم النموذج وإعدادات الطلب."
        401, 403 -> "مفتاح API غير صحيح أو غير مصرح به (HTTP $code). تحقق من المفتاح في إعدادات المعلم."
        404 -> "عنوان API أو اسم النموذج غير صحيح (HTTP 404)."
        408 -> "انتهت مهلة خدمة المعلم (HTTP 408). حاول مجدداً."
        429 -> "المعلم مشغول حالياً (HTTP 429: تجاوز حد الطلبات). انتظر قليلاً ثم أعد المحاولة."
        in 500..599 -> "خدمة المعلم تواجه عطلاً مؤقتاً (HTTP $code). حاول لاحقاً."
        else -> "فشل طلب المعلم (HTTP $code)."
    }

    fun describe(e: Throwable): String = when (e) {
        is TeacherApiException -> e.message ?: forStatus(e.statusCode)
        is SocketTimeoutException -> "انتهت مهلة الاتصال بخدمة المعلم. تحقق من الاتصال أو جرّب لاحقاً."
        is UnknownHostException -> "تعذّر الوصول إلى خادم المعلم. تحقق من الاتصال بالإنترنت وعنوان API."
        is IOException -> e.message?.takeIf { msg -> msg.any { it in '\u0600'..'\u06FF' } }
            ?: "تعذّر الاتصال بخدمة المعلم. تحقق من الاتصال بالإنترنت ثم أعد المحاولة."
        else -> e.message?.takeIf { it.isNotBlank() } ?: "فشل الاتصال بخدمة المعلم."
    }
}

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

    /** اختبار اتصال خفيف: محاولة واحدة فقط ولا يستهلك إلا طلباً واحداً من الميزانية. */
    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        try { Result.success(chat(listOf(ChatMessage("user", "قل: متصل")), maxAttempts = 1)) }
        catch (e: Exception) { Log.e(TAG, "connection failed: ${e.message}"); Result.failure(IOException(TeacherErrorMessages.describe(e), e)) }
    }

    suspend fun chat(
        messages: List<ChatMessage>,
        temperature: Double = 0.7,
        maxTokens: Int? = null,
        maxAttempts: Int = 3
    ): String = withContext(Dispatchers.IO) {
        val key = settings.teacherApiKey
        require(key.isNotBlank()) { "مفتاح API غير مُعد." }
        val attempts = maxAttempts.coerceIn(1, 5)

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
        for (attempt in 0 until attempts) {
            // تُحسب كل محاولة شبكة فعلية على الميزانية (وليس كل استدعاء منطقي) حتى لا تتضاعف الطلبات خارج العدّاد.
            if (!tryConsumeRequest()) {
                throw IOException("تم استهلاك ميزانية طلبات المعلم لهذه الجلسة ($maxRequestsPerSession). أعد فتح التطبيق أو اضغط «تصفير العدّاد».")
            }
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
                    val code = resp.code
                    val retryable = code == 429 || code >= 500
                    val err = TeacherApiException(code, retryable, raw.take(300))
                    Log.w(TAG, "API error HTTP $code (attempt ${attempt + 1}/$attempts): ${raw.take(200)}")
                    if (!retryable || attempt == attempts - 1) throw err
                    lastError = err
                    val retryAfter = resp.header("Retry-After")?.toLongOrNull()?.times(1000L) ?: (700L shl attempt)
                    try { Thread.sleep(retryAfter.coerceAtMost(5000L)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw err }
                }
            } catch (e: TeacherApiException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == attempts - 1) throw IOException(TeacherErrorMessages.describe(e), e)
                try { Thread.sleep(800L shl attempt) } catch (ie: InterruptedException) { Thread.currentThread().interrupt(); throw IOException(TeacherErrorMessages.describe(e), e) }
            }
        }
        throw IOException(TeacherErrorMessages.describe(lastError ?: IOException("فشل الاتصال بالمعلم")))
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
