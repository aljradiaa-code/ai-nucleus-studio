package com.ainucleus.studio.core.inference

import com.ainucleus.studio.engine.LlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * بوابة الاستدلال الوحيدة أمام المحرك المحلي.
 *
 * المحرك الأصلي (llama.cpp) يعالج طلبًا واحدًا في الوقت نفسه عبر قفل أصلي،
 * لذلك تُسلسل البوابة كل الطلبات في عامل واحد وتنتقي التالي حسب الأولوية
 * (CONTROL > CHAT > EVALUATION > DISTILLATION > BACKTEST > INDEXING)، مع:
 *  - إمكانية إلغاء الطلبات المنتظرة في الطابور فورًا.
 *  - قياس زمن الانتظار منفصلًا عن زمن التنفيذ لكل طلب.
 *  - الإبقاء على كائن المحرك نفسه مدى حياة التطبيق (unload لا يستبدله).
 *
 * ملاحظة: الطلب الذي بدأ تنفيذه فعليًا داخل المحرك لا يمكن قطعه أثناء التوليد
 * لأن الدالة الأصلية متزامنة؛ الإلغاء يظهر عند أول نقطة تحقق بعد انتهاء الطلب.
 */
class InferenceGateway(
    private val engine: LlmEngine,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxMetrics: Int = 100
) {
    private data class PendingRequest(
        val id: Long,
        val operation: InferenceOperation,
        val priority: InferencePriority,
        val sequence: Long,
        val queuedAt: Long,
        val deferred: CompletableDeferred<Any?>,
        val block: suspend () -> Any?
    )

    private val queueLock = Mutex()
    private val pending = mutableListOf<PendingRequest>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val requestSequence = AtomicLong(0)
    private val requestIds = AtomicLong(0)
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val worker: Job = workerScope.launch { workerLoop() }

    @Volatile private var queued = 0
    /** عدد الطلبات المنتظرة حاليًا في الطابور (لا يشمل الطلب الجاري تنفيذه). */
    val queuedCount: Int get() = queued

    private val _metrics = MutableStateFlow<List<InferenceMetric>>(emptyList())
    val metrics: StateFlow<List<InferenceMetric>> = _metrics.asStateFlow()

    val isLoaded: Boolean get() = engine.isLoaded
    val backendName: String get() = engine.backendName
    val memoryMB: Long get() = engine.memoryMB

    suspend fun load(modelPath: String, contextLength: Int, threadCount: Int): Boolean =
        submit(InferenceOperation.LOAD, InferencePriority.CONTROL) {
            engine.load(modelPath, contextLength, threadCount)
        }

    suspend fun unload(): Unit = submit(InferenceOperation.UNLOAD, InferencePriority.CONTROL) {
        engine.unload()
    }

    suspend fun generate(
        prompt: String,
        maxTokens: Int = 256,
        temperature: Float = 0.7f,
        onToken: (String) -> Unit = {},
        priority: InferencePriority = InferencePriority.CHAT
    ): String = submit(InferenceOperation.GENERATE, priority) {
        engine.generate(prompt, maxTokens, temperature, onToken)
    }

    suspend fun chat(
        messages: List<Pair<String, String>>,
        maxTokens: Int = 256,
        temperature: Float = 0.7f,
        priority: InferencePriority = InferencePriority.CHAT,
        onToken: ((String) -> Unit)? = null
    ): String = submit(InferenceOperation.CHAT, priority) {
        if (onToken != null) engine.chatStream(messages, maxTokens, temperature, onToken)
        else engine.chat(messages, maxTokens, temperature)
    }

    /** يطلب من المحرك إيقاف التوليد الجاري (تعاوني). */
    fun requestStop() {
        try { engine.requestStop() } catch (_: Throwable) {}
    }

    suspend fun embed(
        text: String,
        priority: InferencePriority = InferencePriority.EVALUATION
    ): FloatArray? = submit(InferenceOperation.EMBED, priority) {
        engine.embed(text)
    }

    suspend fun countTokens(
        text: String,
        priority: InferencePriority = InferencePriority.EVALUATION
    ): Int = submit(InferenceOperation.COUNT_TOKENS, priority) {
        engine.countTokens(text)
    }

    /** يوقف عامل الخدمة الخلفي؛ يُستخدم عند إنهاء الاختبارات فقط. */
    fun close() {
        worker.cancel()
        wake.close()
        workerScope.cancel()
    }

    private suspend fun <T> submit(
        operation: InferenceOperation,
        priority: InferencePriority,
        block: suspend () -> T
    ): T {
        val queuedAt = clock()
        val deferred = CompletableDeferred<Any?>()
        val request = PendingRequest(
            id = requestIds.incrementAndGet(),
            operation = operation,
            priority = priority,
            sequence = requestSequence.incrementAndGet(),
            queuedAt = queuedAt,
            deferred = deferred,
            block = { block() }
        )
        queueLock.withLock {
            pending.add(request)
            queued = pending.size
        }
        wake.trySend(Unit)

        try {
            @Suppress("UNCHECKED_CAST")
            return deferred.await() as T
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                queueLock.withLock {
                    if (pending.remove(request)) queued = pending.size
                }
            }
            throw ce
        }
    }

    private suspend fun workerLoop() {
        for (signal in wake) {
            while (true) {
                val next = queueLock.withLock {
                    val index = selectNextIndexLocked()
                    if (index < 0) null else pending.removeAt(index).also { queued = pending.size }
                } ?: break
                process(next)
            }
        }
    }

    private fun selectNextIndexLocked(): Int {
        if (pending.isEmpty()) return -1
        var best = 0
        for (i in 1 until pending.size) {
            val candidate = pending[i]
            val current = pending[best]
            val higherPriority = candidate.priority.rank < current.priority.rank
            val samePriorityEarlier = candidate.priority.rank == current.priority.rank && candidate.sequence < current.sequence
            if (higherPriority || samePriorityEarlier) best = i
        }
        return best
    }

    private suspend fun process(request: PendingRequest) {
        if (request.deferred.isCancelled) return
        val startedAt = clock()
        try {
            val result = request.block()
            val finishedAt = clock()
            recordMetric(
                InferenceMetric(
                    requestId = request.id,
                    operation = request.operation,
                    priority = request.priority,
                    queuedAt = request.queuedAt,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    waitMs = (startedAt - request.queuedAt).coerceAtLeast(0L),
                    runMs = (finishedAt - startedAt).coerceAtLeast(0L),
                    success = true
                )
            )
            request.deferred.complete(result)
        } catch (ce: CancellationException) {
            val finishedAt = clock()
            recordMetric(
                InferenceMetric(
                    requestId = request.id,
                    operation = request.operation,
                    priority = request.priority,
                    queuedAt = request.queuedAt,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    waitMs = (startedAt - request.queuedAt).coerceAtLeast(0L),
                    runMs = (finishedAt - startedAt).coerceAtLeast(0L),
                    success = false,
                    error = "cancelled"
                )
            )
            request.deferred.completeExceptionally(ce)
        } catch (t: Throwable) {
            val finishedAt = clock()
            val error = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            recordMetric(
                InferenceMetric(
                    requestId = request.id,
                    operation = request.operation,
                    priority = request.priority,
                    queuedAt = request.queuedAt,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    waitMs = (startedAt - request.queuedAt).coerceAtLeast(0L),
                    runMs = (finishedAt - startedAt).coerceAtLeast(0L),
                    success = false,
                    error = error
                )
            )
            request.deferred.completeExceptionally(t)
        }
    }

    private fun recordMetric(metric: InferenceMetric) {
        _metrics.update { current -> (listOf(metric) + current).take(maxMetrics) }
    }
}
