package com.ainucleus.studio.data.eval

import com.ainucleus.studio.data.training.ArabicText

/**
 * منطق التقييم النقي (بدون Android أو نموذج) القابل للاختبار:
 *  - رفض إجابات الخطأ/عدم التحميل.
 *  - مطابقة الكلمات المفتاحية بعد التطبيع العربي.
 *  - مطابقة الإجابة المرجعية بمقاييس F1/التغطية المعجمية (مع إتاحة تشابه التمثيلات كطبقة ثانية في الخدمة).
 *  - اختيار عينات حتمي موزّع على كامل مجموعة التحقق.
 */
object EvalLogic {
    const val F1_ACCEPT = 0.42f
    const val F1_MIN_WITH_COVERAGE = 0.28f
    const val COVERAGE_ACCEPT = 0.55f
    const val EMBEDDING_ACCEPT = 0.75f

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

    fun referenceMatchesText(reference: String, actual: String): Boolean {
        if (reference.isBlank() || isRejectedActual(actual)) return false
        val f1 = ArabicText.tokenF1(reference, actual)
        if (f1 >= F1_ACCEPT) return true
        val coverage = ArabicText.coverage(reference, actual)
        return coverage >= COVERAGE_ACCEPT && f1 >= F1_MIN_WITH_COVERAGE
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
}
