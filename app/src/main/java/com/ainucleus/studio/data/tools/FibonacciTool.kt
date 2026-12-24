package com.ainucleus.studio.data.tools

import kotlin.math.abs

class FibonacciTool : Tool {
    override val name = "fibonacci"
    override val description = "يحسب مستويات فيبوناتشي للارتداد (0.236, 0.382, 0.5, 0.618, 0.786) من قمة وقاع."

    override fun execute(input: Map<String, String>): ToolResult {
        val high = input["high"]?.toFloatOrNull() ?: return ToolResult(false, "high مطلوب")
        val low = input["low"]?.toFloatOrNull() ?: return ToolResult(false, "low مطلوب")
        val diff = high - low
        val levels = mapOf(
            "0.236" to high - diff * 0.236f,
            "0.382" to high - diff * 0.382f,
            "0.5" to high - diff * 0.5f,
            "0.618" to high - diff * 0.618f,
            "0.786" to high - diff * 0.786f
        )
        val out = levels.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        return ToolResult(true, out, levels)
    }

    fun levels(high: Float, low: Float): Map<String, Float> {
        val diff = abs(high - low)
        return mapOf(
            "0.236" to high - diff * 0.236f,
            "0.382" to high - diff * 0.382f,
            "0.5" to high - diff * 0.5f,
            "0.618" to high - diff * 0.618f,
            "0.786" to high - diff * 0.786f
        )
    }
}
