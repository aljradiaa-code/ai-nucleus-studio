package com.ainucleus.studio.ui.screens.evaluation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.core.jobs.JobState
import com.ainucleus.studio.core.jobs.JobStatus
import com.ainucleus.studio.data.db.entity.DatasetEntity
import com.ainucleus.studio.data.eval.EvaluationService
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.flow.flowOf

@Composable
fun EvaluationScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val scroll = rememberScrollState()
    var qa by remember {
        mutableStateOf("ما هو RAG؟|RAG,استرجاع\nما الفرق بين Fine-Tuning وLoRA؟|أوزان,معاملات\nما هي GGUF؟|صيغة,نموذج")
    }
    var qaError by remember { mutableStateOf<String?>(null) }
    var datasets by remember { mutableStateOf<List<DatasetEntity>>(emptyList()) }
    var selectedDsId by remember { mutableStateOf<Long?>(null) }

    // كل حالة التقييم مشتقة من JobManager.
    val evalJobs = remember(jobs) {
        jobs.values.filter { it.kind.isEvaluationKind }
            .sortedWith(compareByDescending<JobState> { it.createdAt }.thenByDescending { it.id })
    }
    val activeEval = evalJobs.firstOrNull { it.isActive }
    val latestEval = evalJobs.firstOrNull()
    val busy = activeEval != null
    val resultText: String? = activeEval?.let {
        "${it.kind.labelAr}: ${it.message.ifBlank { "${((it.progress ?: 0f) * 100).toInt()}%" }}"
    } ?: latestEval?.let { job ->
        job.resultSummary ?: when (job.status) {
            JobStatus.CANCELLED -> "أُلغيت العملية"
            JobStatus.FAILED -> job.error ?: job.message
            else -> job.message.takeIf { it.isNotBlank() }
        }
    }

    val modelId = active?.id
    LaunchedEffect(modelId) {
        datasets = emptyList()
        selectedDsId = null
        if (modelId == null) return@LaunchedEffect
        vm.trainingRepo.observeDatasets(modelId).collect { list ->
            datasets = list
            if (selectedDsId == null || list.none { it.id == selectedDsId }) selectedDsId = list.firstOrNull()?.id
        }
    }
    val evalsFlow = remember(modelId) {
        modelId?.let { vm.evalService.observe(it) } ?: flowOf(emptyList())
    }
    val evals by evalsFlow.collectAsState(initial = emptyList())

    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "مختبر التقييم") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                Text("تقييم استيعاب (كلمات مفتاحية) • تقييم على مجموعة تحقق val • تقييم استرجاع RAG. كل فشل يُسجَّل كنقطة ضعف لتغذية التقطير العلاجي.")
                Spacer(Modifier.height(8.dp)); Text("أسئلة (سؤال|كلمات_مفتاحية):")
                OutlinedTextField(qa, { qa = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp), maxLines = 8, enabled = !busy)
                qaError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    val model = active ?: return@Button
                    val qs = qa.lines().mapNotNull { raw ->
                        if (!raw.contains("|")) return@mapNotNull null
                        val (q, k) = raw.split("|", limit = 2)
                        val keywords = k.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        if (q.isBlank() || keywords.isEmpty()) null
                        else EvaluationService.EvalQuestion(q.trim(), keywords, "عام")
                    }
                    if (qs.isEmpty()) {
                        qaError = "أضف سطراً واحداً على الأقل بصيغة: سؤال|كلمة1,كلمة2"
                    } else {
                        qaError = null
                        vm.evaluateComprehension(model, qs)
                    }
                }, enabled = !busy) { Text("تشغيل اختبار الأسئلة") }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "تقييم على مجموعة تحقق (val)") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else if (datasets.isEmpty()) Text("لا توجد مجموعات بيانات بعد. ولّد مجموعة من مختبر التدريب أولاً.", style = MaterialTheme.typography.bodySmall)
            else {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    datasets.forEach { ds ->
                        FilterChip(
                            selected = ds.id == selectedDsId,
                            onClick = { selectedDsId = ds.id },
                            label = { Text("#${ds.id} (val ${ds.valCount})") },
                            enabled = !busy,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                }
                val sel = datasets.firstOrNull { it.id == selectedDsId }
                if (sel != null) {
                    StatRow("المجموعة", sel.name.take(40))
                    StatRow("أمثلة val المعتمدة", "${sel.valCount}")
                    Spacer(Modifier.height(6.dp))
                }
                if (!vm.isEngineLoaded) Text("ملاحظة: تقييم إجابات النموذج يتطلب تحميل النموذج أولاً من ساحة النموذج. تقييم الاسترجاع يعمل بدون تحميل (معجمياً) وبجودة أعلى مع التمثيلات.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Button(onClick = {
                        val model = active ?: return@Button
                        val dsId = selectedDsId ?: return@Button
                        vm.evaluateDataset(model, dsId, retrievalOnly = false)
                    }, enabled = !busy && selectedDsId != null, modifier = Modifier.padding(end = 6.dp)) { Text("تقييم النموذج على val") }
                    OutlinedButton(onClick = {
                        val model = active ?: return@OutlinedButton
                        val dsId = selectedDsId ?: return@OutlinedButton
                        vm.evaluateDataset(model, dsId, retrievalOnly = true)
                    }, enabled = !busy && selectedDsId != null) { Text("تقييم استرجاع RAG") }
                }
                if (activeEval != null) {
                    Spacer(Modifier.height(6.dp))
                    val p = activeEval.progress
                    if (p != null) LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                resultText?.let {
                    Spacer(Modifier.height(6.dp))
                    val color = if (latestEval?.status == JobStatus.FAILED && activeEval == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    Text(it, color = color, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "نتائج سابقة") {
            if (active != null) {
                if (evals.isEmpty()) Text("لا توجد اختبارات.")
                else for (e in evals.take(20)) {
                    Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Column(Modifier.padding(8.dp)) {
                            Text("${e.evalType} — ${e.modelVersion}", style = MaterialTheme.typography.bodyMedium)
                            StatRow("الدقة", "${(e.accuracy * 100).toInt()}% (${e.correctAnswers}/${e.totalQuestions})")
                            StatRow("النتيجة", if (e.passed) "نجح ✓" else "لم يجتز")
                            if (e.avgLatencyMs > 0) StatRow("متوسط الزمن", "${e.avgLatencyMs} ms")
                            e.notes?.takeIf { it.isNotBlank() }?.let { Text(it.take(300), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) }
                        }
                    }
                }
            }
        }
        if (evalJobs.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            SectionCard(title = "سجل مهام التقييم") {
                evalJobs.take(10).forEach { job -> EvalJobRow(job) }
            }
        }
    }
}

@Composable
private fun EvalJobRow(job: JobState) {
    val statusLabel = when (job.status) {
        JobStatus.QUEUED -> "في الانتظار"
        JobStatus.RUNNING -> "قيد التنفيذ"
        JobStatus.CANCELLING -> "جارٍ الإلغاء"
        JobStatus.COMPLETED -> "مكتملة"
        JobStatus.FAILED -> "فشلت"
        JobStatus.CANCELLED -> "ملغاة"
    }
    val color = when (job.status) {
        JobStatus.COMPLETED -> MaterialTheme.colorScheme.primary
        JobStatus.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outline
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("${job.kind.labelAr} — $statusLabel", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, color = color)
        val line = job.resultSummary ?: job.error ?: job.message
        if (line.isNotBlank() && line != job.kind.labelAr) {
            Text(line.take(300), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
}
