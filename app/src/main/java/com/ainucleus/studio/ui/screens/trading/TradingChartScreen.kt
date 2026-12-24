package com.ainucleus.studio.ui.screens.trading

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.ui.AppViewModel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TradingChartScreen(vm: AppViewModel, nav: NavHostController) {
    val candlesByTf by vm.tradingRepo.candlesByTimeframe.collectAsState()
    val status by vm.tradingRepo.dataStatus.collectAsState()
    val lastUpdate by vm.tradingRepo.lastUpdate.collectAsState()
    val wsConnected by vm.wsConnected.collectAsState()
    var selectedTf by remember { mutableStateOf(Timeframe.M5) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val symbol by remember { mutableStateOf(vm.tradingRepo.symbol) }
    val isBinance = vm.tradingRepo.isBinance()
    val actualApiKey = remember { vm.settings.twelveDataApiKey }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var fetchStatus by remember { mutableStateOf<String?>(null) }
    // تتبع آخر بيانات دفعناها للشارت لتجنب إعادة الرسم غير الضروري
    var lastPushedSize by remember { mutableStateOf(0) }
    var lastPushedTf by remember { mutableStateOf<Timeframe?>(null) }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
            Column(Modifier.padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(symbol, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(if (isBinance) "Binance" else "Twelve Data", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
                    if (!isBinance && actualApiKey.isBlank()) {
                        Text("⚠ مفتاح API مفقود", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } else {
                        Text(status, style = MaterialTheme.typography.bodySmall, color = if (wsConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        if (wsConnected) vm.disconnectWebSocket()
                        else vm.connectWebSocket(symbol, Timeframe.M5)
                    }) { Text(if (wsConnected) "إيقاف" else "تشغيل") }
                    if (!isBinance) {
                        Spacer(Modifier.width(4.dp))
                        OutlinedButton(onClick = {
                            scope.launch {
                                fetchStatus = "جارٍ جلب 100 شمعة…"
                                val r = vm.tradingRepo.fetch100Candles(selectedTf, 100)
                                fetchStatus = r.fold(onSuccess = { "✓ تم جلب ${it.size} شمعة" }, onFailure = { "✗ ${it.message}" })
                            }
                        }) { Text("جلب 100 شمعة") }
                    }
                }
                fetchStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp)) }
                Spacer(Modifier.height(4.dp))
                Row {
                    vm.tradingRepo.supportedTimeframes.forEach { tf ->
                        FilterChip(
                            selected = selectedTf == tf,
                            onClick = {
                                selectedTf = tf
                                webView?.evaluateJavascript("Android.setSymbol('$symbol','${tf.label}')", null)
                            },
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
        }
        Spacer(Modifier.height(8.dp))

        // الشارت — استخدام setData دفعة واحدة بدلاً من update لكل شمعة
        AndroidView(factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = WebViewClient()
                loadUrl("file:///android_asset/trading/chart.html")
                webView = this
            }
        }, modifier = Modifier.weight(1f).fillMaxWidth(), update = { wv ->
            val candles = candlesByTf[selectedTf] ?: emptyList()
            // فقط أعد الرسم إذا تغير عدد الشموع أو تغير الفريم
            val currentSize = candles.size
            if (candles.isNotEmpty() && (currentSize != lastPushedSize || selectedTf != lastPushedTf)) {
                lastPushedSize = currentSize
                lastPushedTf = selectedTf
                // بناء JSON array وتمريره دفعة واحدة
                val arr = JSONArray()
                candles.takeLast(100).forEach { c ->
                    arr.put(JSONObject().apply {
                        put("time", c.time / 1000) // Lightweight Charts يتطلب ثواني
                        put("open", c.open)
                        put("high", c.high)
                        put("low", c.low)
                        put("close", c.close)
                    })
                }
                // escape for JS string
                val jsonStr = arr.toString().replace("\\", "\\\\").replace("'", "\\'")
                wv.evaluateJavascript("Android.setCandles('$jsonStr')", null)
            }
        })

        Spacer(Modifier.height(8.dp))

        // ===== صلاحية التنفيذ الذاتي + حلقة التعلم الدائرية =====
        val autoTrading by vm.autoTrading.collectAsState()
        val autoStatus by vm.autoTradeStatus.collectAsState()
        val autoError by vm.autoTradeError.collectAsState()
        val trades by vm.trades.collectAsState()
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
            Column(Modifier.padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("صلاحية تنفيذ الصفقات للنموذج", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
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
                    Spacer(Modifier.height(4.dp))
                    Text("آخر الصفقات (${trades.size}):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    trades.takeLast(3).reversed().forEach { t ->
                        val pnlColor = if (t.pnl > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        Text(
                            "• ${if (t.direction == com.ainucleus.studio.data.trading.TradeDirection.LONG) "شراء" else "بيع"} @ ${t.entryPrice} → ${t.exitPrice ?: "—"} | ${t.exitReason ?: if (t.status == com.ainucleus.studio.data.trading.TradeStatus.OPEN) "مفتوحة" else ""} | ${"%.2f".format(t.pnl)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = pnlColor
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // عرض آخر شمعة لكل فريم
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
            Column(Modifier.padding(8.dp)) {
                Text("آخر سعر لكل فريم:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                vm.tradingRepo.supportedTimeframes.forEach { tf ->
                    val candles = candlesByTf[tf]
                    val last = candles?.lastOrNull()
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${tf.label}:", style = MaterialTheme.typography.bodySmall)
                        Text(if (last != null) "${last.close} (${candles!!.size} شمعة)" else "—", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
