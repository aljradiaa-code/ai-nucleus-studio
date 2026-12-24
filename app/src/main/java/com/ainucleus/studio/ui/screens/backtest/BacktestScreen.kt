package com.ainucleus.studio.ui.screens.backtest

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.core.jobs.JobStatus
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.CsvReader
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BacktestScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val repoProgress by vm.backtestProgress.collectAsState()
    val result by vm.backtestResult.collectAsState()
    val trades by vm.backtestTrades.collectAsState()
    val livePortfolio by vm.backtestPortfolio.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val reader = remember { CsvReader() }
    val scroll = rememberScrollState()

    // الحالة كلها مشتقة من JobManager — لا يوجد علم running محلي.
    val backtestJobs = remember(jobs) {
        jobs.values.filter { it.kind == JobKind.BACKTEST }
            .sortedWith(compareByDescending<com.ainucleus.studio.core.jobs.JobState> { it.createdAt }.thenByDescending { it.id })
    }
    val activeBacktestJob = backtestJobs.firstOrNull { it.isActive }
    val latestBacktestJob = activeBacktestJob ?: backtestJobs.firstOrNull()
    val running = activeBacktestJob != null
    val progress = if (running) (activeBacktestJob?.progress ?: 0f) else repoProgress

    // الشموع المحلَّلة تبقى في الذاكرة لعرض الحالة والإحصاءات دون إعادة قراءة الملف عند التشغيل
    val candlesByTf = remember { mutableStateMapOf<Timeframe, List<Candle>>() }
    val skippedByTf = remember { mutableStateMapOf<Timeframe, Int>() }
    val errorsByTf = remember { mutableStateMapOf<Timeframe, String>() }
    val pendingTf = remember { mutableStateOf<Timeframe?>(null) }
    var readingTf by remember { mutableStateOf<Timeframe?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val tf = pendingTf.value
        pendingTf.value = null
        if (uri != null && tf != null) {
            readingTf = tf
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    try {
                        reader.read(uri, ctx)
                    } catch (e: Exception) {
                        CsvReader.ParseResult(emptyList(), 0, "تعذّر قراءة الملف: ${e.message ?: e.javaClass.simpleName}")
                    }
                }
                if (res.error != null || res.candles.isEmpty()) {
                    candlesByTf.remove(tf)
                    skippedByTf.remove(tf)
                    errorsByTf[tf] = res.error ?: "لا توجد شموع صالحة في الملف"
                } else {
                    errorsByTf.remove(tf)
                    candlesByTf[tf] = res.candles
                    skippedByTf[tf] = res.skippedRows
                }
                readingTf = null
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "رفع ملفات CSV (4 فريمات)") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                Text("البنية: Date;Open;High;Low;Close;Volume — يدعم الفواصل , ; Tab والتواريخ yyyy.MM.dd / ISO")
                Spacer(Modifier.height(8.dp))
                Timeframe.values().forEach { tf ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("إطار ${tf.label}", fontWeight = FontWeight.SemiBold)
                                val cs = candlesByTf[tf]
                                val err = errorsByTf[tf]
                                when {
                                    readingTf == tf -> Text("جارٍ قراءة الملف…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                    err != null -> Text("✗ $err", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    cs != null -> {
                                        val skipped = skippedByTf[tf] ?: 0
                                        Text(
                                            "✓ ${cs.size} شمعة" + if (skipped > 0) " (تجاهل $skipped صفاً غير صالح)" else "",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    else -> Text("لم يُرفع", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                }
                            }
                            OutlinedButton(onClick = {
                                pendingTf.value = tf
                                launcher.launch(arrayOf("text/csv", "text/*", "*/*"))
                            }, enabled = !running && readingTf == null) { Text("رفع") }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "تشغيل الباكتيست") {
            val allUploaded = Timeframe.values().all { (candlesByTf[it]?.size ?: 0) > 0 }
            if (running) {
                LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text(
                    "${(progress.coerceIn(0f, 1f) * 100).toInt()}% — ${activeBacktestJob?.message?.takeIf { it.isNotBlank() } ?: "جارٍ التشغيل…"}",
                    style = MaterialTheme.typography.bodySmall
                )
                livePortfolio.let { p ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "الرصيد ${String.format("%.2f", p.balance)} | حقوق الملكية ${String.format("%.2f", p.equity)} | صفقات ${p.totalTrades}" +
                            (p.openTrade?.let { " | مفتوحة: ${if (it.direction.name == "LONG") "شراء" else "بيع"} @ ${it.entryPrice}" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.height(4.dp))
                Button(onClick = { vm.stopBacktest() }) { Text("إيقاف") }
            } else {
                Button(
                    onClick = {
                        val model = active ?: return@Button
                        if (allUploaded) {
                            vm.startBacktest(candlesByTf.toMap(), model.id, "XAU/USD")
                        }
                    },
                    enabled = allUploaded && active != null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("ابدأ الباكتيست") }
                latestBacktestJob?.let { job ->
                    val msg = job.resultSummary ?: job.error ?: job.message
                    if (msg.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        val color = when (job.status) {
                            JobStatus.FAILED -> MaterialTheme.colorScheme.error
                            JobStatus.CANCELLED -> MaterialTheme.colorScheme.outline
                            else -> MaterialTheme.colorScheme.primary
                        }
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
        }
        result?.let { r ->
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "النتائج") {
                StatRow("الصفقات", "${r.totalTrades}")
                StatRow("الرابحة", "${r.winningTrades}")
                StatRow("الخاسرة", "${r.losingTrades}")
                StatRow("معدل الربح", "${(r.winRate * 100).toInt()}%")
                StatRow("PnL", String.format("%.2f", r.totalPnl))
                StatRow("أقصى تراجع", "${(r.maxDrawdown * 100).toInt()}%")
                StatRow("الرصيد", String.format("%.2f", r.finalBalance))
                if (r.profitFactor.isFinite()) StatRow("معامل الربح", String.format("%.2f", r.profitFactor))
                if (r.candlesEvaluated > 0) StatRow("الشموع المُحلَّلة", "${r.candlesEvaluated}")
                if (r.failedAnalyses > 0) StatRow("تحليلات فاشلة", "${r.failedAnalyses}")
            }
        }
        if (trades.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "دفتر الصفقات (${trades.size})") {
                val closed = trades.count { it.status == com.ainucleus.studio.data.trading.TradeStatus.CLOSED }
                if (closed > 0) Text("مغلقة: $closed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                trades.takeLast(20).reversed().forEach { t ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Column(Modifier.padding(8.dp)) {
                            Text(
                                "${t.symbol} • ${if (t.direction.name == "LONG") "شراء" else "بيع"} • ${if (t.status.name == "OPEN") "مفتوحة" else "مغلقة"}",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "دخول ${t.entryPrice} → خروج ${t.exitPrice ?: "—"} • PnL ${String.format("%.2f", t.pnl)}" +
                                    (t.exitReason?.let { " • $it" } ?: ""),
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
