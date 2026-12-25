package com.ainucleus.studio.ui.screens.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.data.diagnostics.DiagCheck
import com.ainucleus.studio.data.diagnostics.DiagSeverity
import com.ainucleus.studio.data.diagnostics.DiagnosticsReport
import com.ainucleus.studio.data.diagnostics.formatBytesAr
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import com.ainucleus.studio.ui.components.StatusBadge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * شاشة التشخيص (المرحلة 5): لقطة شاملة عن النظام + فحوصات سلامة النماذج
 * (SHA-256 + بنية GGUF) + إحصائيات المحرك والاستدلال + تقرير عربي قابل للمشاركة/النسخ.
 */
@Composable
fun DiagnosticsScreen(vm: AppViewModel, nav: NavHostController) {
    val context = LocalContext.current
    val report by vm.diagnosticsReport.collectAsState()
    val running by vm.diagnosticsRunning.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val modelHealth by vm.modelHealth.collectAsState()
    val models by vm.models.collectAsState()

    val diagJob = jobs.values.firstOrNull { it.kind == JobKind.DIAGNOSTICS }
    val diagActive = diagJob?.isActive == true
    var deepProbe by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(models.map { it.id to it.status }) {
        vm.refreshModelHealth()
    }

    ScreenScroll {
        SectionCard(title = "تشخيص النظام") {
            Text(
                "يفحص المكتبة الأصلية، المحرك، النموذج النشط وسلامة كل النماذج (SHA-256 + GGUF)، الذاكرة، التخزين، قاعدة البيانات، الإعدادات، إحصائيات الاستدلال، المهام، سجل الأعطال، ومسار التعلّم. التقرير لا يتضمن أي مفاتيح API.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("تضمين الفحص العميق (ترميز + تمثيلات + توليد تجريبي)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(deepProbe, { deepProbe = it }, enabled = !running)
            }
            if (deepProbe) {
                Text(
                    "يتطلب محركاً محمّلاً بنموذج سليم؛ قد يستغرق بضع ثوانٍ.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.runDiagnostics(deepProbe) },
                    enabled = !running && !diagActive,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(if (running) Icons.Filled.Refresh else Icons.Filled.BugReport, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (running) "جارٍ التشخيص…" else "تشخيص الآن")
                }
                OutlinedButton(
                    onClick = { vm.verifyAllModels() },
                    enabled = !running,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Security, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("فحص سلامة الجميع")
                }
            }
            if (diagActive && diagJob != null) {
                Spacer(Modifier.height(8.dp))
                val p = diagJob.progress
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text(diagJob.message, style = MaterialTheme.typography.labelSmall)
            }
        }

        val rep = report
        if (rep == null) {
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "لا يوجد تقرير بعد") {
                Text("اضغط «تشخيص الآن» لتوليد أول تقرير.", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Spacer(Modifier.height(8.dp))
            OverallCard(rep)
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "النتائج (${rep.checks.size} فحصاً)") {
                val grouped = rep.checks.sortedBy { severityRank(it.severity) }
                grouped.forEach { check ->
                    val isOpen = check.id in expanded
                    CheckRow(
                        check = check,
                        expanded = isOpen,
                        onToggle = {
                            expanded = if (isOpen) expanded - check.id else expanded + check.id
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "مشاركة التقرير") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, rep.text)
                                putExtra(Intent.EXTRA_SUBJECT, "AI Nucleus Studio — تقرير التشخيص")
                            }
                            runCatching { context.startActivity(Intent.createChooser(send, "مشاركة تقرير التشخيص")) }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("مشاركة")
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("AI Nucleus Diagnostics", rep.text))
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("نسخ")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "يُحفظ التقرير أيضاً في files/diagnostics_report.txt",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            Spacer(Modifier.height(8.dp))
            SystemSummaryCard(rep, modelHealth.values.map { it.summaryAr() })
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "التقرير النصي الكامل") {
                Text(
                    rep.text,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())
                )
            }
        }
    }
}

private fun severityRank(s: DiagSeverity): Int = when (s) {
    DiagSeverity.ERROR -> 0
    DiagSeverity.WARN -> 1
    DiagSeverity.INFO -> 2
    DiagSeverity.OK -> 3
}

@Composable
private fun severityColor(s: DiagSeverity): Color = when (s) {
    DiagSeverity.ERROR -> MaterialTheme.colorScheme.error
    DiagSeverity.WARN -> Color(0xFFF59E0B)
    DiagSeverity.INFO -> MaterialTheme.colorScheme.primary
    DiagSeverity.OK -> MaterialTheme.colorScheme.primary
}

private fun severityIcon(s: DiagSeverity) = when (s) {
    DiagSeverity.ERROR -> Icons.Filled.Error
    DiagSeverity.WARN -> Icons.Filled.Warning
    DiagSeverity.INFO -> Icons.Filled.Info
    DiagSeverity.OK -> Icons.Filled.CheckCircle
}

@Composable
private fun OverallCard(rep: DiagnosticsReport) {
    val color = severityColor(rep.overall)
    val ok = rep.checks.count { it.severity == DiagSeverity.OK }
    val info = rep.checks.count { it.severity == DiagSeverity.INFO }
    val warn = rep.checks.count { it.severity == DiagSeverity.WARN }
    val err = rep.checks.count { it.severity == DiagSeverity.ERROR }
    val time = remember(rep.generatedAt) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(rep.generatedAt))
    }
    SectionCard(title = "الحالة العامة") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(severityIcon(rep.overall), contentDescription = null, tint = color)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(rep.overall.labelAr, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = color)
                Text(
                    "${rep.snapshot.appVersion} (${rep.snapshot.versionCode}) • $time",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            StatusBadge("${rep.checks.size} فحصاً", color)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            CountPill(ok, "سليم", MaterialTheme.colorScheme.primary)
            CountPill(info, "معلومة", MaterialTheme.colorScheme.primary)
            CountPill(warn, "تحذير", Color(0xFFF59E0B))
            CountPill(err, "خطأ", MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun CountPill(count: Int, label: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(count.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun CheckRow(check: DiagCheck, expanded: Boolean, onToggle: () -> Unit) {
    val color = severityColor(check.severity)
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(severityIcon(check.severity), contentDescription = check.severity.labelAr, tint = color, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(check.titleAr, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(check.summary, style = MaterialTheme.typography.bodySmall, color = color)
            }
            if (check.details.isNotEmpty() || check.suggestion != null) {
                TextButton(onClick = onToggle, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (expanded) "إخفاء" else "تفاصيل", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            Column(Modifier.padding(start = 32.dp)) {
                check.details.forEach { d ->
                    Text("• $d", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                check.suggestion?.let { s ->
                    Spacer(Modifier.height(2.dp))
                    Text("→ $s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun SystemSummaryCard(rep: DiagnosticsReport, healthSummaries: List<String>) {
    val s = rep.snapshot
    SectionCard(title = "ملخص النظام") {
        StatRow("الجهاز", "${s.deviceManufacturer} ${s.deviceModel}")
        StatRow("Android / ABI", "${s.androidVersion} • ${s.abi}")
        StatRow("المعالج", "${s.cpuCores} نواة")
        StatRow("الذاكرة", "متاح ${formatBytesAr(s.availRamBytes)} من ${formatBytesAr(s.totalRamBytes)}")
        StatRow("المكتبة الأصلية", if (s.nativeAvailable) "محمّلة" else "غير متوفرة")
        StatRow("المحرك", if (s.engineLoaded) "${s.engineBackend} (${s.engineMemoryMB}MB)" else "غير محمّل")
        StatRow("النموذج النشط", s.activeModel?.let { "${it.name} — ${it.labelAr}" } ?: "لا يوجد")
        StatRow("مساحة النماذج", "${formatBytesAr(s.storage.modelsDirBytes)} (${s.storage.fileCount} ملفاً)")
        StatRow("التخزين الحر", formatBytesAr(s.storage.freeBytes))
        StatRow("قاعدة البيانات", "نماذج ${s.db.models} • مجموعات ${s.db.datasets} • أمثلة ${s.db.trainingExamples}")
        StatRow("إحصائيات الاستدلال", "${s.inference.totalRequests} طلباً • نجاح ${((s.inference.successRate * 1000).toInt() / 10.0)}%")
        if (s.storage.partialFiles.isNotEmpty()) {
            StatRow("ملفات جزئية", "${s.storage.partialFiles.size} ملف")
        }
        if (s.storage.orphanFiles.isNotEmpty()) {
            StatRow("ملفات GGUF يتيمة", "${s.storage.orphanFiles.size} ملف")
        }
        if (s.crashLogs.isNotEmpty()) {
            StatRow("سجل الأعطال", "${s.crashLogs.sumOf { it.entries }} عطل")
        }
        if (healthSummaries.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text("خدمة سلامة النماذج:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            healthSummaries.forEach { Text("• $it", style = MaterialTheme.typography.labelSmall) }
        }
        s.pipelineStage?.takeIf { it != "IDLE" }?.let { stage ->
            Spacer(Modifier.height(6.dp))
            Text("مسار التعلّم: $stage${s.pipelineMessage?.let { " — $it" } ?: ""}", style = MaterialTheme.typography.labelSmall)
        }
    }
}
