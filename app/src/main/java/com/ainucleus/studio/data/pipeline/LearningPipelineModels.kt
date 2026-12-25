package com.ainucleus.studio.data.pipeline

import com.ainucleus.studio.data.eval.EvalLogic
import org.json.JSONArray
import org.json.JSONObject

/** مراحل مسار التعلّم المغلق (LearningPipeline). */
enum class PipelineStage(val labelAr: String) {
    IDLE("جاهز"),
    PREPARING("قيد التحضير"),
    WAITING_FOR_CANDIDATE("بانتظار النموذج المرشح"),
    EVALUATING_CANDIDATE("تقييم المرشح"),
    READY_TO_PROMOTE("جاهز للترقية"),
    PROMOTED("تمت الترقية"),
    REJECTED("رُفض المرشح — بقي الأساس"),
    FAILED("فشل المسار")
}

data class PipelineConfig(
    val mode: String = "KNOWLEDGE_GROUNDED",
    val topic: String = "",
    val targetCount: Int = 40,
    val perUnit: Int = 2,
    val threshold: Float = 0.6f,
    val useLocalTeacher: Boolean = false,
    val category: String = "تداول",
    val baseModel: String = "",
    val method: String = "qlora",
    val epochs: Int = 3,
    val autoPromote: Boolean = false,
    val valRatio: Float = 0.15f,
    val minVal: Int = EvalLogic.MIN_EVAL_SAMPLES,
    val minTrain: Int = 10,
    val maxRemedialRounds: Int = 2
)

/**
 * حالة المسار الكاملة (تُحفظ في ملف JSON لتستمر بعد إغلاق التطبيق أثناء التدريب في Colab).
 */
data class PipelineState(
    val runId: String = "",
    val modelId: Long = 0,
    val stage: PipelineStage = PipelineStage.IDLE,
    val datasetId: Long? = null,
    val packagePath: String? = null,
    val baseline: EvalLogic.EvalSnapshot? = null,
    val candidateVersionId: Long? = null,
    val candidateVersionLabel: String? = null,
    val candidate: EvalLogic.EvalSnapshot? = null,
    val comparison: EvalLogic.EvalComparison? = null,
    val config: PipelineConfig = PipelineConfig(),
    val remedialRound: Int = 0,
    val message: String? = null,
    val updatedAt: Long = 0,
    val history: List<String> = emptyList()
) {
    val isWaitingForCandidate: Boolean get() = stage == PipelineStage.WAITING_FOR_CANDIDATE
    val isReadyToPromote: Boolean get() = stage == PipelineStage.READY_TO_PROMOTE
    val isActiveStage: Boolean get() = stage == PipelineStage.PREPARING || stage == PipelineStage.EVALUATING_CANDIDATE
}

/** ترميز/فك ترميز حالة المسار (JSON) — نقي وقابل للاختبار. */
object PipelineCodec {
    fun encode(state: PipelineState): String = JSONObject().apply {
        put("runId", state.runId)
        put("modelId", state.modelId)
        put("stage", state.stage.name)
        state.datasetId?.let { put("datasetId", it) }
        state.packagePath?.let { put("packagePath", it) }
        state.baseline?.let { put("baseline", snapshotToJson(it)) }
        state.candidateVersionId?.let { put("candidateVersionId", it) }
        state.candidateVersionLabel?.let { put("candidateVersionLabel", it) }
        state.candidate?.let { put("candidate", snapshotToJson(it)) }
        state.comparison?.let { put("comparison", comparisonToJson(it)) }
        put("config", configToJson(state.config))
        put("remedialRound", state.remedialRound)
        state.message?.let { put("message", it) }
        put("updatedAt", state.updatedAt)
        put("history", JSONArray(state.history))
    }.toString()

    fun decode(json: String): PipelineState? = try {
        val o = JSONObject(json)
        val baseline = o.optJSONObject("baseline")?.let(::snapshotFromJson)
        val candidate = o.optJSONObject("candidate")?.let(::snapshotFromJson)
        val comparison = o.optJSONObject("comparison")?.let(::comparisonFromJson)
        val historyArr = o.optJSONArray("history")
        val history = if (historyArr != null) (0 until historyArr.length()).map { historyArr.optString(it) } else emptyList()
        PipelineState(
            runId = o.optString("runId", ""),
            modelId = o.optLong("modelId", 0L),
            stage = runCatching { PipelineStage.valueOf(o.optString("stage", PipelineStage.IDLE.name)) }.getOrDefault(PipelineStage.IDLE),
            datasetId = if (o.has("datasetId")) o.optLong("datasetId") else null,
            packagePath = o.optString("packagePath", "").takeIf { it.isNotBlank() },
            baseline = baseline,
            candidateVersionId = if (o.has("candidateVersionId")) o.optLong("candidateVersionId") else null,
            candidateVersionLabel = o.optString("candidateVersionLabel", "").takeIf { it.isNotBlank() },
            candidate = candidate,
            comparison = comparison,
            config = o.optJSONObject("config")?.let(::configFromJson) ?: PipelineConfig(),
            remedialRound = o.optInt("remedialRound", 0),
            message = o.optString("message", "").takeIf { it.isNotBlank() },
            updatedAt = o.optLong("updatedAt", 0L),
            history = history
        )
    } catch (_: Exception) { null }

    private fun snapshotToJson(s: EvalLogic.EvalSnapshot): JSONObject = JSONObject().apply {
        put("versionLabel", s.versionLabel)
        put("total", s.total)
        put("correct", s.correct)
        put("accuracy", s.accuracy.toDouble())
        put("exactRate", s.exactRate.toDouble())
        put("avgTokenF1", s.avgTokenF1.toDouble())
        put("avgKeywordRecall", s.avgKeywordRecall.toDouble())
        s.retrievalRecall?.let { put("retrievalRecall", it.toDouble()) }
        put("outcomes", s.outcomes.joinToString("") { if (it) "1" else "0" })
        put("avgLatencyMs", s.avgLatencyMs)
        put("timestamp", s.timestamp)
    }

    private fun snapshotFromJson(o: JSONObject): EvalLogic.EvalSnapshot = EvalLogic.EvalSnapshot(
        versionLabel = o.optString("versionLabel", ""),
        total = o.optInt("total", 0),
        correct = o.optInt("correct", 0),
        accuracy = o.optDouble("accuracy", 0.0).toFloat(),
        exactRate = o.optDouble("exactRate", 0.0).toFloat(),
        avgTokenF1 = o.optDouble("avgTokenF1", 0.0).toFloat(),
        avgKeywordRecall = o.optDouble("avgKeywordRecall", 0.0).toFloat(),
        retrievalRecall = if (o.has("retrievalRecall")) o.optDouble("retrievalRecall").toFloat() else null,
        outcomes = o.optString("outcomes", "").map { it == '1' },
        avgLatencyMs = o.optLong("avgLatencyMs", 0L),
        timestamp = o.optLong("timestamp", 0L)
    )

    private fun comparisonToJson(c: EvalLogic.EvalComparison): JSONObject = JSONObject().apply {
        put("decision", c.decision.name)
        put("passedGate", c.passedGate)
        put("deltaAccuracy", c.deltaAccuracy.toDouble())
        put("deltaTokenF1", c.deltaTokenF1.toDouble())
        put("deltaExactRate", c.deltaExactRate.toDouble())
        put("deltaKeywordRecall", c.deltaKeywordRecall.toDouble())
        put("ciLow", c.ciLow.toDouble())
        put("ciHigh", c.ciHigh.toDouble())
        put("reason", c.reason)
    }

    private fun comparisonFromJson(o: JSONObject): EvalLogic.EvalComparison = EvalLogic.EvalComparison(
        decision = runCatching { EvalLogic.PromotionDecision.valueOf(o.optString("decision", EvalLogic.PromotionDecision.NEEDS_MORE_DATA.name)) }
            .getOrDefault(EvalLogic.PromotionDecision.NEEDS_MORE_DATA),
        passedGate = o.optBoolean("passedGate", false),
        deltaAccuracy = o.optDouble("deltaAccuracy", 0.0).toFloat(),
        deltaTokenF1 = o.optDouble("deltaTokenF1", 0.0).toFloat(),
        deltaExactRate = o.optDouble("deltaExactRate", 0.0).toFloat(),
        deltaKeywordRecall = o.optDouble("deltaKeywordRecall", 0.0).toFloat(),
        ciLow = o.optDouble("ciLow", 0.0).toFloat(),
        ciHigh = o.optDouble("ciHigh", 0.0).toFloat(),
        reason = o.optString("reason", "")
    )

    private fun configToJson(c: PipelineConfig): JSONObject = JSONObject().apply {
        put("mode", c.mode); put("topic", c.topic); put("targetCount", c.targetCount); put("perUnit", c.perUnit)
        put("threshold", c.threshold.toDouble()); put("useLocalTeacher", c.useLocalTeacher); put("category", c.category)
        put("baseModel", c.baseModel); put("method", c.method); put("epochs", c.epochs)
        put("autoPromote", c.autoPromote); put("valRatio", c.valRatio.toDouble())
        put("minVal", c.minVal); put("minTrain", c.minTrain); put("maxRemedialRounds", c.maxRemedialRounds)
    }

    private fun configFromJson(o: JSONObject): PipelineConfig = PipelineConfig(
        mode = o.optString("mode", "KNOWLEDGE_GROUNDED"),
        topic = o.optString("topic", ""),
        targetCount = o.optInt("targetCount", 40),
        perUnit = o.optInt("perUnit", 2),
        threshold = o.optDouble("threshold", 0.6).toFloat(),
        useLocalTeacher = o.optBoolean("useLocalTeacher", false),
        category = o.optString("category", "تداول"),
        baseModel = o.optString("baseModel", ""),
        method = o.optString("method", "qlora"),
        epochs = o.optInt("epochs", 3),
        autoPromote = o.optBoolean("autoPromote", false),
        valRatio = o.optDouble("valRatio", 0.15).toFloat(),
        minVal = o.optInt("minVal", EvalLogic.MIN_EVAL_SAMPLES),
        minTrain = o.optInt("minTrain", 10),
        maxRemedialRounds = o.optInt("maxRemedialRounds", 2)
    )
}
