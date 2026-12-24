package com.ainucleus.studio.ui.screens.modelstore

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.download.DownloadState
import com.ainucleus.studio.data.model.ModelPreset
import com.ainucleus.studio.data.model.ModelRepository
import com.ainucleus.studio.engine.native_.NativeLlama
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import com.ainucleus.studio.ui.components.StatusBadge

@Composable
fun ModelStoreScreen(vm: AppViewModel, nav: NavHostController) {
    val models by vm.models.collectAsState(); val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(scroll)) {
        SectionCard(title = "حالة المحرك الأصلي") {
            val avail = NativeLlama.isAvailable(); val err = NativeLlama.nativeError()
            Row(verticalAlignment = Alignment.CenterVertically) { Icon(if (avail) Icons.Filled.CheckCircle else Icons.Filled.Memory, contentDescription = null, tint = if (avail) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Column { Text(if (avail) "libllama.so محمّلة — تشغيل حقيقي" else "المكتبة غير متوفرة", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold); Text(if (avail) "توليد لغة فعلية بـ llama.cpp" else (err ?: "تنفيذ احتياطي"), style = MaterialTheme.typography.bodySmall, color = if (avail) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) } }
        }
        Spacer(Modifier.height(12.dp))
        SectionCard(title = "مكتبة النماذج الجاهزة") { ModelRepository.DEFAULT_MODELS.forEach { p -> PresetCard(p, models, vm); Spacer(Modifier.height(8.dp)) } }
        Spacer(Modifier.height(12.dp))
        SectionCard(title = "النماذج المثبتة") { if (models.isEmpty()) Text("لا توجد نماذج.") else models.forEach { m -> Surface(onClick = { vm.setActive(m.id) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = MaterialTheme.shapes.medium, color = if (m.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(m.name, fontWeight = FontWeight.SemiBold); Text("${m.version} • ${m.status}", style = MaterialTheme.typography.bodySmall) }; if (m.status == "downloading" || m.status == "paused") { val st by vm.observeDownload(m.id).collectAsState(); LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.width(80.dp)) }; if (m.status == "downloading") IconButton(onClick = { vm.pauseDownload(m.id) }) { Icon(Icons.Filled.Pause, contentDescription = "إيقاف") } else if (m.status != "verified") IconButton(onClick = { vm.startDownload(m.id) }) { Icon(Icons.Filled.Download, contentDescription = "تنزيل") } } } } }
    }
}

@Composable
private fun PresetCard(preset: ModelPreset, models: List<com.ainucleus.studio.data.db.entity.ModelEntity>, vm: AppViewModel) {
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
