package com.ainucleus.studio.core.jobs

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * مدير مهام مركزي:
 *  - يمنع تكرار المهمة النشطة من النوع نفسه (single active per kind).
 *  - يمنع تعارض المهام داخل المجموعة نفسها (مثلًا تقييمان معًا).
 *  - يدير الإلغاء التعاوني عبر Coroutine Job.
 *  - ينشر الحالة والتقدم والرسائل والنتائج عبر [jobs] (StateFlow).
 *  - يحتفظ بآخر [maxHistory] مهمة منتهية لسجل التشخيص.
 */
class JobManager(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxHistory: Int = 50
) {
    private val lock = Any()
    private val sequence = AtomicLong(0)
    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val _jobs = MutableStateFlow<Map<String, JobState>>(emptyMap())
    val jobs: StateFlow<Map<String, JobState>> = _jobs.asStateFlow()

    /** سياق يُمرَّر إلى جسم المهمة لتحديث التقدم والرسالة والتحقق من الإلغاء. */
    inner class JobContext internal constructor(val id: String) {
        val kind: JobKind get() = _jobs.value[id]?.kind ?: error("Unknown job $id")

        fun update(progress: Float? = null, message: String? = null) {
            updateState(id) { state ->
                if (!state.isActive) state
                else state.copy(
                    progress = progress?.coerceIn(0f, 1f) ?: state.progress,
                    message = message ?: state.message
                )
            }
        }

        suspend fun ensureActive() {
            currentCoroutineContext().ensureActive()
        }
    }

    fun activeJob(kind: JobKind): JobState? = _jobs.value.values.firstOrNull { it.kind == kind && it.isActive }

    fun activeJobInGroup(group: String): JobState? = _jobs.value.values.firstOrNull { it.kind.group == group && it.isActive }

    fun job(jobId: String): JobState? = _jobs.value[jobId]

    /** ينتظر انتهاء المهمة المحددة ويعيد حالتها النهائية (للاختبارات والاستدعاءات البرمجية). */
    suspend fun awaitJob(jobId: String): JobState =
        jobs.map { it[jobId] }.filterNotNull().first { it.status.isFinished }

    /**
     * يبدأ مهمة جديدة. إذا كانت هناك مهمة نشطة من النوع نفسه أو داخل مجموعته
     * يعيد [JobStartResult.AlreadyActive] دون تشغيل نسخة ثانية.
     */
    fun start(
        kind: JobKind,
        initialMessage: String = "",
        block: suspend JobContext.() -> String?
    ): JobStartResult {
        return synchronized(lock) {
            val conflict = _jobs.value.values.firstOrNull {
                it.isActive && (it.kind == kind || (kind.group != null && it.kind.group == kind.group))
            }
            if (conflict != null) {
                return@synchronized JobStartResult.AlreadyActive(conflict)
            }

            val id = "job-${sequence.incrementAndGet()}"
            val now = clock()
            val initial = JobState(
                id = id,
                kind = kind,
                status = JobStatus.QUEUED,
                message = initialMessage,
                createdAt = now,
                queuedAt = now
            )
            _jobs.update { current ->
                val merged = current + (id to initial)
                if (merged.values.count { it.isActive } <= maxHistory) merged else trim(merged)
            }

            // ننشئ المهمة ونضعها في السجل ثم نبدأها داخل القفل نفسه حتى لا يمكن
            // أن يسبق إلغاءٌ فوري بدءَها فتعلق في حالة CANCELLING بلا تنفيذ.
            val coroutine = scope.launch(start = CoroutineStart.LAZY) { runJob(id, block) }
            // شبكة أمان: إذا أُلغي الكوروتين قبل أن يبدأ جسمه فعلياً، نُغلق الحالة
            // بدل أن تبقى CANCELLING إلى الأبد.
            coroutine.invokeOnCompletion {
                updateState(id) { state ->
                    if (!state.isActive) state
                    else state.copy(
                        status = JobStatus.CANCELLED,
                        finishedAt = clock(),
                        message = "أُلغيت المهمة",
                        error = null
                    )
                }
                runningJobs.remove(id)
            }
            runningJobs[id] = coroutine
            coroutine.start()
            JobStartResult.Started(id)
        }
    }

    /** يطلب إلغاء مهمة نشطة. الإلغاء تعاوني: المهمة الجارية تنتهي عند أول نقطة تحقق. */
    fun cancel(jobId: String): Boolean {
        var coroutine: Job? = null
        synchronized(lock) {
            val existing = _jobs.value[jobId] ?: return false
            if (!existing.isActive || existing.status == JobStatus.CANCELLING) return false
            updateState(jobId) { state ->
                if (!state.isActive || state.status == JobStatus.CANCELLING) state
                else state.copy(status = JobStatus.CANCELLING, message = "جارٍ إلغاء المهمة…")
            }
            // قد تكون المهمة انتهت بين الفحص والتحديث؛ لا نلمس حالة منتهية أبدًا.
            if (_jobs.value[jobId]?.status != JobStatus.CANCELLING) return false
            coroutine = runningJobs[jobId]
        }
        coroutine?.cancel(CancellationException("أُلغيت المهمة $jobId بطلب من المستخدم"))
        return true
    }

    fun cancelActive(kind: JobKind): Boolean {
        val active = activeJob(kind) ?: return false
        return cancel(active.id)
    }

    fun cancelAll() {
        _jobs.value.values.filter { it.isActive }.forEach { cancel(it.id) }
    }

    private suspend fun runJob(id: String, block: suspend JobContext.() -> String?) {
        val startedAt = clock()
        updateState(id) { it.copy(status = JobStatus.RUNNING, startedAt = startedAt) }
        val context = JobContext(id)
        try {
            val summary = context.block()
            updateState(id) { state ->
                if (state.status == JobStatus.CANCELLING) {
                    state.copy(
                        status = JobStatus.CANCELLED,
                        finishedAt = clock(),
                        message = "أُلغيت المهمة",
                        error = null
                    )
                } else {
                    state.copy(
                        status = JobStatus.COMPLETED,
                        progress = 1f,
                        finishedAt = clock(),
                        resultSummary = summary,
                        message = summary?.takeIf { it.isNotBlank() } ?: state.message
                    )
                }
            }
        } catch (ce: CancellationException) {
            updateState(id) { state ->
                if (!state.isActive) state
                else state.copy(
                    status = JobStatus.CANCELLED,
                    finishedAt = clock(),
                    message = "أُلغيت المهمة",
                    error = null
                )
            }
            throw ce
        } catch (t: Throwable) {
            val err = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            updateState(id) {
                it.copy(
                    status = JobStatus.FAILED,
                    finishedAt = clock(),
                    error = err,
                    message = "فشلت المهمة: $err"
                )
            }
        } finally {
            runningJobs.remove(id)
        }
    }

    private fun updateState(id: String, transform: (JobState) -> JobState) {
        _jobs.update { current ->
            val existing = current[id] ?: return@update current
            val updated = transform(existing)
            val merged = current + (id to updated)
            if (updated.status.isFinished) trim(merged) else merged
        }
    }

    private fun trim(map: Map<String, JobState>): Map<String, JobState> {
        val active = map.values.filter { it.isActive }
        val finished = map.values.filter { it.status.isFinished }
            .sortedByDescending { it.finishedAt ?: it.createdAt }
            .take(maxHistory)
        return (active + finished).associateBy { it.id }
    }
}
