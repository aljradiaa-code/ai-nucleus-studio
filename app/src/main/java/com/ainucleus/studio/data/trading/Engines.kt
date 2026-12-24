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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class TradingEngine(private val gateway: InferenceGateway, private val memory: TradeMemory) {
    private val contextBuilder = HierarchicalContextBuilder()
    private val reactEngine = ReActEngine(gateway)
    private val toolsDesc = com.ainucleus.studio.data.tools.ToolRegistry.availableToolsDescription()

    data class TradeSignal(val direction: TradeDirection, val confidence: Float, val reasoning: String, val entryPrice: Float, val stopLoss: Float?, val takeProfit: Float?, val toolsUsed: List<String>)

    suspend fun analyzeOpportunity(
        candles: Map<Timeframe, List<Candle>>,
        symbol: String,
        modelId: Long,
        priority: InferencePriority = InferencePriority.BACKTEST
    ): TradeSignal {
        val fullContext = contextBuilder.buildFullContext(candles, symbol)
        val lessons = try {
            memory.getRecentLessons(modelId, 5)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
        val result = reactEngine.runReasoningLoop(fullContext, toolsDesc, lessons, priority)
        val entryPrice = reactEngine.parseEntryPrice(result.finalAnswer) ?: candles[Timeframe.M5]?.lastOrNull()?.close ?: 0f
        return TradeSignal(result.decision, result.confidence, result.reasoning, entryPrice, reactEngine.parseStopLoss(result.finalAnswer), reactEngine.parseTakeProfit(result.finalAnswer), result.toolsUsed)
    }
    companion object { private const val TAG = "TradingEngine" }
}

class BacktestEngine(private val gateway: InferenceGateway, private val memory: TradeMemory, private val feedbackLoop: FeedbackLoop) {
    private val tradingEngine = TradingEngine(gateway, memory)

    data class BacktestConfig(val initialBalance: Float = 10000f, val riskPerTrade: Float = 0.02f, val analysisInterval: Int = 30, val maxCandlesPerTimeframe: Int = 50)

    suspend fun runBacktest(
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        config: BacktestConfig = BacktestConfig(),
        onProgress: (Int, Int, Portfolio) -> Unit,
        onTrade: (Trade) -> Unit
    ): BacktestResult = withContext(Dispatchers.Default) {
        ensureActive()
        val execCandles = candlesByTimeframe[Timeframe.M5] ?: candlesByTimeframe[Timeframe.M15] ?: candlesByTimeframe.values.firstOrNull() ?: emptyList()
        if (execCandles.isEmpty()) {
            return@withContext BacktestResult(0, 0, 0, 0f, 0f, 0f, 0f, 0f, config.initialBalance, emptyList(), emptyList())
        }
        var balance = config.initialBalance; var equity = balance; var openTrade: Trade? = null
        val trades = mutableListOf<Trade>(); val lessons = mutableListOf<String>(); var maxDrawdown = 0f; var peakEquity = balance; var lastAnalysisIndex = -config.analysisInterval
        for (i in config.maxCandlesPerTimeframe until execCandles.size) {
            ensureActive()
            val current = execCandles[i]
            if (equity > peakEquity) peakEquity = equity; val dd = (peakEquity - equity) / peakEquity; if (dd > maxDrawdown) maxDrawdown = dd
            if (openTrade != null) {
                val shouldClose = checkExit(openTrade, current)
                if (shouldClose.first) {
                    val pnl = Trade.computePnl(openTrade.entryPrice, shouldClose.second, openTrade.size, openTrade.direction)
                    balance += pnl; equity = balance
                    val closed = openTrade.copy(exitPrice = shouldClose.second, exitTime = current.time, exitReason = shouldClose.third, pnl = pnl, balanceAfter = balance, status = TradeStatus.CLOSED)
                    trades.add(closed); onTrade(closed)
                    try {
                        val lesson = feedbackLoop.evaluateTrade(closed, gateway, modelId, InferencePriority.BACKTEST)
                        if (lesson.isNotBlank()) lessons.add(lesson)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {}
                    openTrade = null
                }
            }
            val eventTriggered = i >= 20 && (current.close > execCandles.slice(i - 20 until i).maxOf { it.high } || current.close < execCandles.slice(i - 20 until i).minOf { it.low })
            if (openTrade == null && (i - lastAnalysisIndex >= config.analysisInterval || eventTriggered)) {
                lastAnalysisIndex = i
                val windowCandles = candlesByTimeframe.mapValues { (_, cs) -> cs.filter { it.time <= current.time }.takeLast(config.maxCandlesPerTimeframe) }
                if (windowCandles.values.all { it.size >= 10 }) {
                    try {
                        ensureActive()
                        val signal = tradingEngine.analyzeOpportunity(windowCandles, symbol, modelId, InferencePriority.BACKTEST)
                        ensureActive()
                        if (signal.direction != TradeDirection.FLAT && signal.confidence > 0.5f) {
                            val size = (balance * config.riskPerTrade) / abs(signal.entryPrice - (signal.stopLoss ?: signal.entryPrice * 0.98f)).coerceAtLeast(0.001f)
                            openTrade = Trade(modelId = modelId, symbol = symbol, timeframe = Timeframe.M5.name, entryTime = current.time, entryPrice = signal.entryPrice, direction = signal.direction, size = size, balanceAfter = balance, status = TradeStatus.OPEN, entryReason = signal.reasoning.take(200))
                            val tradeId = memory.recordTrade(openTrade); openTrade = openTrade.copy(id = tradeId); onTrade(openTrade)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {}
                }
            }
            if (openTrade != null) { val unrealized = Trade.computePnl(openTrade.entryPrice, current.close, openTrade.size, openTrade.direction); equity = balance + unrealized } else equity = balance
            onProgress(i, execCandles.size, Portfolio(balance = balance, equity = equity, openTrade = openTrade, totalTrades = trades.size, winningTrades = trades.count { it.pnl > 0 }, losingTrades = trades.count { it.pnl < 0 }, totalPnl = trades.sumOf { it.pnl.toDouble() }.toFloat(), maxDrawdown = maxDrawdown, winRate = if (trades.isNotEmpty()) trades.count { it.pnl > 0 }.toFloat() / trades.size else 0f))
        }
        ensureActive()
        if (openTrade != null) {
            val last = execCandles.last()
            val pnl = Trade.computePnl(openTrade.entryPrice, last.close, openTrade.size, openTrade.direction)
            balance += pnl
            val closed = openTrade.copy(exitPrice = last.close, exitTime = last.time, exitReason = "نهاية الباكتيست", pnl = pnl, balanceAfter = balance, status = TradeStatus.CLOSED)
            trades.add(closed)
            onTrade(closed)
        }
        val wt = trades.count { it.pnl > 0 }; val lt = trades.count { it.pnl < 0 }; val gp = trades.filter { it.pnl > 0 }.sumOf { it.pnl.toDouble() }.toFloat(); val gl = abs(trades.filter { it.pnl < 0 }.sumOf { it.pnl.toDouble() }.toFloat())
        val pf = if (gl > 0) gp / gl else if (gp > 0) Float.POSITIVE_INFINITY else 0f
        val wr = if (trades.isNotEmpty()) wt.toFloat() / trades.size else 0f; val tpnl = trades.sumOf { it.pnl.toDouble() }.toFloat()
        val comp = feedbackLoop.comparePerformance(trades)
        BacktestResult(trades.size, wt, lt, tpnl, maxDrawdown, wr, pf, 0f, balance, trades, lessons, comp)
    }

    private fun checkExit(trade: Trade, candle: Candle): Triple<Boolean, Float, String> {
        val sl = if (trade.direction == TradeDirection.LONG) trade.entryPrice * 0.98f else trade.entryPrice * 1.02f
        val tp = if (trade.direction == TradeDirection.LONG) trade.entryPrice * 1.04f else trade.entryPrice * 0.96f
        if (trade.direction == TradeDirection.LONG) { if (candle.low <= sl) return Triple(true, sl, "وقف خسارة"); if (candle.high >= tp) return Triple(true, tp, "هدف") }
        else { if (candle.high >= sl) return Triple(true, sl, "وقف خسارة"); if (candle.low <= tp) return Triple(true, tp, "هدف") }
        return Triple(false, 0f, "")
    }
    companion object { private const val TAG = "BacktestEngine" }
}

class TradingRepository(private val app: AIApplication, private val gateway: InferenceGateway) {
    private val memory = TradeMemory(app)
    private val feedbackLoop = FeedbackLoop(memory)
    private val backtestEngine = BacktestEngine(gateway, memory, feedbackLoop)
    private val tradingEngine = TradingEngine(gateway, memory)

    // ===== منظومة التعلم الدائرية: التنفيذ الذاتي للصفقات =====
    /** ينفذ الصفقات تلقائياً عند تحقق شروط الثقة، ويحلل نتائجها ويتعلم منها */
    inner class AutoTrader {
        @Volatile var enabled = false
        @Volatile var modelId: Long = -1
        private var lastRunAt = 0L
        private val openTradeSlTp = FloatArray(2) // [sl, tp] للصفقة المفتوحة

        /** خطوة واحدة: تحليل → تنفيذ/إغلاق → تعلّم. تُستدعى مع كل دورة بيانات */
        suspend fun step() = withContext(Dispatchers.Default) {
            if (!enabled || modelId < 0 || !gateway.isLoaded) return@withContext
            val now = System.currentTimeMillis()
            if (now - lastRunAt < 45_000L) return@withContext // throttle 45 ثانية
            lastRunAt = now

            val candles = _candlesByTimeframe.value
            if (candles.values.any { it.size < 20 }) return@withContext

            val symbol = this@TradingRepository.symbol
            val gate = app.settings.autoTradeConfidenceGate

            try {
                // 1) إدارة الصفقة المفتوحة: فحص SL/TP على آخر شمعة
                val open = memory.getOpenTrade(modelId)
                if (open != null) {
                    val latest = candles[Timeframe.M5]?.lastOrNull() ?: candles[Timeframe.M15]?.lastOrNull() ?: return@withContext
                    val sl = if (openTradeSlTp[0] > 0f) openTradeSlTp[0] else if (open.direction == TradeDirection.LONG) open.entryPrice * 0.98f else open.entryPrice * 1.02f
                    val tp = if (openTradeSlTp[1] > 0f) openTradeSlTp[1] else if (open.direction == TradeDirection.LONG) open.entryPrice * 1.04f else open.entryPrice * 0.96f
                    var closePrice: Float? = null; var reason = ""
                    if (open.direction == TradeDirection.LONG) {
                        if (latest.low <= sl) { closePrice = sl; reason = "وقف خسارة" }
                        else if (latest.high >= tp) { closePrice = tp; reason = "الهدف" }
                    } else {
                        if (latest.high >= sl) { closePrice = sl; reason = "وقف خسارة" }
                        else if (latest.low <= tp) { closePrice = tp; reason = "الهدف" }
                    }
                    if (closePrice != null) {
                        val pnl = Trade.computePnl(open.entryPrice, closePrice, open.size, open.direction)
                        val closed = open.copy(exitPrice = closePrice, exitTime = latest.time, exitReason = reason, pnl = pnl, balanceAfter = (open.balanceAfter + pnl), status = TradeStatus.CLOSED)
                        memory.updateTrade(closed)
                        _trades.value = _trades.value.filter { it.id != closed.id } + closed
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
                    return@withContext
                }

                // 2) لا صفقة مفتوحة → تحليل الفرصة وتنفيذها إن توفرت الثقة
                val signal = tradingEngine.analyzeOpportunity(candles, symbol, modelId, InferencePriority.CHAT)
                if (signal.direction != TradeDirection.FLAT && signal.confidence >= gate) {
                    val balance = loadBalance()
                    val slDist = abs(signal.entryPrice - (signal.stopLoss ?: (signal.entryPrice * 0.98f)))
                    val size = (balance * 0.02f) / slDist.coerceAtLeast(0.001f)
                    var t = Trade(modelId = modelId, symbol = symbol, timeframe = Timeframe.M5.name, entryTime = latestTime(candles), entryPrice = signal.entryPrice, direction = signal.direction, size = size, balanceAfter = balance, status = TradeStatus.OPEN, entryReason = signal.reasoning.take(200))
                    val id = memory.recordTrade(t)
                    t = t.copy(id = id)
                    openTradeSlTp[0] = signal.stopLoss ?: 0f; openTradeSlTp[1] = signal.takeProfit ?: 0f
                    _trades.value = _trades.value + t
                    _autoStatus.value = "نفّذ النموذج صفقة ${if (signal.direction == TradeDirection.LONG) "شراء" else "بيع"} ${signal.entryPrice} (ثقة ${"%.0f".format(signal.confidence * 100)}%)"
                } else if (signal.direction != TradeDirection.FLAT) {
                    _autoStatus.value = "إشارة ${signal.direction} بثقة ${"%.0f".format(signal.confidence * 100)}% — أقل من الحد (${"%.0f".format(gate * 100)}%) — لم تُنفّذ"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w("TradingRepository", "autoTrader step failed: ${e.message}")
            }
        }

        private suspend fun loadBalance(): Float {
            val closed = memory.getTrades(modelId).filter { it.status == TradeStatus.CLOSED }
            return closed.lastOrNull()?.balanceAfter ?: 10000f
        }
        private fun latestTime(candles: Map<Timeframe, List<Candle>>): Long =
            candles[Timeframe.M5]?.lastOrNull()?.time ?: candles[Timeframe.M15]?.lastOrNull()?.time ?: System.currentTimeMillis()
    }
    val autoTrader = AutoTrader()
    private val _autoStatus = kotlinx.coroutines.flow.MutableStateFlow<String>("")
    val autoTradeStatus: kotlinx.coroutines.flow.StateFlow<String> = _autoStatus

    private val _autoTrading = kotlinx.coroutines.flow.MutableStateFlow(false)
    val autoTrading: kotlinx.coroutines.flow.StateFlow<Boolean> = _autoTrading

    /** تفعيل/إيقاف صلاحية التنفيذ الذاتي */
    fun setAutoTrading(enabled: Boolean, modelId: Long) {
        autoTrader.enabled = enabled
        autoTrader.modelId = modelId
        _autoTrading.value = enabled
        _autoStatus.value = if (enabled) "التنفيذ الذاتي مفعّل — النموذج يستطيع فتح صفقات ضمن حد الثقة" else "التنفيذ الذاتي متوقف"
        if (enabled) startLivePolling()
    }

    // كلا الموفرين متاحان — الاختيار من الإعدادات
    private val twelveData = TwelveDataClient(apiKeyProvider = { app.settings.twelveDataApiKey })
    private val binance = BinanceWebSocket()

    private val _portfolio = kotlinx.coroutines.flow.MutableStateFlow(Portfolio.empty())
    val portfolio: kotlinx.coroutines.flow.StateFlow<Portfolio> = _portfolio
    private val _backtestProgress = kotlinx.coroutines.flow.MutableStateFlow(0f)
    val backtestProgress: kotlinx.coroutines.flow.StateFlow<Float> = _backtestProgress
    private val _backtestResult = kotlinx.coroutines.flow.MutableStateFlow<BacktestResult?>(null)
    val backtestResult: kotlinx.coroutines.flow.StateFlow<BacktestResult?> = _backtestResult
    private val _tradingCandles = kotlinx.coroutines.flow.MutableStateFlow<List<Candle>>(emptyList())
    val tradingCandles: kotlinx.coroutines.flow.StateFlow<List<Candle>> = _tradingCandles
    private val _wsConnected = kotlinx.coroutines.flow.MutableStateFlow(false)
    val wsConnected: kotlinx.coroutines.flow.StateFlow<Boolean> = _wsConnected
    private val _trades = kotlinx.coroutines.flow.MutableStateFlow<List<Trade>>(emptyList())
    val trades: kotlinx.coroutines.flow.StateFlow<List<Trade>> = _trades

    /** المزود الحالي: "twelvedata" أو "binance" */
    val dataProvider get() = app.settings.dataProvider
    /** رمز التداول من الإعدادات (XAU/USD افتراضياً للذهب، أو BTCUSDT لـ Binance) */
    val symbol get() = app.settings.tradingSymbol
    /** الفريمات الأربعة المدعومة */
    val supportedTimeframes get() = twelveData.supportedTimeframes

    // بيانات الفريمات — موحّدة من كلا المصدرين
    private val _candlesByTimeframe = kotlinx.coroutines.flow.MutableStateFlow<Map<Timeframe, List<Candle>>>(emptyMap())
    val candlesByTimeframe: kotlinx.coroutines.flow.StateFlow<Map<Timeframe, List<Candle>>> = _candlesByTimeframe

    private val _status = kotlinx.coroutines.flow.MutableStateFlow("غير متصل")
    val dataStatus: kotlinx.coroutines.flow.StateFlow<String> = _status

    private val _lastUpdate = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val lastUpdate: kotlinx.coroutines.flow.StateFlow<Long> = _lastUpdate

    private val pollingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var autoTickJob: Job? = null
    @Volatile private var polling = false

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
        twelveData.stopPolling()
        polling = true
        pollJob = pollingScope.launch {
            _status.value = "جارٍ الجلب الأول…"
            while (polling) {
                val result = twelveData.fetchAllTimeframes(symbol)
                if (result.isSuccess) {
                    _candlesByTimeframe.value = twelveData.candlesByTimeframe.value
                    _lastUpdate.value = System.currentTimeMillis()
                    _status.value = twelveData.status.value + " | كل ${intervalSeconds}ث"
                    // منظومة التعلم الدائرية: خطوة تحليل/تنفيذ/تعلّم مع كل دورة بيانات
                    if (autoTrader.enabled) try { autoTrader.step() } catch (ce: CancellationException) { throw ce } catch (_: Exception) {}
                } else {
                    _status.value = twelveData.status.value
                }
                if (!polling) break
                delay(intervalSeconds * 1000)
            }
        }
    }

    private fun startBinanceStreaming() {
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
        if (autoTickJob == null) {
            autoTickJob = pollingScope.launch {
                while (true) {
                    delay(60_000L)
                    if (autoTrader.enabled) try { autoTrader.step() } catch (ce: CancellationException) { throw ce } catch (_: Exception) {}
                }
            }
        }
    }

    fun disconnectWebSocket() {
        polling = false
        pollJob?.cancel()
        pollJob = null
        if (isBinance()) binance.disconnect()
        else twelveData.stopPolling()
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

    suspend fun startBacktest(
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        onProgress: (Int, Int, Portfolio) -> Unit = { _, _, _ -> }
    ): BacktestResult {
        _backtestProgress.value = 0f
        _backtestResult.value = null
        _trades.value = emptyList()
        _portfolio.value = Portfolio.empty()
        val result = backtestEngine.runBacktest(
            candlesByTimeframe = candlesByTimeframe,
            modelId = modelId,
            symbol = symbol,
            onProgress = { cur, total, p ->
                _backtestProgress.value = if (total > 0) cur.toFloat() / total else 0f
                _portfolio.value = p
                onProgress(cur, total, p)
            },
            onTrade = { t -> _trades.value = _trades.value + t }
        )
        _backtestProgress.value = 1f
        _backtestResult.value = result
        _portfolio.value = Portfolio(
            balance = result.finalBalance, equity = result.finalBalance,
            totalTrades = result.totalTrades, winningTrades = result.winningTrades,
            losingTrades = result.losingTrades, totalPnl = result.totalPnl,
            maxDrawdown = result.maxDrawdown, winRate = result.winRate,
            profitFactor = result.profitFactor, sharpeRatio = result.sharpeRatio
        )
        return result
    }
    suspend fun loadPortfolio(modelId: Long) { val trades = memory.getTrades(modelId); _trades.value = trades; val closed = trades.filter { it.status == TradeStatus.CLOSED }; val balance = if (closed.isNotEmpty()) closed.last().balanceAfter else 10000f; _portfolio.value = Portfolio(balance = balance, equity = balance, openTrade = trades.find { it.status == TradeStatus.OPEN }, totalTrades = closed.size, winningTrades = closed.count { it.pnl > 0 }, losingTrades = closed.count { it.pnl < 0 }, totalPnl = closed.sumOf { it.pnl.toDouble() }.toFloat(), winRate = if (closed.isNotEmpty()) closed.count { it.pnl > 0 }.toFloat() / closed.size else 0f) }
}
