package com.ainucleus.studio

import com.ainucleus.studio.data.tools.FibonacciTool
import com.ainucleus.studio.data.tools.PivotPointsTool
import com.ainucleus.studio.data.tools.ToolRegistry
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.ChartVisualizer
import com.ainucleus.studio.data.trading.SwingDetector
import com.ainucleus.studio.data.trading.Trade
import com.ainucleus.studio.data.trading.TradeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradingTest {
    @Test fun tradePnlCalculation() {
        val pnlLong = Trade.computePnl(100f, 110f, 10f, TradeDirection.LONG)
        assertEquals(100f, pnlLong, 0.01f)
        val pnlShort = Trade.computePnl(100f, 90f, 10f, TradeDirection.SHORT)
        assertEquals(100f, pnlShort, 0.01f)
        assertEquals(0f, Trade.computePnl(100f, 110f, 10f, TradeDirection.FLAT), 0.0001f)
    }

    @Test fun swingDetectionWorks() {
        val candles = listOf(
            Candle(1, 100f, 105f, 95f, 102f, 1000f),
            Candle(2, 102f, 108f, 100f, 106f, 1200f),
            Candle(3, 106f, 110f, 104f, 108f, 1500f),
            Candle(4, 108f, 109f, 100f, 102f, 1100f),
            Candle(5, 102f, 106f, 99f, 104f, 1300f),
            Candle(6, 104f, 112f, 103f, 110f, 1600f),
            Candle(7, 110f, 115f, 108f, 112f, 1400f),
            Candle(8, 112f, 113f, 105f, 107f, 1200f),
            Candle(9, 107f, 110f, 103f, 105f, 1000f),
            Candle(10, 105f, 108f, 100f, 103f, 900f)
        )
        val swings = SwingDetector().detectSwings(candles, window = 2)
        assertTrue(swings.isNotEmpty())
        assertTrue(swings.any { it.type == SwingDetector.SwingType.HIGH })
        assertTrue(swings.any { it.type == SwingDetector.SwingType.LOW })
    }

    @Test fun fibonacciToolWorks() {
        val tool = FibonacciTool()
        val result = tool.execute(mapOf("high" to "45200", "low" to "44800"))
        assertTrue(result.success)
        val expected618 = 45200f - (45200f - 44800f) * 0.618f
        assertEquals(expected618, result.data["0.618"] as Float, 0.1f)
    }

    @Test fun pivotPointsCalculation() {
        val tool = PivotPointsTool()
        val result = tool.execute(mapOf("high" to "100", "low" to "90", "close" to "95"))
        assertTrue(result.success)
        val expectedPP = (100f + 90f + 95f) / 3f
        assertEquals(expectedPP, result.data["PP"] as Float, 0.01f)
    }

    @Test fun toolRegistryParseCall() {
        val text = """تحليل... TOOL: fibonacci(high=45200, low=44800)"""
        val call = ToolRegistry.parseToolCall(text)
        assertNotNull(call)
        assertEquals("fibonacci", call!!.name)
        assertEquals("45200", call.args["high"])
    }

    @Test fun hierarchicalContextIsCompactPerTimeframe() {
        val candles = listOf(
            Candle(1, 100f, 106f, 96f, 102f), Candle(2, 102f, 108f, 98f, 104f),
            Candle(3, 104f, 110f, 100f, 106f), Candle(4, 106f, 112f, 102f, 108f),
            Candle(5, 108f, 114f, 104f, 110f), Candle(6, 110f, 120f, 102f, 112f),
            Candle(7, 104f, 106f, 80f, 88f), Candle(8, 88f, 98f, 86f, 96f)
        )
        val ctx = com.ainucleus.studio.data.trading.HierarchicalContextBuilder()
            .buildFullContext(mapOf(com.ainucleus.studio.data.trading.Timeframe.M5 to candles), "XAU/USD")
        assertTrue(ctx.contains("رمز: XAU/USD"))
        assertTrue(ctx.contains("[5د] إغلاق=96.0 أعلى=120.0 أدنى=80.0"))
        // سطر واحد للفريم بدل عدة أسطر
        assertEquals(2, ctx.trim().lines().size)
        assertTrue(ctx.length < 180)
    }

    @Test fun reactOutputTokenLimitIsCompact() {
        assertTrue(com.ainucleus.studio.data.trading.ReActEngine.MAX_OUTPUT_TOKENS <= 128)
    }

    @Test fun chartVisualizerSupportResistance() {
        // قمة واضحة عند 120 وقاع واضح عند 80 مع نافذة 5 شموع
        val candles = listOf(
            Candle(1, 100f, 106f, 96f, 102f), Candle(2, 102f, 108f, 98f, 104f),
            Candle(3, 104f, 110f, 100f, 106f), Candle(4, 106f, 112f, 102f, 108f),
            Candle(5, 108f, 114f, 104f, 110f), Candle(6, 110f, 120f, 102f, 112f),
            Candle(7, 104f, 106f, 80f, 88f), Candle(8, 88f, 98f, 86f, 96f),
            Candle(9, 96f, 104f, 92f, 100f), Candle(10, 100f, 108f, 94f, 102f),
            Candle(11, 102f, 110f, 96f, 104f), Candle(12, 104f, 112f, 98f, 106f)
        )
        val (support, resistance) = ChartVisualizer().supportResistance(candles)
        assertTrue(support.isNotEmpty())
        assertTrue(resistance.isNotEmpty())
    }
}
