package com.ainucleus.studio.data.trading

import java.util.Locale
import kotlin.math.abs

/** لقطة حالة الشارت: الشموع المعروضة + بصمة العلامات المشتقة من دفتر الصفقات. */
data class ChartSnapshot(
    val candles: List<Candle> = emptyList(),
    val markers: String = "[]"
)

/** أمر قابل للتنفيذ على جسر JavaScript في chart.html. */
sealed interface ChartCommand {
    data class SetCandles(val json: String) : ChartCommand
    data class AppendCandle(val json: String) : ChartCommand
    data class SetMarkers(val json: String) : ChartCommand
    object Clear : ChartCommand

    fun toJs(): String = when (this) {
        is SetCandles -> "Android.setCandles('${ChartSync.escapeJs(json)}')"
        is AppendCandle -> "Android.appendCandle('${ChartSync.escapeJs(json)}')"
        is SetMarkers -> "Android.setMarkers('${ChartSync.escapeJs(json)}')"
        Clear -> "Android.clearChart()"
    }
}

/**
 * منطق نقٍ لمزامنة الشارت (بدون Android/WebView):
 *  - يبني JSON للشموع والعلامات (Markers) وفق صيغة Lightweight Charts.
 *  - يحسب أقل عدد من الأوامر بين لقطتين: إعادة ضبط كاملة، إلحاق شمعة، تحديث آخر شمعة، أو تحديث العلامات فقط.
 *  - العلامات مشتقة من دفتر الصفقات ([Trade]) وليست مصدر حقيقة مستقلًا.
 */
object ChartSync {
    private const val GREEN = "#22C55E"
    private const val RED = "#EF4444"
    private const val AMBER = "#F59E0B"
    private const val RED_DARK = "#DC2626"

    fun snapshot(candles: List<Candle>, trades: List<Trade>): ChartSnapshot =
        ChartSnapshot(candles = candles, markers = markersJson(trades))

    fun escapeJs(raw: String): String =
        raw.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")

    fun jsString(raw: String): String = "'${escapeJs(raw)}'"

    fun candlesJson(candles: List<Candle>): String =
        candles.joinToString(prefix = "[", postfix = "]", separator = ",") { candleJson(it) }

    fun candleJson(c: Candle): String {
        // Lightweight Charts يتطلب الوقت بالثواني
        val t = c.time / 1000
        return "{\"time\":$t,\"open\":${num(c.open)},\"high\":${num(c.high)},\"low\":${num(c.low)},\"close\":${num(c.close)}}"
    }

    private fun num(v: Float): String = if (v.isFinite()) v.toString() else "0"

    private fun price(v: Float): String =
        if (v.isFinite()) String.format(Locale.US, "%.2f", v) else "—"

    private fun jsonText(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")

    private data class Marker(
        val time: Long,
        val position: String,
        val color: String,
        val shape: String,
        val text: String
    )

    /**
     * علامات الشارت من دفتر الصفقات:
     *  - دخول LONG: سهم صاعد أخضر أسفل الشمعة | دخول SHORT: سهم هابط أحمر أعلى الشمعة.
     *  - إغلاق LONG: دائرة أعلى الشمعة | إغلاق SHORT: دائرة أسفل الشمعة (ذهبية للربح/حمراء للخسارة).
     * مرتبة تصاعديًا بالزمن (مطلوب لـ Lightweight Charts).
     */
    fun markersJson(trades: List<Trade>): String {
        val markers = ArrayList<Marker>()
        for (t in trades) {
            if (t.direction == TradeDirection.FLAT) continue
            val isLong = t.direction == TradeDirection.LONG
            val entrySec = (t.entryTime / 1000).coerceAtLeast(0L)
            markers += Marker(
                time = entrySec,
                position = if (isLong) "belowBar" else "aboveBar",
                color = if (isLong) GREEN else RED,
                shape = if (isLong) "arrowUp" else "arrowDown",
                text = (if (isLong) "شراء @" else "بيع @") + " " + price(t.entryPrice)
            )
            val exitTime = t.exitTime
            if (t.status == TradeStatus.CLOSED && exitTime != null) {
                val win = t.pnl >= 0f
                val sign = if (t.pnl >= 0f) "+" else "-"
                markers += Marker(
                    time = (exitTime / 1000).coerceAtLeast(0L),
                    position = if (isLong) "aboveBar" else "belowBar",
                    color = if (win) AMBER else RED_DARK,
                    shape = "circle",
                    text = "إغلاق $sign${price(abs(t.pnl))}"
                )
            }
        }
        // sortedBy مستقر (TimSort) فيحافظ على ترتيب الدخول ثم الخروج عند تساوي الوقت.
        val sorted = markers.sortedBy { it.time }
        return sorted.joinToString(prefix = "[", postfix = "]", separator = ",") { m ->
            "{\"time\":${m.time},\"position\":\"${m.position}\",\"color\":\"${m.color}\",\"shape\":\"${m.shape}\",\"text\":\"${jsonText(m.text)}\"}"
        }
    }

    /**
     * يحسب الأوامر اللازمة للانتقال من [prev] إلى [next]:
     *  - قائمة فارغة: مسح الشارت إن كان غير فارغ.
     *  - [forceReset] أو اختلاف البنية: setCandles كامل.
     *  - شمعة جديدة في النهاية: appendCandle (تحديث تزايدي).
     *  - تغيّر آخر شمعة فقط (نفس الوقت): appendCandle لتحديثها.
     *  - العلامات: setMarkers عند تغيّرها أو عند إعادة الضبط.
     */
    fun diff(
        prev: ChartSnapshot,
        next: ChartSnapshot,
        forceReset: Boolean = false
    ): Pair<ChartSnapshot, List<ChartCommand>> {
        if (next.candles.isEmpty()) {
            val commands = if (forceReset || prev.candles.isNotEmpty() || prev.markers != "[]") {
                listOf(ChartCommand.Clear)
            } else emptyList()
            return ChartSnapshot(emptyList(), "[]") to commands
        }

        val commands = ArrayList<ChartCommand>(2)
        val prevC = prev.candles
        val nextC = next.candles

        var prefix = 0
        val minSize = minOf(prevC.size, nextC.size)
        while (prefix < minSize && prevC[prefix] == nextC[prefix]) prefix++

        when {
            forceReset || prevC.isEmpty() -> commands += ChartCommand.SetCandles(candlesJson(nextC))
            prefix == nextC.size && nextC.size == prevC.size -> Unit // لا تغيير
            prefix == prevC.size && nextC.size == prevC.size + 1 ->
                commands += ChartCommand.AppendCandle(candleJson(nextC.last()))
            prefix == prevC.size - 1 && nextC.size == prevC.size && prevC.last().time == nextC.last().time ->
                commands += ChartCommand.AppendCandle(candleJson(nextC.last()))
            else -> commands += ChartCommand.SetCandles(candlesJson(nextC))
        }

        if (forceReset || next.markers != prev.markers) {
            commands += ChartCommand.SetMarkers(next.markers)
        }
        return next to commands
    }
}
