package com.ainucleus.studio

import com.ainucleus.studio.data.trading.BacktestConfig
import com.ainucleus.studio.data.trading.BacktestEvent
import com.ainucleus.studio.data.trading.BacktestSimulator
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.data.trading.Trade
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeSignal
import com.ainucleus.studio.data.trading.TradeStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BacktestSimulatorTest {

    private val config = BacktestConfig(
        initialBalance = 10000f,
        riskPerTrade = 0.02f,
        analysisInterval = 1,
        maxCandlesPerTimeframe = 60,
        warmupBars = 2,
        defaultStopLossPct = 0.02f,
        defaultTakeProfitPct = 0.04f,
        minConfidence = 0.5f,
        minBars = 3
    )

    private fun bar(minute: Long, open: Float = 100f, high: Float = 101f, low: Float = 99f, close: Float = 100f) =
        Candle(minute * 60_000L, open, high, low, close)

    private fun flatCandles(count: Int): MutableList<Candle> =
        (0 until count).map { bar(it.toLong()) }.toMutableList()

    private fun signal(
        direction: TradeDirection,
        confidence: Float = 1f,
        sl: Float?,
        tp: Float?
    ) = TradeSignal(direction, confidence, "سبب اختباري", 100f, sl, tp)

    @Test
    fun longTradeHitsTakeProfitAndUpdatesBalanceAndLedger() = runBlocking {
        val candles = flatCandles(8)
        candles[3] = bar(3, open = 100f, high = 104.5f, low = 99.5f, close = 103f)
        val events = ArrayList<Trade>()
        val progress = ArrayList<Pair<Int, Int>>()
        val entryTime = 2 * 60_000L

        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 7L,
            symbol = "XAU/USD",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == entryTime) signal(TradeDirection.LONG, sl = 98f, tp = 104f) else null
            },
            onProgress = { c, t, _ -> progress += c to t },
            onTrade = { events += it }
        )

        assertEquals(1, result.totalTrades)
        assertEquals(1, result.winningTrades)
        assertEquals(0, result.losingTrades)
        assertEquals(1f, result.winRate, 0.0001f)
        assertEquals(400f, result.totalPnl, 0.01f)
        assertEquals(10400f, result.finalBalance, 0.01f)
        assertEquals(0f, result.maxDrawdown, 0.0001f)
        assertTrue(result.profitFactor.isInfinite())

        val trade = result.trades.single()
        assertEquals(entryTime, trade.entryTime)
        assertEquals(100f, trade.entryPrice, 0.001f)
        assertEquals(104f, trade.exitPrice!!, 0.001f)
        assertEquals(3 * 60_000L, trade.exitTime)
        assertEquals("هدف", trade.exitReason)
        assertEquals(100f, trade.size, 0.001f) // (10000*0.02) / |100-98|
        assertEquals(TradeStatus.CLOSED, trade.status)

        // بثّ حي: فتح ثم إغلاق بنفس المعرّف، والنتيجة النهائية مغلقة فقط
        assertEquals(2, events.size)
        assertEquals(TradeStatus.OPEN, events[0].status)
        assertEquals(TradeStatus.CLOSED, events[1].status)
        assertEquals(events[0].id, events[1].id)

        // التقدم: يبدأ من فهرس الإحماء وينتهي عند العدد الكلي
        assertEquals(2 to 8, progress.first())
        assertEquals(8 to 8, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b.first > a.first })
    }

    @Test
    fun shortTradeGapThroughStopFillsAtOpenAndCountsDrawdown() = runBlocking {
        val candles = flatCandles(6)
        // فجوة صعودية فوق وقف الخسارة (102) عند افتتاح الشمعة التالية
        candles[3] = bar(3, open = 103f, high = 104f, low = 102f, close = 103f)
        val entryTime = 2 * 60_000L

        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "BTCUSDT",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == entryTime) signal(TradeDirection.SHORT, sl = 102f, tp = 96f) else null
            }
        )

        assertEquals(1, result.totalTrades)
        assertEquals(0, result.winningTrades)
        assertEquals(1, result.losingTrades)
        assertEquals(0f, result.winRate, 0.0001f)
        assertEquals(-300f, result.totalPnl, 0.01f)
        assertEquals(9700f, result.finalBalance, 0.01f)
        assertEquals(0.03f, result.maxDrawdown, 0.0005f)
        val trade = result.trades.single()
        assertEquals(103f, trade.exitPrice!!, 0.001f)
        assertEquals("وقف خسارة", trade.exitReason)
        assertEquals(100f, trade.size, 0.001f)
    }

    @Test
    fun invalidSignalLevelsFallBackToDefaultPercentages() = runBlocking {
        val candles = flatCandles(6)
        candles[3] = bar(3, open = 100f, high = 104.5f, low = 99.5f, close = 103f)
        val entryTime = 2 * 60_000L

        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "X",
            config = config,
            // LONG مع وقف فوق الدخول وهدف تحته — يجب تجاهلهما واستخدام 2%/4%
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == entryTime) signal(TradeDirection.LONG, sl = 105f, tp = 90f) else null
            }
        )

        assertEquals(1, result.totalTrades)
        assertEquals(400f, result.totalPnl, 0.01f)
        assertEquals(104f, result.trades.single().exitPrice!!, 0.001f)
        assertEquals("هدف", result.trades.single().exitReason)
    }

    @Test
    fun sameBarStopAndTargetAreConservativeStopFirst() = runBlocking {
        val candles = flatCandles(6)
        // الشمعة تلمس الوقف (97 <= 98) والهدف (105 >= 104) معًا
        candles[3] = bar(3, open = 100f, high = 105f, low = 97f, close = 100f)
        val entryTime = 2 * 60_000L

        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "X",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == entryTime) signal(TradeDirection.LONG, sl = 98f, tp = 104f) else null
            }
        )

        val trade = result.trades.single()
        assertEquals("وقف خسارة", trade.exitReason)
        assertEquals(98f, trade.exitPrice!!, 0.001f)
        assertEquals(-200f, result.totalPnl, 0.01f)
        assertEquals(9800f, result.finalBalance, 0.01f)
    }

    @Test
    fun signalProviderNeverSeesFutureCandles() = runBlocking {
        val candles = flatCandles(8)
        // شموع مستقبلية شديدة الارتفاع يجب ألا تظهر في نوافذ التحليل قبل أوانها
        for (i in 5..7) candles[i] = bar(i.toLong(), open = 9999f, high = 10000f, low = 9998f, close = 9999f)
        val seenTimes = ArrayList<Long>()
        val seenCloses = ArrayList<Float>()
        val windowSizes = ArrayList<Int>()

        BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "X",
            config = config,
            signalProvider = { w ->
                val win = w[Timeframe.M5]!!
                seenTimes += win.last().time
                seenCloses += win.last().close
                windowSizes += win.size
                assertTrue("النافذة يجب أن تكون مرتبة زمنيًا", win.zipWithNext().all { (a, b) -> a.time < b.time })
                null
            }
        )

        // تُستدعى عند الشموع 2..6 (آخر شمعة لا يُفتح فيها مركز جديد)
        assertEquals((2..6).map { it * 60_000L }, seenTimes)
        assertEquals(listOf(100f, 100f, 100f, 9999f, 9999f), seenCloses)
        assertTrue(windowSizes.all { it in 3..60 })
    }

    @Test
    fun repeatedRunsAreDeterministic() = runBlocking {
        fun candles(): List<Candle> = flatCandles(10).also {
            it[3] = bar(3, open = 100f, high = 104.5f, low = 99.5f, close = 103f)
            it[7] = bar(7, open = 100f, high = 105f, low = 96f, close = 102f)
        }
        suspend fun runOnce(): com.ainucleus.studio.data.trading.BacktestResult {
            val entryTimes = setOf(2 * 60_000L, 6 * 60_000L)
            return BacktestSimulator().run(
                candlesByTimeframe = mapOf(Timeframe.M5 to candles()),
                modelId = 3L,
                symbol = "X",
                config = config,
                signalProvider = { w ->
                    val t = w[Timeframe.M5]!!.last().time
                    when (t) {
                        2 * 60_000L -> signal(TradeDirection.LONG, sl = 98f, tp = 104f)
                        6 * 60_000L -> signal(TradeDirection.LONG, sl = 97f, tp = 105f)
                        else -> null
                    }
                }
            )
        }
        val a = runOnce()
        val b = runOnce()
        assertEquals(a, b)
        assertTrue(a.totalTrades >= 1)
    }

    @Test
    fun providerFailureIsCountedAndDoesNotAbortRun() = runBlocking {
        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to flatCandles(8)),
            modelId = 1L,
            symbol = "X",
            config = config,
            signalProvider = { throw IllegalStateException("boom") }
        )
        assertEquals(0, result.totalTrades)
        assertEquals(10000f, result.finalBalance, 0.001f)
        // يُستدعى عند الشموع 2..6
        assertEquals(5, result.failedAnalyses)
        assertEquals(6, result.candlesEvaluated)
    }

    @Test
    fun openPositionIsForceClosedAtLastClose() = runBlocking {
        val candles = flatCandles(8)
        candles[7] = bar(7, open = 100f, high = 102f, low = 99f, close = 101f)
        val entryTime = 6 * 60_000L

        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "X",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == entryTime) signal(TradeDirection.LONG, sl = 95f, tp = 110f) else null
            }
        )

        assertEquals(1, result.totalTrades)
        val trade = result.trades.single()
        assertEquals("نهاية الباكتيست", trade.exitReason)
        assertEquals(101f, trade.exitPrice!!, 0.001f)
        assertEquals(7 * 60_000L, trade.exitTime)
        assertEquals(40f, trade.size, 0.001f) // (10000*0.02)/5
        assertEquals(40f, result.totalPnl, 0.01f)
        assertEquals(10040f, result.finalBalance, 0.01f)
    }

    @Test
    fun lowConfidenceSignalIsIgnored() = runBlocking {
        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to flatCandles(8)),
            modelId = 1L,
            symbol = "X",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == 2 * 60_000L)
                    signal(TradeDirection.LONG, confidence = 0.3f, sl = 98f, tp = 104f)
                else null
            }
        )
        assertEquals(0, result.totalTrades)
        assertEquals(10000f, result.finalBalance, 0.001f)
    }

    @Test
    fun emptyOrSingleCandleDataReturnsZeroResult() = runBlocking {
        val sim = BacktestSimulator()
        val empty = sim.run(emptyMap(), 1L, "X", config, { null })
        assertEquals(0, empty.totalTrades)
        assertEquals(10000f, empty.finalBalance, 0.001f)
        val single = sim.run(
            mapOf(Timeframe.M5 to listOf(bar(0))),
            1L, "X", config, { null }
        )
        assertEquals(0, single.totalTrades)
        assertEquals(0, single.candlesEvaluated)
    }

    @Test
    fun cancellationDuringAnalysisPropagates() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            BacktestSimulator().run(
                candlesByTimeframe = mapOf(Timeframe.M5 to flatCandles(8)),
                modelId = 1L,
                symbol = "X",
                config = config,
                signalProvider = {
                    entered.complete(Unit)
                    never.await()
                    null
                }
            )
        }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertFalse(never.isCompleted)
    }

    @Test
    fun emitsOrderedEventsCoveringWarmupCandlesTradesAndCompletion() = runBlocking {
        val candles = flatCandles(8)
        candles[3] = bar(3, open = 100f, high = 104.5f, low = 99.5f, close = 103f)
        val entryTime = 2 * 60_000L
        val events = ArrayList<BacktestEvent>()

        val result = BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 7L,
            symbol = "XAU/USD",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == entryTime) signal(TradeDirection.LONG, sl = 98f, tp = 104f) else null
            },
            onEvent = { events += it }
        )

        // كل شمعة (بما فيها الإحماء) لها حدث CandleStep مرتب
        val candleEvents = events.filterIsInstance<BacktestEvent.CandleStep>()
        assertEquals((0..7).map { it * 60_000L }, candleEvents.map { it.candle.time })
        assertEquals((0..7).toList(), candleEvents.map { it.index })
        assertTrue(candleEvents.all { it.timeframe == Timeframe.M5 && it.total == 8 })

        // أحداث Progress: تبدأ من بداية التقييم (2/8) وتتزايد حتى 8/8
        val progresses = events.filterIsInstance<BacktestEvent.Progress>()
        assertEquals(2 to 8, progresses.first().current to progresses.first().total)
        assertEquals(8, progresses.last().current)
        assertEquals(7, progresses.size)
        assertTrue(progresses.zipWithNext().all { (a, b) -> b.current > a.current })

        // فتح ثم إغلاق بنفس المعرّف
        val opened = events.filterIsInstance<BacktestEvent.TradeOpened>().single()
        val closed = events.filterIsInstance<BacktestEvent.TradeClosed>().single()
        assertEquals(1L, opened.trade.id)
        assertEquals(TradeStatus.OPEN, opened.trade.status)
        assertEquals(opened.trade.id, closed.trade.id)
        assertEquals(TradeStatus.CLOSED, closed.trade.status)
        assertEquals(104f, closed.trade.exitPrice!!, 0.001f)
        assertEquals(400f, closed.trade.pnl, 0.01f)

        // الترتيب: شمعة 3 ← إغلاق الصفقة ← Progress؛ والفتح بعد شمعة 2 وقبل Progress الثالث
        val idxCandle3 = events.indexOf(candleEvents[3])
        val idxClosed = events.indexOf(closed)
        assertTrue(idxCandle3 < idxClosed)
        val openedIdx = events.indexOf(opened)
        assertTrue(events.indexOf(candleEvents[2]) < openedIdx)
        assertTrue(openedIdx < events.indexOf(progresses[1]))

        // آخر حدث Completed يطابق النتيجة النهائية
        val completed = events.last() as BacktestEvent.Completed
        assertEquals(result, completed.result)
    }

    @Test
    fun forcedCloseAtEndEmitsTradeClosedThenCompleted() = runBlocking {
        val candles = flatCandles(8)
        candles[7] = bar(7, open = 100f, high = 102f, low = 99f, close = 101f)
        val events = ArrayList<BacktestEvent>()

        BacktestSimulator().run(
            candlesByTimeframe = mapOf(Timeframe.M5 to candles),
            modelId = 1L,
            symbol = "X",
            config = config,
            signalProvider = { w ->
                if (w[Timeframe.M5]!!.last().time == 6 * 60_000L) signal(TradeDirection.LONG, sl = 95f, tp = 110f) else null
            },
            onEvent = { events += it }
        )

        val closedIdx = events.indexOfFirst { it is BacktestEvent.TradeClosed }
        assertTrue(closedIdx >= 0)
        val closed = events[closedIdx] as BacktestEvent.TradeClosed
        assertEquals("نهاية الباكتيست", closed.trade.exitReason)
        assertTrue(events.last() is BacktestEvent.Completed)
        assertTrue(events.drop(closedIdx + 1).all { it is BacktestEvent.Completed })
    }
}
