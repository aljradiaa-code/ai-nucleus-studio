package com.ainucleus.studio.data.trading

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.data.memory.FeedbackLoop
import com.ainucleus.studio.data.memory.TradeMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

class TradingEngine(private val gateway: InferenceGateway, private val memory: TradeMemory) {
    private val contextBuilder = HierarchicalContextBuilder()
    private val reactEngine = ReActEngine(gateway)
    private val toolsDesc = com.ainucleus.studio.data.tools.ToolRegistry.availableToolsDescription()

    suspend fun analyzeOpportunity(
        candles: Map<Timeframe, List<Candle>>,
        symbol: String,
        modelId: Long,
        priority: InferencePriority = InferencePriority.BACKTEST,
        includeLessons: Boolean = true
    ): TradeSignal {
        val fullContext = contextBuilder.buildFullContext(candles, symbol)
        // في الباكتيست نفصل التحليل عن ذاكرة المحفظة الورقية (includeLessons=false) حتى لا تتلوث النتائج بدروس الصفقات الحية.
        val lessons = if (!includeLessons) emptyList() else try {
            memory.getRecentLessons(modelId, 5)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
        val result = reactEngine.runReasoningLoop(fullContext, toolsDesc, lessons, priority)
        val lastClose = candles[Timeframe.M5]?.lastOrNull()?.close
            ?: candles.values.firstOrNull()?.lastOrNull()?.close
            ?: 0f
        val entryPrice = reactEngine.parseEntryPrice(result.finalAnswer) ?: lastClose
        return TradeSignal(
            direction = result.decision,
            confidence = result.confidence,
            reasoning = result.reasoning,
            entryPrice = entryPrice,
            stopLoss = reactEngine.parseStopLoss(result.finalAnswer),
            takeProfit = reactEngine.parseTakeProfit(result.finalAnswer),
            toolsUsed = result.toolsUsed
        )
    }

    companion object { private const val TAG = "TradingEngine" }
}

/**
 * محرك الباكتيست: يغلف [BacktestSimulator] النقي:
 *  - وضع TECHNICAL: إشارات [TechnicalSignalEngine] النقية ودروس تقنية محلية — بلا أي استدعاء LLM، فوري وقابل للتكرار.
 *  - وضع LLM: إشارات [TradingEngine] ودروس [FeedbackLoop.analyzeTrade] مع سقف استدعاءات (config.maxSignalCalls/maxLessonCalls)
 *    وفصل عن ذاكرة المحفظة الورقية (includeLessons=false) ودون أي كتابة في قاعدة البيانات.
 */
class BacktestEngine(
    private val gateway: InferenceGateway,
    private val memory: TradeMemory,
    private val feedbackLoop: FeedbackLoop
) {
    private val tradingEngine = TradingEngine(gateway, memory)
    private val technicalEngine = TechnicalSignalEngine()
    private val simulator = BacktestSimulator()

    suspend fun runBacktest(
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        config: BacktestConfig = BacktestConfig(),
        onProgress: (Int, Int, Portfolio) -> Unit = { _, _, _ -> },
        onTrade: (Trade) -> Unit = {},
        onEvent: (BacktestEvent) -> Unit = {},
        onCalls: (signalCalls: Int, lessonCalls: Int) -> Unit = { _, _ -> }
    ): BacktestResult {
        val technical = config.mode == BacktestMode.TECHNICAL
        val result = simulator.run(
            candlesByTimeframe = candlesByTimeframe,
            modelId = modelId,
            symbol = symbol,
            config = config,
            signalProvider = { window ->
                if (technical) technicalEngine.analyze(window, symbol)
                else tradingEngine.analyzeOpportunity(window, symbol, modelId, InferencePriority.BACKTEST, includeLessons = false)
            },
            lessonProvider = { trade ->
                if (technical) TechnicalSignalEngine.technicalLesson(trade)
                else feedbackLoop.analyzeTrade(trade, gateway, modelId, InferencePriority.BACKTEST).lesson
            },
            onProgress = onProgress,
            onTrade = onTrade,
            // نُمرّر كل الأحداث عدا Completed لأن نسخة المحرك تحمل مقارنة الأداء النهائية.
            onEvent = { ev -> if (ev !is BacktestEvent.Completed) onEvent(ev) },
            onCalls = onCalls
        )
        val finalResult = result.copy(comparison = feedbackLoop.comparePerformance(result.trades))
        onEvent(BacktestEvent.Completed(finalResult))
        return finalResult
    }

    companion object { private const val TAG = "BacktestEngine" }
}

class TradingRepository(private val app: AIApplication, private val gateway: InferenceGateway) {
    private val memory = TradeMemory(app)
    private val feedbackLoop = FeedbackLoop(memory)
    private val backtestEngine = BacktestEngine(gateway, memory, feedbackLoop)
    private val tradingEngine = TradingEngine(gateway, memory)

    // ===== المحفظة الورقية والصفقات الحقيقية (Paper) =====
    private val _portfolio = MutableStateFlow(Portfolio.empty())
    val portfolio: StateFlow<Portfolio> = _portfolio
    private val _trades = MutableStateFlow<List<Trade>>(emptyList())
    val trades: StateFlow<List<Trade>> = _trades

    // ===== حالة الباكتيست معزولة تمامًا عن المحفظة الورقية =====
    private val _backtestProgress = MutableStateFlow(0f)
    val backtestProgress: StateFlow<Float> = _backtestProgress
    private val _backtestResult = MutableStateFlow<BacktestResult?>(null)
    val backtestResult: StateFlow<BacktestResult?> = _backtestResult
    private val _backtestPortfolio = MutableStateFlow(Portfolio.empty())
    val backtestPortfolio: StateFlow<Portfolio> = _backtestPortfolio
    private val _backtestTrades = MutableStateFlow<List<Trade>>(emptyList())
    val backtestTrades: StateFlow<List<Trade>> = _backtestTrades

    // ===== الباكتيست الحي وإعادة التشغيل (أحداث + إطار عرض للشارت) =====
    private val replayScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val replay = BacktestReplayController(replayScope)
    val backtestFrame: StateFlow<BacktestFrame> = replay.state

    /** سجل أحداث آخر باكتيست — مصدر إعادة التشغيل والاختبار. */
    fun backtestEvents(): List<BacktestEvent> = replay.recordedEvents()
    fun startBacktestReplay(speed: Float): Boolean = replay.startReplay(speed)
    fun pauseBacktestReplay() = replay.pause()
    fun resumeBacktestReplay(speed: Float): Boolean = replay.resume(speed)
    fun seekBacktestEnd() = replay.seekToEnd()
    fun setBacktestReplaySpeed(speed: Float): Float = replay.setSpeed(speed)

    private val _autoStatus = MutableStateFlow("")
    val autoTradeStatus: StateFlow<String> = _autoStatus
    private val _autoTrading = MutableStateFlow(false)
    val autoTrading: StateFlow<Boolean> = _autoTrading

    // ===== منظومة التعلم الدائرية: التنفيذ الذاتي للصفقات =====
    /** ينفذ الصفقات تلقائياً عند تحقق شروط الثقة، ويحلل نتائجها ويتعلم منها */
    inner class AutoTrader {
        @Volatile var enabled = false
        @Volatile var modelId: Long = -1
        private var lastRunAt = 0L
        private val openTradeSlTp = FloatArray(2) // [sl, tp] للصفقة المفتوحة
        private val stepMutex = Mutex()

        fun reset() {
            lastRunAt = 0L
            openTradeSlTp.fill(0f)
        }

        /** خطوة واحدة: تحليل → تنفيذ/إغلاق → تعلّم. تُستدعى مع كل دورة بيانات */
        suspend fun step() = withContext(Dispatchers.Default) {
            stepMutex.withLock {
                if (!enabled || modelId < 0 || !gateway.isLoaded) return@withLock
                val now = System.currentTimeMillis()
                if (now - lastRunAt < 45_000L) return@withLock // throttle 45 ثانية
                lastRunAt = now

                val candles = _candlesByTimeframe.value
                if (candles.values.none { it.size >= 20 }) return@withLock

                val symbol = this@TradingRepository.symbol
                val gate = app.settings.autoTradeConfidenceGate

                try {
                    // 1) إدارة الصفقة المفتوحة: فحص SL/TP على آخر شمعة
                    val open = memory.getOpenTrade(modelId)
                    if (open != null) {
                        val latest = candles[Timeframe.M5]?.lastOrNull()
                            ?: candles[Timeframe.M15]?.lastOrNull()
                            ?: return@withLock
                        val sl = if (openTradeSlTp[0] > 0f) openTradeSlTp[0]
                            else if (open.direction == TradeDirection.LONG) open.entryPrice * 0.98f else open.entryPrice * 1.02f
                        val tp = if (openTradeSlTp[1] > 0f) openTradeSlTp[1]
                            else if (open.direction == TradeDirection.LONG) open.entryPrice * 1.04f else open.entryPrice * 0.96f
                        var closePrice: Float? = null
                        var reason = ""
                        if (open.direction == TradeDirection.LONG) {
                            if (latest.open <= sl) { closePrice = latest.open; reason = "وقف خسارة" }
                            else if (latest.low <= sl) { closePrice = sl; reason = "وقف خسارة" }
                            else if (latest.high >= tp) { closePrice = tp; reason = "الهدف" }
                        } else {
                            if (latest.open >= sl) { closePrice = latest.open; reason = "وقف خسارة" }
                            else if (latest.high >= sl) { closePrice = sl; reason = "وقف خسارة" }
                            else if (latest.low <= tp) { closePrice = tp; reason = "الهدف" }
                        }
                        if (closePrice != null) {
                            val pnl = Trade.computePnl(open.entryPrice, closePrice, open.size, open.direction)
                            val closed = open.copy(
                                exitPrice = closePrice,
                                exitTime = latest.time,
                                exitReason = reason,
                                pnl = pnl,
                                balanceAfter = (open.balanceAfter + pnl),
                                status = TradeStatus.CLOSED
                            )
                            memory.updateTrade(closed)
                            openTradeSlTp.fill(0f)
                            refreshPaperPortfolio(modelId)
                            // حلقة التعلم: تحليل السبب بالـ LLM + تخزين الدرس
                            if (app.settings.tradeFeedbackEnabled) {
                                try {
                                    feedbackLoop.evaluateTrade(closed, gateway, modelId, InferencePriority.CHAT)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {}
                            }
                            _autoStatus.value = "أُغلقت صفقة ($reason) — ${if (pnl >= 0) "ربح" else "خسارة"} ${"%.2f".format(pnl)} وخُزّن الدرس"
                        }
                        return@withLock
                    }

                    // 2) لا صفقة مفتوحة → تحليل الفرصة وتنفيذها إن توفرت الثقة
                    val signal = tradingEngine.analyzeOpportunity(candles, symbol, modelId, InferencePriority.CHAT)
                    if (signal.direction == TradeDirection.FLAT) return@withLock
                    if (signal.confidence < gate) {
                        _autoStatus.value = "إشارة ${signal.direction} بثقة ${"%.0f".format(signal.confidence * 100)}% — أقل من الحد (${"%.0f".format(gate * 100)}%) — لم تُنفّذ"
                        return@withLock
                    }
                    // التنفيذ بسعر آخر شمعة حقيقية بدل سعر قد يكون مستخرجًا من نص الإجابة
                    val latest = candles[Timeframe.M5]?.lastOrNull()
                        ?: candles[Timeframe.M15]?.lastOrNull()
                        ?: return@withLock
                    val fill = latest.close
                    if (!fill.isFinite() || fill <= 0f) return@withLock
                    val balance = loadBalance(modelId)
                    if (balance <= 0f) {
                        _autoStatus.value = "الرصيد الورقي صفر — لا تُفتح صفقات جديدة"
                        return@withLock
                    }
                    val minDist = fill * 0.0005f
                    val defaultSl = if (signal.direction == TradeDirection.LONG) fill * 0.98f else fill * 1.02f
                    val defaultTp = if (signal.direction == TradeDirection.LONG) fill * 1.04f else fill * 0.96f
                    val sl = signal.stopLoss?.takeIf { v ->
                        v.isFinite() && v > 0f &&
                            (if (signal.direction == TradeDirection.LONG) v < fill - minDist else v > fill + minDist)
                    } ?: defaultSl
                    val tp = signal.takeProfit?.takeIf { v ->
                        v.isFinite() && v > 0f &&
                            (if (signal.direction == TradeDirection.LONG) v > fill + minDist else v < fill - minDist)
                    } ?: defaultTp
                    val slDist = abs(fill - sl).coerceAtLeast(minDist)
                    val size = (balance * 0.02f) / slDist
                    if (!size.isFinite() || size <= 0f) return@withLock
                    memory.recordTrade(
                        Trade(
                            modelId = modelId,
                            symbol = symbol,
                            timeframe = Timeframe.M5.name,
                            entryTime = latest.time,
                            entryPrice = fill,
                            direction = signal.direction,
                            size = size,
                            balanceAfter = balance,
                            status = TradeStatus.OPEN,
                            entryReason = signal.reasoning.take(200)
                        )
                    )
                    openTradeSlTp[0] = sl
                    openTradeSlTp[1] = tp
                    refreshPaperPortfolio(modelId)
                    _autoStatus.value = "نفّذ النموذج صفقة ${if (signal.direction == TradeDirection.LONG) "شراء" else "بيع"} ${fill} (ثقة ${"%.0f".format(signal.confidence * 100)}%)"
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w("TradingRepository", "autoTrader step failed: ${e.message}")
                }
            }
        }

        private suspend fun loadBalance(modelId: Long): Float {
            val closed = memory.getTrades(modelId).filter { it.status == TradeStatus.CLOSED }
            return closed.maxWithOrNull(compareBy<Trade>({ it.exitTime ?: it.entryTime }, { it.id }))?.balanceAfter ?: 10000f
        }
    }

    val autoTrader = AutoTrader()
    /** تفعيل/إيقاف صلاحية التنفيذ الذاتي */
    fun setAutoTrading(enabled: Boolean, modelId: Long) {
        autoTrader.reset()
        autoTrader.enabled = enabled
        autoTrader.modelId = modelId
        _autoTrading.value = enabled
        _autoStatus.value = if (enabled) "التنفيذ الذاتي مفعّل — النموذج يستطيع فتح صفقات ضمن حد الثقة" else "التنفيذ الذاتي متوقف"
        if (enabled) startLivePolling()
    }

    // كلا الموفرين متاحان — الاختيار من الإعدادات
    private val twelveData = TwelveDataClient(apiKeyProvider = { app.settings.twelveDataApiKey })
    private val binance = BinanceWebSocket()

    private val _tradingCandles = MutableStateFlow<List<Candle>>(emptyList())
    val tradingCandles: StateFlow<List<Candle>> = _tradingCandles
    private val _wsConnected = MutableStateFlow(false)
    val wsConnected: StateFlow<Boolean> = _wsConnected
    private val _candlesByTimeframe = MutableStateFlow<Map<Timeframe, List<Candle>>>(emptyMap())
    val candlesByTimeframe: StateFlow<Map<Timeframe, List<Candle>>> = _candlesByTimeframe
    private val _status = MutableStateFlow("غير متصل")
    val dataStatus: StateFlow<String> = _status
    private val _lastUpdate = MutableStateFlow(0L)
    val lastUpdate: StateFlow<Long> = _lastUpdate

    private val pollingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var autoTickJob: Job? = null
    @Volatile private var polling = false

    /** المزود الحالي: "twelvedata" أو "binance" */
    val dataProvider get() = app.settings.dataProvider
    /** رمز التداول من الإعدادات (XAU/USD افتراضياً للذهب، أو BTCUSDT لـ Binance) */
    val symbol get() = app.settings.tradingSymbol
    /** الفريمات الأربعة المدعومة */
    val supportedTimeframes get() = twelveData.supportedTimeframes
    /** هل المزود الحالي Binance؟ */
    fun isBinance(): Boolean = dataProvider == "binance"
    /** الفاصل الزمني للجلب بالثواني — من الإعدادات */
    val pollingIntervalSeconds get() = app.settings.pollingIntervalSeconds

    /**
     * يبدأ الجلب الدوري من المزود المختار لكل الفريمات الأربعة.
     * Twelve Data: كل pollingIntervalSeconds (افتراضي 150 ثانية = 2.5 دقيقة).
     * Binance: WebSocket مستمر — لا حاجة لاستطلاع.
     */
    fun connectWebSocket(symbol: String, timeframe: Timeframe) { startLivePolling() }

    fun startLivePolling(intervalSeconds: Long = pollingIntervalSeconds.toLong()) {
        _wsConnected.value = true
        if (isBinance()) {
            startBinanceStreaming()
        } else {
            startTwelveDataPolling(intervalSeconds)
        }
    }

    private fun startTwelveDataPolling(intervalSeconds: Long) {
        // منع تكرار حلقات الجلب عند الضغط المتكرر أو تبديل المزود
        pollJob?.cancel()
        autoTickJob?.cancel()
        autoTickJob = null
        binance.disconnect()
        twelveData.stopPolling()
        polling = true
        _wsConnected.value = true
        pollJob = pollingScope.launch {
            _status.value = "جارٍ الجلب الأول…"
            while (polling && isActive) {
                val result = twelveData.fetchAllTimeframes(symbol)
                if (result.isSuccess) {
                    _candlesByTimeframe.value = twelveData.candlesByTimeframe.value
                    _lastUpdate.value = System.currentTimeMillis()
                    _status.value = twelveData.status.value + " | كل ${intervalSeconds}ث"
                    // منظومة التعلم الدائرية: خطوة تحليل/تنفيذ/تعلّم مع كل دورة بيانات
                    if (autoTrader.enabled) try {
                        autoTrader.step()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {}
                } else {
                    _status.value = twelveData.status.value
                }
                if (!polling) break
                delay(intervalSeconds.coerceAtLeast(1L) * 1000)
            }
        }
    }

    private fun startBinanceStreaming() {
        pollJob?.cancel()
        pollJob = null
        twelveData.stopPolling()
        // Binance: WebSocket لكل فريم — كل فريم يحدّث _candlesByTimeframe
        val sym = symbol
        _status.value = "جارٍ الاتصال بـ Binance…"
        for (tf in supportedTimeframes) {
            binance.connect(sym, tf, onCandle = { c ->
                val tfList = (_candlesByTimeframe.value[tf] ?: emptyList()).toMutableList()
                if (tfList.isNotEmpty() && tfList.last().time == c.time) tfList[tfList.size - 1] = c
                else tfList.add(c)
                if (tfList.size > 500) tfList.removeAt(0)
                val newMap = _candlesByTimeframe.value.toMutableMap()
                newMap[tf] = tfList
                _candlesByTimeframe.value = newMap
                _lastUpdate.value = System.currentTimeMillis()
                _status.value = "متصل (Binance WebSocket)"
            }, onError = { _status.value = "خطأ: $it" })
        }
        // دارة التعلم الدائرية لـ Binance: نبضة دورية مستقلة
        autoTickJob?.cancel()
        autoTickJob = pollingScope.launch {
            while (isActive) {
                delay(60_000L)
                if (autoTrader.enabled) try {
                    autoTrader.step()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {}
            }
        }
    }

    fun disconnectWebSocket() {
        polling = false
        pollJob?.cancel()
        pollJob = null
        autoTickJob?.cancel()
        autoTickJob = null
        if (isBinance()) binance.disconnect() else twelveData.stopPolling()
        binance.disconnect()
        _wsConnected.value = false
        _status.value = "متوقف"
    }

    /**
     * يجلب آخر 100 شمعة لفريم محدد (Twelve Data فقط).
     * زر يدوي في شاشة الشارت.
     */
    suspend fun fetch100Candles(timeframe: Timeframe, count: Int = 100): Result<List<Candle>> {
        if (isBinance()) return Result.failure(IllegalStateException("Binance يستخدم WebSocket — لا يدعم الجلب اليدوي."))
        val result = twelveData.fetchCandles(symbol, timeframe, count)
        if (result.isSuccess) {
            val candles = result.getOrThrow()
            val newMap = _candlesByTimeframe.value.toMutableMap()
            newMap[timeframe] = candles
            _candlesByTimeframe.value = newMap
            _lastUpdate.value = System.currentTimeMillis()
            _status.value = "تم جلب ${candles.size} شمعة لـ ${timeframe.label}"
        }
        return result
    }

    fun resetBacktestState() {
        _backtestProgress.value = 0f
        _backtestResult.value = null
        _backtestPortfolio.value = Portfolio.empty()
        _backtestTrades.value = emptyList()
        replay.reset()
    }

    suspend fun startBacktest(
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        config: BacktestConfig = BacktestConfig(),
        onProgress: (Int, Int, Portfolio) -> Unit = { _, _, _ -> },
        onCalls: (signalCalls: Int, lessonCalls: Int) -> Unit = { _, _ -> }
    ): BacktestResult {
        resetBacktestState()
        val result = backtestEngine.runBacktest(
            candlesByTimeframe = candlesByTimeframe,
            modelId = modelId,
            symbol = symbol,
            config = config,
            onProgress = { cur, total, p ->
                _backtestProgress.value = if (total > 0) cur.toFloat() / total else 0f
                _backtestPortfolio.value = p
                onProgress(cur, total, p)
            },
            onTrade = { t -> upsertBacktestTrade(t) },
            onEvent = { ev -> replay.record(ev) },
            onCalls = onCalls
        )
        _backtestProgress.value = 1f
        _backtestResult.value = result
        _backtestPortfolio.value = Portfolio(
            balance = result.finalBalance,
            equity = result.finalBalance,
            openTrade = null,
            totalTrades = result.totalTrades,
            winningTrades = result.winningTrades,
            losingTrades = result.losingTrades,
            totalPnl = result.totalPnl,
            maxDrawdown = result.maxDrawdown,
            winRate = result.winRate,
            profitFactor = result.profitFactor,
            sharpeRatio = result.sharpeRatio
        )
        return result
    }

    suspend fun loadPortfolio(modelId: Long) {
        val trades = memory.getTrades(modelId).sortedWith(compareBy({ it.entryTime }, { it.id }))
        _trades.value = trades
        _portfolio.value = summarizePaperPortfolio(trades)
    }

    private suspend fun refreshPaperPortfolio(modelId: Long) {
        val trades = memory.getTrades(modelId).sortedWith(compareBy({ it.entryTime }, { it.id }))
        _trades.value = trades
        _portfolio.value = summarizePaperPortfolio(trades)
    }

    private fun summarizePaperPortfolio(trades: List<Trade>): Portfolio {
        val closed = trades.filter { it.status == TradeStatus.CLOSED }
        val balance = closed.maxWithOrNull(compareBy<Trade>({ it.exitTime ?: it.entryTime }, { it.id }))?.balanceAfter ?: 10000f
        val open = trades.lastOrNull { it.status == TradeStatus.OPEN }
        val winners = closed.count { it.pnl > 0f }
        val losers = closed.count { it.pnl < 0f }
        val grossProfit = closed.filter { it.pnl > 0f }.sumOf { it.pnl.toDouble() }.toFloat()
        val grossLoss = abs(closed.filter { it.pnl < 0f }.sumOf { it.pnl.toDouble() }.toFloat())
        return Portfolio(
            balance = balance,
            equity = balance,
            openTrade = open,
            totalTrades = closed.size,
            winningTrades = winners,
            losingTrades = losers,
            totalPnl = closed.sumOf { it.pnl.toDouble() }.toFloat(),
            maxDrawdown = 0f,
            winRate = if (closed.isNotEmpty()) winners.toFloat() / closed.size else 0f,
            profitFactor = when {
                grossLoss > 0f -> grossProfit / grossLoss
                grossProfit > 0f -> Float.POSITIVE_INFINITY
                else -> 0f
            },
            sharpeRatio = 0f
        )
    }

    private fun upsertBacktestTrade(trade: Trade) {
        _backtestTrades.update { list ->
            val index = list.indexOfFirst { it.id == trade.id }
            if (index >= 0) list.toMutableList().also { it[index] = trade } else list + trade
        }
    }
}
