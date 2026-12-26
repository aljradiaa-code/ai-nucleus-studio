package com.ainucleus.studio

import com.ainucleus.studio.data.eval.EvalLogic
import com.ainucleus.studio.data.pipeline.PipelineCodec
import com.ainucleus.studio.data.pipeline.PipelineConfig
import com.ainucleus.studio.data.pipeline.PipelineStage
import com.ainucleus.studio.data.pipeline.PipelineState
import com.ainucleus.studio.data.training.ScientificSplit
import org.junit.Assert.*
import org.junit.Test

class ScientificEvalTest {

    // ==================== التقسيم العلمي حسب المصدر ====================

    @Test
    fun splitGroupsSameSourceTogetherAndIsDeterministic() {
        val keys = (0 until 20).flatMap { chunk -> List(2) { "chunk:$chunk" } }
        val first = ScientificSplit.assign(keys, valRatio = 0.15f, minVal = 10, minTrain = 10)
        val second = ScientificSplit.assign(keys, valRatio = 0.15f, minVal = 10, minTrain = 10)
        assertEquals(first, second)
        assertEquals(keys.size, first.size)
        // كل أمثلة المقطع الواحد في نفس التقسيم
        keys.indices.groupBy { keys[it] }.forEach { (_, idx) ->
            assertEquals(1, idx.map { first[it] }.distinct().size)
        }
        // الحد الأدنى مضمون دون كسر التجميع
        assertTrue(first.count { it == "val" } >= 10)
        assertTrue(first.count { it == "train" } >= 10)
    }

    @Test
    fun splitHandlesUniqueUngroupedItemsAndSingleGroup() {
        val unique = (0 until 5).map { "text:$it" }
        val splits = ScientificSplit.assign(unique, valRatio = 0.15f, minVal = 2, minTrain = 3)
        assertEquals(2, splits.count { it == "val" })
        assertEquals(3, splits.count { it == "train" })
        assertEquals(splits, ScientificSplit.assign(unique, valRatio = 0.15f, minVal = 2, minTrain = 3))

        // مجموعة واحدة فقط لا يمكن تقسيمها دون تسرّب → تبقى كلها train
        val single = ScientificSplit.assign(List(4) { "chunk:7" }, valRatio = 0.15f, minVal = 1, minTrain = 1)
        assertTrue(single.all { it == "train" })
    }

    @Test
    fun auditDetectsSourceOverlapAndCrossSplitDuplicatesAndFilterRemovesThem() {
        val cleanTrain = ScientificSplit.ExampleInfo("سؤال أ", "جواب", "train", sourceChunkId = 1, sourceDocId = 10)
        val cleanVal = ScientificSplit.ExampleInfo("سؤال ب", "جواب", "val", sourceChunkId = 2, sourceDocId = 10)
        val ok = ScientificSplit.audit(List(10) { cleanTrain.copy(prompt = "ت$it") } + List(10) { cleanVal.copy(prompt = "ف$it") }, 10, 10)
        assertTrue(ok.ok)
        assertTrue(ok.issues.isEmpty())

        val leakSource = ScientificSplit.ExampleInfo("سؤال مصدره مشترك", "جواب", "train", sourceChunkId = 2, sourceDocId = 10)
        val leakPrompt = ScientificSplit.ExampleInfo("ف0", "جواب آخر", "train", sourceChunkId = 99, sourceDocId = 10)
        val train = List(9) { ScientificSplit.ExampleInfo("ت$it", "جواب", "train", sourceChunkId = 1) } + leakSource + leakPrompt
        val valSet = List(10) { ScientificSplit.ExampleInfo("ف$it", "جواب", "val", sourceChunkId = 2) }
        val audit = ScientificSplit.audit(train + valSet, 10, 10)
        assertFalse(audit.ok)
        assertEquals(1, audit.valSourceOverlap)
        assertEquals(1, audit.crossSplitDuplicates)
        assertTrue(audit.issues.any { it.contains("تسرّب مصدر") })
        assertTrue(audit.issues.any { it.contains("تكرار سؤال") })

        val filtered = ScientificSplit.filterTrainLeakage(train, valSet)
        assertFalse(filtered.any { it.sourceChunkId == 2L || it.prompt == "ف0" })
        assertEquals(9, filtered.size)
    }

    @Test
    fun minValAndTrainThresholdsFollowScientificGate() {
        // أقل من 20 مثالاً: حد أدنى رمزي 1 (لا تقييم/تصدير برسالة val غير كافية)
        assertEquals(0, ScientificSplit.minValFor(0))
        assertEquals(0, ScientificSplit.minValFor(1))
        assertEquals(1, ScientificSplit.minValFor(2))
        assertEquals(1, ScientificSplit.minValFor(19))
        assertEquals(1, ScientificSplit.minTrainFor(19))
        assertEquals(1, ScientificSplit.minTrainFor(2))
        // ≥ 20 مثالاً: بوابة علمية val ≥ 10 وtrain ≥ 10
        assertEquals(10, ScientificSplit.minValFor(20))
        assertEquals(10, ScientificSplit.minTrainFor(20))
        assertEquals(10, ScientificSplit.minValFor(200))

        // تقسيم 20 مثالاً مستقلاً بحدود 10/10 يحقق val ≥ 10 وtrain ≥ 10
        val keys = (0 until 20).map { "text:$it" }
        val splits = ScientificSplit.assign(keys, 0.1f, ScientificSplit.minValFor(20), ScientificSplit.minTrainFor(20))
        assertTrue(splits.count { it == "val" } >= 10)
        assertTrue(splits.count { it == "train" } >= 10)
    }

    @Test
    fun auditFailsWhenSampleSizeInsufficient() {
        val few = List(4) { ScientificSplit.ExampleInfo("س$it", "ج", if (it < 2) "train" else "val", sourceChunkId = it.toLong()) }
        val audit = ScientificSplit.audit(few, 10, 10)
        assertFalse(audit.ok)
        assertFalse(audit.valEnough)
        assertFalse(audit.trainEnough)
        assertTrue(audit.issues.any { it.contains("val غير كافية") })
        assertTrue(audit.issues.any { it.contains("train غير كافية") })
    }

    // ==================== أخذ العينات الحتمي ====================

    @Test
    fun seededSamplingIsDeterministicBoundedAndUnique() {
        val a = EvalLogic.sampleIndices(100, 20, EvalLogic.EVAL_SEED)
        val b = EvalLogic.sampleIndices(100, 20, EvalLogic.EVAL_SEED)
        assertEquals(a, b)
        assertEquals(20, a.size)
        assertEquals(20, a.toSet().size)
        assertTrue(a.all { it in 0 until 100 })
        assertEquals(a, a.sorted())
        // بذرة مختلفة تعطي عينة مختلفة (احتمال التطابق ضئيل جداً)
        assertNotEquals(a, EvalLogic.sampleIndices(100, 20, EvalLogic.EVAL_SEED + 7))
        // عند طلب كل العناصر تُرجع الكل
        assertEquals((0 until 5).toList(), EvalLogic.sampleIndices(5, 10))
        assertTrue(EvalLogic.sampleIndices(0, 5).isEmpty())
    }

    // ==================== المقاييس الحسابية/المرجعية ====================

    @Test
    fun referenceAndKeywordMetricsAreComputedDeterministically() {
        val ref = "التقطير يعيد تدريب نموذج صغير على أمثلة عالية الجودة من نموذج معلم"
        assertTrue(EvalLogic.normalizedExactMatch(ref, "التقطير يعيد تدريب نموذج صغير على أمثلة عالية الجودة من نموذج معلم"))
        assertFalse(EvalLogic.normalizedExactMatch(ref, "إجابة أخرى"))
        assertFalse(EvalLogic.normalizedExactMatch(ref, ""))

        val kw = listOf("استرجاع", "مصادر", "تمثيلات")
        assertEquals(1f, EvalLogic.keywordRecall(kw, "يعتمد RAG على استرجاع المعلومات من مصادر متعددة والتمثيلات الدلالية"), 0.001f)
        assertEquals(2f / 3f, EvalLogic.keywordRecall(kw, "استرجاع ومصادر فقط"), 0.001f)
        assertEquals(0f, EvalLogic.keywordRecall(kw, "[خطأ: فشل]"), 0.001f)

        val exact = EvalLogic.scoreAnswer(ref, emptyList(), ref)
        assertTrue(exact.passed)
        assertTrue(exact.exactMatch)
        assertEquals(1f, exact.tokenF1, 0.001f)

        val unrelated = EvalLogic.scoreAnswer(ref, emptyList(), "الطقس مشمس اليوم في المدينة")
        assertFalse(unrelated.passed)
        assertFalse(unrelated.exactMatch)
        assertTrue(unrelated.tokenF1 < 0.2f)

        val keywordQuestion = EvalLogic.scoreAnswer(null, listOf("زخم", "70"), "يقيس زخم السعر وتشبع 70")
        assertTrue(keywordQuestion.passed)
        assertEquals(1f, keywordQuestion.keywordRecall, 0.001f)

        // تشابه تمثيلات مرتفع يعتمد كطبقة ثانية فقط عند وجود إجابة مرجعية
        val embAccepted = EvalLogic.scoreAnswer(ref, emptyList(), "جواب مختلف صياغةً", embeddingSimilarity = 0.9f)
        assertTrue(embAccepted.passed)
        // النتيجة المركبة = max(F1, 0.8×التغطية، 0.9×تشابه التمثيلات)
        assertEquals(0.81f, embAccepted.score, 0.001f)
    }

    @Test
    fun aggregateComputesAccuracyExactAndAverages() {
        val scores = listOf(
            EvalLogic.AnswerScore(false, true, 1f, 1f, 1f, null, true, 1f),
            EvalLogic.AnswerScore(false, false, 0.5f, 0.5f, 0.5f, null, true, 0.5f),
            EvalLogic.AnswerScore(false, false, 0f, 0f, 0f, null, false, 0f),
            EvalLogic.AnswerScore(true, false, 0f, 0f, 0f, null, false, 0f)
        )
        val agg = EvalLogic.aggregate(scores, minSamples = 3)
        assertEquals(4, agg.total)
        assertEquals(2, agg.correct)
        assertEquals(0.5f, agg.accuracy, 0.001f)
        assertEquals(0.25f, agg.exactRate, 0.001f)
        assertEquals(0.375f, agg.avgTokenF1, 0.001f)
        assertEquals(0.375f, agg.avgKeywordRecall, 0.001f)
        assertTrue(agg.sufficientSample)
        assertFalse(EvalLogic.aggregate(scores, minSamples = 10).sufficientSample)
    }

    // ==================== المقارنة مع الأساس (bootstrap مقترن) ====================

    private fun snap(label: String, outcomes: List<Boolean>, f1: Float = 0.5f): EvalLogic.EvalSnapshot {
        val n = outcomes.size
        return EvalLogic.EvalSnapshot(
            versionLabel = label, total = n, correct = outcomes.count { it },
            accuracy = if (n == 0) 0f else outcomes.count { it }.toFloat() / n,
            exactRate = 0f, avgTokenF1 = f1, avgKeywordRecall = 0f,
            outcomes = outcomes, timestamp = 1L
        )
    }

    @Test
    fun comparePromotesClearlyImprovedCandidateThatPassesGate() {
        val base = snap("base", List(10) { false }, f1 = 0.2f)
        val cand = snap("v1", List(10) { true }, f1 = 0.8f)
        val cmp = EvalLogic.compareSnapshots(base, cand, minAccGate = 0.75f)
        assertEquals(EvalLogic.PromotionDecision.PROMOTE, cmp.decision)
        assertTrue(cmp.passedGate)
        assertEquals(1f, cmp.deltaAccuracy, 0.001f)
        assertEquals(1f, cmp.ciLow, 0.001f)
        assertEquals(-0.2f + 0.8f, cmp.deltaTokenF1, 0.001f)
    }

    @Test
    fun compareKeepsBaselineOnRegressionOrGateFailure() {
        val base = snap("base", List(10) { true }, f1 = 0.9f)
        val worse = snap("v1", List(10) { it < 5 }, f1 = 0.9f)
        val cmpWorse = EvalLogic.compareSnapshots(base, worse, minAccGate = 0.75f)
        assertEquals(EvalLogic.PromotionDecision.KEEP_BASELINE, cmpWorse.decision)
        assertFalse(cmpWorse.passedGate)

        // نفس الدقة (0.8) لكن F1 تراجع بوضوح عن الأساس
        val baseGate = snap("base", List(10) { it < 8 }, f1 = 0.8f)
        val candLowF1 = snap("v1", List(10) { it < 8 }, f1 = 0.5f)
        val cmpF1 = EvalLogic.compareSnapshots(baseGate, candLowF1, minAccGate = 0.75f)
        assertEquals(EvalLogic.PromotionDecision.KEEP_BASELINE, cmpF1.decision)
        assertTrue(cmpF1.reason.contains("F1"))
    }

    @Test
    fun compareRejectsInsufficientSampleAndMismatchedSamples() {
        val base = snap("base", List(9) { true })
        val cand = snap("v1", List(9) { true })
        val cmp = EvalLogic.compareSnapshots(base, cand, minAccGate = 0.75f)
        assertEquals(EvalLogic.PromotionDecision.NEEDS_MORE_DATA, cmp.decision)
        assertTrue(cmp.reason.contains("غير كافية"))

        val full = snap("base", List(10) { true })
        val otherSize = snap("v1", List(12) { true })
        assertEquals(EvalLogic.PromotionDecision.NEEDS_MORE_DATA, EvalLogic.compareSnapshots(full, otherSize, 0.75f).decision)
    }

    @Test
    fun compareRequiresStatisticallySecureDelta() {
        // نفس الدقة ومتوسطات متساوية: لا تراجع → ترقية مسموحة
        val base = snap("base", List(10) { it < 8 }, f1 = 0.7f)
        val cand = snap("v1", List(10) { it < 8 }, f1 = 0.7f)
        val tie = EvalLogic.compareSnapshots(base, cand, minAccGate = 0.75f)
        assertEquals(EvalLogic.PromotionDecision.PROMOTE, tie.decision)
        assertEquals(0f, tie.ciLow, 0.001f)
        assertEquals(0f, tie.ciHigh, 0.001f)

        // 100 سؤال: الأساس 90/100 والمرشح 86/100 (فرق -4% ضمن التسامح 5%، لكن حد الثقة الأدنى للـbootstrap ≈ -8% < -5%)
        val base100 = snap("base", MutableList(100) { it < 90 }, f1 = 0.7f)
        val cand100 = snap("v1", MutableList(100) { it < 86 }, f1 = 0.7f)
        val uncertain = EvalLogic.compareSnapshots(base100, cand100, minAccGate = 0.75f)
        assertEquals(EvalLogic.PromotionDecision.KEEP_BASELINE, uncertain.decision)
        assertTrue(uncertain.ciLow < -EvalLogic.REGRESSION_TOLERANCE)
        assertTrue(uncertain.reason.contains("غير مؤكد"))
    }

    @Test
    fun pairedBootstrapCiIsDeterministicAndZeroForIdenticalOutcomes() {
        val a = List(20) { it % 3 == 0 }
        val b = List(20) { it % 2 == 0 }
        val ci1 = EvalLogic.pairedDeltaCi(a, b)
        val ci2 = EvalLogic.pairedDeltaCi(a, b)
        assertNotNull(ci1)
        assertArrayEquals(ci1, ci2, 0.0001f)
        assertTrue(ci1!![0] <= ci1[1])
        val zero = EvalLogic.pairedDeltaCi(a, a)
        assertArrayEquals(floatArrayOf(0f, 0f), zero, 0.0001f)
        assertNull(EvalLogic.pairedDeltaCi(a, b.dropLast(1)))
        assertNull(EvalLogic.pairedDeltaCi(emptyList(), emptyList()))
    }

    // ==================== ترميز حالة المسار ====================

    @Test
    fun pipelineStateRoundTripsThroughJson() {
        val baseline = EvalLogic.EvalSnapshot(
            versionLabel = "base", total = 20, correct = 15, accuracy = 0.75f,
            exactRate = 0.2f, avgTokenF1 = 0.61f, avgKeywordRecall = 0.55f,
            retrievalRecall = 0.8f, outcomes = List(20) { it < 15 }, avgLatencyMs = 1200, timestamp = 42L
        )
        val candidate = snap("v1", List(20) { it < 16 }, f1 = 0.66f)
        val comparison = EvalLogic.compareSnapshots(baseline, candidate, 0.75f)
        val state = PipelineState(
            runId = "run-1", modelId = 7L, stage = PipelineStage.READY_TO_PROMOTE,
            datasetId = 3L, packagePath = "/files/exports/pkg.zip", baseline = baseline,
            candidateVersionId = 9L, candidateVersionLabel = "v1", candidate = candidate,
            comparison = comparison, config = PipelineConfig(topic = "الذهب", autoPromote = true, targetCount = 60),
            remedialRound = 1, message = "جاهز", updatedAt = 100L, history = listOf("خطوة 1", "خطوة 2")
        )
        val decoded = PipelineCodec.decode(PipelineCodec.encode(state))
        assertNotNull(decoded)
        assertEquals(state.runId, decoded!!.runId)
        assertEquals(state.stage, decoded.stage)
        assertEquals(state.datasetId, decoded.datasetId)
        assertEquals(state.packagePath, decoded.packagePath)
        assertEquals(state.candidateVersionId, decoded.candidateVersionId)
        assertEquals(state.baseline!!.accuracy, decoded.baseline!!.accuracy, 0.0001f)
        assertEquals(state.baseline!!.outcomes, decoded.baseline!!.outcomes)
        assertEquals(state.baseline!!.retrievalRecall, decoded.baseline!!.retrievalRecall)
        assertEquals(state.comparison!!.decision, decoded.comparison!!.decision)
        assertEquals(state.comparison!!.reason, decoded.comparison!!.reason)
        assertEquals(state.config.topic, decoded.config.topic)
        assertTrue(decoded.config.autoPromote)
        assertEquals(60, decoded.config.targetCount)
        assertEquals(1, decoded.remedialRound)
        assertEquals(state.history, decoded.history)
        assertNull(PipelineCodec.decode("ليس JSON"))
    }
}
