package com.ainucleus.studio.data.trading

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * محرك إشارات تقني نقي (بلا LLM وبلا Android) للباكتيست السريع:
 *  - يختار فريم التنفيذ (M5 إن وُجد) ويستخدم الفريم الأعلى المتاح كتأكيد اتجاه.
 *  - الاستراتيجية: ترتيب متوسطات EMA (8/21) + RSI(14) + اختراق نطاق 10 شموع + ATR للوقف والهدف.
 *  - لا نظرة مستقبلية: يقرأ فقط الشموع المغلقة الموجودة في النافذة الزمنية المُمرَّرة.
 *  - حتمي بالكامل: نفس النافذة تعطي نفس الإشارة.
 */
class TechnicalSignalEngine(
    private val emaFastPeriod: Int = 8,
    private val emaSlowPeriod: Int = 21,
    private val rsiPeriod: Int = 14,
    private val atrPeriod: Int = 14,
    private val breakoutLookback: Int = 10,
    private val minConfidence: Float = 0.55f,
    private val atrStopMult: Float = 1.5f,
    private val atrTargetMult: Float = 2.5f
) {
    /** عدد الشموع الدنيا المطلوبة على فريم التنفيذ قبل إصدار أي إشارة. */
    val minBarsRequired: Int get() = max(emaSlowPeriod, max(rsiPeriod, atrPeriod)) + 2

    fun analyze(window: Map<Timeframe, List<Candle>>, symbol: String = ""): TradeSignal? {
        val execTf = Timeframe.values().firstOrNull { (window[it]?.size ?: 0) > 0 } ?: return null
        val candles = window[execTf].orEmpty()
        if (candles.size < minBarsRequired) return null

        val closes = candles.map { it.close }
        if (closes.any { !it.isFinite() || it <= 0f }) return null
        val fast = emaLast(closes, emaFastPeriod)
        val slow = emaLast(closes, emaSlowPeriod)
        if (!fast.isFinite() || !slow.isFinite()) return null

        val last = candles.last()
        val close = last.close
        val rsi = rsi(closes, rsiPeriod) ?: return null
        val atr = atr(candles, atrPeriod) ?: return null
        if (!atr.isFinite() || atr <= 0f) return null

        val from = (candles.size - 1 - breakoutLookback).coerceAtLeast(0)
        var prevHigh = Float.NEGATIVE_INFINITY
        var prevLow = Float.POSITIVE_INFINITY
        for (j in from until candles.size - 1) {
            prevHigh = max(prevHigh, candles[j].high)
            prevLow = min(prevLow, candles[j].low)
        }
        val breakoutUp = prevHigh.isFinite() && close > prevHigh
        val breakoutDown = prevLow.isFinite() && close < prevLow

        val trendUp = fast > slow && close > slow
        val trendDown = fast < slow && close < slow
        val longSignal = trendUp && rsi in 45f..82f && (breakoutUp || fast > slow * 1.0005f)
        val shortSignal = trendDown && rsi in 18f..55f && (breakoutDown || fast < slow * 0.9995f)
        if (!longSignal && !shortSignal) return null

        val long = longSignal && (!shortSignal || fast > slow)
        val htfTrend = higherTimeframeTrend(window, execTf)
        val dirSign = if (long) 1 else -1

        var confidence = 0.55f
        if (long && breakoutUp) confidence += 0.15f
        if (!long && breakoutDown) confidence += 0.15f
        if (long && rsi in 50f..70f) confidence += 0.10f
        if (!long && rsi in 30f..50f) confidence += 0.10f
        if (htfTrend == dirSign) confidence += 0.10f
        else if (htfTrend != 0) confidence -= 0.10f
        confidence = confidence.coerceIn(0.05f, 0.95f)
        if (confidence < minConfidence.coerceIn(0f, 1f)) return null

        val stopDist = atr * atrStopMult.coerceAtLeast(0.2f)
        val targetDist = atr * atrTargetMult.coerceAtLeast(0.2f)
        if (!stopDist.isFinite() || !targetDist.isFinite() || stopDist <= 0f || targetDist <= 0f) return null
        val minFloor = close * 0.001f

        return if (long) {
            val sl = (close - stopDist).coerceAtLeast(minFloor)
            val tp = close + targetDist
            TradeSignal(
                direction = TradeDirection.LONG,
                confidence = confidence,
                reasoning = buildString {
                    append("إشارة فنية: اتجاه صاعد EMA$emaFastPeriod>EMA$emaSlowPeriod، RSI=${rsi.toInt()}، ATR=${fmt(atr)}")
                    if (breakoutUp) append("، اختراق قمة $breakoutLookback شموع")
                    if (htfTrend == 1) append("، تأكيد الفريم الأعلى")
                    if (symbol.isNotBlank()) append(" [$symbol]")
                },
                entryPrice = close,
                stopLoss = sl,
                takeProfit = tp,
                toolsUsed = listOf("technical")
            )
        } else {
            val sl = close + stopDist
            val tp = (close - targetDist).coerceAtLeast(minFloor)
            TradeSignal(
                direction = TradeDirection.SHORT,
                confidence = confidence,
                reasoning = buildString {
                    append("إشارة فنية: اتجاه هابط EMA$emaFastPeriod<EMA$emaSlowPeriod، RSI=${rsi.toInt()}، ATR=${fmt(atr)}")
                    if (breakoutDown) append("، كسر قاع $breakoutLookback شموع")
                    if (htfTrend == -1) append("، تأكيد الفريم الأعلى")
                    if (symbol.isNotBlank()) append(" [$symbol]")
                },
                entryPrice = close,
                stopLoss = sl,
                takeProfit = tp,
                toolsUsed = listOf("technical")
            )
        }
    }

    private fun higherTimeframeTrend(window: Map<Timeframe, List<Candle>>, execTf: Timeframe): Int {
        val candidates = when (execTf) {
            Timeframe.M5 -> listOf(Timeframe.M15, Timeframe.H1, Timeframe.H4)
            Timeframe.M15 -> listOf(Timeframe.H1, Timeframe.H4)
            Timeframe.H1 -> listOf(Timeframe.H4)
            Timeframe.H4 -> emptyList()
        }
        for (tf in candidates) {
            val cs = window[tf] ?: continue
            if (cs.size < emaSlowPeriod + 1) continue
            val closes = cs.map { it.close }
            if (closes.any { !it.isFinite() || it <= 0f }) continue
            val f = emaLast(closes, emaFastPeriod)
            val s = emaLast(closes, emaSlowPeriod)
            if (f.isFinite() && s.isFinite() && f != s) return if (f > s) 1 else -1
        }
        return 0
    }

    companion object {
        /** EMA بسيطة ببذرة أول إغلاق؛ تعيد آخر قيمة. */
        fun emaLast(values: List<Float>, period: Int): Float {
            if (values.isEmpty() || period <= 0) return Float.NaN
            val k = 2f / (period + 1f)
            var e = values[0]
            for (i in 1 until values.size) e = values[i] * k + e * (1f - k)
            return e
        }

        /** RSI بسيط (متوسط المكاسب/الخسائر على آخر period تغييراً) — null إن تعذّر. */
        fun rsi(closes: List<Float>, period: Int): Float? {
            if (period <= 0 || closes.size < period + 1) return null
            var gains = 0f
            var losses = 0f
            val start = closes.size - period
            for (i in start until closes.size) {
                val diff = closes[i] - closes[i - 1]
                if (diff >= 0f) gains += diff else losses -= diff
            }
            if (gains == 0f && losses == 0f) return 50f
            if (losses == 0f) return 100f
            val rs = gains / losses
            return 100f - (100f / (1f + rs))
        }

        /** ATR بسيط: متوسط المدى الحقيقي على آخر period شموع — null إن تعذّر. */
        fun atr(candles: List<Candle>, period: Int): Float? {
            if (period <= 0 || candles.size < period + 1) return null
            var sum = 0f
            val start = candles.size - period
            for (i in start until candles.size) {
                val c = candles[i]
                val prevClose = candles[i - 1].close
                val tr = max(c.high - c.low, max(abs(c.high - prevClose), abs(c.low - prevClose)))
                if (!tr.isFinite()) return null
                sum += tr
            }
            return sum / period
        }

        /** درس تقني محلي يُحفظ مع الصفقة المغلقة في الباكتيست التقني (بدون LLM). */
        fun technicalLesson(trade: Trade): String {
            val dir = if (trade.direction == TradeDirection.LONG) "شراء" else "بيع"
            val resultText = when (trade.exitReason) {
                "هدف" -> "بلغ الهدف"
                "وقف خسارة" -> "ضرب وقف الخسارة"
                "نهاية الباكتيست" -> "أُغلقت عند نهاية البيانات"
                else -> trade.exitReason ?: "إغلاق"
            }
            val outcome = if (trade.pnl >= 0f) "ربح" else "خسارة"
            return "درس تقني [$dir ${trade.timeframe}]: $resultText — $outcome ${fmt(trade.pnl)} (دخول ${fmt(trade.entryPrice)}، خروج ${fmt(trade.exitPrice ?: 0f)})"
        }

        private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)
    }
}
