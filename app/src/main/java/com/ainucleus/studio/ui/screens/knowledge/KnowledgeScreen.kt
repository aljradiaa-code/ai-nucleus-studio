package com.ainucleus.studio.ui.screens.knowledge

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.launch

@Composable
fun KnowledgeScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState(); val scope = rememberCoroutineScope(); val ctx = LocalContext.current
    var lastImport by remember { mutableStateOf<String?>(null) }
    var libraryStatus by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<com.ainucleus.studio.data.db.entity.DocumentEntity?>(null) }
    var indexing by remember { mutableStateOf(false) }
    val ragProgress by vm.ragIndexProgress.collectAsState()
    var docs by remember { mutableStateOf<List<com.ainucleus.studio.data.db.entity.DocumentEntity>>(emptyList()) }
    val stats by vm.knowledgeStats.collectAsState()
    val hits by vm.retrievalTest.collectAsState()
    val testing by vm.retrievalTesting.collectAsState()
    val retInfo by vm.retrievalInfo.collectAsState()
    var testQuery by remember { mutableStateOf("") }
    var expandedDocId by remember { mutableStateOf<Long?>(null) }
    var expandedChunks by remember { mutableStateOf<List<com.ainucleus.studio.data.db.entity.ChunkEntity>>(emptyList()) }
    var chunksLoading by remember { mutableStateOf(false) }
    LaunchedEffect(active?.id) {
        val id = active?.id ?: return@LaunchedEffect
        vm.knowledgeRepo.observeDocuments(id).collect { docs = it }
    }
    LaunchedEffect(active?.id) {
        val id = active?.id ?: return@LaunchedEffect
        vm.loadKnowledgeStats(id)
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && active != null) {
            indexing = true
            val name = queryFileName(ctx, uri)
            vm.importAndIndex(active!!, uri, name) { msg ->
                lastImport = msg; indexing = false
            }
        }
    }

    ScreenScroll {
        SectionCard(title = "تغذية النموذج معرفة محلية") {
            Text("كل ملف تنشئه هنا يُفهرس في ذاكرة النموذج المحلية ويتعلم منه مباشرة (RAG) — لا تدريب خارجي.")
            Spacer(Modifier.height(8.dp))
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                Text("الأنواع: PDF, TXT, DOCX, MD, JSON, CSV", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { launcher.launch(arrayOf("application/pdf", "text/plain", "text/markdown", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/json", "text/csv", "*/*")) }, enabled = !indexing) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null); Text("اختر ملفاً للتعلّم")
                }
                if (indexing || (ragProgress?.total ?: 0) > 0) {
                    val p = ragProgress
                    if (p != null && p.total > 0) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { if (p.total > 0) p.done.toFloat() / p.total else 0f }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(4.dp))
                        Text("فهرسة المعرفة: ${p.done}/${p.total} مقطعاً", style = MaterialTheme.typography.bodySmall)
                    }
                }
                lastImport?.let { Spacer(Modifier.height(8.dp)); Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "مكتبة معرفة النموذج") {
            if (docs.isEmpty()) Text("لا توجد مستندات بعد.")
            else LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(docs, key = { it.id }) { d ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Row(Modifier.padding(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.fileName, style = MaterialTheme.typography.bodyMedium)
                                Text("النوع: ${d.fileType} • الصفحات: ${d.pageCount} • المقاطع: ${d.totalChunks} • الحالة: ${if (d.status == "approved") "معتمد" else d.status}", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = {
                                if (expandedDocId == d.id) {
                                    expandedDocId = null; expandedChunks = emptyList()
                                } else {
                                    expandedDocId = d.id
                                    chunksLoading = true
                                    expandedChunks = emptyList()
                                    scope.launch {
                                        expandedChunks = vm.knowledgeRepo.getChunksOf(d.id)
                                        chunksLoading = false
                                    }
                                }
                            }) { Text(if (expandedDocId == d.id) "إخفاء" else "عرض المقاطع", style = MaterialTheme.typography.labelSmall) }
                            TextButton(onClick = { pendingDelete = d }, enabled = !indexing) {
                                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("حذف", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            if (expandedDocId != null) {
                Spacer(Modifier.height(6.dp))
                Text("مقاطع المستند (${expandedChunks.size}) — للتحقق البشري من النص المستخرج:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                if (chunksLoading) Text("جارٍ التحميل…", style = MaterialTheme.typography.bodySmall)
                expandedChunks.forEach { c ->
                    Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp), tonalElevation = 1.dp) {
                        Column(Modifier.padding(8.dp)) {
                            Text("مقطع #${c.chunkIndex + 1} • صفحة ${c.pageNumber}" + (c.heading?.let { " • $it" } ?: "") + " • ${c.content.length} حرفاً • جودة ${"%.2f".format(c.qualityScore)}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(2.dp))
                            Text(c.content, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            libraryStatus?.let { msg ->
                Spacer(Modifier.height(6.dp))
                Text(
                    msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (msg.startsWith("فشل")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "حالة تعلّم النموذج") {
            val s = stats
            if (active == null) {
                Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            } else if (s == null) {
                Text("جارٍ قراءة الإحصاءات…", style = MaterialTheme.typography.bodySmall)
            } else {
                val (total, indexed) = s
                StatRow("المقاطع المعرفية المحفوظة", "$total")
                StatRow("المقاطع المفهرسة بتمثيلات دلالية", "$indexed")
                if (total == 0) {
                    Text("لا توجد معرفة محفوظة لهذا النموذج بعد — استورد ملفاً أو غذِّ من المعلم.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else if (indexed < total) {
                    Text("الفهرس غير مكتمل (${total - indexed} مقطعاً بلا تمثيلات). حمّل النموذج من ساحة النموذج ثم اضغط الزر أدناه.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else if (total > 0) {
                    Text("كل المعرفة مفهرسة وجاهزة للاسترجاع في المحادثة (فعّل مفتاح RAG في شاشة المحادثة).", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        if (active != null) {
                            indexing = true
                            vm.indexRag(active!!)
                            scope.launch { indexing = false }
                        }
                    },
                    enabled = active != null && !indexing,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) { Text("بناء/تحديث فهرس المعرفة") }
                if (!vm.isEngineLoaded) {
                    Spacer(Modifier.height(4.dp))
                    Text("ملاحظة: حمّل النموذج أولاً حتى تستطيع بناء الفهرس.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // أداة التحقق: ماذا يعرف النموذج فعلاً؟
        SectionCard(title = "اختبار ما تعلمه النموذج") {
            Text("اكتب سؤالاً من محتوى الكتب المُستوردة — ستظهر لك المقاطع التي يسترجعها النموذج ويضعها في إجابته، مع المصدر والصفحة ودرجة الارتباط.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(
                    value = testQuery,
                    onValueChange = { testQuery = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("سؤال من الكتاب…") },
                    singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { active?.let { vm.testRetrieval(it.id, testQuery) } },
                    enabled = active != null && testQuery.isNotBlank() && !testing
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null); Text("اختبر")
                }
            }
            if (testing) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text("جارٍ الاسترجاع…", style = MaterialTheme.typography.bodySmall)
            }
            retInfo?.let { (ms, dense) ->
                Spacer(Modifier.height(4.dp))
                Text("زمن الاسترجاع: $ms ms • الطريقة: " + if (dense) "معجمي BM25 + تمثيلات دلالية" else "معجمي BM25 فقط (سريع، بلا تضمين)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            hits?.let { list ->
                Spacer(Modifier.height(8.dp))
                if (list.isEmpty()) {
                    Text("لا يوجد أي مقطع مرتبط بهذا السؤال — تأكد أن الملف مُستورد وأن الفهرس مكتمل.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("النموذج سيستخدم هذه المقاطع (${list.size}) في إجابة المحادثة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(list) { h ->
                            Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp), tonalElevation = 1.dp) {
                                Column(Modifier.padding(8.dp)) {
                                    Text("مستند: ${h.docName} — صفحة ${h.page}" + (h.heading?.let { " • $it" } ?: ""), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Text("درجة الارتباط: ${"%.2f".format(h.score)}" + if (h.hasEmbedding) " (تمثيل دلالي)" else " (كلمات مطابقة فقط)", style = MaterialTheme.typography.labelSmall)
                                    Text(h.snippet, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val toDelete = pendingDelete
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("حذف المستند؟") },
            text = { Text("سيُحذف «${toDelete.fileName}» وكل مقاطعه (${toDelete.totalChunks}) من مكتبة معرفة النموذج نهائياً. لا تُحذف بقية المستندات.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    val m = active
                    if (m != null) {
                        vm.deleteKnowledgeDocument(m, toDelete) { msg -> libraryStatus = msg }
                    }
                }) { Text("حذف", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("إلغاء") } }
        )
    }
}
private fun queryFileName(ctx: android.content.Context, uri: Uri): String { var name = "document"; ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) }; return name }
