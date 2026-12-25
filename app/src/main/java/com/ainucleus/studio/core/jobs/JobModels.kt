package com.ainucleus.studio.core.jobs

/**
 * أنواع المهام الثقيلة التي يديرها [JobManager] مركزيًا.
 * المهام داخل المجموعة نفسها (group) لا تعمل في وقت واحد — مثلًا لا يُسمح
 * بتقييم val وتقييم RAG معًا حتى لا يتنافسا على المحرك المحلي.
 */
private const val GROUP_EVALUATION_VALUE = "evaluation"

enum class JobKind(val labelAr: String, val group: String? = null) {
    BACKTEST("باكتيست"),
    EVAL_COMPREHENSION("تقييم استيعاب", GROUP_EVALUATION_VALUE),
    EVAL_VAL("تقييم تحقق (val)", GROUP_EVALUATION_VALUE),
    EVAL_RETRIEVAL("تقييم استرجاع RAG", GROUP_EVALUATION_VALUE),
    CHAT_GENERATION("توليد محادثة"),
    DISTILLATION("تقطير معرفة"),
    KNOWLEDGE_INDEXING("فهرسة معرفة"),
    MODEL_VERIFICATION("فحص سلامة النماذج"),
    DIAGNOSTICS("تشخيص النظام"),
    // المسار يستخدم المحرك المحلي للتقييم/التقطير المحلي، لذا يشارك مجموعة التقييم
    // حتى لا يتنافس مع تقييم val/الاسترجاع على المحرك نفسه.
    LEARNING_PIPELINE("مسار التعلّم", GROUP_EVALUATION_VALUE),
    PIPELINE_CANDIDATE("استيراد وتقييم مرشح", GROUP_EVALUATION_VALUE);

    val isEvaluationKind: Boolean get() = group == GROUP_EVALUATION

    companion object {
        const val GROUP_EVALUATION = GROUP_EVALUATION_VALUE
    }
}

enum class JobStatus {
    QUEUED,
    RUNNING,
    CANCELLING,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean get() = this == QUEUED || this == RUNNING || this == CANCELLING
    val isFinished: Boolean get() = !isActive
}

data class JobState(
    val id: String,
    val kind: JobKind,
    val status: JobStatus,
    val progress: Float? = null,
    val message: String = "",
    val createdAt: Long,
    val queuedAt: Long = createdAt,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val error: String? = null,
    val resultSummary: String? = null
) {
    val isActive: Boolean get() = status.isActive
}

sealed interface JobStartResult {
    data class Started(val jobId: String) : JobStartResult
    data class AlreadyActive(val existing: JobState) : JobStartResult
}
