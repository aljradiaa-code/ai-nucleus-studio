package com.ainucleus.studio.ui.screens.training

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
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
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.core.jobs.JobStartResult
import com.ainucleus.studio.core.jobs.JobState
import com.ainucleus.studio.core.jobs.JobStatus
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.eval.EvalLogic
import com.ainucleus.studio.data.pipeline.PipelineConfig
import com.ainucleus.studio.data.pipeline.PipelineStage
import com.ainucleus.studio.data.pipeline.PipelineState
import com.ainucleus.studio.data.training.DistillationService
import com.ainucleus.studio.data.training.TrainingRepository
import com.ainucleus.studio.ui.AppViewModel
import com.ainucleus.studio.ui.components.ScreenScroll
import com.ainucleus.studio.ui.components.SectionCard
import com.ainucleus.studio.ui.components.StatRow
import java.io.File

private fun pctText(x: Float): String = "${((x * 1000).toInt() / 10.0)}%"

/**
 * تبويب «مسار التعلّم»: حلقة مغلقة بضغطة واحدة —
 * فهرسة → تقطير → تقسيم علمي حسب المصدر → تدقيق → تقييم الأساس → حزمة LoRA/QLoRA
 * → استيراد مرشح GGUF → تقييم مقارن (bootstrap) → ترقية بموافقة (أو تلقائية) → تقطير علاجي عند الفشل.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PipelineTab(
    vm: AppViewModel,
    ctx: android.content.Context,
    model: ModelEntity,
    onGoToDatasets: () -> Unit
) {
    val state by vm.pipelineState.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val pipelineJobs = remember(jobs) {
        jobs.values.filter { it.kind == JobKind.LEARNING_PIPELINE || it.kind == JobKind.PIPELINE_CANDIDATE }
            .sortedWith(compareByDescending<JobState> { it.createdAt }.thenByDescending { it.id })
    }
    val activeJob = pipelineJobs.firstOrNull { it.isActive }
    val latestJob = pipelineJobs.firstOrNull()
    val busy = activeJob != null

    var mode by remember { mutableStateOf(DistillationService.Mode.KNOWLEDGE_GROUNDED) }
    var topic by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("40") }
    var threshold by remember { mutableStateOf("0.60") }
    var category by remember { mutableStateOf("تداول") }
    var useLocal by remember { mutableStateOf(false) }
    var baseModel by remember(model.id) { mutableStateOf(TrainingRepository.suggestHfBaseModel(model.name)) }
    var method by remember { mutableStateOf("qlora") }
    var epochs by remember { mutableStateOf("3") }
    var autoPromote by remember { mutableStateOf(vm.settings.autoPromoteModel) }
    var localStatus by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = queryFileName(ctx, uri)
            val started = vm.importCandidateAndEvaluate(model, uri, name, method)
            localStatus = if (started is JobStartResult.AlreadyActive) {
                "هناك مهمة نشطة بالفعل: ${started.existing.kind.labelAr} — انتظر انتهاءها أولاً."
            } else {
                "جارٍ استيراد $name ثم تقييمه…"
            }
        }
    }

    ScreenScroll {
        // ===== بطاقة الحالة الحية =====
        SectionCard(title = "مسار التعلّم المغلق (LearningPipeline)") {
            Text("حلقة كاملة: فهرسة RAG ← تقطير بالمعلم ← بوابة جودة ← تقسيم علمي حسب المصدر ← تدقيق بلا تسرّب ← تقييم الأساس ← حزمة LoRA/QLoRA (التدريب خارج الهاتف) ← استيراد مرشح GGUF ← تقييم مقارن ← ترقية بموافقة (أو تلقائية) ← تقطير علاجي عند الفشل.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            if (!vm.isEngineLoaded) {
                Text("⚠ حمّل النموذج الأساس أولاً من ساحة النموذج (مطلوب للفهرسة والتقييم).", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
            }
            val st = state
            if (st != null) {
                Spacer(Modifier.height(4.dp))
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.padding(10.dp)) {
                        Text("الحالة: ${st.stage.labelAr}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                        st.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Spacer(Modifier.height(4.dp))
                        StatRow("الجولة العلاجية", "${st.remedialRound} / ${st.config.maxRemedialRounds}")
                        st.datasetId?.let { StatRow("المجموعة", "#$it") }
                        st.packagePath?.let { StatRow("الحزمة", File(it).name) }
                        st.candidateVersionLabel?.let { StatRow("المرشح", it) }
                    }
                }
            }
            if (activeJob != null) {
                Spacer(Modifier.height(8.dp))
                Text(activeJob.kind.labelAr + ": " + activeJob.message.ifBlank { "جارٍ…" }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                val p = activeJob.progress
                if (p != null) LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { vm.cancelJob(activeJob.id) }, modifier = Modifier.fillMaxWidth()) { Text("إلغاء العملية") }
            } else if (latestJob != null && latestJob.status == JobStatus.FAILED) {
                Spacer(Modifier.height(6.dp))
                Text("آخر مهمة فشلت: ${latestJob.error ?: latestJob.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(8.dp))

        val st = state
        // ===== بطاقة تقييم الأساس والمرشح =====
        if (st?.baseline != null || st?.candidate != null) {
            SectionCard(title = "التقييم العلمي المقارن") {
                val b = st.baseline
                val c = st.candidate
                if (b != null) {
                    Text("الأساس (${b.versionLabel.ifBlank { model.version }})", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                    StatRow("الدقة", "${pctText(b.accuracy)} (${b.correct}/${b.total})")
                    StatRow("exact / token-F1", "${pctText(b.exactRate)} / ${"%.3f".format(b.avgTokenF1)}")
                    StatRow("keyword-recall", pctText(b.avgKeywordRecall))
                    b.retrievalRecall?.let { StatRow("Recall@K للاسترجاع", pctText(it)) }
                }
                if (c != null) {
                    Spacer(Modifier.height(6.dp))
                    Text("المرشح (${c.versionLabel})", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                    StatRow("الدقة", "${pctText(c.accuracy)} (${c.correct}/${c.total})")
                    StatRow("exact / token-F1", "${pctText(c.exactRate)} / ${"%.3f".format(c.avgTokenF1)}")
                    StatRow("keyword-recall", pctText(c.avgKeywordRecall))
                }
                val cmp = st.comparison
                if (cmp != null) {
                    Spacer(Modifier.height(6.dp))
                    val color = when (cmp.decision) {
                        EvalLogic.PromotionDecision.PROMOTE -> MaterialTheme.colorScheme.primary
                        EvalLogic.PromotionDecision.KEEP_BASELINE -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.outline
                    }
                    Text("القرار: ${cmp.decision.labelAr}", color = color, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                    Text(cmp.reason, style = MaterialTheme.typography.bodySmall)
                    StatRow("فرق الدقة (CI 95%)", "${pctText(cmp.deltaAccuracy)} [${pctText(cmp.ciLow)}، ${pctText(cmp.ciHigh)}]")
                    StatRow("فرق token-F1", "%.3f".format(cmp.deltaTokenF1))
                }
                if (b != null && b.total < EvalLogic.MIN_EVAL_SAMPLES) {
                    Text("⚠ عدد أسئلة التحقق ${b.total} أقل من الحد الأدنى ${EvalLogic.MIN_EVAL_SAMPLES} — القرار سيكون «بيانات غير كافية».", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // ===== إجراءات حسب المرحلة =====
        when {
            st != null && st.isWaitingForCandidate && st.modelId == model.id -> {
                SectionCard(title = "بانتظار النموذج المرشح") {
                    val pkg = st.packagePath?.let { File(it) }
                    if (pkg != null && pkg.exists()) {
                        Text("حزمة التدريب: ${pkg.name} (${pkg.length() / 1024}KB)", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            Button(onClick = { shareFile(ctx, pkg) }, modifier = Modifier.padding(end = 6.dp)) { Text("مشاركة الحزمة (ZIP)") }
                            OutlinedButton(onClick = onGoToDatasets) { Text("عرض المجموعة") }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Text("1) شارك ZIP إلى Google Drive وشغّل train_lora.py على Colab (T4) ثم merge_to_gguf.sh.\n2) بعد تنزيل ملف nucleus-specialized-Q4_K_M.gguf استورده هنا كمرشح — سيُحمَّل ويُقيَّم تلقائياً على نفس val بنفس البذرة ويُقارن بالأساس.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    val selectedMethod = st.config.method.ifBlank { method }
                    Button(onClick = { importLauncher.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.UploadFile, contentDescription = null); Text("اختيار ملف GGUF المرشح واستيراده وتقييمه")
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { vm.cancelWaitingPipeline() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("إلغاء مسار الانتظار") }
                    if (selectedMethod.isNotBlank()) Text("الطريقة المسجلة للمرشح: $selectedMethod", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                Spacer(Modifier.height(8.dp))
            }
            st != null && st.isReadyToPromote && st.modelId == model.id -> {
                SectionCard(title = "قرار الترقية (موافقة بشرية)") {
                    Text("المرشح ${st.candidateVersionLabel ?: ""} اجتاز البوابة والمقارنة مع الأساس. هل تعتمد ترقيته ليصبح النموذج النشط؟ (يبقى الإصدار السابق محفوظاً في السجل)", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { vm.approvePipelinePromotion() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("اعتماد الترقية إلى ${st.candidateVersionLabel ?: "المرشح"}") }
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(onClick = { vm.rejectPipelinePromotion() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("رفض المرشح والإبقاء على الأساس") }
                }
                Spacer(Modifier.height(8.dp))
            }
            st != null && !st.isActiveStage && !st.isWaitingForCandidate && !st.isReadyToPromote && st.stage != PipelineStage.IDLE -> {
                SectionCard(title = "نتيجة المسار") {
                    Text(st.message ?: st.stage.labelAr, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { vm.clearPipelineState() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("مسح النتيجة وبدء مسار جديد") }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        localStatus?.let { msg ->
            if (!busy) {
                SectionCard(title = "آخر عملية") {
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        // ===== إعداد مسار جديد =====
        val canStart = !busy && vm.isEngineLoaded && (st == null || (!st.isActiveStage && !st.isWaitingForCandidate && !st.isReadyToPromote) || st.modelId != model.id)
        if (canStart || st == null || st.stage == PipelineStage.PROMOTED || st.stage == PipelineStage.REJECTED || st.stage == PipelineStage.FAILED) {
            SectionCard(title = "إعداد مسار تعلّم جديد") {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    FilterChip(selected = mode == DistillationService.Mode.KNOWLEDGE_GROUNDED, onClick = { mode = DistillationService.Mode.KNOWLEDGE_GROUNDED }, label = { Text("من المعرفة (RAG)") }, modifier = Modifier.padding(end = 6.dp))
                    FilterChip(selected = mode == DistillationService.Mode.WEAKNESS_DRIVEN, onClick = { mode = DistillationService.Mode.WEAKNESS_DRIVEN }, label = { Text("علاج نقاط الضعف") }, modifier = Modifier.padding(end = 6.dp))
                    FilterChip(selected = mode == DistillationService.Mode.TOPIC, onClick = { mode = DistillationService.Mode.TOPIC }, label = { Text("من موضوع") })
                }
                Spacer(Modifier.height(4.dp))
                if (mode != DistillationService.Mode.WEAKNESS_DRIVEN) {
                    OutlinedTextField(topic, { topic = it }, label = { Text(if (mode == DistillationService.Mode.KNOWLEDGE_GROUNDED) "موضوع الاسترجاع (اختياري)" else "الموضوع") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Spacer(Modifier.height(4.dp))
                }
                Row {
                    OutlinedTextField(target, { target = it.filter { c -> c.isDigit() } }, label = { Text("عدد الأمثلة (≥ 20)") }, modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(threshold, { threshold = it }, label = { Text("حد الجودة") }, modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                Spacer(Modifier.height(4.dp))
                Row {
                    OutlinedTextField(category, { category = it }, label = { Text("التصنيف") }, modifier = Modifier.weight(1f), singleLine = true)
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(baseModel, { baseModel = it }, label = { Text("النموذج الأساس (HF)") }, modifier = Modifier.weight(1.4f), singleLine = true)
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = method == "qlora", onClick = { method = "qlora" }, label = { Text("QLoRA") }, modifier = Modifier.padding(end = 6.dp))
                    FilterChip(selected = method == "lora", onClick = { method = "lora" }, label = { Text("LoRA") })
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(epochs, { epochs = it.filter { c -> c.isDigit() } }, label = { Text("Epochs") }, modifier = Modifier.width(84.dp), singleLine = true)
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("ترقية تلقائية عند النجاح", style = MaterialTheme.typography.bodySmall)
                        Text("افتراضياً: الترقية تتطلب موافقتك من شاشة المسار", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Switch(checked = autoPromote, onCheckedChange = { autoPromote = it; vm.settings.autoPromoteModel = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("المعلم المحلي (بدون API)", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = useLocal, onCheckedChange = { useLocal = it })
                }
                if (!useLocal) Text("متبقٍ من طلبات المعلم: ${vm.teacherService.remainingRequests()} / ${vm.teacherService.maxRequestsPerSession}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        vm.settings.autoPromoteModel = autoPromote
                        localStatus = null
                        val res = vm.startLearningPipeline(
                            vm.tradingProfile(model),
                            PipelineConfig(
                                mode = mode.name, topic = topic.trim(),
                                targetCount = (target.toIntOrNull() ?: 40).coerceIn(20, 500),
                                threshold = (threshold.toFloatOrNull() ?: 0.6f).coerceIn(0.2f, 0.95f),
                                useLocalTeacher = useLocal, category = category.ifBlank { "تداول" },
                                baseModel = baseModel.trim(), method = method,
                                epochs = (epochs.toIntOrNull() ?: 3).coerceIn(1, 10),
                                autoPromote = autoPromote
                            )
                        )
                        if (res is JobStartResult.AlreadyActive) {
                            localStatus = "هناك مهمة نشطة بالفعل: ${res.existing.kind.labelAr} — انتظر انتهاءها أولاً."
                        }
                    },
                    enabled = canStart && (mode != DistillationService.Mode.TOPIC || topic.isNotBlank() || vm.tradingProfile(model).subSpecializations.isNotEmpty()),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "جارٍ العمل…" else "بدء مسار التعلّم") }
                if (!vm.isEngineLoaded) Text("يتطلب تحميل النموذج الأساس أولاً.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(8.dp))
        }

        SectionCard(title = "قواعد التقييم العلمي في المسار") {
            Text("• التقسيم حسب وحدة المصدر (مقطع/مستند) مع بذرة حتمية — لا يتسرّب نفس المقطع/السؤال بين train وval.\n• الحد الأدنى للبوابة العلمية: ${EvalLogic.MIN_EVAL_SAMPLES} عينة val و${EvalLogic.MIN_EVAL_SAMPLES} عينة train، وval لا يُدرَّب عليه أبداً.\n• المقاييس حسابية/مرجعية: exact-match مطبَّع، token-F1، تغطية، keyword-recall (والتشابه الدلالي طبقة ثانية فقط).\n• العينة حتمية ببذرة ثابتة (${EvalLogic.EVAL_SEED}) — نفس أسئلة val تُطرح على الأساس والمرشح.\n• الترقية تتطلب اجتياز بوابة الدقة ${((vm.settings.minAccuracyGate * 100).toInt())}% + عدم تراجع الدقة بأكثر من ${(EvalLogic.REGRESSION_TOLERANCE * 100).toInt()}% أو token-F1 بأكثر من ${(EvalLogic.F1_REGRESSION_TOLERANCE * 100).toInt()}% + حد الثقة الأدنى لفارق bootstrap المقترن ≥ -${(EvalLogic.REGRESSION_TOLERANCE * 100).toInt()}%.\n• عند الفشل: رفض المرشح (يبقى الأساس نشطاً) + تقطير علاجي لنقاط الضعف + حزمة جديدة تلقائياً (حتى ${PipelineConfig().maxRemedialRounds} جولات).", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun queryFileName(ctx: android.content.Context, uri: Uri): String {
    var name = "candidate.gguf"
    try {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
    } catch (_: Exception) {}
    return name
}

private fun shareFile(ctx: android.content.Context, file: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "*/*"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }, "مشاركة ${file.name}"))
}
