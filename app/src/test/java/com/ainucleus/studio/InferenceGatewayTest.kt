package com.ainucleus.studio

import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferenceOperation
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.engine.LlmEngine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class InferenceGatewayTest {

    private class FakeEngine : LlmEngine {
        override val backendName: String = "fake-backend"
        override val memoryMB: Long = 42L
        @Volatile override var isLoaded: Boolean = false

        val executed = CopyOnWriteArrayList<String>()
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        @Volatile var blockFirstChat = false
        val clock = AtomicLong(0L)
        @Volatile var onChat: ((String) -> Unit)? = null

        override fun load(modelPath: String, contextLength: Int, threadCount: Int): Boolean {
            executed.add("load:$modelPath")
            isLoaded = true
            return true
        }

        override fun generate(prompt: String, maxTokens: Int, temperature: Float, onToken: (String) -> Unit): String {
            executed.add("generate:$prompt")
            return "gen:$prompt"
        }

        override fun chat(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): String {
            val text = messages.lastOrNull()?.second ?: ""
            if (blockFirstChat && text == "first") {
                started.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            onChat?.invoke(text)
            executed.add("chat:$text")
            return "ok:$text"
        }

        override fun embed(text: String): FloatArray? {
            executed.add("embed:$text")
            return floatArrayOf(1f, 2f)
        }

        override fun countTokens(text: String): Int {
            executed.add("count:$text")
            return text.length
        }

        override fun unload() {
            executed.add("unload")
            isLoaded = false
        }
    }

    @Test
    fun enforcesPriorityThenFifoOrder() = runBlocking {
        val engine = FakeEngine().apply { blockFirstChat = true }
        val gateway = InferenceGateway(engine)
        try {
            // طلبات تُرسل بالترتيب نفسه (UNDISPATCHED) بينما العامل محجوز بالطلب الأول
            val blocker = async(start = CoroutineStart.UNDISPATCHED) {
                gateway.chat(listOf("user" to "first"), priority = InferencePriority.CHAT)
            }
            assertTrue(engine.started.await(5, TimeUnit.SECONDS))

            val low1 = async(start = CoroutineStart.UNDISPATCHED) { gateway.chat(listOf("user" to "low1"), priority = InferencePriority.BACKTEST) }
            val low2 = async(start = CoroutineStart.UNDISPATCHED) { gateway.chat(listOf("user" to "low2"), priority = InferencePriority.BACKTEST) }
            val index = async(start = CoroutineStart.UNDISPATCHED) { gateway.chat(listOf("user" to "index"), priority = InferencePriority.INDEXING) }
            val eval = async(start = CoroutineStart.UNDISPATCHED) { gateway.chat(listOf("user" to "eval"), priority = InferencePriority.EVALUATION) }
            val chat = async(start = CoroutineStart.UNDISPATCHED) { gateway.chat(listOf("user" to "chat"), priority = InferencePriority.CHAT) }

            withTimeout(5_000) {
                while (gateway.queuedCount < 5) delay(5)
            }
            // بينما العامل مشغول: الطلبات الخمسة منتظرة
            assertEquals(5, gateway.queuedCount)
            assertTrue(engine.executed.isEmpty())

            engine.gate.countDown()
            assertEquals("ok:first", blocker.await())
            assertEquals("ok:low1", low1.await())
            assertEquals("ok:low2", low2.await())
            assertEquals("ok:index", index.await())
            assertEquals("ok:eval", eval.await())
            assertEquals("ok:chat", chat.await())

            assertEquals(
                listOf("chat:first", "chat:chat", "chat:eval", "chat:low1", "chat:low2", "chat:index"),
                engine.executed.toList()
            )
        } finally {
            gateway.close()
        }
    }

    @Test
    fun cancellingQueuedRequestRemovesItBeforeExecution() = runBlocking {
        val engine = FakeEngine().apply { blockFirstChat = true }
        val gateway = InferenceGateway(engine)
        try {
            val blocker = async(start = CoroutineStart.UNDISPATCHED) {
                gateway.chat(listOf("user" to "first"), priority = InferencePriority.CHAT)
            }
            assertTrue(engine.started.await(5, TimeUnit.SECONDS))

            val victim = async(start = CoroutineStart.UNDISPATCHED) {
                gateway.chat(listOf("user" to "victim"), priority = InferencePriority.BACKTEST)
            }
            val survivor = async(start = CoroutineStart.UNDISPATCHED) {
                gateway.chat(listOf("user" to "survivor"), priority = InferencePriority.EVALUATION)
            }
            withTimeout(5_000) {
                while (gateway.queuedCount < 2) delay(5)
            }
            victim.cancelAndJoin()
            withTimeout(5_000) {
                while (gateway.queuedCount > 1) delay(5)
            }

            engine.gate.countDown()
            assertEquals("ok:first", blocker.await())
            assertEquals("ok:survivor", survivor.await())
            assertFalse(engine.executed.contains("chat:victim"))
            assertEquals(listOf("chat:first", "chat:survivor"), engine.executed.toList())
            assertEquals(0, gateway.queuedCount)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun metricsSeparateQueueWaitFromExecutionTime() = runBlocking {
        // نجعل الطلب الأول يحجز العامل ثم نتقدم بساعة الاختبار أثناء انتظاره
        val engine = FakeEngine().apply {
            blockFirstChat = true
            onChat = { text ->
                if (text == "second") clock.addAndGet(20)
            }
        }
        val gateway = InferenceGateway(engine, clock = { engine.clock.get() })
        try {
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                gateway.chat(listOf("user" to "first"), priority = InferencePriority.CHAT)
            }
            assertTrue(engine.started.await(5, TimeUnit.SECONDS))

            // عند هذه اللحظة: الأول بدأ عند 0 وما زال ينفّذ. نقدّم الساعة إلى 100 ثم نرسل الثاني.
            engine.clock.set(100)
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                gateway.chat(listOf("user" to "second"), priority = InferencePriority.EVALUATION)
            }
            withTimeout(5_000) {
                while (gateway.queuedCount < 1) delay(5)
            }
            engine.clock.addAndGet(30) // 130: لحظة انتهاء الأول وبدء الثاني
            engine.gate.countDown()

            assertEquals("ok:first", first.await())
            assertEquals("ok:second", second.await())

            val metrics = gateway.metrics.value
            val secondMetric = metrics.first { it.priority == InferencePriority.EVALUATION }
            assertEquals(30L, secondMetric.waitMs)
            assertEquals(20L, secondMetric.runMs)
            assertTrue(secondMetric.success)
            assertEquals(50L, secondMetric.totalMs)
            assertEquals(2, metrics.size)
            val firstMetric = metrics.first { it.priority == InferencePriority.CHAT }
            assertEquals(130L, firstMetric.runMs)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun exposesEngineOperationsAndMetrics() = runBlocking {
        val engine = FakeEngine()
        val gateway = InferenceGateway(engine)
        try {
            assertFalse(gateway.isLoaded)
            assertEquals("fake-backend", gateway.backendName)
            assertEquals(42L, gateway.memoryMB)

            assertTrue(gateway.load("model.gguf", 2048, 4))
            assertTrue(gateway.isLoaded)
            assertEquals("gen:p", gateway.generate("p"))
            assertEquals("ok:q", gateway.chat(listOf("user" to "q")))
            assertEquals(listOf(1f, 2f), gateway.embed("t")!!.toList())
            assertEquals(1, gateway.countTokens("a"))
            gateway.unload()
            assertFalse(gateway.isLoaded)

            val ops = gateway.metrics.value.map { it.operation }.toSet()
            assertEquals(
                setOf(
                    InferenceOperation.LOAD,
                    InferenceOperation.GENERATE,
                    InferenceOperation.CHAT,
                    InferenceOperation.EMBED,
                    InferenceOperation.COUNT_TOKENS,
                    InferenceOperation.UNLOAD
                ),
                ops
            )
            val loadMetric = gateway.metrics.value.first { it.operation == InferenceOperation.LOAD }
            assertEquals(InferencePriority.CONTROL, loadMetric.priority)
            assertTrue(loadMetric.success)
            assertTrue(loadMetric.waitMs >= 0 && loadMetric.runMs >= 0)
        } finally {
            gateway.close()
        }
    }

    @Test
    fun failureIsReportedToCallerAndRecorded() = runBlocking {
        val engine = object : LlmEngine {
            override val backendName: String = "fail"
            override val memoryMB: Long = 0
            override val isLoaded: Boolean = false
            override fun load(modelPath: String, contextLength: Int, threadCount: Int): Boolean = false
            override fun generate(prompt: String, maxTokens: Int, temperature: Float, onToken: (String) -> Unit): String = ""
            override fun chat(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): String {
                throw IllegalStateException("engine-broken")
            }
            override fun embed(text: String): FloatArray? = null
            override fun countTokens(text: String): Int = 0
            override fun unload() {}
        }
        val gateway = InferenceGateway(engine)
        try {
            var thrown: Throwable? = null
            try {
                gateway.chat(listOf("user" to "x"))
            } catch (t: Throwable) {
                thrown = t
            }
            assertTrue(thrown is IllegalStateException)
            assertEquals("engine-broken", thrown?.message)
            val m = gateway.metrics.value.first()
            assertFalse(m.success)
            assertEquals("engine-broken", m.error)
        } finally {
            gateway.close()
        }
    }
}
