package com.ainucleus.studio.ui.screens.backtest

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.core.jobs.JobState
import com.ainucleus.studio.core.jobs.JobStatus
import com.ainucleus.studio.data.trading.BacktestMode
import com.ainucleus.studio.data.trading.BacktestReplayController
import com.ainucleus.studio.data.trading.Candle
import com.ainucleus.studio.data.trading.CsvReader
import com.ainucleus.studio.data.trading.Timeframe
import com.ainucleus.studio.data.trading.TradeDirection
import com.ainucleus.studio.data.trading.TradeStatus
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import com.ainucleus.studio.ui.components.TradingChart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun BacktestScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val result by vm.backtestResult.collectAsState()
    val legacyTrades by vm.backtestTrades.collectAsState()
    val frame by vm.backtestFrame.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val reader = remember { CsvReader() }
    var replaySpeed by remember { mutableStateOf(4f) }
    var mode by remember { mutableStateOf(BacktestMode.TECHNICAL) }
    var maxLlmCallsText by remember { mutableStateOf("20") }

    // الحالة كلها مشتقة من JobManager — لا يوجد علم running محلي.
    val backtestJobs = remember(jobs) {
        jobs.values.filter { it.kind == JobKind.BACKTEST }
            .sortedWith(compareByDescending<JobState> { it.createdAt }.thenByDescending { it.id })
    }
    val activeBacktestJob = backtestJobs.firstOrNull { it.isActive }
    val latestBacktestJob = activeBacktestJob ?: backtestJobs.firstOrNull()
    val running = activeBacktestJob != null
    val progress = if (running) (activeBacktestJob?.progress ?: frame.progress) else frame.progress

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

    // ===== اشتقاق ما يُعرض على الشارت =====
    // قبل أي تشغيل: معاينة الشموع المرفوعة. أثناء البث/الإعادة: إطار الباكتيست (أحداث).
    val hasBacktestFrame = frame.eventCount > 0 || frame.finished || frame.result != null
    val previewTf = Timeframe.values().firstOrNull { (candlesByTf[it]?.size ?: 0) > 0 }
    val previewCandles = previewTf?.let { candlesByTf[it] } ?: emptyList()
    val allUploaded = Timeframe.values().all { (candlesByTf[it]?.size ?: 0) > 0 }
    val missingTimeframes = Timeframe.values().filter { (candlesByTf[it]?.size ?: 0) == 0 }
    val previewKey = remember(previewTf, previewCandles) {
        "preview:${previewTf?.name}:${previewCandles.size}:${previewCandles.firstOrNull()?.time}:${previewCandles.lastOrNull()?.time}"
    }
    val chartCandles = if (hasBacktestFrame) frame.candles else previewCandles
    val chartTrades = if (hasBacktestFrame) frame.trades else emptyList()
    val chartTfLabel = when {
        hasBacktestFrame -> frame.timeframe?.label ?: previewTf?.label ?: Timeframe.M5.label
        else -> previewTf?.label ?: Timeframe.M5.label
    }
    val chartResetKey = if (hasBacktestFrame) "run:${frame.runId}" else previewKey
    val symbol = vm.tradingRepo.symbol
    val ledger = if (hasBacktestFrame) frame.trades else legacyTrades
    val shownResult = frame.result ?: result
    val fmt = { v: Float -> String.format(Locale.US, "%.2f", v) }

    ScreenScroll {
        SectionCard(title = "رفع ملفات CSV (4 فريمات)") {
            if (active == null) Text("فعّل نموذجاً أولاً (يكفي معرّفه في الوضع التقني، أما وضع LLM فيتطلب تحميله).", color = MaterialTheme.colorScheme.error)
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
        Spacer(Modifier.height(4.dp))

        // ===== الشارت الحي + إعادة التشغيل =====
        SectionCard(title = "الشارت الحي للباكتيست") {
            val statusText: String
            val statusColor: androidx.compose.ui.graphics.Color
            when {
                running -> {
                    statusText = "🔴 بث مباشر — ${activeBacktestJob?.message?.takeIf { it.isNotBlank() } ?: "جارٍ التحليل…"} (${(progress.coerceIn(0f, 1f) * 100).toInt()}%)"
                    statusColor = MaterialTheme.colorScheme.error
                }
                frame.replaying -> {
                    statusText = "▶ إعادة تشغيل ${frame.speed.toInt()}× — حدث ${frame.eventIndex}/${frame.eventCount} (${(frame.progress * 100).toInt()}%)"
                    statusColor = MaterialTheme.colorScheme.primary
                }
                frame.pausedMidReplay -> {
                    statusText = "⏸ متوقف مؤقتًا — حدث ${frame.eventIndex}/${frame.eventCount} (${(frame.progress * 100).toInt()}%)"
                    statusColor = MaterialTheme.colorScheme.tertiary
                }
                hasBacktestFrame && frame.result != null -> {
                    statusText = "✓ اكتمل الباكتيست — ${frame.current}/${frame.total} شمعة، ${frame.eventCount} حدثًا"
                    statusColor = MaterialTheme.colorScheme.primary
                }
                previewCandles.isNotEmpty() -> {
                    if (allUploaded) {
                        statusText = "✓ جاهز لبدء الباكتيست — الفريمات الأربعة مرفوعة (معاينة ${previewTf?.label}: ${previewCandles.size} شمعة) — اضغط «ابدأ الباكتيست»"
                        statusColor = MaterialTheme.colorScheme.primary
                    } else {
                        statusText = "معاينة بيانات ${previewTf?.label} (${previewCandles.size} شمعة) — ارفع بقية الفريمات (${missingTimeframes.joinToString("، ") { it.label }}) ثم ابدأ الباكتيست"
                        statusColor = MaterialTheme.colorScheme.outline
                    }
                }
                else -> {
                    statusText = "ارفع ملفات CSV أو ابدأ الباكتيست لعرض الحركة الحية."
                    statusColor = MaterialTheme.colorScheme.outline
                }
            }
            Text(statusText, style = MaterialTheme.typography.bodySmall, color = statusColor, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))

            TradingChart(
                candles = chartCandles,
                symbol = symbol,
                timeframeLabel = chartTfLabel,
                trades = chartTrades,
                resetKey = chartResetKey,
                modifier = Modifier.fillMaxWidth().height(300.dp).clip(MaterialTheme.shapes.medium)
            )

            if (hasBacktestFrame) {
                Spacer(Modifier.height(6.dp))
                val p = frame.portfolio
                val closed = frame.trades.count { it.status == TradeStatus.CLOSED }
                val open = frame.trades.lastOrNull { it.status == TradeStatus.OPEN }
                Text(
                    "الرصيد ${fmt(p.balance)} | حقوق الملكية ${fmt(p.equity)} | دفتر الصفقات: $closed مغلقة" +
                        (open?.let { " | مفتوحة: ${if (it.direction == TradeDirection.LONG) "شراء" else "بيع"} @ ${fmt(it.entryPrice)}" } ?: "") +
                        " | إجمالي PnL ${fmt(p.totalPnl)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                val canReplay = frame.canReplay && !running
                when {
                    frame.replaying -> {
                        OutlinedButton(onClick = { vm.pauseBacktestReplay() }) { Text("إيقاف مؤقت") }
                    }
                    frame.pausedMidReplay -> {
                        Button(onClick = { vm.resumeBacktestReplay(replaySpeed) }) { Text("متابعة") }
                        Spacer(Modifier.width(6.dp))
                        OutlinedButton(onClick = { vm.replayBacktest(replaySpeed) }) { Text("من البداية") }
                    }
                    else -> {
                        Button(onClick = {
                            vm.setBacktestReplaySpeed(replaySpeed)
                            vm.replayBacktest(replaySpeed)
                        }, enabled = canReplay) { Text("إعادة التشغيل على الشارت") }
                    }
                }
                if (frame.replaying || frame.pausedMidReplay) {
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { vm.seekBacktestEnd() }) { Text("النتيجة النهائية") }
                }
                Spacer(Modifier.width(8.dp))
                BacktestReplayController.SPEEDS.forEach { s ->
                    FilterChip(
                        selected = replaySpeed == s,
                        onClick = {
                            replaySpeed = s
                            if (canReplay && (frame.replaying || frame.pausedMidReplay)) vm.setBacktestReplaySpeed(s)
                        },
                        label = { Text("${s.toInt()}×") },
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
            }
            if (running) {
                Text("يمكن الإيقاف ثم إعادة التشغيل بعد الاكتمال.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
        }

        Spacer(Modifier.height(4.dp))
        SectionCard(title = "تشغيل الباكتيست") {
            if (running) {
                LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text(
                    "${(progress.coerceIn(0f, 1f) * 100).toInt()}% — ${activeBacktestJob?.message?.takeIf { it.isNotBlank() } ?: "جارٍ التشغيل…"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(4.dp))
                Button(onClick = { vm.stopBacktest() }) { Text("إيقاف") }
                Spacer(Modifier.height(4.dp))
                Text("الإلغاء تعاوني: يتوقف عند أقرب شمعة/استدعاء التالي.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            } else {
                Text("وضع التشغيل", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == BacktestMode.TECHNICAL,
                        onClick = { mode = BacktestMode.TECHNICAL },
                        label = { Text("تقني سريع (بلا LLM)") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = mode == BacktestMode.LLM,
                        onClick = { mode = BacktestMode.LLM },
                        label = { Text("LLM بسقف استدعاءات") },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (mode == BacktestMode.LLM) {
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = maxLlmCallsText,
                        onValueChange = { maxLlmCallsText = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("أقصى عدد استدعاءات LLM (1–200)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!vm.isEngineLoaded) {
                        Spacer(Modifier.height(4.dp))
                        Text("وضع LLM يتطلب تحميل النموذج — حمّله من ساحة النموذج أو استخدم الوضع التقني السريع.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    Spacer(Modifier.height(4.dp))
                    Text("إشارات EMA/RSI/ATR محلية فورية بلا استدعاءات LLM — مناسبة للاختبار السريع وقابلية التكرار.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                val maxCalls = (maxLlmCallsText.toIntOrNull() ?: 20).coerceIn(1, 200)
                val (evalBars, estCalls) = remember(mode, maxCalls, candlesByTf.toMap()) {
                    vm.estimateBacktest(mode, maxCalls, candlesByTf.toMap())
                }
                if (allUploaded) {
                    Spacer(Modifier.height(4.dp))
                    val estimate = if (mode == BacktestMode.TECHNICAL) {
                        "تقدير: ~$evalBars شمعة تقييم — فوري (أقل من ثانية عادةً)"
                    } else {
                        val mins = (estCalls * 25 + 59) / 60
                        "تقدير: ~$evalBars شمعة تقييم — حتى $estCalls استدعاء LLM (~$mins دقيقة كحد أقصى تقديري)"
                    }
                    Text(estimate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        val model = active ?: return@Button
                        if (allUploaded) {
                            vm.startBacktest(candlesByTf.toMap(), model.id, symbol, mode, maxCalls)
                        }
                    },
                    enabled = allUploaded && active != null && (mode == BacktestMode.TECHNICAL || vm.isEngineLoaded),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("ابدأ الباكتيست") }
                if (!allUploaded && active != null) {
                    Spacer(Modifier.height(4.dp))
                    Text("ارفع ملف CSV صالحًا للفريمات الناقصة (${missingTimeframes.joinToString("، ") { it.label }}) لبدء الباكتيست.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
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

        shownResult?.let { r ->
            Spacer(Modifier.height(4.dp))
            SectionCard(title = "النتائج") {
                StatRow("الصفقات", "${r.totalTrades}")
                StatRow("الرابحة", "${r.winningTrades}")
                StatRow("الخاسرة", "${r.losingTrades}")
                StatRow("معدل الربح", "${(r.winRate * 100).toInt()}%")
                StatRow("PnL", fmt(r.totalPnl))
                StatRow("أقصى تراجع", "${(r.maxDrawdown * 100).toInt()}%")
                StatRow("الرصيد", fmt(r.finalBalance))
                if (r.profitFactor.isFinite()) StatRow("معامل الربح", fmt(r.profitFactor))
                if (r.candlesEvaluated > 0) StatRow("الشموع المُحلَّلة", "${r.candlesEvaluated}")
                StatRow("الوضع", if (r.mode == BacktestMode.TECHNICAL) "تقني سريع (بلا LLM)" else "LLM")
                StatRow("استدعاءات التحليل", "${r.signalCalls}")
                StatRow("استدعاءات الدروس", "${r.lessonCalls}")
                if (r.failedAnalyses > 0) StatRow("تحليلات فاشلة", "${r.failedAnalyses}")
            }
        }

        if (ledger.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            SectionCard(title = "دفتر الصفقات (${ledger.size})") {
                val closed = ledger.count { it.status == TradeStatus.CLOSED }
                if (closed > 0) Text("مغلقة: $closed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                ledger.takeLast(20).reversed().forEach { t ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp), shape = MaterialTheme.shapes.small) {
                        Column(Modifier.padding(8.dp)) {
                            Text(
                                "${t.symbol} • ${if (t.direction == TradeDirection.LONG) "شراء" else "بيع"} • ${if (t.status == TradeStatus.OPEN) "مفتوحة" else "مغلقة"}",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "دخول ${fmt(t.entryPrice)} → خروج ${t.exitPrice?.let { fmt(it) } ?: "—"} • PnL ${fmt(t.pnl)}" +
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
