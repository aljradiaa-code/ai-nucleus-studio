package com.ainucleus.studio.ui.screens.arena

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.engine.native_.NativeLlama
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArenaScreen(vm: AppViewModel, nav: NavHostController) {
    val models by vm.models.collectAsState()
    val activeModel by vm.activeModel.collectAsState()
    val engineStatus by vm.engineStatus.collectAsState()
    val isLoadingModel by vm.isLoadingModel.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val scroll = rememberScrollState()
    var uploadError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { if (vm.llmFactory.isLoaded()) vm.refreshEngineStatus() }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    uploadError = null
                    withContext(Dispatchers.IO) {
                        val name = queryFileName(ctx, uri) ?: "model.gguf"
                        if (!name.endsWith(".gguf", ignoreCase = true)) {
                            uploadError = "الملف ليس بصيغة GGUF. اختر ملفاً بامتداد .gguf"
                            return@withContext
                        }
                        val modelDir = File(ctx.filesDir, "models").apply { mkdirs() }
                        val destFile = File(modelDir, "uploaded_${System.currentTimeMillis()}_$name")
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        val sizeBytes = destFile.length()
                        if (sizeBytes < 1024) {
                            uploadError = "الملف صغير جداً (${sizeBytes} بايت). تأكد من أنه ملف نموذج كامل."
                            destFile.delete()
                            return@withContext
                        }
                        val modelId = vm.modelRepo.addModel(
                            name.removeSuffix(".gguf"),
                            "مرفوع من الجهاز",
                            "local://${destFile.absolutePath}",
                            sizeBytes, null, "Q4_K_M"
                        )
                        vm.modelRepo.updateModelPath(modelId, destFile.absolutePath, sizeBytes)
                        vm.setActive(modelId)
                    }
                } catch (e: Exception) {
                    uploadError = "خطأ في رفع الملف: ${e.message}"
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "النموذج النشط") {
            if (activeModel == null) {
                Text("لا يوجد نموذج نشط.", style = MaterialTheme.typography.bodyMedium)
                if (uploadError != null) { Spacer(Modifier.height(4.dp)); Text(uploadError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(onClick = { nav.navigate("model_store") }) { Text("مكتبة النماذج") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { modelPicker.launch(arrayOf("application/octet-stream", "*/*")) }) {
                        Icon(Icons.Filled.CloudUpload, contentDescription = null); Text("رفع من الجهاز")
                    }
                }
            } else {
                val m = activeModel!!
                StatRow("الاسم", m.name)
                StatRow("الإصدار", m.version)
                StatRow("الحالة", m.status)
                StatRow("الحجم", "${m.expectedSizeBytes / 1_000_000} MB")
                StatRow("المكتبة الأصلية", if (NativeLlama.isAvailable()) "✓ محمّلة" else "✗ غير متوفرة")
                StatRow("المحرك", if (vm.llmFactory.isLoaded()) engineStatus else "غير محمّل — اضغط تشغيل")
                if (uploadError != null) { Spacer(Modifier.height(4.dp)); Text(uploadError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(8.dp))

                // مؤشر التحميل
                if (isLoadingModel) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("جارٍ تحميل النموذج… انتظر", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        isLoadingModel -> {
                            // أثناء التحميل: لا أزرار
                        }
                        vm.llmFactory.isLoaded() -> {
                            Button(onClick = { nav.navigate("chat") }) { Icon(Icons.Filled.PlayArrow, contentDescription = null); Text("محادثة") }
                            OutlinedButton(onClick = { vm.unloadModel() }) { Icon(Icons.Filled.Stop, contentDescription = null); Text("إيقاف") }
                        }
                        else -> {
                            Button(
                                onClick = { vm.loadModel(m) },
                                enabled = m.status == "verified" && m.filePath.isNotBlank()
                            ) { Icon(Icons.Filled.PlayArrow, contentDescription = null); Text("تشغيل النموذج") }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { modelPicker.launch(arrayOf("application/octet-stream", "*/*")) }, modifier = Modifier.fillMaxWidth(), enabled = !isLoadingModel) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null); Text("رفع نموذج GGUF من الجهاز")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("النماذج (${models.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { showAdd = true }) { Icon(Icons.Filled.Add, contentDescription = "إضافة") }
        }
        HorizontalDivider()
        models.forEach { m ->
            ListItem(
                headlineContent = { Text(m.name, fontWeight = FontWeight.Medium) },
                supportingContent = { Text("${m.version} • ${m.status}") },
                trailingContent = { if (m.isActive) Icon(Icons.Filled.Star, contentDescription = "نشط", tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier
            )
            HorizontalDivider()
        }
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            confirmButton = { TextButton(onClick = { showAdd = false; nav.navigate("model_store") }) { Text("مكتبة النماذج") } },
            dismissButton = { TextButton(onClick = { showAdd = false; modelPicker.launch(arrayOf("application/octet-stream", "*/*")) }) { Text("رفع من الجهاز") } },
            title = { Text("إضافة نموذج") },
            text = { Text("اختر طريقة الإضافة:\n\n• مكتبة النماذج: تنزيل من الإنترنت\n• رفع من الجهاز: اختيار ملف GGUF من هاتفك") }
        )
    }
}

private fun queryFileName(ctx: android.content.Context, uri: Uri): String? {
    var name: String? = null
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
    }
    return name
}
