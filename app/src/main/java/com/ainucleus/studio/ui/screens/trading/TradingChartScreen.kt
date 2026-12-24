package com.ainucleus.studio.ui.screens.trading

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeStatus
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.TradingChart
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TradingChartScreen(vm: AppViewModel, nav: NavHostController) {
    val candlesByTf by vm.tradingRepo.candlesByTimeframe.collectAsState()
    val status by vm.tradingRepo.dataStatus.collectAsState()
    val lastUpdate by vm.tradingRepo.lastUpdate.collectAsState()
    val wsConnected by vm.wsConnected.collectAsState()
    val autoTrading by vm.autoTrading.collectAsState()
    val autoStatus by vm.autoTradeStatus.collectAsState()
    val autoError by vm.autoTradeError.collectAsState()
    val trades by vm.trades.collectAsState()
    var selectedTf by remember { mutableStateOf(Timeframe.M5) }
    val symbol = vm.tradingRepo.symbol
    val isBinance = vm.tradingRepo.isBinance()
    val actualApiKey = vm.settings.twelveDataApiKey
    val scope = rememberCoroutineScope()
    var fetchStatus by remember { mutableStateOf<String?>(null) }

    ScreenScroll {
        SectionCard(title = "بيانات السوق") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(symbol, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(if (isBinance) "Binance" else "Twelve Data", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
                if (!isBinance && actualApiKey.isBlank()) {
                    Text("⚠ مفتاح API مفقود", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                } else {
                    Text(status, style = MaterialTheme.typography.bodySmall, color = if (wsConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Button(onClick = {
                    if (wsConnected) vm.disconnectWebSocket()
                    else vm.connectWebSocket(symbol, Timeframe.M5)
                }) { Text(if (wsConnected) "إيقاف" else "تشغيل") }
                if (!isBinance) {
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        scope.launch {
                            fetchStatus = "جارٍ جلب 100 شمعة…"
                            val r = vm.tradingRepo.fetch100Candles(selectedTf, 100)
                            fetchStatus = r.fold(onSuccess = { "✓ تم جلب ${it.size} شمعة" }, onFailure = { "✗ ${it.message}" })
                        }
                    }) { Text("جلب 100 شمعة") }
                }
            }
            fetchStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                vm.tradingRepo.supportedTimeframes.forEach { tf ->
                    FilterChip(
                        selected = selectedTf == tf,
                        onClick = { selectedTf = tf },
                        label = { Text(tf.label) },
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
            }
            if (lastUpdate > 0) {
                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(lastUpdate))
                val intervalText = if (isBinance) "WebSocket" else "كل ${vm.tradingRepo.pollingIntervalSeconds}ث"
                Text("آخر تحديث: $timeStr | $intervalText", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
            }
        }

        Spacer(Modifier.height(4.dp))
        TradingChart(
            candles = candlesByTf[selectedTf] ?: emptyList(),
            symbol = symbol,
            timeframeLabel = selectedTf.label,
            resetKey = "${selectedTf.name}:$symbol:$isBinance",
            modifier = Modifier.fillMaxWidth().height(320.dp).clip(MaterialTheme.shapes.medium)
        )
        Spacer(Modifier.height(4.dp))

        SectionCard(title = "صلاحية تنفيذ الصفقات للنموذج") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("السماح للنموذج بفتح الصفقات تلقائياً", style = MaterialTheme.typography.bodyMedium)
                    Text("يحلل • ينفذ • يخزن • يتعلم من النتائج", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                Switch(checked = autoTrading, onCheckedChange = { vm.setAutoTrading(it) })
            }
            if (autoError != null) Text(autoError!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp))
            if (autoTrading) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("حد الثقة: ${"%.0f".format(vm.autoTradeGate * 100)}%", style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.width(8.dp))
                    Slider(
                        value = vm.autoTradeGate,
                        onValueChange = { vm.setAutoTradeGate(it) },
                        valueRange = 0.3f..1f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (autoStatus.isNotBlank()) Text(autoStatus, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp))
            if (trades.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("آخر الصفقات (${trades.size}):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                trades.takeLast(5).reversed().forEach { t ->
                    val pnlColor = if (t.pnl > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    Text(
                        "• ${if (t.direction == TradeDirection.LONG) "شراء" else "بيع"} @ ${t.entryPrice} → ${t.exitPrice ?: "—"} | ${t.exitReason ?: if (t.status == TradeStatus.OPEN) "مفتوحة" else ""} | ${String.format(Locale.US, "%.2f", t.pnl)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = pnlColor
                    )
                }
            }
        }

        SectionCard(title = "آخر سعر لكل فريم") {
            vm.tradingRepo.supportedTimeframes.forEach { tf ->
                val candles = candlesByTf[tf]
                val last = candles?.lastOrNull()
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${tf.label}:", style = MaterialTheme.typography.bodySmall)
                    Text(if (last != null) "${last.close} (${candles.size} شمعة)" else "—", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
