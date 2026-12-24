package com.ainucleus.studio

import com.ainucleus.studio.data.trading.BacktestEvent
import com.ainucleus.studio.data.trading.BacktestFrame
import com.ainucleus.studio.data.trading.BacktestFrameReducer
import com.ainucleus.studio.data.trading.BacktestReplayController
import com.ainucleus.studio.data.trading.BacktestResult
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.Portfolio
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.data.trading.Trade
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BacktestReplayControllerTest {

    private fun candle(minute: Long, close: Float = 100f): Candle {
        val hi = maxOf(100f, close) + 1f
        val lo = minOf(100f, close) - 1f
        return Candle(minute * 60_000L, 100f, hi, lo, close)
    }

    private fun trade(
        id: Long,
        entryMin: Long,
        exitMin: Long? = null,
        pnl: Float = 0f,
        direction: TradeDirection = TradeDirection.LONG
    ) = Trade(
        id = id,
        modelId = 1L,
        symbol = "X",
        timeframe = "M5",
        entryTime = entryMin * 60_000L,
        entryPrice = if (direction == TradeDirection.LONG) 100f else 105f,
        direction = direction,
        size = 10f,
        exitPrice = if (exitMin != null) 104f else null,
        exitTime = exitMin?.times(60_000L),
        exitReason = if (exitMin != null) "هدف" else null,
        pnl = pnl,
        balanceAfter = 10000f + pnl,
        status = if (exitMin != null) TradeStatus.CLOSED else TradeStatus.OPEN
    )

    private fun sampleResult(trades: List<Trade> = listOf(trade(1, 1, 2, 40f))) = BacktestResult(
        totalTrades = trades.size,
        winningTrades = trades.count { it.pnl > 0f },
        losingTrades = trades.count { it.pnl < 0f },
        totalPnl = trades.sumOf { it.pnl.toDouble() }.toFloat(),
        maxDrawdown = 0.01f,
        winRate = if (trades.isEmpty()) 0f else trades.count { it.pnl > 0f }.toFloat() / trades.size,
        profitFactor = 2f,
        sharpeRatio = 0.5f,
        finalBalance = 10000f + trades.sumOf { it.pnl.toDouble() }.toFloat(),
        trades = trades,
        candlesEvaluated = 3
    )

    private fun sampleEvents(): List<BacktestEvent> {
        val opened = trade(1, 1)
        val closed = trade(1, 1, 2, 40f)
        val result = sampleResult(listOf(closed))
        return listOf(
            BacktestEvent.CandleStep(Timeframe.M5, candle(0), 0, 3),
            BacktestEvent.Progress(1, 3, Portfolio(balance = 10000f, equity = 10000f)),
            BacktestEvent.CandleStep(Timeframe.M5, candle(1), 1, 3),
            BacktestEvent.TradeOpened(opened),
            BacktestEvent.Progress(2, 3, Portfolio(balance = 10000f, equity = 10000f, openTrade = opened)),
            BacktestEvent.CandleStep(Timeframe.M5, candle(2, 104f), 2, 3),
            BacktestEvent.TradeClosed(closed),
            BacktestEvent.Progress(3, 3, Portfolio(balance = 10040f, equity = 10040f, totalTrades = 1, winningTrades = 1, totalPnl = 40f)),
            BacktestEvent.Completed(result)
        )
    }

    @Test
    fun reducerBuildsCandlesTradesAndFinalPortfolio() {
        var f = BacktestFrame(runId = 5)

        f = BacktestFrameReducer.apply(f, BacktestEvent.CandleStep(Timeframe.M5, candle(0), 0, 3))
        f = BacktestFrameReducer.apply(f, BacktestEvent.CandleStep(Timeframe.M5, candle(1), 1, 3))
        // تحديث نفس الشمعة (نفس الوقت) يستبدل الأخيرة بدل التكرار
        f = BacktestFrameReducer.apply(f, BacktestEvent.CandleStep(Timeframe.M5, candle(1, 101f), 1, 3))
        assertEquals(listOf(0L, 60_000L), f.candles.map { it.time })
        assertEquals(101f, f.candles.last().close, 0.001f)
        assertEquals(Timeframe.M5, f.timeframe)

        // فتح ثم إغلاق بنفس المعرّف: سجل واحد محدَّث وليس صفين
        f = BacktestFrameReducer.apply(f, BacktestEvent.TradeOpened(trade(1, 1)))
        assertEquals(1, f.trades.size)
        assertEquals(TradeStatus.OPEN, f.trades.single().status)
        f = BacktestFrameReducer.apply(f, BacktestEvent.TradeClosed(trade(1, 1, 2, 40f)))
        assertEquals(1, f.trades.size)
        assertEquals(TradeStatus.CLOSED, f.trades.single().status)
        assertEquals(40f, f.trades.single().pnl, 0.001f)

        val port = Portfolio(
            balance = 10040f, equity = 10040f, totalTrades = 1, winningTrades = 1,
            totalPnl = 40f, winRate = 1f, profitFactor = Float.POSITIVE_INFINITY
        )
        f = BacktestFrameReducer.apply(f, BacktestEvent.Progress(3, 3, port))
        assertEquals(1f, f.progress, 0.0001f)
        assertEquals(10040f, f.portfolio.balance, 0.01f)
        assertEquals(5L, f.runId)

        val result = sampleResult()
        f = BacktestFrameReducer.apply(f, BacktestEvent.Completed(result))
        assertTrue(f.finished)
        assertEquals(result, f.result)
        assertEquals(10040f, f.portfolio.balance, 0.01f)
        assertEquals(1, f.portfolio.totalTrades)
        assertNull(f.portfolio.openTrade)
        assertEquals(3, f.current)
        assertEquals(3, f.total)
    }

    @Test
    fun liveRecordingAppliesEventsImmediately() = runTest {
        val ctrl = BacktestReplayController(scope = this)
        ctrl.reset()
        val runId = ctrl.state.value.runId
        assertTrue(runId > 0L)
        assertTrue(ctrl.state.value.candles.isEmpty())
        assertFalse(ctrl.state.value.canReplay)

        val events = sampleEvents()
        events.forEach { ctrl.record(it) }

        val live = ctrl.state.value
        assertFalse(live.replaying)
        assertEquals(events.size, live.eventCount)
        assertEquals(events.size, live.eventIndex)
        assertEquals(runId, live.runId)
        assertEquals(3, live.candles.size)
        assertEquals(104f, live.candles.last().close, 0.001f)
        assertEquals(1, live.trades.size)
        assertEquals(TradeStatus.CLOSED, live.trades.single().status)
        assertEquals(40f, live.trades.single().pnl, 0.001f)
        assertEquals(10040f, live.portfolio.balance, 0.01f)
        assertTrue(live.finished)
        assertEquals(events, ctrl.recordedEvents())
    }

    @Test
    fun replayWithControlledDelayReproducesEveryStepAndSpeedAffectsDelay() = runTest {
        val delays = ArrayList<Long>()
        val ctrl = BacktestReplayController(
            scope = this,
            stepDelayMs = 80L,
            delayFn = { delays += it }
        )
        ctrl.reset()
        val runId = ctrl.state.value.runId
        val events = sampleEvents()
        events.forEach { ctrl.record(it) }

        assertTrue(ctrl.startReplay(4f))
        // بداية الإعادة: إطار فارغ في وضع إعادة التشغيل بنفس runId
        val start = ctrl.state.value
        assertTrue(start.replaying)
        assertTrue(start.candles.isEmpty())
        assertTrue(start.trades.isEmpty())
        assertEquals(0, start.eventIndex)
        assertEquals(events.size, start.eventCount)
        assertEquals(runId, start.runId)

        advanceUntilIdle()

        assertEquals(events.size, delays.size)
        assertTrue("كل خطوة بسرعة 4× تأخذ 20ms", delays.all { it == 20L })

        val end = ctrl.state.value
        assertFalse(end.replaying)
        assertTrue(end.finished)
        assertEquals(events.size, end.eventIndex)
        assertEquals(3, end.candles.size)
        assertEquals(1, end.trades.size)
        assertEquals(TradeStatus.CLOSED, end.trades.single().status)
        assertEquals(10040f, end.portfolio.balance, 0.01f)
        assertEquals(4f, end.speed, 0.001f)
        assertTrue(end.result != null)
    }

    @Test
    fun liveEventsArrivingDuringReplayAreIgnored() = runTest {
        val ctrl = BacktestReplayController(scope = this, stepDelayMs = 10L, delayFn = { })
        ctrl.reset()
        val events = sampleEvents()
        events.forEach { ctrl.record(it) }
        assertTrue(ctrl.startReplay(1f))
        assertFalse(ctrl.isLive)
        // أثناء الإعادة (حتى لو لم تكتمل بعد) تُرفض الأحداث الجديدة
        ctrl.record(BacktestEvent.CandleStep(Timeframe.M5, candle(99), 99, 100))
        assertEquals(events.size, ctrl.recordedEvents().size)
        advanceUntilIdle()
        assertEquals(events.size, ctrl.state.value.eventCount)
        assertTrue(ctrl.isLive)
    }

    @Test
    fun pauseStopsAtCursorResumeContinuesFromThere() = runTest {
        val ctrl = BacktestReplayController(scope = this, stepDelayMs = 100L)
        ctrl.reset()
        val events = sampleEvents()
        events.forEach { ctrl.record(it) }

        assertTrue(ctrl.startReplay(1f))
        runCurrent()
        assertEquals(0, ctrl.state.value.eventIndex)

        // بعد 100ms: يُطبَّق الحدث الأول فقط
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, ctrl.state.value.eventIndex)
        assertEquals(1, ctrl.state.value.candles.size)
        assertTrue(ctrl.state.value.replaying)

        // إيقاف مؤقت عند الحدث 2
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, ctrl.state.value.eventIndex)
        ctrl.pause()
        assertFalse(ctrl.state.value.replaying)
        assertTrue(ctrl.state.value.pausedMidReplay)

        // لا تقدم أثناء الإيقاف
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, ctrl.state.value.eventIndex)

        // استئناف بسرعة 4×: كل خطوة 25ms
        assertTrue(ctrl.resume(4f))
        assertTrue(ctrl.state.value.replaying)
        advanceTimeBy(26)
        runCurrent()
        assertEquals(3, ctrl.state.value.eventIndex)
        assertEquals(2, ctrl.state.value.candles.size)

        advanceUntilIdle()
        val end = ctrl.state.value
        assertFalse(end.replaying)
        assertTrue(end.finished)
        assertEquals(events.size, end.eventIndex)
        assertEquals(3, end.candles.size)
        assertEquals(1, end.trades.size)
        assertEquals(10040f, end.portfolio.balance, 0.01f)
    }

    @Test
    fun seekToEndJumpsToFinalFrameAndResetClearsEverything() = runTest {
        val ctrl = BacktestReplayController(scope = this, stepDelayMs = 1_000L)
        ctrl.reset()
        val runId = ctrl.state.value.runId
        val events = sampleEvents()
        events.forEach { ctrl.record(it) }

        assertTrue(ctrl.startReplay(1f))
        runCurrent()
        assertEquals(0, ctrl.state.value.eventIndex)

        ctrl.seekToEnd()
        val f = ctrl.state.value
        assertFalse(f.replaying)
        assertTrue(f.finished)
        assertEquals(events.size, f.eventIndex)
        assertEquals(3, f.candles.size)
        assertEquals(1, f.trades.size)
        assertEquals(10040f, f.portfolio.balance, 0.01f)
        assertEquals(runId, f.runId)

        // إعادة الضبط: سجل فارغ، إطار فارغ، runId جديد
        ctrl.reset()
        val fresh = ctrl.state.value
        assertTrue(fresh.candles.isEmpty())
        assertTrue(fresh.trades.isEmpty())
        assertFalse(fresh.finished)
        assertTrue(fresh.runId > runId)
        assertTrue(ctrl.recordedEvents().isEmpty())
        assertFalse(ctrl.startReplay())
        assertFalse(ctrl.resume())
    }

    @Test
    fun speedNormalizationAndSpeedChangeDuringReplay() = runTest {
        assertEquals(1f, BacktestReplayController.normalizeSpeed(0f), 0.0001f)
        assertEquals(1f, BacktestReplayController.normalizeSpeed(-5f), 0.0001f)
        assertEquals(1f, BacktestReplayController.normalizeSpeed(Float.NaN), 0.0001f)
        assertEquals(0.25f, BacktestReplayController.normalizeSpeed(0.1f), 0.0001f)
        assertEquals(32f, BacktestReplayController.normalizeSpeed(999f), 0.0001f)
        assertEquals(listOf(1f, 4f, 16f), BacktestReplayController.SPEEDS)

        val delays = ArrayList<Long>()
        val ctrl = BacktestReplayController(scope = this, stepDelayMs = 80L, delayFn = { delays += it })
        ctrl.reset()
        sampleEvents().forEach { ctrl.record(it) }

        assertTrue(ctrl.startReplay(1f))
        assertEquals(1f, ctrl.state.value.speed, 0.001f)
        // أي تحديث سرعة أثناء الإعادة يُسجَّل في الحالة (الاختبار الفعلي للتأخير في الاختبار أعلاه)
        val changed = ctrl.setSpeed(16f)
        assertEquals(16f, changed, 0.001f)
        assertEquals(16f, ctrl.state.value.speed, 0.001f)
        advanceUntilIdle()
        assertTrue(ctrl.state.value.finished)
        assertEquals(16f, ctrl.state.value.speed, 0.001f)
    }
}
