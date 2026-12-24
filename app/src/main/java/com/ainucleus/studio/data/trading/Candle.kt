package com.ainucleus.studio.data.trading

data class Candle(
    val time: Long,
    val open: Float,
    val high: Float,
    val low: Float,
    val close: Float,
    val volume: Float = 0f
) {
    val isGreen: Boolean get() = close >= open
    val body: Float get() = kotlin.math.abs(close - open)
    val upperWick: Float get() = high - kotlin.math.max(open, close)
    val lowerWick: Float get() = kotlin.math.min(open, close) - low
    val range: Float get() = high - low
}

enum class Timeframe(val minutes: Int, val label: String, val binanceInterval: String) {
    M5(5, "5د", "5m"),
    M15(15, "15د", "15m"),
    H1(60, "1س", "1h"),
    H4(240, "4س", "4h");
}
