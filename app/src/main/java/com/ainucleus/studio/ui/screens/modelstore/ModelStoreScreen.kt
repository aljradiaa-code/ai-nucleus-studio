package com.ainucleus.studio.ui.screens.modelstore

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.core.jobs.JobState
import com.ainucleus.studio.core.jobs.JobStatus
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.download.DownloadState
import com.ainucleus.studio.data.integrity.HealthStatus
import com.ainucleus.studio.data.integrity.ModelHealthReport
import com.ainucleus.studio.data.model.ModelPreset
import com.ainucleus.studio.data.model.ModelRepository
import com.ainucleus.studio.engine.native_.NativeLlama
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import com.ainucleus.studio.ui.components.StatusBadge

@Composable
fun ModelStoreScreen(vm: AppViewModel, nav: NavHostController) {
    val models by vm.models.collectAsState()
    val health by vm.modelHealth.collectAsState()
    val jobs by vm.jobs.collectAsState()
    var pendingDelete by remember { mutableStateOf<ModelEntity?>(null) }
    val verifyJob = jobs.values.firstOrNull { it.kind == com.ainucleus.studio.core.jobs.JobKind.MODEL_VERIFICATION && it.isActive }
    val lastVerifyJob = remember(jobs) {
        jobs.values.filter { it.kind == com.ainucleus.studio.core.jobs.JobKind.MODEL_VERIFICATION && !it.isActive }
            .maxWithOrNull(compareBy<JobState>({ it.finishedAt ?: it.createdAt }, { it.id }))
    }

    LaunchedEffect(models.map { it.id to Triple(it.status, it.filePath, it.sha256Actual) }) {
        vm.refreshModelHealth()
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("حذف النموذج") },
            text = { Text("سيُحذف «${target.name} ${target.version}» وملفه من التخزين. هل أنت متأكد؟") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteModel(target)
                    pendingDelete = null
                }) { Text("حذف", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("إلغاء") } }
        )
    }

    ScreenScroll {
        SectionCard(title = "حالة المحرك الأصلي") {
            val avail = NativeLlama.isAvailable(); val err = NativeLlama.nativeError()
            Row(verticalAlignment = Alignment.CenterVertically) { Icon(if (avail) Icons.Filled.CheckCircle else Icons.Filled.Memory, contentDescription = null, tint = if (avail) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Column { Text(if (avail) "libllama.so محمّلة — تشغيل حقيقي" else "المكتبة غير متوفرة", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold); Text(if (avail) "توليد لغة فعلية بـ llama.cpp" else (err ?: "تنفيذ احتياطي"), style = MaterialTheme.typography.bodySmall, color = if (avail) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) } }
        }
        Spacer(Modifier.height(12.dp))
        SectionCard(title = "مكتبة النماذج الجاهزة") { ModelRepository.DEFAULT_MODELS.forEach { p -> PresetCard(p, models, vm); Spacer(Modifier.height(8.dp)) } }
        Spacer(Modifier.height(12.dp))
        SectionCard(title = "النماذج المثبتة") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                val healthy = models.count { m ->
                    val s = health[m.id]?.status
                    m.status == "verified" && (s == HealthStatus.HEALTHY || s == HealthStatus.WARNING)
                }
                Text(
                    if (models.isEmpty()) "لا توجد نماذج." else "$healthy سليم/تحذير من أصل ${models.size} • اضغط «تحقق» لحساب SHA-256 وفحص GGUF",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                if (models.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { vm.verifyAllModels() },
                        enabled = verifyJob == null,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("فحص الكل", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (verifyJob != null) {
                Spacer(Modifier.height(8.dp))
                val p = verifyJob.progress
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text(verifyJob.message, style = MaterialTheme.typography.labelSmall)
            } else {
                lastVerifyJob?.let { job ->
                    val msg = job.resultSummary ?: job.error ?: job.message
                    if (msg.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        val color = when (job.status) {
                            JobStatus.FAILED -> MaterialTheme.colorScheme.error
                            JobStatus.CANCELLED -> MaterialTheme.colorScheme.outline
                            else -> MaterialTheme.colorScheme.primary
                        }
                        Text(
                            (if (job.status == JobStatus.FAILED) "فشل آخر فحص: " else "نتيجة آخر فحص: ") + msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = color
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            if (models.isEmpty()) Text("لا توجد نماذج.")
            else models.forEach { m ->
                key(m.id) {
                    val h = health[m.id]
                    val dl by vm.observeDownload(m.id).collectAsState(
                        initial = DownloadState(m.id, 0, 0, 0, 0, false, false, false, false)
                    )
                    ModelRow(
                        model = m,
                        report = h,
                        download = dl,
                        verifyEnabled = verifyJob == null,
                        onSelect = { vm.setActive(m.id) },
                        onVerify = { vm.verifyModel(m) },
                        onDelete = { pendingDelete = m },
                        onPause = { vm.pauseDownload(m.id) },
                        onResume = { vm.resumeDownload(m.id) },
                        onDownload = { vm.startDownload(m.id) }
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun ModelRow(
    model: ModelEntity,
    report: ModelHealthReport?,
    download: DownloadState,
    verifyEnabled: Boolean,
    onSelect: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDownload: () -> Unit
) {
    Surface(
        onClick = onSelect,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (model.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(model.name, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${model.version} • ${model.status}${if (model.isActive) " • نشط" else ""}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (model.status == "downloading" || model.status == "paused") {
                    LinearProgressIndicator(progress = { download.progress }, modifier = Modifier.width(80.dp))
                }
            }
            if (report != null) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val (label, color) = when (report.status) {
                        HealthStatus.HEALTHY -> "✓ سليم" to MaterialTheme.colorScheme.primary
                        HealthStatus.WARNING -> "! تحذير" to Color(0xFFF59E0B)
                        HealthStatus.CORRUPTED -> "✗ تالف" to MaterialTheme.colorScheme.error
                        HealthStatus.MISSING -> "✗ مفقود" to MaterialTheme.colorScheme.error
                        HealthStatus.UNVERIFIED -> "… غير متحقق" to MaterialTheme.colorScheme.outline
                    }
                    StatusBadge(label, color)
                    if (report.status == HealthStatus.HEALTHY && !report.hashChecked) {
                        StatusBadge("فحص سريع", MaterialTheme.colorScheme.outline)
                    }
                    report.ggufInfo?.quantizationLabel?.let { StatusBadge(it, MaterialTheme.colorScheme.primary) }
                }
                Spacer(Modifier.height(4.dp))
                val summary = when (report.status) {
                    HealthStatus.HEALTHY -> buildString {
                        append(report.summaryAr())
                        report.sha256Actual?.let { append(" • SHA-256: ${it.take(12)}…") }
                    }
                    else -> report.summaryAr()
                }
                Text(summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                report.ggufInfo?.let { info ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "GGUF v${info.version} • ${info.tensorCount} موتراً • ${info.architecture ?: "?"} • سياق ${info.contextLength ?: "?"} • ${info.blockCount ?: "?"} طبقة • ${info.fileSize / (1024 * 1024)}MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (model.status == "downloading") {
                    OutlinedButton(onClick = onPause, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("إيقاف", style = MaterialTheme.typography.labelSmall)
                    }
                } else if (model.status == "paused" || model.status == "error" || model.status == "not_downloaded") {
                    OutlinedButton(onClick = if (model.status == "paused") onResume else onDownload, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (model.status == "paused") "استئناف" else "تنزيل", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (model.status == "verified" || model.status == "corrupted" || model.status == "missing") {
                    OutlinedButton(
                        onClick = onVerify,
                        enabled = verifyEnabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Filled.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تحقق", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onDelete,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text("حذف", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    OutlinedButton(
                        onClick = onDelete,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text("حذف", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetCard(preset: ModelPreset, models: List<ModelEntity>, vm: AppViewModel) {
    val existing = models.firstOrNull { it.downloadUrl == preset.url }; val verified = existing?.status == "verified"
    val downloading = existing != null && (existing.status == "downloading" || existing.status == "paused")
    val dlState by (if (existing != null) vm.observeDownload(existing.id) else kotlinx.coroutines.flow.flowOf(DownloadState(0, 0, 0, 0, 0, false, false, false, false))).collectAsState(DownloadState(0, 0, 0, 0, 0, false, false, false, false))
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Filled.CloudDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)); Text(preset.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(4.dp)); Text(preset.description, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp)); StatRow("الحجم", "${preset.sizeBytes / 1024 / 1024} MB"); StatRow("الكمّية", preset.quantization)
            if (preset.sizeBytes > 500 * 1024 * 1024) { Spacer(Modifier.height(4.dp)); StatusBadge("✓ يتجاوز 500MB", MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(12.dp))
            when { verified -> Button(onClick = { existing?.let { vm.setActive(it.id) } }, modifier = Modifier.fillMaxWidth(), enabled = existing != null) { Icon(Icons.Filled.CheckCircle, contentDescription = null); Text("تفعيل") }
                downloading -> { LinearProgressIndicator(progress = { dlState.progress }, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)); Text("${dlState.progressPercent}%", style = MaterialTheme.typography.labelSmall); Spacer(Modifier.height(4.dp)); if (dlState.isPaused) Button(onClick = { existing?.let { vm.resumeDownload(it.id) } }, modifier = Modifier.fillMaxWidth()) { Text("استئناف") } else Button(onClick = { existing?.let { vm.pauseDownload(it.id) } }, modifier = Modifier.fillMaxWidth()) { Text("إيقاف") } }
                existing != null -> Button(onClick = { existing.let { vm.startDownload(it.id) } }, modifier = Modifier.fillMaxWidth()) { Text("استئناف") }
                else -> Button(onClick = { vm.addModel(preset.name, preset.version, preset.url, preset.sizeBytes, preset.sha256, preset.quantization) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Download, contentDescription = null); Text("تنزيل") } }
        }
    }
}
