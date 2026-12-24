package com.ainucleus.studio.data.eval

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.data.db.entity.EvaluationEntity
import com.ainucleus.studio.data.db.entity.WeaknessEntity
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.training.ArabicText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * مختبر التقييم v3:
 *  - استيعاب (كلمات مفتاحية أو إجابة مرجعية)
 *  - تقييم على مجموعة تحقق (val) من Dataset
 *  - تقييم جودة الاسترجاع RAG (Recall@K / MRR)
 *  - تسجيل كل فشل كنقطة ضعف (WeaknessEntity) لتغذية حلقة التقطير العلاجي
 *
 * كل استدعاءات النموذج تمر عبر [InferenceGateway] بأولوية EVALUATION،
 * وكل حلقة تفحص الإلغاء التعاوني بين الأسئلة.
 */
class EvaluationService(
    private val app: AIApplication,
    private val gateway: InferenceGateway,
    private val settings: SettingsRepository
) {
    data class EvalQuestion(
        val question: String,
        val expectedKeywords: List<String>,
        val topic: String,
        val expectedAnswer: String? = null
    )
    data class EvalFailure(val question: String, val expected: String, val actual: String, val topic: String)
    data class EvalResult(
        val total: Int,
        val correct: Int,
        val accuracy: Float,
        val passed: Boolean,
        val failures: List<EvalFailure> = emptyList(),
        val perTopic: Map<String, String> = emptyMap(),
        val avgLatencyMs: Long = 0,
        val note: String? = null
    )

    private val systemPrompt = "أنت نموذج متخصص. أجب بإيجاز ودقة بالعربية، ولا تختلق معلومات لا تعرفها."

    private suspend fun isCorrect(actual: String, q: EvalQuestion): Boolean {
        if (actual.isBlank()) return false
        if (actual.startsWith("[النموذج غير محمّل") || actual.startsWith("[خطأ")) return false
        val normActual = ArabicText.normalize(actual)
        val ref = q.expectedAnswer
        if (ref.isNullOrBlank()) {
            return q.expectedKeywords.any { it.isNotBlank() && normActual.contains(ArabicText.normalize(it)) }
        }
        // إجابة مرجعية: مطلوب تطابق دلالي/معجمي معتبر معها (وليس مجرد كلمة عابرة)
        val f1 = ArabicText.tokenF1(ref, actual)
        if (f1 >= 0.42f) return true
        val coverage = ArabicText.coverage(ref, actual)
        if (coverage >= 0.55f && f1 >= 0.28f) return true
        val embSim = embeddingSimilarity(ref, actual)
        return embSim >= 0.75f
    }

    private suspend fun embeddingSimilarity(a: String, b: String): Float {
        return try {
            if (!gateway.isLoaded) return 0f
            val ea = gateway.embed(a.take(1200), InferencePriority.EVALUATION) ?: return 0f
            val eb = gateway.embed(b.take(1200), InferencePriority.EVALUATION) ?: return 0f
            if (ea.isEmpty() || ea.size != eb.size) return 0f
            var dot = 0.0; var na = 0.0; var nb = 0.0
            for (i in ea.indices) { dot += ea[i] * eb[i]; na += ea[i] * ea[i]; nb += eb[i] * eb[i] }
            if (na == 0.0 || nb == 0.0) 0f else (dot / (Math.sqrt(na) * Math.sqrt(nb))).toFloat()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            0f
        }
    }

    suspend fun evalComprehension(
        modelId: Long,
        questions: List<EvalQuestion>,
        saveWeaknesses: Boolean = true,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): EvalResult = withContext(Dispatchers.IO) {
        if (questions.isEmpty()) return@withContext EvalResult(0, 0, 0f, false, note = "لا توجد أسئلة")
        val failures = mutableListOf<EvalFailure>()
        val topicStats = LinkedHashMap<String, IntArray>() // [correct, total]
        var correct = 0
        var totalLatency = 0L
        for ((index, q) in questions.withIndex()) {
            ensureActive()
            val t0 = System.currentTimeMillis()
            val actual = try {
                gateway.chat(
                    listOf("system" to systemPrompt, "user" to q.question),
                    maxTokens = 192,
                    temperature = 0.2f,
                    priority = InferencePriority.EVALUATION
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "eval question failed", e); ""
            }
            totalLatency += (System.currentTimeMillis() - t0)
            ensureActive()
            val ok = isCorrect(actual, q)
            val st = topicStats.getOrPut(q.topic.ifBlank { "عام" }) { IntArray(2) }
            st[1]++
            if (ok) { correct++; st[0]++ } else {
                val expected = q.expectedAnswer?.takeIf { it.isNotBlank() } ?: q.expectedKeywords.joinToString("، ")
                failures += EvalFailure(q.question, expected, actual.take(600), q.topic.ifBlank { "عام" })
            }
            onProgress(index + 1, questions.size)
        }
        val acc = correct.toFloat() / questions.size
        val perTopic = topicStats.mapValues { (_, v) -> "${v[0]}/${v[1]} (${if (v[1] > 0) (100 * v[0] / v[1]) else 0}%)" }
        if (saveWeaknesses) recordWeaknesses(modelId, failures)
        EvalResult(
            total = questions.size, correct = correct, accuracy = acc, passed = acc >= settings.minAccuracyGate,
            failures = failures, perTopic = perTopic, avgLatencyMs = totalLatency / questions.size
        )
    }

    /** تقييم النموذج على أمثلة مجموعة التحقق (val) — الإجابة المرجعية هي response */
    suspend fun evalDataset(
        modelId: Long,
        datasetId: Long,
        sampleLimit: Int = 20,
        saveWeaknesses: Boolean = true,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): EvalResult = withContext(Dispatchers.IO) {
        val dao = app.database.trainingDao()
        val valSet = dao.getApprovedBySplit(datasetId, "val")
        if (valSet.isEmpty()) {
            return@withContext EvalResult(0, 0, 0f, false, note = "لا توجد أمثلة تحقق (val). أعد تقسيم المجموعة أو اعتمد أمثلة أولاً.")
        }
        val step = (valSet.size / sampleLimit).coerceAtLeast(1)
        val picked = valSet.filterIndexed { i, _ -> i % step == 0 }.take(sampleLimit)
        val failures = mutableListOf<EvalFailure>()
        val topicStats = LinkedHashMap<String, IntArray>()
        var correct = 0
        var totalLatency = 0L
        for ((index, ex) in picked.withIndex()) {
            ensureActive()
            val q = EvalQuestion(ex.prompt, emptyList(), ex.category.ifBlank { "عام" }, ex.response)
            val t0 = System.currentTimeMillis()
            val actual = try {
                gateway.chat(
                    listOf("system" to systemPrompt, "user" to q.question),
                    maxTokens = 256,
                    temperature = 0.2f,
                    priority = InferencePriority.EVALUATION
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "eval dataset item failed", e); ""
            }
            totalLatency += (System.currentTimeMillis() - t0)
            ensureActive()
            val ok = isCorrect(actual, q)
            val st = topicStats.getOrPut(q.topic) { IntArray(2) }
            st[1]++
            if (ok) { correct++; st[0]++ } else failures += EvalFailure(q.question, ex.response.take(600), actual.take(600), q.topic)
            onProgress(index + 1, picked.size)
        }
        val acc = correct.toFloat() / picked.size
        val perTopic = topicStats.mapValues { (_, v) -> "${v[0]}/${v[1]} (${if (v[1] > 0) (100 * v[0] / v[1]) else 0}%)" }
        if (saveWeaknesses) recordWeaknesses(modelId, failures)
        EvalResult(
            total = picked.size, correct = correct, accuracy = acc, passed = acc >= settings.minAccuracyGate,
            failures = failures, perTopic = perTopic, avgLatencyMs = totalLatency / picked.size
        )
    }

    /** تقييم الاسترجاع: هل يعيد RAG المقطع المصدر الذي بُني منه المثال؟ */
    suspend fun evalRetrieval(
        modelId: Long,
        datasetId: Long,
        rag: RagService,
        k: Int = settings.ragTopK,
        sampleLimit: Int = 25,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): EvalResult = withContext(Dispatchers.IO) {
        val valSet = app.database.trainingDao().getApprovedBySplit(datasetId, "val")
            .filter { it.sourceChunkId != null || it.sourceDocId != null }
        if (valSet.isEmpty()) {
            return@withContext EvalResult(0, 0, 0f, false, note = "لا توجد أمثلة تحقق مرتبطة بمصدر معرفي. ولّد المجموعة بوضع «من المعرفة (RAG)».")
        }
        val step = (valSet.size / sampleLimit).coerceAtLeast(1)
        val picked = valSet.filterIndexed { i, _ -> i % step == 0 }.take(sampleLimit)
        val queries = picked.map { RagService.RetrievalQuery(it.prompt, it.sourceChunkId, it.sourceDocId) }
        val r = rag.evaluateRetrieval(modelId, queries, k, onProgress)
        EvalResult(
            total = r.total, correct = r.hits, accuracy = r.recallAtK,
            passed = r.recallAtK >= settings.minAccuracyGate,
            note = "Recall@$k = ${(r.recallAtK * 100).toInt()}% | MRR = ${"%.2f".format(r.mrr)}"
        )
    }

    private suspend fun recordWeaknesses(modelId: Long, failures: List<EvalFailure>) {
        val dao = app.database.evolutionDao()
        for (f in failures.take(50)) {
            currentCoroutineContext().ensureActive()
            try {
                dao.insertWeakness(WeaknessEntity(
                    modelId = modelId, category = f.topic,
                    description = "فشل في سؤال: ${f.question.take(120)}",
                    sampleQuestion = f.question, expectedAnswer = f.expected.take(1000), actualAnswer = f.actual.take(1000)
                ))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "record weakness failed: ${e.message}")
            }
        }
        if (failures.isNotEmpty()) {
            try {
                app.database.evolutionDao().insert(
                    com.ainucleus.studio.data.db.entity.EvolutionLogEntity(
                        modelId = modelId, eventType = "eval_weaknesses",
                        title = "رصد ${failures.size} نقطة ضعف", description = "أُضيفت إلى قائمة نقاط الضعف — استخدم التقطير العلاجي في مختبر التدريب",
                        severity = "warning"
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {}
        }
    }

    private fun topicNotes(perTopic: Map<String, String>): String? = try {
        if (perTopic.isEmpty()) null else JSONObject().apply { for ((k, v) in perTopic) put(k, v) }.toString()
    } catch (_: Exception) { null }

    suspend fun saveResult(modelId: Long, modelVersion: String, result: EvalResult): Long = saveResult(modelId, modelVersion, result, "comprehension")

    suspend fun saveResult(modelId: Long, modelVersion: String, result: EvalResult, evalType: String): Long = withContext(Dispatchers.IO) {
        val notes = result.note ?: topicNotes(result.perTopic)
        app.database.evalDao().insert(EvaluationEntity(
            modelId = modelId, modelVersion = modelVersion, evalType = evalType,
            totalQuestions = result.total, correctAnswers = result.correct, accuracy = result.accuracy,
            avgLatencyMs = result.avgLatencyMs, notes = notes, passed = result.passed
        ))
    }

    fun observe(modelId: Long) = app.database.evalDao().observe(modelId)
    suspend fun latestOfType(modelId: Long, type: String) = app.database.evalDao().latestOfType(modelId, type)

    suspend fun passGate(modelId: Long, minAcc: Float = settings.minAccuracyGate): Boolean = withContext(Dispatchers.IO) {
        val l = app.database.evalDao().latest(modelId) ?: return@withContext false
        l.accuracy >= minAcc && l.passed
    }

    companion object { private const val TAG = "EvaluationService" }
}
