package com.ainucleus.studio.data.trading

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.sqrt

/** وضع الباكتيست: تقني سريع بلا LLM أو تحليل بالـ LLM مع سقف استدعاءات. */
enum class BacktestMode { TECHNICAL, LLM }

/** إعدادات الباكتيست — قابلة للاختبار بدون Android. */
data class BacktestConfig(
    val initialBalance: Float = 10000f,
    val riskPerTrade: Float = 0.02f,
    val analysisInterval: Int = 30,
    val maxCandlesPerTimeframe: Int = 50,
    val warmupBars: Int = 20,
    val defaultStopLossPct: Float = 0.02f,
    val defaultTakeProfitPct: Float = 0.04f,
    val minConfidence: Float = 0.5f,
    val minBars: Int = 10,
    val mode: BacktestMode = BacktestMode.LLM,
    /** 0 = بلا سقف؛ يُطبَّق فقط على استدعاءات مزوّد الإشارة (LLM في وضع LLM). */
    val maxSignalCalls: Int = 0,
    /** 0 = بلا سقف؛ سقف استدعاءات توليد الدروس. */
    val maxLessonCalls: Int = 0,
    /** أقل عدد شموع بين تحليلين مُحفَّزين باختراق (0 = بلا قيد). */
    val eventCooldown: Int = 0
)

/**
 * محاكي باكتيست نقي (بدون قاعدة بيانات أو Android) يفصل الحساب عن العرض:
 *  - لا كتابة في Room إطلاقًا: الصفقات والأرباح محاكاة معزولة عن المحفظة الورقية.
 *  - لا نظرة مستقبلية: كل تحليل يرى فقط الشموع المغلقة حتى الشمعة الحالية (`time <= current.time`).
 *  - التنفيذ بسعر إغلاق الشمعة الحقيقية، مع SL/TP من الإشارة إن كانت منطقية وإلا النِسب الافتراضية.
 *  - عند لمس الوقف والهدف في نفس الشمعة يُفترض الوقف أولًا (افتراض متحفظ).
 *  - الفجوة السعرية عبر الوقف تُنفَّذ عند سعر افتتاح الشمعة (أسوأ من الوقف).
 *  - حجم الصفقة يُحسب من المخاطرة الثابتة: (الرصيد × riskPerTrade) ÷ مسافة الوقف.
 *  - `onTrade` يبثّ فتح/تحديث/إغلاق بنفس المعرّف (للعرض الحي)، و`result.trades` صفقات مغلقة فقط.
 */
class BacktestSimulator {

    suspend fun run(
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        config: BacktestConfig = BacktestConfig(),
        signalProvider: suspend (window: Map<Timeframe, List<Candle>>) -> TradeSignal?,
        lessonProvider: suspend (Trade) -> String? = { null },
        onProgress: (Int, Int, Portfolio) -> Unit = { _, _, _ -> },
        onTrade: (Trade) -> Unit = {},
        onEvent: (BacktestEvent) -> Unit = {},
        onCalls: (signalCalls: Int, lessonCalls: Int) -> Unit = { _, _ -> }
    ): BacktestResult {
        currentCoroutineContext().ensureActive()

        // فرز نسخة محلية ضمانًا لعدم الاعتماد على ترتيب الملف أو تعديل الخارج.
        val sortedByTf = candlesByTimeframe.mapValues { (_, cs) -> cs.sortedBy { it.time } }
        val execTf = Timeframe.values().firstOrNull { !sortedByTf[it].isNullOrEmpty() }
        val execCandles = execTf?.let { sortedByTf[it] }.orEmpty()
        if (execTf == null || execCandles.size < 2) return emptyResult(config)

        val maxWindow = config.maxCandlesPerTimeframe.coerceAtLeast(1)
        val warmup = config.warmupBars.coerceAtLeast(1)
        val minBars = config.minBars.coerceAtLeast(1)
        val lastIndex = execCandles.lastIndex
        // نبدأ بعد فترة إحماء كافية؛ إن كانت البيانات أقصر من نافذة الإحماء الكاملة نبدأ من warmupBars.
        val startIndex = if (execCandles.size > maxWindow) maxWindow else warmup.coerceAtMost(lastIndex)
        val interval = config.analysisInterval.coerceAtLeast(1)
        val minConfidence = config.minConfidence.coerceIn(0f, 1f)
        val riskFraction = config.riskPerTrade.coerceIn(0f, 1f)
        val maxSignalCalls = config.maxSignalCalls.coerceAtLeast(0)
        val maxLessonCalls = config.maxLessonCalls.coerceAtLeast(0)
        val cooldown = config.eventCooldown.coerceAtLeast(0)

        var balance = config.initialBalance
        var peakEquity = balance
        var maxDrawdown = 0f
        var openTrade: Trade? = null
        var stopLoss = 0f
        var takeProfit = 0f
        var nextTradeId = 1L
        var lastAnalysisIndex = startIndex - interval
        var failedAnalyses = 0
        var candlesEvaluated = 0
        var signalCalls = 0
        var lessonCalls = 0
        val trades = ArrayList<Trade>()
        val lessons = ArrayList<String>()

        // شموع الإحماء (قبل أول تقييم) تُبثّ كأحداث شارت فقط دون تقييم أو تقدم.
        for (i in 0 until startIndex) {
            currentCoroutineContext().ensureActive()
            onEvent(BacktestEvent.CandleStep(execTf, execCandles[i], i, execCandles.size))
        }
        val initialPortfolio = portfolioOf(balance, balance, null, trades, maxDrawdown)
        onEvent(BacktestEvent.Progress(startIndex, execCandles.size, initialPortfolio))
        onProgress(startIndex, execCandles.size, initialPortfolio)

        for (i in startIndex..lastIndex) {
            currentCoroutineContext().ensureActive()
            val current = execCandles[i]
            candlesEvaluated++
            onEvent(BacktestEvent.CandleStep(execTf, current, i, execCandles.size))
            var closedThisBar = false

            // 1) إدارة الخروج للصفقة المفتوحة من شموع سابقة فقط.
            val open = openTrade
            if (open != null) {
                val exit = checkExit(open, current, stopLoss, takeProfit)
                if (exit != null) {
                    val pnl = Trade.computePnl(open.entryPrice, exit.price, open.size, open.direction)
                    balance += pnl
                    val closed = open.copy(
                        exitPrice = exit.price,
                        exitTime = current.time,
                        exitReason = exit.reason,
                        pnl = pnl,
                        balanceAfter = balance,
                        status = TradeStatus.CLOSED
                    )
                    trades.add(closed)
                    onTrade(closed)
                    onEvent(BacktestEvent.TradeClosed(closed))
                    openTrade = null
                    stopLoss = 0f
                    takeProfit = 0f
                    closedThisBar = true
                    lastAnalysisIndex = i
                    if (maxLessonCalls == 0 || lessonCalls < maxLessonCalls) {
                        lessonCalls++
                        onCalls(signalCalls, lessonCalls)
                        try {
                            val lesson = lessonProvider(closed)
                            if (!lesson.isNullOrBlank()) lessons.add(lesson)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            // فشل تحليل الدرس لا يفسد نتيجة الصفقة
                        }
                    }
                }
            }

            // 2) فحص إشارة دخول جديدة — لا ندخل في شمعة الخروج نفسها ولا في آخر شمعة (لا فائدة زمنية).
            val eventTriggered = i >= LOOKBACK && (i - lastAnalysisIndex) >= cooldown && isBreakout(execCandles, i, current.close)
            val dueForAnalysis = (i - lastAnalysisIndex >= interval) || eventTriggered
            val capReached = maxSignalCalls > 0 && signalCalls >= maxSignalCalls
            if (openTrade == null && !closedThisBar && i < lastIndex && balance > 0f && dueForAnalysis && !capReached) {
                val window = buildWindow(sortedByTf, current.time, maxWindow, minBars)
                if ((window[execTf]?.size ?: 0) >= minBars) {
                    lastAnalysisIndex = i
                    signalCalls++
                    onCalls(signalCalls, lessonCalls)
                    val signal = try {
                        signalProvider(window)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        failedAnalyses++
                        null
                    }
                    if (signal != null && signal.confidence >= minConfidence) {
                        val prepared = prepareOpen(
                            signal = signal,
                            fillPrice = current.close,
                            time = current.time,
                            balance = balance,
                            riskFraction = riskFraction,
                            execTf = execTf,
                            modelId = modelId,
                            symbol = symbol,
                            config = config,
                            tradeId = nextTradeId
                        )
                        if (prepared != null) {
                            openTrade = prepared.trade
                            stopLoss = prepared.sl
                            takeProfit = prepared.tp
                            nextTradeId++
                            onTrade(prepared.trade)
                            onEvent(BacktestEvent.TradeOpened(prepared.trade))
                        }
                    }
                }
            }

            // 3) حقوق الملكية والتراجع الأقصى ثم إشعار التقدم.
            val equity = openTrade?.let { t ->
                balance + Trade.computePnl(t.entryPrice, current.close, t.size, t.direction)
            } ?: balance
            if (equity > peakEquity) peakEquity = equity
            if (peakEquity > 0f) {
                val dd = ((peakEquity - equity) / peakEquity).coerceAtLeast(0f)
                if (dd > maxDrawdown) maxDrawdown = dd
            }
            val progressPortfolio = portfolioOf(balance, equity, openTrade, trades, maxDrawdown)
            onEvent(BacktestEvent.Progress(i + 1, execCandles.size, progressPortfolio))
            onProgress(i + 1, execCandles.size, progressPortfolio)
        }

        currentCoroutineContext().ensureActive()
        // إغلاق إجباري عند نهاية البيانات بسعر إغلاق آخر شمعة.
        openTrade?.let { open ->
            val last = execCandles.last()
            val pnl = Trade.computePnl(open.entryPrice, last.close, open.size, open.direction)
            balance += pnl
            val closed = open.copy(
                exitPrice = last.close,
                exitTime = last.time,
                exitReason = "نهاية الباكتيست",
                pnl = pnl,
                balanceAfter = balance,
                status = TradeStatus.CLOSED
            )
            trades.add(closed)
            onTrade(closed)
            onEvent(BacktestEvent.TradeClosed(closed))
            openTrade = null
            if (maxLessonCalls == 0 || lessonCalls < maxLessonCalls) {
                lessonCalls++
                onCalls(signalCalls, lessonCalls)
                try {
                    val lesson = lessonProvider(closed)
                    if (!lesson.isNullOrBlank()) lessons.add(lesson)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {}
            }
        }

        val winners = trades.count { it.pnl > 0f }
        val losers = trades.count { it.pnl < 0f }
        val grossProfit = trades.filter { it.pnl > 0f }.sumOf { it.pnl.toDouble() }.toFloat()
        val grossLoss = abs(trades.filter { it.pnl < 0f }.sumOf { it.pnl.toDouble() }.toFloat())
        val profitFactor = when {
            grossLoss > 0f -> grossProfit / grossLoss
            grossProfit > 0f -> Float.POSITIVE_INFINITY
            else -> 0f
        }
        val totalPnl = trades.sumOf { it.pnl.toDouble() }.toFloat()
        val winRate = if (trades.isNotEmpty()) winners.toFloat() / trades.size else 0f
        val result = BacktestResult(
            totalTrades = trades.size,
            winningTrades = winners,
            losingTrades = losers,
            totalPnl = totalPnl,
            maxDrawdown = maxDrawdown,
            winRate = winRate,
            profitFactor = profitFactor,
            sharpeRatio = sharpeRatio(trades),
            finalBalance = balance,
            trades = trades.toList(),
            lessons = lessons.toList(),
            failedAnalyses = failedAnalyses,
            candlesEvaluated = candlesEvaluated,
            signalCalls = signalCalls,
            lessonCalls = lessonCalls,
            mode = config.mode
        )
        onEvent(BacktestEvent.Completed(result))
        return result
    }

    private data class PreparedOpen(val trade: Trade, val sl: Float, val tp: Float)

    private fun prepareOpen(
        signal: TradeSignal,
        fillPrice: Float,
        time: Long,
        balance: Float,
        riskFraction: Float,
        execTf: Timeframe,
        modelId: Long,
        symbol: String,
        config: BacktestConfig,
        tradeId: Long
    ): PreparedOpen? {
        if (signal.direction == TradeDirection.FLAT) return null
        if (!fillPrice.isFinite() || fillPrice <= 0f) return null
        val (sl, tp) = levelsFor(signal, fillPrice, config) ?: return null
        val stopDistance = abs(fillPrice - sl)
        if (!stopDistance.isFinite() || stopDistance <= 0f) return null
        val size = (balance * riskFraction) / stopDistance
        if (!size.isFinite() || size <= 0f) return null
        val trade = Trade(
            id = tradeId,
            modelId = modelId,
            symbol = symbol,
            timeframe = execTf.name,
            entryTime = time,
            entryPrice = fillPrice,
            direction = signal.direction,
            size = size,
            balanceAfter = balance,
            status = TradeStatus.OPEN,
            entryReason = signal.reasoning.take(200)
        )
        return PreparedOpen(trade, sl, tp)
    }

    private fun levelsFor(signal: TradeSignal, fill: Float, config: BacktestConfig): Pair<Float, Float>? {
        if (signal.direction == TradeDirection.FLAT) return null
        val slPct = config.defaultStopLossPct.coerceIn(0.0001f, 0.5f)
        val tpPct = config.defaultTakeProfitPct.coerceIn(0.0001f, 1f)
        val minDist = fill * 0.0005f
        val defaultSl = if (signal.direction == TradeDirection.LONG) fill * (1f - slPct) else fill * (1f + slPct)
        val defaultTp = if (signal.direction == TradeDirection.LONG) fill * (1f + tpPct) else fill * (1f - tpPct)

        val rawSl = signal.stopLoss
        val rawTp = signal.takeProfit
        val slValid = rawSl != null && rawSl.isFinite() && rawSl > 0f &&
            (if (signal.direction == TradeDirection.LONG) rawSl < fill - minDist else rawSl > fill + minDist)
        val tpValid = rawTp != null && rawTp.isFinite() && rawTp > 0f &&
            (if (signal.direction == TradeDirection.LONG) rawTp > fill + minDist else rawTp < fill - minDist)
        val sl = if (slValid) rawSl!! else defaultSl
        val tp = if (tpValid) rawTp!! else defaultTp
        if (!sl.isFinite() || !tp.isFinite() || sl <= 0f || tp <= 0f) return null
        return sl to tp
    }

    private fun checkExit(trade: Trade, candle: Candle, sl: Float, tp: Float): Exit? {
        if (trade.direction == TradeDirection.LONG) {
            return when {
                candle.open <= sl -> Exit(candle.open, "وقف خسارة")
                candle.low <= sl -> Exit(sl, "وقف خسارة")
                candle.high >= tp -> Exit(tp, "هدف")
                else -> null
            }
        }
        if (trade.direction == TradeDirection.SHORT) {
            return when {
                candle.open >= sl -> Exit(candle.open, "وقف خسارة")
                candle.high >= sl -> Exit(sl, "وقف خسارة")
                candle.low <= tp -> Exit(tp, "هدف")
                else -> null
            }
        }
        return null
    }

    private data class Exit(val price: Float, val reason: String)

    private fun isBreakout(candles: List<Candle>, index: Int, close: Float): Boolean {
        val from = (index - LOOKBACK).coerceAtLeast(0)
        if (from >= index) return false
        var hi = Float.NEGATIVE_INFINITY
        var lo = Float.POSITIVE_INFINITY
        for (j in from until index) {
            val c = candles[j]
            if (c.high > hi) hi = c.high
            if (c.low < lo) lo = c.low
        }
        return close > hi || close < lo
    }

    private fun buildWindow(
        sorted: Map<Timeframe, List<Candle>>,
        upTo: Long,
        maxWindow: Int,
        minBars: Int
    ): Map<Timeframe, List<Candle>> {
        val out = LinkedHashMap<Timeframe, List<Candle>>()
        for (tf in Timeframe.values()) {
            val cs = sorted[tf] ?: continue
            val w = cs.filter { it.time <= upTo }.takeLast(maxWindow)
            if (w.size >= minBars) out[tf] = w
        }
        return out
    }

    private fun portfolioOf(
        balance: Float,
        equity: Float,
        openTrade: Trade?,
        trades: List<Trade>,
        maxDrawdown: Float
    ): Portfolio {
        val winners = trades.count { it.pnl > 0f }
        val losers = trades.count { it.pnl < 0f }
        val grossProfit = trades.filter { it.pnl > 0f }.sumOf { it.pnl.toDouble() }.toFloat()
        val grossLoss = abs(trades.filter { it.pnl < 0f }.sumOf { it.pnl.toDouble() }.toFloat())
        return Portfolio(
            balance = balance,
            equity = equity,
            openTrade = openTrade,
            totalTrades = trades.size,
            winningTrades = winners,
            losingTrades = losers,
            totalPnl = trades.sumOf { it.pnl.toDouble() }.toFloat(),
            maxDrawdown = maxDrawdown,
            winRate = if (trades.isNotEmpty()) winners.toFloat() / trades.size else 0f,
            profitFactor = when {
                grossLoss > 0f -> grossProfit / grossLoss
                grossProfit > 0f -> Float.POSITIVE_INFINITY
                else -> 0f
            }
        )
    }

    private fun sharpeRatio(trades: List<Trade>): Float {
        if (trades.size < 2) return 0f
        val returns = trades.mapNotNull { t ->
            val prior = t.balanceAfter - t.pnl
            if (prior > 0f && t.pnl.isFinite()) (t.pnl / prior).toDouble() else null
        }
        if (returns.size < 2) return 0f
        val mean = returns.average()
        val variance = returns.sumOf { (it - mean) * (it - mean) } / (returns.size - 1)
        if (variance <= 1e-12) return 0f
        return (mean / sqrt(variance) * sqrt(returns.size.toDouble())).toFloat()
    }

    private fun emptyResult(config: BacktestConfig) = BacktestResult(
        totalTrades = 0,
        winningTrades = 0,
        losingTrades = 0,
        totalPnl = 0f,
        maxDrawdown = 0f,
        winRate = 0f,
        profitFactor = 0f,
        sharpeRatio = 0f,
        finalBalance = config.initialBalance,
        trades = emptyList(),
        mode = config.mode
    )

    companion object {
        const val LOOKBACK = 20
    }
}
