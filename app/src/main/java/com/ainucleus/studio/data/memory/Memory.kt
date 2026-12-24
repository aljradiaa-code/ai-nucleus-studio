package com.ainucleus.studio.data.memory

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.data.db.entity.TradeEntity
import com.ainucleus.studio.data.db.entity.TradeMemoryEntity
import com.ainucleus.studio.data.trading.PerformanceComparison
import com.ainucleus.studio.data.trading.Trade
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeStatus
import kotlinx.coroutines.CancellationException

class TradeMemory(private val app: AIApplication) {
    private val dao get() = app.database.tradeDao()

    suspend fun recordTrade(trade: Trade): Long {
        val entity = TradeEntity(
            id = trade.id,
            modelId = trade.modelId,
            symbol = trade.symbol,
            timeframe = trade.timeframe,
            entryTime = trade.entryTime,
            entryPrice = trade.entryPrice,
            direction = trade.direction.name,
            size = trade.size,
            exitPrice = trade.exitPrice,
            exitTime = trade.exitTime,
            exitReason = trade.exitReason,
            pnl = trade.pnl,
            balanceAfter = trade.balanceAfter,
            status = trade.status.name,
            entryReason = trade.entryReason
        )
        return dao.insertMemory(TradeMemoryEntity(modelId = trade.modelId, pattern = "صفقة ${trade.symbol}", action = trade.direction.name, outcome = "مسجّلة", lesson = "trade recorded")).let {
            dao.insertTrade(entity)
        }
    }

    suspend fun getOpenTrade(modelId: Long): Trade? {
        val e = dao.getOpenTrade(modelId) ?: return null
        return e.toTrade()
    }

    suspend fun getTrades(modelId: Long): List<Trade> = dao.getTrades(modelId).map { it.toTrade() }

    suspend fun recordMemory(modelId: Long, lesson: String): Long {
        return dao.insertMemory(TradeMemoryEntity(modelId = modelId, pattern = "صفقة", action = "تداول", outcome = "تقييم", lesson = lesson))
    }

    /** getMemories يأخذ modelId فقط — نأخذ أول limit من النتيجة */
    suspend fun getRecentLessons(modelId: Long, limit: Int = 5): List<String> {
        return dao.getMemories(modelId).take(limit).map { it.lesson }
    }

    suspend fun updateTrade(trade: Trade) {
        dao.updateTrade(TradeEntity(
            id = trade.id, modelId = trade.modelId, symbol = trade.symbol, timeframe = trade.timeframe,
            entryTime = trade.entryTime, entryPrice = trade.entryPrice, direction = trade.direction.name,
            size = trade.size, exitPrice = trade.exitPrice, exitTime = trade.exitTime,
            exitReason = trade.exitReason, pnl = trade.pnl, balanceAfter = trade.balanceAfter,
            status = trade.status.name, entryReason = trade.entryReason
        ))
    }

    private fun TradeEntity.toTrade(): Trade = Trade(
        id = id,
        modelId = modelId,
        symbol = symbol,
        timeframe = timeframe,
        entryTime = entryTime,
        entryPrice = entryPrice,
        direction = runCatching { TradeDirection.valueOf(direction) }.getOrDefault(TradeDirection.FLAT),
        size = size,
        exitPrice = exitPrice,
        exitTime = exitTime,
        exitReason = exitReason,
        pnl = pnl,
        balanceAfter = balanceAfter,
        status = runCatching { TradeStatus.valueOf(status) }.getOrDefault(TradeStatus.OPEN),
        entryReason = entryReason
    )
}

/**
 * حلقة التغذية المرتجعة الدائرية:
 * بعد إغلاق كل صفقة يُحلَّل السبب الجذري للنجاح/الفشل بالنموذج المحلي نفسه،
 * ويُخزَّن الدرس في الذاكرة، ويُعاد حقنه في قرارات الصفقات القادمة (التعلم المستمر).
 */
class FeedbackLoop(private val memory: TradeMemory) {
    data class TradeAnalysis(val lesson: String, val cause: String, val wasLlmAnalyzed: Boolean)

    suspend fun evaluateTrade(
        trade: Trade,
        gateway: InferenceGateway,
        modelId: Long,
        priority: InferencePriority = InferencePriority.BACKTEST
    ): String {
        val analysis = analyzeTrade(trade, gateway, modelId, priority)
        try {
            memory.recordMemory(modelId, analysis.lesson)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {}
        return analysis.lesson
    }

    /** تحليل عميق: سبب النجاح/الفشل + درس يُحقن في القرارات القادمة */
    suspend fun analyzeTrade(
        trade: Trade,
        gateway: InferenceGateway,
        modelId: Long,
        priority: InferencePriority = InferencePriority.BACKTEST
    ): TradeAnalysis {
        val quickLesson = if (trade.pnl > 0)
            "صفقة رابحة باتجاه ${trade.direction} — استمر."
        else "صفقة خاسرة (${trade.exitReason ?: "غير محدد"}) — راجع الإشارة."

        // تحليل بالنموذج المحلي — سبب جوهري + درس قابل للتطبيق
        val llmLesson = try {
            if (!gateway.isLoaded) null else {
                val outcome = if (trade.pnl > 0) "رابحة (+${"%.2f".format(trade.pnl)})" else "خاسرة (${"%.2f".format(trade.pnl)})"
                val prompt = """حلّل صفقة تداول انتهت وأجب بإيجاز شديد في 3 أسطر كحد أقصى:
الرمز: ${trade.symbol} | الاتجاه: ${trade.direction} | النتيجة: $outcome | سبب الخروج: ${trade.exitReason ?: "-"}
الدخول: ${trade.entryPrice} | الخروج: ${trade.exitPrice}
تعلّم الدرس القابلة للتطبيق: لماذا نجحت أو فشلت؟ وما الشرط الذي يجب مراعاته في الصفقة القادمة؟
اكتب سطرين فقط: سطر "السبب:" وسطر "الدرس:"."""
                val reply = gateway.chat(
                    listOf("system" to "أنت مدرّب تداول يحلل صفقات النموذج ويعلمه من أخطائه.", "user" to prompt),
                    maxTokens = 120,
                    temperature = 0.3f,
                    priority = priority
                )
                if (reply.isNotBlank() && !reply.startsWith("[") ) reply.trim() else null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w("FeedbackLoop", "llm analysis failed: ${e.message}")
            null
        }

        val lesson = llmLesson ?: quickLesson
        return TradeAnalysis(lesson, cause = llmLesson?.lineSequence()?.firstOrNull()?.removePrefix("السبب:")?.trim() ?: "غير محدد", wasLlmAnalyzed = llmLesson != null)
    }

    fun comparePerformance(trades: List<Trade>): PerformanceComparison {
        if (trades.isEmpty()) return PerformanceComparison()
        val winners = trades.count { it.pnl > 0 }
        val accuracy = winners.toFloat() / trades.size
        return PerformanceComparison(
            beforeAccuracy = 0f,
            afterAccuracy = accuracy,
            improvement = accuracy,
            beforeTrades = 0,
            afterTrades = trades.size
        )
    }
}
