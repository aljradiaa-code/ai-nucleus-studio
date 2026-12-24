package com.ainucleus.studio.core.inference

/**
 * أولويات طابور الاستدلال — الرقم الأصغر يعني أولوية أعلى.
 * التحكم بالنموذج (تحميل/إلغاء تحميل) يتقدم على كل شيء، ثم المحادثة،
 * ثم التقييم، ثم التقطير، ثم الباكتيست، وأخيرًا فهرسة المعرفة.
 */
enum class InferencePriority(val rank: Int) {
    CONTROL(0),
    CHAT(1),
    EVALUATION(2),
    DISTILLATION(3),
    BACKTEST(4),
    INDEXING(5)
}

enum class InferenceOperation {
    LOAD,
    UNLOAD,
    GENERATE,
    CHAT,
    EMBED,
    COUNT_TOKENS
}

/** قياس شفّاف لطلب استدلال واحد: زمن الانتظار في الطابور منفصل عن زمن التنفيذ. */
data class InferenceMetric(
    val requestId: Long,
    val operation: InferenceOperation,
    val priority: InferencePriority,
    val queuedAt: Long,
    val startedAt: Long,
    val finishedAt: Long,
    val waitMs: Long,
    val runMs: Long,
    val success: Boolean,
    val error: String? = null
) {
    val totalMs: Long get() = (finishedAt - queuedAt).coerceAtLeast(0L)
}
