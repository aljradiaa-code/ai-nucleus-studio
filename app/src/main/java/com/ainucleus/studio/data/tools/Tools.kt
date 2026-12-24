package com.ainucleus.studio.data.tools

import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.ChartVisualizer
import com.ainucleus.studio.data.trading.PatternDetector
import kotlin.math.abs

class AbcdTool : Tool {
    override val name = "abcd"
    override val description = "يكتشف نموذج ABCD من شموع الأسعار."

    override fun execute(input: Map<String, String>): ToolResult {
        val candlesJson = input["candles"] ?: return ToolResult(false, "candles مطلوبة")
        val candles = parseCandles(candlesJson)
        val patterns = PatternDetector().detectAbcd(candles)
        val out = if (patterns.isEmpty()) "لا يوجد نموذج ABCD"
        else patterns.joinToString("\n") { "ABCD نسبة CD/AB=${it.cdAbRatio}" }
        return ToolResult(true, out)
    }

    fun parseCandles(s: String): List<Candle> {
        return s.split(";").mapNotNull { line ->
            val p = line.split(",")
            if (p.size < 5) null
            else try { Candle(p[0].toLong(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), p[4].toFloat()) } catch (_: Exception) { null }
        }
    }
}

class PivotPointsTool : Tool {
    override val name = "pivot_points"
    override val description = "يحسب نقاط البيفوت الكلاسيكية (PP, R1, R2, S1, S2)."

    override fun execute(input: Map<String, String>): ToolResult {
        val high = input["high"]?.toFloatOrNull() ?: return ToolResult(false, "high مطلوب")
        val low = input["low"]?.toFloatOrNull() ?: return ToolResult(false, "low مطلوب")
        val close = input["close"]?.toFloatOrNull() ?: return ToolResult(false, "close مطلوب")
        val pp = (high + low + close) / 3f
        val r1 = 2 * pp - low; val s1 = 2 * pp - high
        val r2 = pp + (high - low); val s2 = pp - (high - low)
        return ToolResult(true, "PP=$pp, R1=$r1, R2=$r2, S1=$s1, S2=$s2",
            mapOf("PP" to pp, "R1" to r1, "R2" to r2, "S1" to s1, "S2" to s2))
    }
}

class SupportResistanceTool : Tool {
    override val name = "support_resistance"
    override val description = "يحسب مستويات الدعم والمقاومة من القمم والقيعان."

    override fun execute(input: Map<String, String>): ToolResult {
        val candlesJson = input["candles"] ?: return ToolResult(false, "candles مطلوبة")
        val candles = AbcdTool().parseCandles(candlesJson)
        val (support, resistance) = ChartVisualizer().supportResistance(candles)
        val out = buildString {
            support.take(3).forEach { append("دعم: $it\n") }
            resistance.take(3).forEach { append("مقاومة: $it\n") }
        }
        return ToolResult(true, out.trim())
    }
}

class OrderBlocksTool : Tool {
    override val name = "order_blocks"
    override val description = "يكتشف بلوكات الأوامر (مناطق عرضية من الشموع المتتالية)."

    override fun execute(input: Map<String, String>): ToolResult {
        val candlesJson = input["candles"] ?: return ToolResult(false, "candles مطلوبة")
        val candles = AbcdTool().parseCandles(candlesJson)
        // بسيط: يبحث عن 3 شموع متتالية بنفس الاتجاه (كتلة طلب/عرض)
        val blocks = mutableListOf<String>()
        for (i in 2 until candles.size) {
            val a = candles[i - 2]; val b = candles[i - 1]; val c = candles[i]
            if (a.isGreen && b.isGreen && c.isGreen) blocks.add("طلب صاعد عند ${c.close}")
            else if (!a.isGreen && !b.isGreen && !c.isGreen) blocks.add("عرض هابط عند ${c.close}")
        }
        val out = if (blocks.isEmpty()) "لا توجد بلوكات" else blocks.joinToString("\n")
        return ToolResult(true, out)
    }
}

object ToolRegistry {
    val tools: List<Tool> = listOf(
        FibonacciTool(),
        AbcdTool(),
        PivotPointsTool(),
        SupportResistanceTool(),
        OrderBlocksTool()
    )

    fun availableToolsDescription(): String =
        tools.joinToString("\n") { t -> "- ${t.name}: ${t.description}" }

    fun parseToolCall(text: String): ToolCall? {
        val regex = Regex("TOOL:\\s*(\\w+)\\s*\\(([^)]*)\\)", RegexOption.IGNORE_CASE)
        val m = regex.find(text) ?: return null
        val name = m.groupValues[1]
        val argsStr = m.groupValues[2]
        val args = if (argsStr.isBlank()) emptyMap()
        else argsStr.split(",").mapNotNull {
            val kv = it.split("=", limit = 2)
            if (kv.size == 2) kv[0].trim() to kv[1].trim() else null
        }.toMap()
        return ToolCall(name, args)
    }
}
