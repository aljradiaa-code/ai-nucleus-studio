package com.ainucleus.studio.data.eval

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.data.db.entity.EvaluationEntity
import com.ainucleus.studio.data.db.entity.WeaknessEntity
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SettingsRepository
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
        val note: String? = null,
        val exactRate: Float = 0f,
        val avgTokenF1: Float = 0f,
        val avgKeywordRecall: Float = 0f,
        val outcomes: List<Boolean> = emptyList(),
        val sufficientSample: Boolean = true
    )

    private val systemPrompt = "أنت نموذج متخصص. أجب بإيجاز ودقة بالعربية، ولا تختلق معلومات لا تعرفها."

    /** تقييم إجابة بمقاييس حسابية/مرجعية (exact, F1, keyword recall) + تشابه التمثيلات كطبقة ثانية. */
    private suspend fun scoreAnswer(actual: String, q: EvalQuestion): EvalLogic.AnswerScore {
        val ref = q.expectedAnswer
        val emb: Float? = if (!ref.isNullOrBlank() && !EvalLogic.isRejectedActual(actual) && !EvalLogic.referenceMatchesText(ref, actual)) {
            val sim = embeddingSimilarity(ref, actual)
            if (sim > 0f) sim else null
        } else null
        return EvalLogic.scoreAnswer(ref, q.expectedKeywords, actual, emb)
    }

    private suspend fun isCorrect(actual: String, q: EvalQuestion): Boolean = scoreAnswer(actual, q).passed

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
        val scores = mutableListOf<EvalLogic.AnswerScore>()
        val topicStats = LinkedHashMap<String, IntArray>() // [correct, total]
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
            val sc = scoreAnswer(actual, q)
            scores += sc
            val st = topicStats.getOrPut(q.topic.ifBlank { "عام" }) { IntArray(2) }
            st[1]++
            if (sc.passed) { st[0]++ } else {
                val expected = q.expectedAnswer?.takeIf { it.isNotBlank() } ?: q.expectedKeywords.joinToString("، ")
                failures += EvalFailure(q.question, expected, actual.take(600), q.topic.ifBlank { "عام" })
            }
            onProgress(index + 1, questions.size)
        }
        val agg = EvalLogic.aggregate(scores)
        val perTopic = topicStats.mapValues { (_, v) -> "${v[0]}/${v[1]} (${if (v[1] > 0) (100 * v[0] / v[1]) else 0}%)" }
        if (saveWeaknesses) recordWeaknesses(modelId, failures)
        val note = if (!agg.sufficientSample) "عينات غير كافية للبوابة العلمية (${agg.total}/${EvalLogic.MIN_EVAL_SAMPLES})" else null
        EvalResult(
            total = agg.total, correct = agg.correct, accuracy = agg.accuracy,
            passed = agg.accuracy >= settings.minAccuracyGate,
            failures = failures, perTopic = perTopic, avgLatencyMs = if (agg.total > 0) totalLatency / agg.total else 0,
            note = note, exactRate = agg.exactRate, avgTokenF1 = agg.avgTokenF1, avgKeywordRecall = agg.avgKeywordRecall,
            outcomes = scores.map { it.passed }, sufficientSample = agg.sufficientSample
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
        val auditNote = splitAuditBlockNote(datasetId)
        if (auditNote != null) {
            return@withContext EvalResult(0, 0, 0f, false, note = auditNote, sufficientSample = false)
        }
        val valSet = dao.getApprovedBySplit(datasetId, "val")
        if (valSet.isEmpty()) {
            return@withContext EvalResult(0, 0, 0f, false, note = "لا توجد أمثلة تحقق (val). أعد تقسيم المجموعة أو اعتمد أمثلة أولاً.")
        }
        val limit = sampleLimit.coerceAtLeast(1)
        // عينة حتمية ببذرة ثابتة: نفس العينة للأساس والمرشح على المجموعة نفسها
        val picked = EvalLogic.sampleIndices(valSet.size, limit).map { valSet[it] }
        val failures = mutableListOf<EvalFailure>()
        val scores = mutableListOf<EvalLogic.AnswerScore>()
        val topicStats = LinkedHashMap<String, IntArray>()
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
            val sc = scoreAnswer(actual, q)
            scores += sc
            val st = topicStats.getOrPut(q.topic) { IntArray(2) }
            st[1]++
            if (sc.passed) { st[0]++ } else failures += EvalFailure(q.question, ex.response.take(600), actual.take(600), q.topic)
            onProgress(index + 1, picked.size)
        }
        val agg = EvalLogic.aggregate(scores)
        val perTopic = topicStats.mapValues { (_, v) -> "${v[0]}/${v[1]} (${if (v[1] > 0) (100 * v[0] / v[1]) else 0}%)" }
        if (saveWeaknesses) recordWeaknesses(modelId, failures)
        val enough = agg.sufficientSample && picked.size >= EvalLogic.MIN_EVAL_SAMPLES
        val note = if (!enough) "عينات التحقق غير كافية للبوابة العلمية (${picked.size}/${EvalLogic.MIN_EVAL_SAMPLES})" else null
        EvalResult(
            total = agg.total, correct = agg.correct, accuracy = agg.accuracy,
            passed = agg.accuracy >= settings.minAccuracyGate && enough,
            failures = failures, perTopic = perTopic, avgLatencyMs = if (agg.total > 0) totalLatency / agg.total else 0,
            note = note, exactRate = agg.exactRate, avgTokenF1 = agg.avgTokenF1, avgKeywordRecall = agg.avgKeywordRecall,
            outcomes = scores.map { it.passed }, sufficientSample = enough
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
        val auditNote = splitAuditBlockNote(datasetId)
        if (auditNote != null) {
            return@withContext EvalResult(0, 0, 0f, false, note = auditNote, sufficientSample = false)
        }
        val valSet = app.database.trainingDao().getApprovedBySplit(datasetId, "val")
            .filter { it.sourceChunkId != null || it.sourceDocId != null }
        if (valSet.isEmpty()) {
            return@withContext EvalResult(0, 0, 0f, false, note = "لا توجد أمثلة تحقق مرتبطة بمصدر معرفي. ولّد المجموعة بوضع «من المعرفة (RAG)».")
        }
        val limit = sampleLimit.coerceAtLeast(1)
        val picked = EvalLogic.sampleIndices(valSet.size, limit).map { valSet[it] }
        val queries = picked.map { RagService.RetrievalQuery(it.prompt, it.sourceChunkId, it.sourceDocId) }
        val r = rag.evaluateRetrieval(modelId, queries, k, onProgress)
        EvalResult(
            total = r.total, correct = r.hits, accuracy = r.recallAtK,
            passed = r.recallAtK >= settings.minAccuracyGate,
            note = "Recall@$k = ${(r.recallAtK * 100).toInt()}% | MRR = ${"%.2f".format(r.mrr)}"
        )
    }

    /**
     * بوابة التدقيق العلمي قبل التقييم: تمنع التقييم قبل val ≥ 10 وtrain ≥ 10 وبلا تسرّب.
     * تعيد رسالة سبب المنع أو null عند الاجتياز.
     */
    private suspend fun splitAuditBlockNote(datasetId: Long): String? {
        val approved = app.database.trainingDao().getApprovedExamples(datasetId)
        val infos = approved.map {
            com.ainucleus.studio.data.training.ScientificSplit.ExampleInfo(
                prompt = it.prompt, response = it.response, split = it.split,
                sourceChunkId = it.sourceChunkId, sourceDocId = it.sourceDocId,
                isApproved = it.isApproved, isDuplicate = it.isDuplicate
            )
        }
        val audit = com.ainucleus.studio.data.training.ScientificSplit.audit(infos)
        return if (audit.ok) null else {
            "بوابة التدقيق العلمي لم تجتز — لا يمكن التقييم قبل val ≥ ${com.ainucleus.studio.data.training.ScientificSplit.MIN_EVAL_SAMPLES} وtrain ≥ ${com.ainucleus.studio.data.training.ScientificSplit.MIN_TRAIN_SAMPLES} وبلا تسرّب: " +
                audit.issues.joinToString("؛ ")
        }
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
        val hasMetrics = evalType in setOf("comprehension", "dataset_val", "baseline_val", "candidate_val")
        val metricLine = if (hasMetrics && result.total > 0) {
            buildString {
                append("دقة=${((result.accuracy * 1000).toInt() / 10.0)}%")
                append(" exact=${((result.exactRate * 1000).toInt() / 10.0)}%")
                append(" F1=${"%.3f".format(result.avgTokenF1)}")
                append(" kw=${((result.avgKeywordRecall * 1000).toInt() / 10.0)}%")
                if (!result.sufficientSample) append(" [عينات غير كافية]")
            }
        } else null
        val notes = listOfNotNull(
            result.note?.takeIf { it.isNotBlank() },
            metricLine,
            if (evalType !in setOf("comprehension", "dataset_val", "baseline_val", "candidate_val")) topicNotes(result.perTopic) else null
        ).joinToString(" | ").takeIf { it.isNotBlank() }
        app.database.evalDao().insert(EvaluationEntity(
            modelId = modelId, modelVersion = modelVersion, evalType = evalType,
            totalQuestions = result.total, correctAnswers = result.correct, accuracy = result.accuracy,
            avgLatencyMs = result.avgLatencyMs, notes = notes, passed = result.passed,
            f1Score = if (hasMetrics) result.avgTokenF1 else 0f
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
