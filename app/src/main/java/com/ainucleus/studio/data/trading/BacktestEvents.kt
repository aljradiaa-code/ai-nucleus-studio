package com.ainucleus.studio.data.trading

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * أحداث الباكتيست المرتبة زمنيًا — تُنتَج من [BacktestSimulator] أثناء التشغيل المباشر
 * وتُخزَّن في [BacktestReplayController] لإعادة التشغيل لاحقًا بنفس الترتيب.
 * الشارت ودفتر الصفقات يُشتقّان من هذه الأحداث فقط (فصل الحساب عن العرض).
 */
sealed interface BacktestEvent {
    /** شمعة جديدة دخلت نطاق العرض (تشمل شموع الإحماء قبل بدء التقييم) */
    data class CandleStep(val timeframe: Timeframe, val candle: Candle, val index: Int, val total: Int) : BacktestEvent
    /** فتح صفقة جديدة في دفتر الصفقات */
    data class TradeOpened(val trade: Trade) : BacktestEvent
    /** تحديث صفقة إلى مغلقة في دفتر الصفقات (بنفس المعرّف) */
    data class TradeClosed(val trade: Trade) : BacktestEvent
    /** تقدّم التقييم + حالة المحفظة اللحظية */
    data class Progress(val current: Int, val total: Int, val portfolio: Portfolio) : BacktestEvent
    /** اكتملت المحاكاة بالنتيجة النهائية */
    data class Completed(val result: BacktestResult) : BacktestEvent
}

/**
 * حالة العرض الإطارية للباكتيست (مشتقة من الأحداث):
 *  - [candles] للشارت فقط، و[trades] هو دفتر الصفقات (مصدر الحقيقة).
 *  - [runId] يتغير مع كل تصفير ليُجبر الشارت على إعادة الضبط الكاملة.
 */
data class BacktestFrame(
    val runId: Long = 0L,
    val timeframe: Timeframe? = null,
    val candles: List<Candle> = emptyList(),
    val trades: List<Trade> = emptyList(),
    val portfolio: Portfolio = Portfolio.empty(),
    val current: Int = 0,
    val total: Int = 0,
    val finished: Boolean = false,
    val result: BacktestResult? = null,
    val replaying: Boolean = false,
    val speed: Float = 1f,
    val eventIndex: Int = 0,
    val eventCount: Int = 0
) {
    val progress: Float get() = if (total > 0) (current.toFloat() / total).coerceIn(0f, 1f) else 0f

    /** هل هناك سجل أحداث كافٍ لإعادة التشغيل؟ */
    val canReplay: Boolean get() = eventCount > 0

    /** هل الإطار متوقف مؤقتًا في منتصف إعادة التشغيل؟ */
    val pausedMidReplay: Boolean
        get() = !replaying && eventCount > 0 && eventIndex in 1 until eventCount && !finished
}

/** تقليص أحداث الباكتيست إلى [BacktestFrame] — دالة نقية قابلة للاختبار. */
object BacktestFrameReducer {
    fun apply(frame: BacktestFrame, event: BacktestEvent): BacktestFrame = when (event) {
        is BacktestEvent.CandleStep -> frame.copy(
            timeframe = event.timeframe,
            candles = upsertCandle(frame.candles, event.candle)
        )
        is BacktestEvent.TradeOpened -> frame.copy(trades = upsertTrade(frame.trades, event.trade))
        is BacktestEvent.TradeClosed -> frame.copy(trades = upsertTrade(frame.trades, event.trade))
        is BacktestEvent.Progress -> frame.copy(
            current = event.current,
            total = event.total,
            portfolio = event.portfolio
        )
        is BacktestEvent.Completed -> {
            val r = event.result
            frame.copy(
                finished = true,
                result = r,
                trades = if (frame.trades.isEmpty()) r.trades else frame.trades,
                portfolio = Portfolio(
                    balance = r.finalBalance,
                    equity = r.finalBalance,
                    openTrade = null,
                    totalTrades = r.totalTrades,
                    winningTrades = r.winningTrades,
                    losingTrades = r.losingTrades,
                    totalPnl = r.totalPnl,
                    maxDrawdown = r.maxDrawdown,
                    winRate = r.winRate,
                    profitFactor = r.profitFactor,
                    sharpeRatio = r.sharpeRatio
                ),
                current = if (frame.total > 0) frame.total else r.candlesEvaluated,
                total = if (frame.total > 0) frame.total else r.candlesEvaluated
            )
        }
    }

    private fun upsertCandle(list: List<Candle>, candle: Candle): List<Candle> {
        if (list.isEmpty()) return listOf(candle)
        val last = list.last()
        return when {
            last.time == candle.time -> list.dropLast(1) + candle
            last.time < candle.time -> list + candle
            else -> {
                val idx = list.indexOfFirst { it.time == candle.time }
                if (idx >= 0) list.toMutableList().also { it[idx] = candle } else list + candle
            }
        }
    }

    private fun upsertTrade(list: List<Trade>, trade: Trade): List<Trade> {
        val idx = list.indexOfFirst { it.id == trade.id }
        return if (idx >= 0) list.toMutableList().also { it[idx] = trade } else list + trade
    }
}

/**
 * متحكم الباكتيست الحي/إعادة التشغيل:
 *  - أثناء التشغيل المباشر: [record] يضيف الحدث إلى السجل ويطبّقه فورًا على الإطار.
 *  - بعد الاكتمال: [startReplay]/[resume]/[pause]/[seekToEnd]/[setSpeed] تعيد تشغيل السجل
 *    بسرعات (1× / 4× / 16×) مع الحفاظ على الفصل عن أي حساب حقيقي.
 * لا يعتمد على Android — قابل للاختبار باستخدام `runTest` و`delayFn` بديل.
 */
class BacktestReplayController(
    private val scope: CoroutineScope,
    private val stepDelayMs: Long = DEFAULT_STEP_DELAY_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    private val lock = Any()
    private val events = ArrayList<BacktestEvent>()
    private var replayJob: Job? = null

    /** أثناء الإعادة لا نقبل أحداثًا مباشرة (المحاكي متوقف أصلًا). */
    @Volatile private var live = true
    @Volatile private var currentSpeed = 1f
    private var nextRunId = 1L

    private val _state = MutableStateFlow(BacktestFrame())
    val state: StateFlow<BacktestFrame> = _state.asStateFlow()

    val isLive: Boolean get() = live

    fun recordedEvents(): List<BacktestEvent> = synchronized(lock) { events.toList() }

    /** تصفير كامل: إلغاء أي إعادة تشغيل ومسح السجل والبدء بـ runId جديد. */
    fun reset() {
        replayJob?.cancel()
        replayJob = null
        synchronized(lock) { events.clear() }
        live = true
        currentSpeed = 1f
        val runId = nextRunId++
        _state.value = BacktestFrame(runId = runId, speed = 1f)
    }

    /** يستقبل حدثًا من المحاكي أثناء التشغيل المباشر. */
    fun record(event: BacktestEvent) {
        var accepted = false
        var count = 0
        synchronized(lock) {
            if (live) {
                events.add(event)
                accepted = true
                count = events.size
            }
        }
        if (!accepted) return
        _state.update { cur ->
            BacktestFrameReducer.apply(cur, event).copy(
                replaying = false,
                speed = currentSpeed,
                eventCount = count,
                eventIndex = count
            )
        }
    }

    /** يبدأ إعادة التشغيل من أول حدث. يعيد false إذا لم يوجد سجل. */
    fun startReplay(speed: Float = currentSpeed): Boolean {
        val snapshot = recordedEvents()
        if (snapshot.isEmpty()) return false
        replayJob?.cancel()
        live = false
        currentSpeed = normalizeSpeed(speed)
        val runId = _state.value.runId
        _state.value = BacktestFrame(
            runId = runId,
            replaying = true,
            speed = currentSpeed,
            eventCount = snapshot.size,
            eventIndex = 0
        )
        launchReplay(snapshot, 0, runId)
        return true
    }

    /** يتابع من موضع الإيقاف المؤقت إن وُجد، وإلا يبدأ من البداية. */
    fun resume(speed: Float = currentSpeed): Boolean {
        val snapshot = recordedEvents()
        if (snapshot.isEmpty()) return false
        val cur = _state.value
        currentSpeed = normalizeSpeed(speed)
        if (cur.eventIndex in 1 until snapshot.size && !cur.replaying && !cur.finished) {
            replayJob?.cancel()
            live = false
            _state.update { it.copy(replaying = true, speed = currentSpeed) }
            launchReplay(snapshot, cur.eventIndex, cur.runId)
            return true
        }
        return startReplay(currentSpeed)
    }

    /** إيقاف مؤقت مع الحفاظ على الموضع الحالي. */
    fun pause() {
        replayJob?.cancel()
        replayJob = null
        _state.update { it.copy(replaying = false, speed = currentSpeed) }
    }

    /** تغيير السرعة أثناء الإعادة (يُطبَّق على الحدث التالي). */
    fun setSpeed(speed: Float): Float {
        currentSpeed = normalizeSpeed(speed)
        _state.update { it.copy(speed = currentSpeed) }
        return currentSpeed
    }

    /** القفز إلى الإطار النهائي (نتيجة الاكتمال) دون انتظار. */
    fun seekToEnd() {
        val snapshot = recordedEvents()
        if (snapshot.isEmpty()) return
        replayJob?.cancel()
        replayJob = null
        val cur = _state.value
        var frame = BacktestFrame(runId = cur.runId, speed = currentSpeed)
        for (ev in snapshot) frame = BacktestFrameReducer.apply(frame, ev)
        _state.value = frame.copy(
            replaying = false,
            speed = currentSpeed,
            eventIndex = snapshot.size,
            eventCount = snapshot.size
        )
        live = true
    }

    private fun launchReplay(snapshot: List<BacktestEvent>, from: Int, runId: Long) {
        replayJob = scope.launch {
            var i = from
            while (i < snapshot.size) {
                currentCoroutineContext().ensureActive()
                val stepDelay = (stepDelayMs / currentSpeed).toLong().coerceAtLeast(1L)
                delayFn(stepDelay)
                currentCoroutineContext().ensureActive()
                val ev = snapshot[i]
                _state.update { cur ->
                    if (cur.runId != runId) cur
                    else BacktestFrameReducer.apply(cur, ev).copy(
                        runId = cur.runId,
                        replaying = true,
                        speed = currentSpeed,
                        eventIndex = i + 1,
                        eventCount = snapshot.size
                    )
                }
                i++
            }
            _state.update { cur ->
                if (cur.runId != runId) cur
                else cur.copy(
                    replaying = false,
                    finished = cur.finished || snapshot.lastOrNull() is BacktestEvent.Completed,
                    eventIndex = snapshot.size,
                    eventCount = snapshot.size,
                    speed = currentSpeed
                )
            }
            live = true
        }
    }

    companion object {
        const val DEFAULT_STEP_DELAY_MS = 80L
        val SPEEDS = listOf(1f, 4f, 16f)
        fun normalizeSpeed(speed: Float): Float =
            if (!speed.isFinite() || speed <= 0f) 1f else speed.coerceIn(0.25f, 32f)
    }
}
