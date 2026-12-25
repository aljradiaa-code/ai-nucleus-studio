package com.ainucleus.studio.ui.screens.training

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.navigation.NavHostController
import com.ainucleus.studio.data.db.entity.DatasetEntity
import com.ainucleus.studio.data.db.entity.TrainingExampleEntity
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.training.DistillationService
import com.ainucleus.studio.data.training.QualityGate
import com.ainucleus.studio.data.training.TrainingRepository
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * مختبر التدريب v3 — المسار الرابع:
 * تقطير معرفة (RAG/نقاط ضعف/موضوع) → بوابة جودة → مجموعة train/val → تصدير حزمة LoRA/QLoRA → استيراد GGUF.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrainingScreen(vm: AppViewModel, nav: NavHostController) {
    val active by vm.activeModel.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(0) }
    val tabs = listOf("مسار التعلّم", "التقطير", "المجموعات", "المراجعة", "التصدير والاستيراد")
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t, maxLines = 1) }) }
        }
        val model = active
        if (model == null) {
            Column(Modifier.padding(16.dp)) {
                Text("فعّل نموذجاً أولاً من ساحة النموذج.", color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                Text("مختبر التدريب يولّد أمثلة من معرفة النموذج (RAG) ونقاط ضعفه، يفحص جودتها، ثم يصدّر حزمة تدريب LoRA/QLoRA لتدريب إصدار جديد من النموذج.", style = MaterialTheme.typography.bodySmall)
            }
        } else {
            val datasets by remember(model.id) { vm.trainingRepo.observeDatasets(model.id) }.collectAsState(initial = emptyList())
            var selectedDsId by remember(model.id) { mutableStateOf<Long?>(null) }
            LaunchedEffect(datasets) {
                if (selectedDsId == null || datasets.none { it.id == selectedDsId }) selectedDsId = datasets.firstOrNull()?.id
            }
            Box(Modifier.fillMaxSize().weight(1f)) {
                when (tab) {
                    0 -> PipelineTab(vm, ctx, model, onGoToDatasets = { tab = 2 })
                    1 -> DistillTab(vm, model, onGoToDatasets = { tab = 2 })
                    2 -> DatasetsTab(vm, ctx, datasets, selectedDsId, onSelect = { selectedDsId = it })
                    3 -> ReviewTab(vm, datasets, selectedDsId, onSelect = { selectedDsId = it })
                    else -> ExportTab(vm, ctx, model, datasets, selectedDsId, onSelect = { selectedDsId = it })
                }
            }
        }
    }
}

// ==================== تبويب 1: التقطير ====================

@Composable
private fun DistillTab(vm: AppViewModel, model: com.ainucleus.studio.data.db.entity.ModelEntity, onGoToDatasets: () -> Unit) {
    var mode by remember { mutableStateOf(DistillationService.Mode.KNOWLEDGE_GROUNDED) }
    var topic by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("20") }
    var perUnit by remember { mutableStateOf("2") }
    var threshold by remember { mutableStateOf("0.60") }
    var dsName by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("تداول") }
    var useLocal by remember { mutableStateOf(false) }
    val progress by vm.distillationProgress.collectAsState()
    val result by vm.distillationResult.collectAsState()
    val running = progress?.running == true
    val profileState by vm.specialization.collectAsState()
    val profile = profileState ?: vm.tradingProfile(model)

    ScreenScroll {
        SectionCard(title = "إعداد التقطير") {
            Text("يحوّل المعلم معرفتك (كتب/PDF مستوردة) ونقاط ضعف النموذج إلى أمثلة تدريب عالية الجودة. النطاق الحالي: ${profile.domain}", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                FilterChip(selected = mode == DistillationService.Mode.KNOWLEDGE_GROUNDED, onClick = { mode = DistillationService.Mode.KNOWLEDGE_GROUNDED }, label = { Text("من المعرفة (RAG)") }, modifier = Modifier.padding(end = 6.dp))
                FilterChip(selected = mode == DistillationService.Mode.WEAKNESS_DRIVEN, onClick = { mode = DistillationService.Mode.WEAKNESS_DRIVEN }, label = { Text("علاج نقاط الضعف") }, modifier = Modifier.padding(end = 6.dp))
                FilterChip(selected = mode == DistillationService.Mode.TOPIC, onClick = { mode = DistillationService.Mode.TOPIC }, label = { Text("من موضوع") })
            }
            Spacer(Modifier.height(4.dp))
            val modeHelp = when (mode) {
                DistillationService.Mode.KNOWLEDGE_GROUNDED -> "يسترجع مقاطع من مكتبة المعرفة (مع RAG) ويولّد أسئلة وأجوبة مرتكِزة على النص حرفياً — الأفضل لتدريب النموذج على كتبك."
                DistillationService.Mode.WEAKNESS_DRIVEN -> "يأخذ نقاط الضعف المسجلة من شاشة التقييم ويولّد أمثلة تصحيحية لها (حلقة تعلّم مغلقة)."
                DistillationService.Mode.TOPIC -> "يولّد أمثلة من موضوع/تخصصاتك الفرعية بدون مصدر — أسرع لكن أقل ارتكازاً."
            }
            Text(modeHelp, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(8.dp))
            if (mode != DistillationService.Mode.WEAKNESS_DRIVEN) {
                OutlinedTextField(
                    value = topic, onValueChange = { topic = it },
                    label = { Text(if (mode == DistillationService.Mode.KNOWLEDGE_GROUNDED) "موضوع الاسترجاع (اختياري — اتركه فارغاً لكل المعرفة)" else "الموضوع (مثال: Order Blocks في الذهب)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
            }
            Row {
                OutlinedTextField(target, { target = it.filter { ch -> ch.isDigit() } }, label = { Text("عدد الأمثلة") }, modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(perUnit, { perUnit = it.filter { ch -> ch.isDigit() } }, label = { Text("لكل مصدر") }, modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            Spacer(Modifier.height(4.dp))
            Row {
                OutlinedTextField(threshold, { threshold = it }, label = { Text("حد الجودة (0-1)") }, modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(category, { category = it }, label = { Text("التصنيف") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(dsName, { dsName = it }, label = { Text("اسم المجموعة (اختياري)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("المعلم المحلي (بدون API — أبطأ)", style = MaterialTheme.typography.bodySmall)
                Switch(checked = useLocal, onCheckedChange = { useLocal = it })
            }
            if (!useLocal) Text("متبقٍ من طلبات المعلم: ${vm.teacherService.remainingRequests()} / ${vm.teacherService.maxRequestsPerSession}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    vm.startDistillation(
                        DistillationService.Request(
                            modelId = model.id, mode = mode, profile = profile,
                            topic = topic.trim(),
                            targetCount = (target.toIntOrNull() ?: 20).coerceIn(1, 500),
                            perUnit = (perUnit.toIntOrNull() ?: 2).coerceIn(1, 10),
                            useLocalTeacher = useLocal,
                            threshold = (threshold.toFloatOrNull() ?: 0.6f).coerceIn(0.2f, 0.95f),
                            datasetName = dsName.trim(),
                            category = category.ifBlank { "تداول" }
                        )
                    )
                },
                enabled = !running && (mode != DistillationService.Mode.TOPIC || topic.isNotBlank() || profile.subSpecializations.isNotEmpty()),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (running) "جارٍ التقطير…" else "بدء التقطير") }
            if (running) {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { vm.cancelDistillation() }, modifier = Modifier.fillMaxWidth()) { Text("إلغاء") }
            }
        }
        Spacer(Modifier.height(8.dp))
        val r = result
        if (r != null) {
            SectionCard(title = "نتيجة التقطير") {
                val failed = r.startsWith("فشل")
                val cancelled = r.startsWith("أُلغيت")
                Text(
                    r,
                    color = when {
                        failed -> MaterialTheme.colorScheme.error
                        cancelled -> MaterialTheme.colorScheme.outline
                        else -> MaterialTheme.colorScheme.primary
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                if (!failed && !cancelled && !running) {
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.clearDistillationStatus(); onGoToDatasets() }, modifier = Modifier.weight(1f)) { Text("عرض المجموعات") }
                        OutlinedButton(onClick = { vm.clearDistillationStatus() }) { Text("إخفاء") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        val p = progress
        if (p != null) {
            SectionCard(title = "تقدّم العملية") {
                Text(p.stage, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                if (p.total > 0) {
                    LinearProgressIndicator(progress = { p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(4.dp))
                    Text("الوحدات: ${p.done}/${p.total}", style = MaterialTheme.typography.labelSmall)
                } else if (p.running) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(4.dp))
                StatRow("مقبول", "${p.accepted}")
                StatRow("مرفوض (بوابة الجودة)", "${p.rejected}")
                p.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "بوابة الجودة (تلقائية)") {
            Text("كل مثال يُفحص: طول كافٍ، صياغة سؤال، ارتكاز على النص المصدر (grounding) ≥ 35%، لغة عربية مطابقة، منع التكرار (تطابق نصّي أو تشابه Jaccard ≥ 0.85). الدرجة النهائية = مزيج من هذه الإشارات؛ ما دون الحد يُرفض تلقائياً.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ==================== تبويب 2: المجموعات ====================

@Composable
private fun DatasetsTab(vm: AppViewModel, ctx: android.content.Context, datasets: List<DatasetEntity>, selectedDsId: Long?, onSelect: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<DatasetEntity?>(null) }
    ScreenScroll {
        SectionCard(title = "مجموعات البيانات (Datasets)") {
            Text("كل مجموعة = أمثلة مولّدة عبر بوابة الجودة ومقسّمة إلى train/val. الأمثلة المعتمدة فقط تُصدَّر.", style = MaterialTheme.typography.bodySmall)
            status?.let { Spacer(Modifier.height(6.dp)); Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
        if (datasets.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("لا توجد مجموعات بعد. ابدأ من تبويب «التقطير» — أو من شاشة المعلّم.", modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium)
        }
        for (ds in datasets) {
            val isSel = ds.id == selectedDsId
            Surface(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                color = if (isSel) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(ds.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("التخصص: ${ds.specialization.ifBlank { "—" }} • الحالة: ${ds.status}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(4.dp))
                    StatRow("الأمثلة", "${ds.exampleCount}")
                    StatRow("المعتمدة", "${ds.approvedCount}")
                    StatRow("train / val", "${ds.trainCount} / ${ds.valCount}")
                    if (ds.valCount < com.ainucleus.studio.data.training.ScientificSplit.MIN_EVAL_SAMPLES) {
                        Text("⚠ val أقل من ${com.ainucleus.studio.data.training.ScientificSplit.MIN_EVAL_SAMPLES} — القرار العلمي سيكون «بيانات غير كافية». ولّد أمثلة أكثر ثم أعد التقسيم.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        FilterChip(selected = isSel, onClick = { onSelect(ds.id) }, label = { Text(if (isSel) "محددة ✓" else "تحديد") }, modifier = Modifier.padding(end = 6.dp))
                        OutlinedButton(onClick = {
                            scope.launch {
                                try { val f = vm.trainingRepo.exportDataset(ds.id, "jsonl"); status = "JSONL: ${f.name}"; shareFile(ctx, f) }
                                catch (e: Exception) { status = "فشل: ${e.message}" }
                            }
                        }, modifier = Modifier.padding(end = 6.dp)) { Text("JSONL") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                try { val f = vm.trainingRepo.exportDataset(ds.id, "chatml"); status = "ChatML: ${f.name}"; shareFile(ctx, f) }
                                catch (e: Exception) { status = "فشل: ${e.message}" }
                            }
                        }, modifier = Modifier.padding(end = 6.dp)) { Text("ChatML") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                try {
                                    vm.trainingRepo.regenerateSplit(ds.id)
                                    val audit = vm.trainingRepo.auditDataset(ds.id)
                                    status = if (audit.ok) {
                                        "أُعيد تقسيم المجموعة #${ds.id} علمياً حسب المصدر: train ${audit.trainCount} / val ${audit.valCount} — اجتازت التدقيق (بلا تسرّب)"
                                    } else {
                                        "أُعيد تقسيم المجموعة #${ds.id}: train ${audit.trainCount} / val ${audit.valCount} — ${audit.issues.joinToString("؛ ")}"
                                    }
                                } catch (e: Exception) { status = "فشل: ${e.message}" }
                            }
                        }, modifier = Modifier.padding(end = 6.dp)) { Text("إعادة تقسيم علمي") }
                        OutlinedButton(onClick = { confirmDelete = ds }) { Icon(Icons.Filled.Delete, contentDescription = null); Text("حذف") }
                    }
                }
            }
        }
    }
    val del = confirmDelete
    if (del != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("حذف المجموعة؟") },
            text = { Text("سيُحذف «${del.name}» وكل أمثلته (${del.exampleCount}) نهائياً.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch {
                        try { vm.trainingRepo.deleteDataset(del.id); status = "حُذفت المجموعة #${del.id}" }
                        catch (e: Exception) { status = "فشل الحذف: ${e.message}" }
                    }
                }) { Text("حذف", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("إلغاء") } }
        )
    }
}

// ==================== تبويب 3: المراجعة ====================

@Composable
private fun ReviewTab(vm: AppViewModel, datasets: List<DatasetEntity>, selectedDsId: Long?, onSelect: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    var onlyApproved by remember { mutableStateOf(false) }
    val examplesFlow = remember(selectedDsId) { if (selectedDsId != null) vm.trainingRepo.observeExamples(selectedDsId) else flowOf(emptyList()) }
    val examples by examplesFlow.collectAsState(initial = emptyList())
    val filtered = if (onlyApproved) examples.filter { it.isApproved && !it.isDuplicate } else examples

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
        item {
            SectionCard(title = "مراجعة الأمثلة") {
                Text("راجع جودة الأسئلة والأجوبة، اعتمد أو ألغِ الاعتماد. الأمثلة المعتمدة فقط تدخل التدريب.", style = MaterialTheme.typography.bodySmall)
                if (datasets.isEmpty()) {
                    Spacer(Modifier.height(6.dp)); Text("لا توجد مجموعات.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else {
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        datasets.forEach { ds ->
                            FilterChip(selected = ds.id == selectedDsId, onClick = { onSelect(ds.id) }, label = { Text("#${ds.id} ${ds.name.take(18)}") }, modifier = Modifier.padding(end = 6.dp))
                        }
                    }
                    val selected = datasets.firstOrNull { it.id == selectedDsId }
                    if (selected != null) {
                        Spacer(Modifier.height(4.dp))
                        StatRow("المجموعة", "#${selected.id} — ${selected.status}")
                        StatRow("الأمثلة / المعتمدة", "${selected.exampleCount} / ${selected.approvedCount}")
                        StatRow("train / val", "${selected.trainCount} / ${selected.valCount}")
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("عرض المعتمد فقط", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = onlyApproved, onCheckedChange = { onlyApproved = it })
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            OutlinedButton(onClick = { scope.launch { vm.trainingRepo.setAllApproved(selected.id, true) } }, modifier = Modifier.padding(end = 6.dp)) { Text("اعتماد الكل") }
                            OutlinedButton(onClick = { scope.launch { vm.trainingRepo.setAllApproved(selected.id, false) } }) { Text("إلغاء اعتماد الكل") }
                        }
                    }
                }
            }
        }
        if (selectedDsId != null && filtered.isEmpty()) {
            item { Text("لا توجد أمثلة مطابقة.", modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall) }
        }
        items(filtered, key = { it.id }) { ex ->
            ExampleCard(ex, dsId = selectedDsId!!, vm = vm, scope = scope)
        }
    }
}

@Composable
private fun ExampleCard(ex: TrainingExampleEntity, dsId: Long, vm: AppViewModel, scope: kotlinx.coroutines.CoroutineScope) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("سؤال #${ex.id}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("${if (ex.isApproved) "معتمد ✓" else "غير معتمد"} • ${ex.split} • جودة ${"%.2f".format(ex.qualityScore)}", style = MaterialTheme.typography.labelSmall, color = if (ex.isApproved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.height(4.dp))
            Text(ex.prompt, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(ex.response, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(4.dp))
            val flags = ex.qualityFlags?.split(",")?.filter { it.isNotBlank() }?.joinToString("، ") { QualityGate.flagLabel(it) }.orEmpty()
            Text("التصنيف: ${ex.category} • المصدر: ${ex.sourceRef ?: "—"}${if (flags.isNotBlank()) " • ملاحظات: $flags" else ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(6.dp))
            Row {
                if (ex.isApproved) OutlinedButton(onClick = { scope.launch { vm.trainingRepo.setApproved(ex.id, dsId, false) } }) { Text("إلغاء الاعتماد") }
                else Button(onClick = { scope.launch { vm.trainingRepo.setApproved(ex.id, dsId, true) } }) { Text("اعتماد") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { scope.launch { vm.trainingRepo.deleteExample(ex.id, dsId) } }) { Icon(Icons.Filled.Delete, contentDescription = null); Text("حذف") }
            }
        }
    }
}

// ==================== تبويب 4: التصدير والاستيراد ====================

@Composable
private fun ExportTab(
    vm: AppViewModel, ctx: android.content.Context,
    model: com.ainucleus.studio.data.db.entity.ModelEntity,
    datasets: List<DatasetEntity>, selectedDsId: Long?, onSelect: (Long) -> Unit
) {
    val scope = rememberCoroutineScope()
    var baseModel by remember(model.id) { mutableStateOf(TrainingRepository.suggestHfBaseModel(model.name)) }
    var method by remember { mutableStateOf("qlora") }
    var epochs by remember { mutableStateOf("3") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val versions by remember(model.id) { vm.trainingRepo.listVersions(model.id) }.collectAsState(initial = emptyList())

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = queryFileName(ctx, uri)
            status = "جارٍ استيراد المرشح $name… إن كان مسار التعلّم بانتظاره سيُقيَّم تلقائياً ويُقارن بالأساس."
            val started = vm.importCandidateAndEvaluate(model, uri, name, method)
            if (started is com.ainucleus.studio.core.jobs.JobStartResult.AlreadyActive) {
                status = "هناك مهمة نشطة بالفعل: ${started.existing.kind.labelAr}"
            }
        }
    }

    ScreenScroll {
        SectionCard(title = "حزمة التدريب LoRA / QLoRA") {
            Text("تُنشئ الحزمة ملف ZIP يحتوي: بيانات train/val بصيغة ChatML + بطاقة البيانات + سكربت train_lora.py + سكربت الدمج والتحويل إلى GGUF + README عربي خطوة بخطوة.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            if (datasets.isEmpty()) {
                Text("لا توجد مجموعات — أنشئ مجموعة من تبويب «التقطير» أولاً.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } else {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    datasets.forEach { ds ->
                        FilterChip(selected = ds.id == selectedDsId, onClick = { onSelect(ds.id) }, label = { Text("#${ds.id} معتمد ${ds.approvedCount}") }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(baseModel, { baseModel = it }, label = { Text("النموذج الأساس (HuggingFace ID)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("الطريقة:", style = MaterialTheme.typography.bodySmall); Spacer(Modifier.width(8.dp))
                FilterChip(selected = method == "qlora", onClick = { method = "qlora" }, label = { Text("QLoRA (4-bit)") }, modifier = Modifier.padding(end = 6.dp))
                FilterChip(selected = method == "lora", onClick = { method = "lora" }, label = { Text("LoRA") })
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(epochs, { epochs = it.filter { c -> c.isDigit() } }, label = { Text("Epochs") }, modifier = Modifier.width(90.dp), singleLine = true)
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    val dsId = selectedDsId ?: return@Button
                    busy = true
                    status = "جارٍ بناء حزمة التدريب…"
                    scope.launch {
                        try {
                            val f = vm.trainingRepo.exportTrainingPackage(dsId, baseModel.trim(), method, (epochs.toIntOrNull() ?: 3).coerceIn(1, 10))
                            status = "الحزمة جاهزة: ${f.name} (${f.length() / 1024}KB) — شاركها إلى Google Drive ثم شغّلها على Colab"
                            shareFile(ctx, f)
                        } catch (e: Exception) {
                            status = "فشل: ${e.message}"
                        } finally { busy = false }
                    }
                },
                enabled = !busy && selectedDsId != null && baseModel.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Icon(Icons.Filled.Download, contentDescription = null); Text("توليد حزمة التدريب (ZIP) ومشاركتها") }
            status?.let { Spacer(Modifier.height(6.dp)); Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("فشل")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "خطوات التدريب على Colab (مجاني)") {
            Text("1) شارك ملف ZIP إلى Google Drive.\n2) افتح colab.research.google.com → New notebook → Runtime: T4 GPU.\n3) فك الملف داخل Colab: !unzip -q /content/drive/MyDrive/<الملف>.zip -d /content/nucleus_train\n4) ثبّت المتطلبات: !pip -q install -r /content/nucleus_train/requirements.txt\n5) درّب وادمج: !cd /content/nucleus_train && python train_lora.py --model $baseModel --dataset-dir ./dataset --method $method --epochs ${epochs.ifBlank { "3" }} --merge\n6) حوّل إلى GGUF: !cd /content/nucleus_train && MERGED_DIR=./output/merged bash merge_to_gguf.sh\n7) نزّل nucleus-specialized-Q4_K_M.gguf ثم استورده من الأسفل.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "استيراد نموذج مدرّب (GGUF)") {
            Text("يتحقق من توقيع GGUF و SHA-256، ينسخ الملف إلى مساحة التطبيق، ويسجّله كمرشح (vN+1) دون استبدال النموذج النشط. إن كان مسار التعلّم بانتظار مرشح يُقيَّم تلقائياً ويُقارن بالأساس؛ وإلا يمكنك ترقيته يدوياً بعد المعاينة.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { importLauncher.launch(arrayOf("*/*")) }, enabled = !busy && vm.activeJob(com.ainucleus.studio.core.jobs.JobKind.PIPELINE_CANDIDATE) == null && vm.activeJob(com.ainucleus.studio.core.jobs.JobKind.LEARNING_PIPELINE) == null, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.UploadFile, contentDescription = null); Text("اختيار ملف GGUF واستيراده كمرشح")
            }
            Spacer(Modifier.height(8.dp))
            val cur = versions.firstOrNull { it.status == "current" }
            StatRow("الإصدار الحالي", cur?.versionLabel ?: model.version)
            StatRow("عدد الإصدارات", "${versions.size}")
            if (versions.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                for (v in versions.take(8)) {
                    val label = when (v.status) {
                        "current" -> "الحالي"
                        "candidate" -> "مرشح"
                        "rejected" -> "مرفوض"
                        "superseded" -> "مؤرشف"
                        else -> v.status
                    }
                    Text("• ${v.versionLabel} — ${v.trainingMethod ?: "base"} — $label${v.datasetId?.let { " — مجموعة #$it" } ?: ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    if (v.status == "candidate") {
                        Row(Modifier.padding(bottom = 4.dp)) {
                            Button(onClick = { vm.promoteVersion(model, v.id) }, modifier = Modifier.padding(end = 6.dp)) { Text("اعتماد الترقية") }
                            OutlinedButton(onClick = { vm.rejectVersion(model, v.id) }) { Text("رفض") }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SectionCard(title = "ملاحظات") {
            Text("• الاستيراد يسجّل GGUF كمرشح فقط (vN+1) ولا يستبدل النموذج النشط حتى تعتمد ترقيته.\n• إن كان مسار التعلّم بانتظار مرشح يُقيَّم تلقائياً على نفس val وبنفس البذرة ويُقارن بالأساس قبل طلب موافقتك.\n• الاستيراد اليدوي خارج المسار لا يُقيَّم تلقائياً — اعتمد الترقية بعد المعاينة من قائمة الإصدارات أعلاه.\n• بعد الترقية يُعاد تحميل النموذج تلقائياً إن كان المحرك يعمل، وإلا اضغط «تشغيل» من ساحة النموذج.\n• كل ذلك لأغراض بحثية/ورقية فقط — لا تنفيذ صفقات حقيقية.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun queryFileName(ctx: android.content.Context, uri: Uri): String {
    var name = "model.gguf"
    try {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
    } catch (_: Exception) {}
    return name
}

private fun shareFile(ctx: android.content.Context, file: java.io.File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "*/*"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }, "مشاركة ${file.name}"))
}
