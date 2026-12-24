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
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.data.trading.CsvReader
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.launch

@Composable
fun BacktestScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val repoProgress by vm.backtestProgress.collectAsState()
    val result by vm.backtestResult.collectAsState()
    val trades by vm.trades.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val reader = remember { CsvReader() }
    val scroll = rememberScrollState()

    // الحالة كلها مشتقة من JobManager — لا يوجد علم running محلي.
    val backtestJobs = remember(jobs) {
        jobs.values.filter { it.kind == JobKind.BACKTEST }.sortedByDescending { it.createdAt }
    }
    val backtestJob = backtestJobs.firstOrNull { it.isActive } ?: backtestJobs.firstOrNull()
    val running = backtestJob?.isActive == true
    val progress = backtestJob?.progress ?: if (running) 0f else repoProgress

    val csvUris = remember { mutableStateMapOf<Timeframe, Uri>() }
    val candleCounts = remember { mutableStateMapOf<Timeframe, Int>() }
    val pendingTf = remember { mutableStateOf<Timeframe?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val tf = pendingTf.value
        if (uri != null && tf != null) {
            scope.launch {
                val candles = reader.readCandles(uri, ctx)
                csvUris[tf] = uri
                candleCounts[tf] = candles.size
            }
        }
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
                            Column(Modifier.weight(1f)) {
                                Text("إطار ${tf.label}", fontWeight = FontWeight.SemiBold)
                                val c = candleCounts[tf] ?: 0
                                val p = csvUris[tf]
                                Text(
                                    if (p != null) "✓ $c شمعة" else "لم يُرفع",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (p != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                            OutlinedButton(onClick = {
                                pendingTf.value = tf
                                launcher.launch(arrayOf("text/csv", "*/*"))
                            }, enabled = !running) { Text("رفع") }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "تشغيل الباكتيست") {
            val allUploaded = Timeframe.values().all { (candleCounts[it] ?: 0) > 0 }
            if (running) {
                LinearProgressIndicator(progress = { (progress ?: 0f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("${((progress ?: 0f) * 100).toInt()}% — ${backtestJob?.message?.takeIf { it.isNotBlank() } ?: "جارٍ التشغيل…"}", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Button(onClick = { vm.stopBacktest() }) { Text("إيقاف") }
            } else {
                Button(
                    onClick = {
                        val model = active ?: return@Button
                        if (allUploaded) {
                            vm.startBacktestFromUris(csvUris.toMap(), model.id, "XAU/USD")
                        }
                    },
                    enabled = allUploaded && active != null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("ابدأ الباكتيست") }
                backtestJob?.message?.takeIf { it.isNotBlank() }?.let { msg ->
                    Spacer(Modifier.height(4.dp))
                    val color = when (backtestJob.status.name) {
                        "FAILED" -> MaterialTheme.colorScheme.error
                        "CANCELLED" -> MaterialTheme.colorScheme.outline
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = color)
                }
            }
        }
        result?.let { r ->
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "النتائج") {
                StatRow("الصفقات", "${r.totalTrades}")
                StatRow("الرابحة", "${r.winningTrades}")
                StatRow("معدل الربح", "${(r.winRate * 100).toInt()}%")
                StatRow("PnL", String.format("%.2f", r.totalPnl))
                StatRow("أقصى تراجع", "${(r.maxDrawdown * 100).toInt()}%")
                StatRow("الرصيد", String.format("%.2f", r.finalBalance))
            }
        }
        if (trades.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "دفتر الصفقات (${trades.size})") {
                trades.takeLast(20).reversed().forEach { t ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Column(Modifier.padding(8.dp)) {
                            Text(
                                "${t.symbol} • ${t.direction} • ${if (t.status.name == "OPEN") "مفتوحة" else "مغلقة"}",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "دخول ${t.entryPrice} → خروج ${t.exitPrice ?: "—"} • PnL ${String.format("%.2f", t.pnl)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (t.pnl >= 0f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }
}
