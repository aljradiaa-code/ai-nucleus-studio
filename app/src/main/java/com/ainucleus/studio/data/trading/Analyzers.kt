package com.ainucleus.studio.data.trading

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class SwingDetector {
    /** يكتشف القمم والقيعان في نافذة بحجم window */
    fun detectSwings(candles: List<Candle>, window: Int = 5): List<Swing> {
        val swings = mutableListOf<Swing>()
        if (candles.size < window * 2 + 1) return swings
        for (i in window until candles.size - window) {
            val c = candles[i]
            val isHigh = (i - window..i + window).all { j -> candles[j].high <= c.high }
            val isLow = (i - window..i + window).all { j -> candles[j].low >= c.low }
            if (isHigh) swings.add(Swing(i, c.time, c.high, SwingType.HIGH))
            if (isLow) swings.add(Swing(i, c.time, c.low, SwingType.LOW))
        }
        return swings
    }

    data class Swing(val index: Int, val time: Long, val price: Float, val type: SwingType)
    enum class SwingType { HIGH, LOW }
}

class PatternDetector {
    /** يكتشف نموذج ABCD */
    fun detectAbcd(candles: List<Candle>): List<AbcdPattern> {
        val patterns = mutableListOf<AbcdPattern>()
        val swings = SwingDetector().detectSwings(candles)
        if (swings.size < 4) return patterns
        for (i in 0 until swings.size - 3) {
            val a = swings[i]; val b = swings[i + 1]; val c = swings[i + 2]; val d = swings[i + 3]
            if (a.type == SwingDetector.SwingType.LOW && b.type == SwingDetector.SwingType.HIGH &&
                c.type == SwingDetector.SwingType.LOW && d.type == SwingDetector.SwingType.HIGH) {
                val ab = abs(b.price - a.price); val cd = abs(d.price - c.price)
                val ratio = if (ab > 0) cd / ab else 0f
                if (ratio in 0.6f..1.6f) {
                    patterns.add(AbcdPattern(a, b, c, d, ratio))
                }
            }
        }
        return patterns
    }

    data class AbcdPattern(
        val a: SwingDetector.Swing,
        val b: SwingDetector.Swing,
        val c: SwingDetector.Swing,
        val d: SwingDetector.Swing,
        val cdAbRatio: Float
    )
}

class ChartVisualizer {
    /** يحسب مستويات الدعم والمقاومة من القمم والقيعان */
    fun supportResistance(candles: List<Candle>): Pair<List<Float>, List<Float>> {
        if (candles.isEmpty()) return emptyList<Float>() to emptyList<Float>()
        val swings = SwingDetector().detectSwings(candles)
        val highs = swings.filter { it.type == SwingDetector.SwingType.HIGH }.map { it.price }
        val lows = swings.filter { it.type == SwingDetector.SwingType.LOW }.map { it.price }
        val support = clusterLevels(lows)
        val resistance = clusterLevels(highs)
        return support to resistance
    }

    private fun clusterLevels(prices: List<Float>, tolerance: Float = 0.002f): List<Float> {
        if (prices.isEmpty()) return emptyList()
        val sorted = prices.sorted()
        val clusters = mutableListOf<MutableList<Float>>()
        for (p in sorted) {
            val last = clusters.lastOrNull()
            if (last != null && abs(p - last.first()) / p < tolerance) last.add(p)
            else clusters.add(mutableListOf(p))
        }
        return clusters.map { it.average().toFloat() }
    }
}
