package com.ainucleus.studio.ui.screens.evaluation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.db.entity.DatasetEntity
import com.ainucleus.studio.data.eval.EvaluationService
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.launch

@Composable
fun EvaluationScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState(); val scope = rememberCoroutineScope(); val scroll = rememberScrollState()
    var qa by remember { mutableStateOf("ما هو RAG؟|RAG,استرجاع\nما الفرق بين Fine-Tuning وLoRA؟|أوزان,معاملات\nما هي GGUF؟|صيغة,نموذج") }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var datasets by remember { mutableStateOf<List<DatasetEntity>>(emptyList()) }
    var selectedDsId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(active?.id) {
        val id = active?.id ?: return@LaunchedEffect
        vm.trainingRepo.observeDatasets(id).collect { list ->
            datasets = list
            if (selectedDsId == null || list.none { it.id == selectedDsId }) selectedDsId = list.firstOrNull()?.id
        }
    }
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(scroll)) {
        SectionCard(title = "مختبر التقييم") {
            if (active == null) Text("فعّل نموذجاً أولاً.", color = MaterialTheme.colorScheme.error)
            else {
                Text("تقييم استيعاب (كلمات مفتاحية) • تقييم على مجموعة تحقق val • تقييم استرجاع RAG. كل فشل يُسجَّل كنقطة ضعف لتغذية التقطير العلاجي.")
                Spacer(Modifier.height(8.dp)); Text("أسئلة (سؤال|كلمات_مفتاحية):")
                OutlinedTextField(qa, { qa = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp), maxLines = 8)
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    scope.launch {
                        busy = true; result = "جارٍ التقييم…"
                        val qs = qa.lines().filter { it.contains("|") }.map { val (q, k) = it.split("|", limit = 2); EvaluationService.EvalQuestion(q, k.split(",").map { it.trim() }, "general") }
                        val r = vm.evalService.evalComprehension(active!!.id, qs)
                        vm.evalService.saveResult(active!!.id, active!!.version, r)
                        result = "النتيجة: ${r.correct}/${r.total} = ${(r.accuracy * 100).toInt()}% — ${if (r.passed) "نجح" else "لم يجتز"} (${r.failures.size} نقطة ضعف مسجلة)"
                        busy = false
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
                        FilterChip(selected = ds.id == selectedDsId, onClick = { selectedDsId = ds.id }, label = { Text("#${ds.id} (val ${ds.valCount})") }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
                val sel = datasets.firstOrNull { it.id == selectedDsId }
                if (sel != null) {
                    StatRow("المجموعة", sel.name.take(40))
                    StatRow("أمثلة val المعتمدة", "${sel.valCount}")
                    Spacer(Modifier.height(6.dp))
                }
                if (!vm.llmFactory.isLoaded()) Text("ملاحظة: تقييم إجابات النموذج يتطلب تحميل النموذج أولاً من ساحة النموذج. تقييم الاسترجاع يعمل بدون تحميل (معجمياً) وبجودة أعلى مع التمثيلات.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Button(onClick = {
                        val model = active ?: return@Button
                        val dsId = selectedDsId ?: return@Button
                        busy = true; result = "جارٍ تقييم النموذج على val…"
                        vm.evaluateDataset(model, dsId, retrievalOnly = false) { msg -> result = msg; busy = false }
                    }, enabled = !busy && selectedDsId != null, modifier = Modifier.padding(end = 6.dp)) { Text("تقييم النموذج على val") }
                    OutlinedButton(onClick = {
                        val model = active ?: return@OutlinedButton
                        val dsId = selectedDsId ?: return@OutlinedButton
                        busy = true; result = "جارٍ تقييم الاسترجاع…"
                        vm.evaluateDataset(model, dsId, retrievalOnly = true) { msg -> result = msg; busy = false }
                    }, enabled = !busy && selectedDsId != null) { Text("تقييم استرجاع RAG") }
                }
                result?.let { Spacer(Modifier.height(6.dp)); Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "نتائج سابقة") {
            if (active != null) {
                val evals by vm.evalService.observe(active!!.id).collectAsState(initial = emptyList())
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
    }
}
