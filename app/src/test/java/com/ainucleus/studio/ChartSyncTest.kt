package com.ainucleus.studio

import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.ChartCommand
import com.ainucleus.studio.data.trading.ChartSnapshot
import com.ainucleus.studio.data.trading.ChartSync
import com.ainucleus.studio.data.trading.Trade
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSyncTest {

    private fun candle(minute: Long, close: Float = 100f): Candle {
        val hi = maxOf(100f, close) + 1f
        val lo = minOf(100f, close) - 1f
        return Candle(minute * 60_000L, 100f, hi, lo, close)
    }

    private fun trade(
        id: Long,
        entryMin: Long,
        exitMin: Long? = null,
        entryPrice: Float = 100f,
        exitPrice: Float? = null,
        pnl: Float = 0f,
        direction: TradeDirection = TradeDirection.LONG,
        status: TradeStatus = if (exitMin != null) TradeStatus.CLOSED else TradeStatus.OPEN
    ) = Trade(
        id = id,
        modelId = 1L,
        symbol = "X",
        timeframe = "M5",
        entryTime = entryMin * 60_000L,
        entryPrice = entryPrice,
        direction = direction,
        size = 10f,
        exitPrice = exitPrice,
        exitTime = exitMin?.times(60_000L),
        exitReason = if (exitMin != null) "هدف" else null,
        pnl = pnl,
        balanceAfter = 10000f + pnl,
        status = status
    )

    // ===== JSON =====

    @Test
    fun candleJsonUsesSecondsAndFiniteNumbers() {
        val c = Candle(1_700_000_000_000L, 100f, 101.5f, 99.25f, 100.75f)
        val o = JSONObject(ChartSync.candleJson(c))
        assertEquals(1_700_000_000L, o.getLong("time"))
        assertEquals(100.0, o.getDouble("open"), 0.0001)
        assertEquals(101.5, o.getDouble("high"), 0.0001)
        assertEquals(99.25, o.getDouble("low"), 0.0001)
        assertEquals(100.75, o.getDouble("close"), 0.0001)

        val bad = Candle(1_000L, Float.NaN, Float.POSITIVE_INFINITY, 1f, Float.NaN)
        val b = JSONObject(ChartSync.candleJson(bad))
        assertEquals(1L, b.getLong("time"))
        assertEquals(0.0, b.getDouble("open"), 0.0001)
        assertEquals(0.0, b.getDouble("high"), 0.0001)
        assertEquals(1.0, b.getDouble("low"), 0.0001)
        assertEquals(0.0, b.getDouble("close"), 0.0001)

        val arr = JSONArray(ChartSync.candlesJson(listOf(c, candle(2))))
        assertEquals(2, arr.length())
        assertEquals(1_700_000_000L, arr.getJSONObject(0).getLong("time"))
        assertEquals(120L, arr.getJSONObject(1).getLong("time"))
    }

    @Test
    fun markersDerivedFromLedgerForLongAndShort() {
        val trades = listOf(
            trade(1, entryMin = 1, exitMin = 3, entryPrice = 100f, exitPrice = 104f, pnl = 40f),
            trade(
                2, entryMin = 2, exitMin = 4, entryPrice = 105f, exitPrice = 107f, pnl = -20f,
                direction = TradeDirection.SHORT
            ),
            trade(3, entryMin = 5, entryPrice = 101.5f, direction = TradeDirection.SHORT),
            trade(4, entryMin = 6, entryPrice = 99f, direction = TradeDirection.FLAT),
            // مغلقة في الحالة لكن دون وقت خروج: تُعرض علامة الدخول فقط
            trade(5, entryMin = 7, entryPrice = 98f, status = TradeStatus.CLOSED, exitMin = null)
        )
        val arr = JSONArray(ChartSync.markersJson(trades))

        // 4 صفقات غير FLAT: 4 دخول + 2 خروج (الخامسة مغلقة دون وقت خروج)
        assertEquals(6, arr.length())
        val times = (0 until arr.length()).map { arr.getJSONObject(it).getLong("time") }
        assertEquals(times.sorted(), times)

        // LONG مفتوحة ثم مغلقة بربح
        val m0 = arr.getJSONObject(0)
        assertEquals(60L, m0.getLong("time"))
        assertEquals("belowBar", m0.getString("position"))
        assertEquals("#22C55E", m0.getString("color"))
        assertEquals("arrowUp", m0.getString("shape"))
        assertEquals("شراء @ 100.00", m0.getString("text"))

        val m2 = arr.getJSONObject(2) // 180s: إغلاق الصفقة 1 قبل دخول الصفقة 2 (نفس الثانية 120؟ لا)
        // الترتيب الزمني: 60 دخول1، 120 دخول2، 180 إغلاق1، 240 إغلاق2، 300 دخول3، 420 دخول5
        assertEquals(120L, arr.getJSONObject(1).getLong("time"))
        assertEquals("بيع @ 105.00", arr.getJSONObject(1).getString("text"))
        assertEquals("aboveBar", arr.getJSONObject(1).getString("position"))
        assertEquals("#EF4444", arr.getJSONObject(1).getString("color"))
        assertEquals("arrowDown", arr.getJSONObject(1).getString("shape"))

        assertEquals(180L, m2.getLong("time"))
        assertEquals("aboveBar", m2.getString("position"))
        assertEquals("#F59E0B", m2.getString("color"))
        assertEquals("circle", m2.getString("shape"))
        assertEquals("إغلاق +40.00", m2.getString("text"))

        val m3 = arr.getJSONObject(3)
        assertEquals(240L, m3.getLong("time"))
        assertEquals("belowBar", m3.getString("position"))
        assertEquals("#DC2626", m3.getString("color"))
        assertEquals("circle", m3.getString("shape"))
        assertEquals("إغلاق -20.00", m3.getString("text"))

        val m4 = arr.getJSONObject(4)
        assertEquals(300L, m4.getLong("time"))
        assertEquals("بيع @ 101.50", m4.getString("text"))
        assertEquals("arrowDown", m4.getString("shape"))

        val m5 = arr.getJSONObject(5)
        assertEquals(420L, m5.getLong("time"))
        assertEquals("شراء @ 98.00", m5.getString("text"))
    }

    @Test
    fun markersAtSameTimeKeepEntryBeforeExitOrder() {
        // خروج صفقة 1 ودخول صفقة 2 في نفس الثانية: الخروج يأتي أولًا (ترتيب دفتر الصفقات المستقر)
        val trades = listOf(
            trade(1, entryMin = 1, exitMin = 2, pnl = 10f),
            trade(2, entryMin = 2, exitMin = 3, pnl = 5f)
        )
        val arr = JSONArray(ChartSync.markersJson(trades))
        val at2min = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.getLong("time") == 120L }
        assertEquals(2, at2min.size)
        assertEquals("إغلاق +10.00", at2min[0].getString("text"))
        assertEquals("شراء @ 100.00", at2min[1].getString("text"))
    }

    @Test
    fun emptyLedgerYieldsEmptyMarkersArray() {
        assertEquals("[]", ChartSync.markersJson(emptyList()))
    }

    // ===== escape / commands =====

    @Test
    fun escapingAndCommandScriptsAreSafe() {
        assertEquals("a\\'b\\\\c\\nd", ChartSync.escapeJs("a'b\\c\nd"))
        assertEquals("'a\\'b'", ChartSync.jsString("a'b"))

        assertEquals("Android.clearChart()", ChartCommand.Clear.toJs())
        val json = "[{\"t\":\"x'y\"}]"
        assertEquals(
            "Android.setCandles('[{\"t\":\"x\\'y\"}]')",
            ChartCommand.SetCandles(json).toJs()
        )
        assertEquals(
            "Android.appendCandle('[{\"t\":\"x\\'y\"}]')",
            ChartCommand.AppendCandle(json).toJs()
        )
        assertEquals("Android.setMarkers('[]')", ChartCommand.SetMarkers("[]").toJs())
    }

    // ===== diff =====

    @Test
    fun diffFromEmptyToEmptyIsNoOp() {
        val (snap, cmds) = ChartSync.diff(ChartSnapshot(), ChartSnapshot())
        assertTrue(cmds.isEmpty())
        assertEquals(ChartSnapshot(), snap)
    }

    @Test
    fun diffBuildsThenAppendsThenUpdatesLastWindow() {
        val c0 = candle(0)
        val c1 = candle(1)
        val c2 = candle(2)
        var prev = ChartSnapshot()

        // أول تحميل: setCandles فقط (العلامات فارغة في الطرفين)
        val step1 = ChartSync.diff(prev, ChartSnapshot(listOf(c0, c1), "[]"))
        prev = step1.first
        assertEquals(1, step1.second.size)
        assertTrue(step1.second.single() is ChartCommand.SetCandles)

        // شمعة جديدة في النهاية: appendCandle فقط
        val step2 = ChartSync.diff(prev, ChartSnapshot(listOf(c0, c1, c2), "[]"))
        prev = step2.first
        val append = step2.second.single() as ChartCommand.AppendCandle
        assertEquals(120L, JSONObject(append.json).getLong("time"))

        // لا تغيير: لا أوامر
        val step3 = ChartSync.diff(prev, ChartSnapshot(listOf(c0, c1, c2), "[]"))
        assertTrue(step3.second.isEmpty())

        // تحديث آخر شمعة (نفس الوقت، إغلاق مختلف): appendCandle لتحديثها
        val c2b = candle(2, close = 103f)
        val step4 = ChartSync.diff(prev, ChartSnapshot(listOf(c0, c1, c2b), "[]"))
        prev = step4.first
        val update = step4.second.single() as ChartCommand.AppendCandle
        assertEquals(103.0, JSONObject(update.json).getDouble("close"), 0.0001)
        assertEquals(3, prev.candles.size)
        assertEquals(103f, prev.candles.last().close, 0.001f)
        assertEquals(120_000L, prev.candles.last().time)
    }

    @Test
    fun diffEmitsSetMarkersOnlyWhenMarkersChange() {
        val base = ChartSnapshot(listOf(candle(0), candle(1)), "[]")
        val markers = ChartSync.markersJson(listOf(trade(1, entryMin = 1)))
        assertTrue(markers != "[]")

        val step = ChartSync.diff(base, base.copy(markers = markers))
        assertEquals(listOf(ChartCommand.SetMarkers(markers)), step.second)

        // نفس العلامات مع شمعة جديدة: appendCandle فقط دون إعادة إرسال العلامات
        val next = base.copy(candles = base.candles + candle(2), markers = markers)
        val step2 = ChartSync.diff(base.copy(markers = markers), next)
        assertEquals(1, step2.second.size)
        assertTrue(step2.second.single() is ChartCommand.AppendCandle)
    }

    @Test
    fun diffForceResetSendsFullCandlesAndMarkers() {
        val prev = ChartSnapshot(listOf(candle(0), candle(1)), "[]")
        val markers = ChartSync.markersJson(listOf(trade(1, entryMin = 1, exitMin = 2, pnl = 40f)))
        val next = prev.copy(markers = markers)
        val (snap, cmds) = ChartSync.diff(prev, next, forceReset = true)
        assertEquals(next, snap)
        assertEquals(2, cmds.size)
        assertTrue(cmds[0] is ChartCommand.SetCandles)
        assertEquals(ChartCommand.SetMarkers(markers), cmds[1])
    }

    @Test
    fun diffStructuralChangeFallsBackToFullSet() {
        val prev = ChartSnapshot(listOf(candle(0), candle(1), candle(2)), "[]")
        // حُذفت الشمعة الأخيرة (إعادة تشغيل/تغيير بيانات): ليس إلحاقًا ولا تحديثًا للآخرة
        val next = ChartSnapshot(listOf(candle(0), candle(1)), "[]")
        val (_, cmds) = ChartSync.diff(prev, next)
        assertEquals(1, cmds.size)
        assertTrue(cmds.single() is ChartCommand.SetCandles)
        // تغيّرت شمعة قديمة (وليس الأخيرة) مع نفس الحجم: إعادة ضبط كاملة
        val changedOld = ChartSnapshot(listOf(candle(0, close = 99f), candle(1), candle(2)), "[]")
        val (_, cmds2) = ChartSync.diff(prev, changedOld)
        assertTrue(cmds2.single() is ChartCommand.SetCandles)
    }

    @Test
    fun diffClearsChartWhenCandlesBecomeEmpty() {
        val prev = ChartSnapshot(listOf(candle(0)), "[]")
        val (snap, cmds) = ChartSync.diff(prev, ChartSnapshot())
        assertEquals(listOf(ChartCommand.Clear), cmds)
        assertTrue(snap.candles.isEmpty())
        assertEquals("[]", snap.markers)
        // من فارغ إلى فارغ دون forceReset: لا شيء
        val (_, cmds2) = ChartSync.diff(ChartSnapshot(), ChartSnapshot())
        assertTrue(cmds2.isEmpty())
        // forceReset من فارغ إلى فارغ: مسح صريح
        val (_, cmds3) = ChartSync.diff(ChartSnapshot(), ChartSnapshot(), forceReset = true)
        assertEquals(listOf(ChartCommand.Clear), cmds3)
    }

    @Test
    fun snapshotDerivesMarkersFromTrades() {
        val trades = listOf(trade(1, entryMin = 1, exitMin = 2, pnl = 40f))
        val snap = ChartSync.snapshot(listOf(candle(0), candle(1), candle(2)), trades)
        assertEquals(3, snap.candles.size)
        assertTrue(snap.markers.startsWith("["))
        assertFalse(snap.markers == "[]")
        assertEquals(2, JSONArray(snap.markers).length())
    }
}
