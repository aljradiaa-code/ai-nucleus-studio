package com.ainucleus.studio.data.trading

import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.data.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class HierarchicalContextBuilder {
    /** سياق مضغوط (سطر لكل فريم) لتقليل زمن المعالجة على الهاتف. */
    fun buildFullContext(candles: Map<Timeframe, List<Candle>>, symbol: String): String {
        val sb = StringBuilder()
        sb.append("رمز: $symbol\n")
        for (tf in listOf(Timeframe.M5, Timeframe.M15, Timeframe.H1, Timeframe.H4)) {
            val cs = candles[tf] ?: continue
            if (cs.isEmpty()) continue
            val last = cs.last()
            val sr = ChartVisualizer().supportResistance(cs)
            sb.append("[${tf.label}] إغلاق=${last.close} أعلى=${cs.maxOf { it.high }} أدنى=${cs.minOf { it.low }}")
            if (sr.first.isNotEmpty()) sb.append(" دعم=${sr.first.take(2).joinToString(",")}")
            if (sr.second.isNotEmpty()) sb.append(" مقاومة=${sr.second.take(2).joinToString(",")}")
            sb.append('\n')
        }
        return sb.toString()
    }
}

class ReActEngine(private val gateway: InferenceGateway) {
    data class ReasoningResult(
        val decision: TradeDirection,
        val confidence: Float,
        val reasoning: String,
        val finalAnswer: String,
        val toolsUsed: List<String>
    )

    suspend fun runReasoningLoop(
        context: String,
        toolsDesc: String,
        lessons: List<String>,
        priority: InferencePriority = InferencePriority.BACKTEST
    ): ReasoningResult {
        val prompt = buildPrompt(context, toolsDesc, lessons)
        val sb = StringBuilder()
        try {
            // عبر قالب المحادثة — نماذج Instruct لا تتبع التعليمات بدون قالب
            sb.append(gateway.chat(
                listOf(
                    "system" to "محلل تداول. أجب بصيغة الإخراج فقط دون شرح.",
                    "user" to prompt
                ),
                maxTokens = MAX_OUTPUT_TOKENS, temperature = 0.2f, priority = priority
            ))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {}
        val answer = sb.toString().ifBlank { "FLAT|0.0|لا يوجد رد" }
        val decision = parseDecision(answer)
        val confidence = parseConfidence(answer)
        val reasoning = answer.lines().firstOrNull { it.isNotBlank() } ?: answer
        val toolsUsed = parseTools(answer)
        return ReasoningResult(decision, confidence, reasoning, answer, toolsUsed)
    }

    fun parseEntryPrice(answer: String): Float? {
        val regex = Regex("entry[:\\s]+([0-9.]+)", RegexOption.IGNORE_CASE)
        return regex.find(answer)?.groupValues?.get(1)?.toFloatOrNull()
    }

    fun parseStopLoss(answer: String): Float? {
        val regex = Regex("stop[_\\s-]?loss[:\\s]+([0-9.]+)", RegexOption.IGNORE_CASE)
        return regex.find(answer)?.groupValues?.get(1)?.toFloatOrNull()
    }

    fun parseTakeProfit(answer: String): Float? {
        val regex = Regex("take[_\\s-]?profit[:\\s]+([0-9.]+)", RegexOption.IGNORE_CASE)
        return regex.find(answer)?.groupValues?.get(1)?.toFloatOrNull()
    }

    private fun buildPrompt(context: String, toolsDesc: String, lessons: List<String>): String {
        val lessonsText = if (lessons.isEmpty()) "-" else lessons.take(3).joinToString("\n") { "- ${it.take(120)}" }
        return """حلل الفرصة التالية وأجب بالصيغة فقط:
$context
دروس:
$lessonsText
أدوات:
$toolsDesc

DECISION: LONG|SHORT|FLAT
CONFIDENCE: 0.0-1.0
ENTRY: <price>
STOP_LOSS: <price>
TAKE_PROFIT: <price>
REASONING: <brief>
TOOLS_USED: <comma-separated>"""
    }

    private fun parseDecision(answer: String): TradeDirection {
        val regex = Regex("DECISION:\\s*(LONG|SHORT|FLAT)", RegexOption.IGNORE_CASE)
        val v = regex.find(answer)?.groupValues?.get(1)?.uppercase() ?: "FLAT"
        return runCatching { TradeDirection.valueOf(v) }.getOrDefault(TradeDirection.FLAT)
    }

    private fun parseConfidence(answer: String): Float {
        val regex = Regex("CONFIDENCE:\\s*([0-9.]+)", RegexOption.IGNORE_CASE)
        return regex.find(answer)?.groupValues?.get(1)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f
    }

    private fun parseTools(answer: String): List<String> {
        val regex = Regex("TOOLS_USED:\\s*([\\w,\\s-]+)", RegexOption.IGNORE_CASE)
        val raw = regex.find(answer)?.groupValues?.get(1) ?: return emptyList()
        return raw.split(",").map { it.trim() }.filter { it.isNotBlank() }
    }

    companion object {
        /** حد رموز إخراج ReAct — 200 كانت تبطئ الباكتيست بلا فائدة (الإخراج المطلوب < 60 رمزاً). */
        const val MAX_OUTPUT_TOKENS = 110
    }
}
