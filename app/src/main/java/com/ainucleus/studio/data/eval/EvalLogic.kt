package com.ainucleus.studio.data.eval

import com.ainucleus.studio.data.training.ArabicText

/**
 * منطق التقييم العلمي النقي (بدون Android أو نموذج) القابل للاختبار:
 *  - رفض إجابات الخطأ/عدم التحميل.
 *  - مطابقة الكلمات المفتاحية بعد التطبيع العربي.
 *  - مقاييس مرجعية حسابية: exact-match مطبَّع، token-F1، تغطية، استرجاع كلمات مفتاحية.
 *  - عينات حتمية ببذرة ثابتة (نفس العينة للأساس والمرشح).
 *  - مقارنة مرشح ضد أساس مع فترة ثقة bootstrap مقترنة (paired) وقرار ترقية.
 */
object EvalLogic {
    const val F1_ACCEPT = 0.42f
    const val F1_MIN_WITH_COVERAGE = 0.28f
    const val COVERAGE_ACCEPT = 0.55f
    const val EMBEDDING_ACCEPT = 0.75f

    /** الحد الأدنى لعينات التحقق (val) لتقييم علمي معتبر. */
    const val MIN_EVAL_SAMPLES = 10
    /** السماح بتراجع طفيف في الدقة/F1 ضمن هامش ضوضاء العينة. */
    const val REGRESSION_TOLERANCE = 0.05f
    const val F1_REGRESSION_TOLERANCE = 0.04f
    const val EVAL_SEED = 0x5EED1A2BL
    const val BOOTSTRAP_SAMPLES = 400

    fun isRejectedActual(actual: String): Boolean {
        val t = actual.trim()
        if (t.isEmpty()) return true
        return t.startsWith("[النموذج غير محمّل") || t.startsWith("[خطأ")
    }

    fun keywordMatch(expectedKeywords: List<String>, actual: String): Boolean {
        if (isRejectedActual(actual)) return false
        val normActual = ArabicText.normalize(actual)
        return expectedKeywords.any { kw ->
            val norm = ArabicText.normalize(kw)
            norm.isNotBlank() && normActual.contains(norm)
        }
    }

    /** نسبة الكلمات المفتاحية المتوقعة التي ظهرت في الإجابة (0..1). */
    fun keywordRecall(expectedKeywords: List<String>, actual: String): Float {
        if (isRejectedActual(actual)) return 0f
        val valid = expectedKeywords.map { ArabicText.normalize(it) }.filter { it.isNotBlank() }
        if (valid.isEmpty()) return 0f
        val normActual = ArabicText.normalize(actual)
        return valid.count { normActual.contains(it) }.toFloat() / valid.size
    }

    fun referenceMatchesText(reference: String, actual: String): Boolean {
        if (reference.isBlank() || isRejectedActual(actual)) return false
        val f1 = ArabicText.tokenF1(reference, actual)
        if (f1 >= F1_ACCEPT) return true
        val coverage = ArabicText.coverage(reference, actual)
        return coverage >= COVERAGE_ACCEPT && f1 >= F1_MIN_WITH_COVERAGE
    }

    /** مطابقة تامة بعد التطبيع العربي (exact-match). */
    fun normalizedExactMatch(reference: String, actual: String): Boolean {
        if (reference.isBlank() || isRejectedActual(actual)) return false
        return ArabicText.normalize(reference) == ArabicText.normalize(actual)
    }

    /** نتيجة تقييم إجابة واحدة بمقاييس حسابية/مرجعية (لا تعتمد على حكم LLM). */
    data class AnswerScore(
        val rejected: Boolean,
        val exactMatch: Boolean,
        val tokenF1: Float,
        val coverage: Float,
        val keywordRecall: Float,
        val embeddingSimilarity: Float?,
        val passed: Boolean,
        val score: Float
    )

    fun scoreAnswer(
        reference: String?,
        expectedKeywords: List<String>,
        actual: String,
        embeddingSimilarity: Float? = null
    ): AnswerScore {
        val rejected = isRejectedActual(actual)
        val hasRef = !reference.isNullOrBlank()
        val exact = if (hasRef && !rejected) normalizedExactMatch(reference!!, actual) else false
        val f1 = if (hasRef && !rejected) ArabicText.tokenF1(reference!!, actual) else 0f
        val cov = if (hasRef && !rejected) ArabicText.coverage(reference!!, actual) else 0f
        val kw = keywordRecall(expectedKeywords, actual)
        val passed = when {
            rejected -> false
            hasRef -> referenceMatchesText(reference!!, actual) || ((embeddingSimilarity ?: 0f) >= EMBEDDING_ACCEPT)
            else -> kw > 0f
        }
        val base = when {
            rejected -> 0f
            hasRef -> maxOf(f1, cov * 0.8f, ((embeddingSimilarity ?: 0f) * 0.9f))
            else -> kw
        }
        return AnswerScore(
            rejected = rejected,
            exactMatch = exact,
            tokenF1 = f1,
            coverage = cov,
            keywordRecall = kw,
            embeddingSimilarity = embeddingSimilarity,
            passed = passed,
            score = base.coerceIn(0f, 1f)
        )
    }

    data class Aggregate(
        val total: Int,
        val correct: Int,
        val accuracy: Float,
        val exactRate: Float,
        val avgTokenF1: Float,
        val avgCoverage: Float,
        val avgKeywordRecall: Float,
        val sufficientSample: Boolean
    )

    fun aggregate(scores: List<AnswerScore>, minSamples: Int = MIN_EVAL_SAMPLES): Aggregate {
        if (scores.isEmpty()) return Aggregate(0, 0, 0f, 0f, 0f, 0f, 0f, false)
        val n = scores.size
        return Aggregate(
            total = n,
            correct = scores.count { it.passed },
            accuracy = scores.count { it.passed }.toFloat() / n,
            exactRate = scores.count { it.exactMatch }.toFloat() / n,
            avgTokenF1 = scores.map { it.tokenF1 }.average().toFloat(),
            avgCoverage = scores.map { it.coverage }.average().toFloat(),
            avgKeywordRecall = scores.map { it.keywordRecall }.average().toFloat(),
            sufficientSample = n >= minSamples
        )
    }

    /**
     * فهارس عينات حتمية من [0, total) بعدد [limit] موزعة بانتظام على كامل المجموعة.
     * لا عشوائية: نفس المدخلات تعطي نفس العينات دائمًا.
     */
    fun pickIndices(total: Int, limit: Int): List<Int> {
        if (total <= 0 || limit <= 0) return emptyList()
        val take = limit.coerceAtMost(total)
        if (take == total) return (0 until total).toList()
        if (take == 1) return listOf(0)
        return (0 until take).map { i -> ((i.toLong() * total) / take).toInt().coerceIn(0, total - 1) }.distinct()
    }

    /**
     * اختيار عينات علمي حتمي ببذرة ثابتة (LCG + Fisher-Yates) ثم ترتيبها تصاعدياً.
     * البذرة نفسها تعطي العينة نفسها لكل من الأساس والمرشح على المجموعة نفسها.
     */
    fun sampleIndices(total: Int, limit: Int, seed: Long = EVAL_SEED): List<Int> {
        if (total <= 0 || limit <= 0) return emptyList()
        val take = limit.coerceAtMost(total)
        if (take == total) return (0 until total).toList()
        val pool = MutableList(total) { it }
        var state = (seed or 1L)
        fun next(): Long {
            state = state * 6364136223846793005L + 1442695040888963407L
            return state
        }
        for (i in 0 until take) {
            val span = total - i
            val j = i + ((next() ushr 33) % span).toInt()
            val tmp = pool[i]; pool[i] = pool[j]; pool[j] = tmp
        }
        return pool.take(take).sorted()
    }

    /** لقطة رقمية لمقارنة نموذجين على نفس مجموعة التحقق. */
    data class EvalSnapshot(
        val versionLabel: String = "",
        val total: Int = 0,
        val correct: Int = 0,
        val accuracy: Float = 0f,
        val exactRate: Float = 0f,
        val avgTokenF1: Float = 0f,
        val avgKeywordRecall: Float = 0f,
        val retrievalRecall: Float? = null,
        val outcomes: List<Boolean> = emptyList(),
        val avgLatencyMs: Long = 0,
        val timestamp: Long = 0
    )

    enum class PromotionDecision(val labelAr: String) {
        PROMOTE("ترقية المرشح"),
        KEEP_BASELINE("الإبقاء على الأساس"),
        NEEDS_MORE_DATA("بيانات غير كافية")
    }

    data class EvalComparison(
        val decision: PromotionDecision,
        val passedGate: Boolean,
        val deltaAccuracy: Float = 0f,
        val deltaTokenF1: Float = 0f,
        val deltaExactRate: Float = 0f,
        val deltaKeywordRecall: Float = 0f,
        val ciLow: Float = 0f,
        val ciHigh: Float = 0f,
        val reason: String = ""
    )

    /** فترة ثقة bootstrap (95% افتراضياً) للفرق المقترن في الدقة بين الأساس والمرشح. */
    fun pairedDeltaCi(
        baselineOutcomes: List<Boolean>,
        candidateOutcomes: List<Boolean>,
        samples: Int = BOOTSTRAP_SAMPLES,
        seed: Long = EVAL_SEED,
        confidence: Float = 0.95f
    ): FloatArray? {
        if (baselineOutcomes.isEmpty() || baselineOutcomes.size != candidateOutcomes.size || samples <= 0) return null
        val n = baselineOutcomes.size
        val diffs = IntArray(n) { (if (candidateOutcomes[it]) 1 else 0) - (if (baselineOutcomes[it]) 1 else 0) }
        val means = FloatArray(samples)
        var state = (seed or 1L)
        fun next(): Long {
            state = state * 6364136223846793005L + 1442695040888963407L
            return state
        }
        for (s in 0 until samples) {
            var sum = 0
            for (i in 0 until n) {
                val idx = ((next() ushr 33) % n).toInt()
                sum += diffs[idx]
            }
            means[s] = sum.toFloat() / n
        }
        means.sort()
        val alpha = ((1f - confidence.coerceIn(0.5f, 0.999f)) / 2f)
        val loIdx = (alpha * samples).toInt().coerceIn(0, samples - 1)
        val hiIdx = ((1f - alpha) * samples).toInt().coerceIn(0, samples - 1)
        return floatArrayOf(means[loIdx], means[hiIdx])
    }

    private fun pct(x: Float): String = "${((x * 1000).toInt() / 10.0)}%"

    /**
     * مقارنة علمية مقترنة بين الأساس والمرشح:
     *  - تتطلب عينة كافية (>= [minSamples]) ومتطابقة الحجم.
     *  - يجب اجتياز بوابة الدقة [minAccGate].
     *  - ألا يتراجع المرشح عن الأساس بأكثر من [tolerance] في الدقة أو [f1Tolerance] في token-F1.
     *  - ألا يكون الحد الأدنى لفترة الثقة المقترنة أقل من -[tolerance].
     */
    fun compareSnapshots(
        baseline: EvalSnapshot,
        candidate: EvalSnapshot,
        minAccGate: Float,
        tolerance: Float = REGRESSION_TOLERANCE,
        f1Tolerance: Float = F1_REGRESSION_TOLERANCE,
        minSamples: Int = MIN_EVAL_SAMPLES
    ): EvalComparison {
        val deltaAcc = candidate.accuracy - baseline.accuracy
        val deltaF1 = candidate.avgTokenF1 - baseline.avgTokenF1
        val common = EvalComparison(
            decision = PromotionDecision.NEEDS_MORE_DATA,
            passedGate = false,
            deltaAccuracy = deltaAcc,
            deltaTokenF1 = deltaF1,
            deltaExactRate = candidate.exactRate - baseline.exactRate,
            deltaKeywordRecall = candidate.avgKeywordRecall - baseline.avgKeywordRecall
        )
        if (baseline.total < minSamples || candidate.total < minSamples) {
            return common.copy(
                decision = PromotionDecision.NEEDS_MORE_DATA,
                passedGate = candidate.accuracy >= minAccGate,
                reason = "عينات غير كافية: الأساس ${baseline.total} والمرشح ${candidate.total} (الحد الأدنى $minSamples)"
            )
        }
        if (baseline.total != candidate.total || baseline.outcomes.size != candidate.outcomes.size) {
            return common.copy(reason = "عينة المقارنة غير متطابقة (${baseline.total} مقابل ${candidate.total})")
        }
        val ci = pairedDeltaCi(baseline.outcomes, candidate.outcomes)
        val lo = ci?.get(0) ?: deltaAcc
        val hi = ci?.get(1) ?: deltaAcc
        val passed = candidate.accuracy >= minAccGate
        val base = common.copy(passedGate = passed, ciLow = lo, ciHigh = hi)
        return when {
            !passed -> base.copy(
                decision = PromotionDecision.KEEP_BASELINE,
                reason = "المرشح لم يجتز بوابة الدقة (${pct(candidate.accuracy)} < ${pct(minAccGate)})"
            )
            deltaAcc < -tolerance -> base.copy(
                decision = PromotionDecision.KEEP_BASELINE,
                reason = "تراجع في الدقة بمقدار ${pct(-deltaAcc)} (التسامح ${pct(tolerance)})"
            )
            deltaF1 < -f1Tolerance -> base.copy(
                decision = PromotionDecision.KEEP_BASELINE,
                reason = "تراجع في token-F1 بمقدار ${"%.3f".format(-deltaF1)} (التسامح ${"%.3f".format(f1Tolerance)})"
            )
            lo < -tolerance -> base.copy(
                decision = PromotionDecision.KEEP_BASELINE,
                reason = "الفارق غير مؤكد إحصائياً: حد الثقة الأدنى ${pct(lo)} أقل من -${pct(tolerance)}"
            )
            else -> base.copy(
                decision = PromotionDecision.PROMOTE,
                reason = "اجتاز البوابة الدقة ${pct(candidate.accuracy)}؛ فرق الدقة ${pct(deltaAcc)} وCI [${pct(lo)}، ${pct(hi)}]"
            )
        }
    }
}
