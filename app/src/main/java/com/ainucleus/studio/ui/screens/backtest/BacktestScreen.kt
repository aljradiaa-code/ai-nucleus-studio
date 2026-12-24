package com.ainucleus.studio.ui.screens.backtest

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.trading.CsvReader
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.launch

@Composable
fun BacktestScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState(); val progress by vm.backtestProgress.collectAsState()
    val result by vm.backtestResult.collectAsState(); val trades by vm.trades.collectAsState()
    val scope = rememberCoroutineScope(); val ctx = LocalContext.current; val reader = remember { CsvReader() }
    var running by remember { mutableStateOf(false) }; val scroll = rememberScrollState()
    val csvPaths = remember { mutableStateMapOf<Timeframe, String>() }; val candleCounts = remember { mutableStateMapOf<Timeframe, Int>() }
    val pendingTf = remember { mutableStateOf<Timeframe?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val tf = pendingTf.value
        if (uri != null && tf != null) { scope.launch { val candles = reader.readCandles(uri, ctx); csvPaths[tf] = uri.toString(); candleCounts[tf] = candles.size } }
        pendingTf.value = null
    }
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "رفع ملفات CSV (4 فريمات)") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                Text("البنية: Date;Open;High;Low;Close;Volume"); Spacer(Modifier.height(8.dp))
                Timeframe.values().forEach { tf ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text("إطار ${tf.label}", fontWeight = FontWeight.SemiBold); val c = candleCounts[tf] ?: 0; val p = csvPaths[tf]; Text(if (p != null) "✓ ${c} شمعة" else "لم يُرفع", style = MaterialTheme.typography.bodySmall, color = if (p != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) }
                            OutlinedButton(onClick = { pendingTf.value = tf; launcher.launch(arrayOf("text/csv", "*/*")) }) { Text("رفع") }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "تشغيل الباكتيست") {
            val allUploaded = Timeframe.values().all { (candleCounts[it] ?: 0) > 0 }
            if (running) { LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()); Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall); Spacer(Modifier.height(4.dp)); Button(onClick = { vm.stopBacktest(); running = false }) { Text("إيقاف") } }
            else { Button(onClick = { if (allUploaded) { running = true; scope.launch { val map = mutableMapOf<Timeframe, List<com.ainucleus.studio.data.trading.Candle>>(); for (tf in Timeframe.values()) { val path = csvPaths[tf] ?: continue; val candles = reader.readCandles(Uri.parse(path), ctx); if (candles.isNotEmpty()) map[tf] = candles }; if (map.isNotEmpty()) vm.startBacktest(map, active!!.id, "XAU/USD"); running = false } } }, enabled = allUploaded && active != null, modifier = Modifier.fillMaxWidth()) { Text("ابدأ الباكتيست") } }
        }
        result?.let { r -> Spacer(Modifier.height(8.dp)); SectionCard(title = "النتائج") { StatRow("الصفقات", "${r.totalTrades}"); StatRow("الرابحة", "${r.winningTrades}"); StatRow("معدل الربح", "${(r.winRate * 100).toInt()}%"); StatRow("PnL", String.format("%.2f", r.totalPnl)); StatRow("أقصى تراجع", "${(r.maxDrawdown * 100).toInt()}%"); StatRow("الرصيد", String.format("%.2f", r.finalBalance)) } }
    }
}
