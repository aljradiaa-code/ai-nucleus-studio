package com.ainucleus.studio

import com.ainucleus.studio.data.trading.BacktestConfig
import com.ainucleus.studio.data.trading.BacktestMode
import com.ainucleus.studio.data.trading.BacktestSimulator
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.TechnicalSignalEngine
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.data.trading.TradeDirection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class TechnicalSignalEngineTest {

    private val engine = TechnicalSignalEngine()

    /** سلسلة صاعدة متذبذبة: 3 صعود ثم تصحيح خفيف — تُبقي RSI دون التشبع الشرائي. */
    private fun oscillatingSeries(count: Int, start: Float, upTrend: Boolean): List<Candle> {
        val out = ArrayList<Candle>()
        var price = start
        val step = 300_000L
        for (i in 0 until count) {
            val delta = if (upTrend) {
                if (i % 4 == 3) -0.6f else 1.0f
            } else {
                if (i % 4 == 3) 0.6f else -1.0f
            }
            val open = price
            val close = price + delta
            val high = max(open, close) + 0.3f
            val low = min(open, close) - 0.3f
            out.add(Candle(i * step, open, high, low, close))
            price = close
        }
        return out
    }

    private fun flatSeries(count: Int): List<Candle> =
        (0 until count).map { Candle(it * 300_000L, 100f, 100.5f, 99.5f, 100f) }

    @Test
    fun uptrendBreakoutProducesValidLongSignal() {
        val signal = engine.analyze(mapOf(Timeframe.M5 to oscillatingSeries(40, 100f, true)), "XAU/USD")
        assertNotNull(signal)
        signal!!
        assertEquals(TradeDirection.LONG, signal.direction)
        assertTrue(signal.confidence >= 0.55f)
        assertTrue(signal.stopLoss!! < signal.entryPrice)
        assertTrue(signal.takeProfit!! > signal.entryPrice)
        assertTrue(signal.toolsUsed.contains("technical"))
        assertTrue(signal.reasoning.contains("إشارة فنية"))
    }

    @Test
    fun downtrendBreakdownProducesValidShortSignal() {
        val signal = engine.analyze(mapOf(Timeframe.M5 to oscillatingSeries(40, 200f, false)), "BTCUSDT")
        assertNotNull(signal)
        signal!!
        assertEquals(TradeDirection.SHORT, signal.direction)
        assertTrue(signal.stopLoss!! > signal.entryPrice)
        assertTrue(signal.takeProfit!! < signal.entryPrice)
        assertTrue(signal.takeProfit!! > 0f)
    }

    @Test
    fun flatOrInsufficientDataReturnsNoSignal() {
        assertNull(engine.analyze(emptyMap()))
        assertNull(engine.analyze(mapOf(Timeframe.M5 to flatSeries(40))))
        assertNull(engine.analyze(mapOf(Timeframe.M5 to oscillatingSeries(10, 100f, true))))
    }

    @Test
    fun higherTimeframeConfluenceRaisesConfidenceWithoutChangingDirection() {
        val m5 = oscillatingSeries(40, 100f, true)
        val alone = engine.analyze(mapOf(Timeframe.M5 to m5))
        val withHtf = engine.analyze(
            mapOf(
                Timeframe.M5 to m5,
                Timeframe.M15 to oscillatingSeries(30, 100f, true)
            )
        )
        assertNotNull(alone); assertNotNull(withHtf)
        assertEquals(TradeDirection.LONG, alone!!.direction)
        assertEquals(TradeDirection.LONG, withHtf!!.direction)
        assertTrue(withHtf.confidence > alone.confidence)
    }

    @Test
    fun technicalBacktestRunsWithoutLlmAndRecordsLocalLessons() = runBlocking {
        val candles = oscillatingSeries(50, 100f, true)
        val config = BacktestConfig(
            mode = BacktestMode.TECHNICAL,
            analysisInterval = 1,
            maxCandlesPerTimeframe = 100,
            warmupBars = 25,
            minBars = 25,
            eventCooldown = 2,
            defaultStopLossPct = 0.02f,
            defaultTakeProfitPct = 0.04f,
            minConfidence = 0.55f
        )
        var calls = 0
        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "XAU/USD",
            config = config,
            signalProvider = { w ->
                calls++
                engine.analyze(w, "XAU/USD")
            },
            lessonProvider = { trade -> TechnicalSignalEngine.technicalLesson(trade) }
        )
        assertEquals(BacktestMode.TECHNICAL, result.mode)
        assertTrue(result.totalTrades >= 1)
        assertEquals(calls, result.signalCalls)
        assertTrue(result.lessons.isNotEmpty())
        assertTrue(result.lessons.all { it.startsWith("درس تقني") })
    }

    @Test
    fun signalAndLessonCapsAreEnforced() = runBlocking {
        val candles = (0 until 12).map { Candle(it * 60_000L, 100f, 100.5f, 99.5f, 100f) }
        var signalCalls = 0
        var lessonCalls = 0
        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "X",
            config = BacktestConfig(
                analysisInterval = 1,
                maxCandlesPerTimeframe = 60,
                warmupBars = 2,
                minBars = 3,
                maxSignalCalls = 2,
                maxLessonCalls = 1
            ),
            signalProvider = {
                signalCalls++
                // صفقة واحدة فقط عند أول استدعاء (تشغل المركز حتى نهاية البيانات ثم تُغلق إجبارياً)
                if (signalCalls == 1) {
                    com.ainucleus.studio.data.trading.TradeSignal(
                        TradeDirection.LONG, 1f, "اختبار", 100f, 98f, 100.5f
                    )
                } else null
            },
            lessonProvider = {
                lessonCalls++
                "درس"
            }
        )
        assertEquals(2, result.signalCalls)
        assertEquals(2, signalCalls)
        assertEquals(1, result.lessonCalls)
        assertEquals(1, lessonCalls)
        assertEquals(1, result.totalTrades)
    }
}
