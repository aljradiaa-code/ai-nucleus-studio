package com.ainucleus.studio.data.trading

enum class TradeDirection { LONG, SHORT, FLAT }
enum class TradeStatus { OPEN, CLOSED }

data class TradeSignal(
    val direction: TradeDirection,
    val confidence: Float,
    val reasoning: String,
    val entryPrice: Float,
    val stopLoss: Float?,
    val takeProfit: Float?,
    val toolsUsed: List<String> = emptyList()
)

data class Trade(
    val id: Long = 0L,
    val modelId: Long,
    val symbol: String,
    val timeframe: String,
    val entryTime: Long,
    val entryPrice: Float,
    val direction: TradeDirection,
    val size: Float,
    val exitPrice: Float? = null,
    val exitTime: Long? = null,
    val exitReason: String? = null,
    val pnl: Float = 0f,
    val balanceAfter: Float = 0f,
    val status: TradeStatus = TradeStatus.OPEN,
    val entryReason: String? = null
) {
    companion object {
        fun computePnl(entry: Float, exit: Float, size: Float, direction: TradeDirection): Float {
            val diff = when (direction) {
                TradeDirection.LONG -> exit - entry
                TradeDirection.SHORT -> entry - exit
                TradeDirection.FLAT -> 0f
            }
            return diff * size
        }
    }
}

data class Portfolio(
    val balance: Float = 10000f,
    val equity: Float = 10000f,
    val openTrade: Trade? = null,
    val totalTrades: Int = 0,
    val winningTrades: Int = 0,
    val losingTrades: Int = 0,
    val totalPnl: Float = 0f,
    val maxDrawdown: Float = 0f,
    val winRate: Float = 0f,
    val profitFactor: Float = 0f,
    val sharpeRatio: Float = 0f
) {
    companion object {
        fun empty() = Portfolio()
    }
}

data class BacktestResult(
    val totalTrades: Int,
    val winningTrades: Int,
    val losingTrades: Int,
    val totalPnl: Float,
    val maxDrawdown: Float,
    val winRate: Float,
    val profitFactor: Float,
    val sharpeRatio: Float,
    val finalBalance: Float,
    val trades: List<Trade>,
    val lessons: List<String> = emptyList(),
    val comparison: PerformanceComparison? = null,
    val failedAnalyses: Int = 0,
    val candlesEvaluated: Int = 0,
    val signalCalls: Int = 0,
    val lessonCalls: Int = 0,
    val mode: BacktestMode = BacktestMode.LLM
)

data class PerformanceComparison(
    val beforeAccuracy: Float = 0f,
    val afterAccuracy: Float = 0f,
    val improvement: Float = 0f,
    val beforeTrades: Int = 0,
    val afterTrades: Int = 0
)
