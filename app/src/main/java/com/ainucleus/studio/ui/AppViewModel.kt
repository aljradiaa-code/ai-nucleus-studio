package com.ainucleus.studio.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.core.jobs.JobManager
import com.ainucleus.studio.core.jobs.JobStartResult
import com.ainucleus.studio.core.jobs.JobState
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.diagnostics.DiagnosticsReport
import com.ainucleus.studio.data.diagnostics.DiagnosticsService
import com.ainucleus.studio.data.eval.EvaluationService
import com.ainucleus.studio.data.integrity.ModelHealthReport
import com.ainucleus.studio.data.pipeline.PipelineConfig
import com.ainucleus.studio.data.pipeline.PipelineState
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.training.DistillationService
import com.ainucleus.studio.data.trading.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatMessage(
    val role: String,
    val content: String,
    val ts: Long = System.currentTimeMillis(),
    val usedRag: Boolean = false,
    val sources: List<RagService.Source> = emptyList(),
    val sourceScores: List<Float> = emptyList(),
    val grounding: Float? = null,
    val elapsedMs: Long = 0L,
    val literal: Boolean = false,
    val cancelled: Boolean = false
)

/** حالة المعلم الخارجي للعرض في بطاقة ثابتة (اختبار الاتصال/توليد/جلب معرفة). */
data class TeacherUiState(
    val busy: Boolean = false,
    val progress: Float? = null,
    val message: String? = null,
    val ok: Boolean? = null
)

class AppViewModel(private val app: AIApplication) : ViewModel() {
    private val container = app.container
    val modelRepo = container.modelRepo
    val knowledgeRepo = container.knowledgeRepo
    val trainingRepo = container.trainingRepo
    val evolutionRepo = container.evolutionRepo
    val settings = container.settings
    val ragService = container.ragService
    val evalService = container.evalService
    val teacherService = container.teacher
    val distillationService = container.distillationService
    val pipelineService = container.pipelineService
    val pipelineState: StateFlow<PipelineState?> = pipelineService.state
    val integrityService = container.integrityService
    val diagnosticsService = container.diagnosticsService
    val tradingRepo = container.tradingRepo

    private val inference = container.inference
    private val jobManager = container.jobManager

    /** حالة كل المهام النشطة والمنتهية (آخر 50 منتهية) — مصدر الحقيقة للشاشات. */
    val jobs: StateFlow<Map<String, JobState>> = jobManager.jobs

    /** قياسات بوابة الاستدلال (انتظار/تنفيذ) — تُعرض في شاشة التشخيص. */
    val inferenceMetrics = inference.metrics

    // ===== سلامة النماذج + التشخيص (المرحلة 5) =====
    private val _modelHealth = MutableStateFlow<Map<Long, ModelHealthReport>>(emptyMap())
    val modelHealth: StateFlow<Map<Long, ModelHealthReport>> = _modelHealth.asStateFlow()

    private val _diagnosticsReport = MutableStateFlow<DiagnosticsReport?>(null)
    val diagnosticsReport: StateFlow<DiagnosticsReport?> = _diagnosticsReport.asStateFlow()

    val diagnosticsRunning: StateFlow<Boolean> = jobManager.jobs
        .map { map -> map.values.any { it.kind == JobKind.DIAGNOSTICS && it.isActive } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** تحديث فحص السلامة السريع لكل النماذج (بنية GGUF + الحجم دون إعادة حساب SHA). */
    fun refreshModelHealth() = viewModelScope.launch {
        refreshModelHealthInternal()
    }

    private suspend fun refreshModelHealthInternal() {
        val models = withContext(Dispatchers.IO) { modelRepo.getAll() }
        val fresh = withContext(Dispatchers.IO) {
            models.associate { m ->
                val light = integrityService.lightCheck(m)
                val prev = _modelHealth.value[m.id]
                // لا نستبدل فحصاً عميقاً سابقاً بنفس الحجم بفحص سريع
                val keepDeep = prev != null && prev.hashChecked && prev.fileSize == light.fileSize &&
                    prev.status == light.status && prev.sha256Actual == light.sha256Actual
                m.id to if (keepDeep) prev!! else light
            }
        }
        _modelHealth.value = fresh
    }

    /** فحص كامل (SHA-256 + GGUF) لنموذج واحد عبر JobManager مع تحديث الحالة وقاعدة البيانات. */
    fun verifyModel(model: ModelEntity): JobStartResult {
        val active = jobManager.activeJob(JobKind.MODEL_VERIFICATION)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(JobKind.MODEL_VERIFICATION, "التحقق من سلامة ${model.name}…") {
            val report = integrityService.verify(
                model, useCache = false, persist = true, logEvent = true
            ) { frac ->
                update(progress = frac, message = "التحقق من ${model.name}: ${(frac * 100).toInt()}%")
            }
            _modelHealth.update { it + (model.id to report) }
            if (model.isActive && !report.loadable) {
                _engineStatus.value = "النموذج النشط غير سليم: ${report.summaryAr()}"
            }
            "${model.name} ${model.version}: ${report.summaryAr()}"
        }
    }

    /** فحص كامل لكل النماذج المثبتة (SHA-256 + GGUF) مع تقدّم إجمالي. */
    fun verifyAllModels(): JobStartResult {
        val active = jobManager.activeJob(JobKind.MODEL_VERIFICATION)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(JobKind.MODEL_VERIFICATION, "فحص سلامة جميع النماذج…") {
            val models = withContext(Dispatchers.IO) { modelRepo.getAll() }
            if (models.isEmpty()) return@start "لا توجد نماذج مثبتة لفحصها"
            var healthy = 0
            var warn = 0
            var unverified = 0
            var bad = 0
            models.forEachIndexed { index, model ->
                ensureActive()
                val report = integrityService.verify(
                    model, useCache = false, persist = true, logEvent = false
                ) { frac ->
                    val overall = (index + frac) / models.size
                    update(
                        progress = overall,
                        message = "فحص ${index + 1}/${models.size}: ${model.name} (${(frac * 100).toInt()}%)"
                    )
                }
                _modelHealth.update { it + (model.id to report) }
                when (report.status) {
                    com.ainucleus.studio.data.integrity.HealthStatus.HEALTHY -> healthy++
                    com.ainucleus.studio.data.integrity.HealthStatus.WARNING -> warn++
                    com.ainucleus.studio.data.integrity.HealthStatus.UNVERIFIED -> unverified++
                    else -> bad++
                }
            }
            if (bad > 0) {
                activeModel.value?.let { m ->
                    _modelHealth.value[m.id]?.takeIf { !it.loadable }?.let { r ->
                        _engineStatus.value = "النموذج النشط غير سليم: ${r.summaryAr()}"
                    }
                }
            }
            "فحص ${models.size} نموذجاً: $healthy سليم • $warn تحذير • $bad تالف/مفقود" +
                if (unverified > 0) " • $unverified غير مكتمل التنزيل" else ""
        }
    }

    /** تشغيل التشخيص الشامل (اختياريًا مع فحص عميق للتوليد/التمثيلات). */
    fun runDiagnostics(deepProbe: Boolean = false): JobStartResult {
        val active = jobManager.activeJob(JobKind.DIAGNOSTICS)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(
            JobKind.DIAGNOSTICS,
            if (deepProbe) "تشخيص عميق للنظام…" else "تشخيص النظام…"
        ) {
            val report = diagnosticsService.run(deepProbe = deepProbe) { msg ->
                update(message = msg)
            }
            _diagnosticsReport.value = report
            val ok = report.checks.count { it.severity == com.ainucleus.studio.data.diagnostics.DiagSeverity.OK }
            val warn = report.checks.count { it.severity == com.ainucleus.studio.data.diagnostics.DiagSeverity.WARN }
            val err = report.checks.count { it.severity == com.ainucleus.studio.data.diagnostics.DiagSeverity.ERROR }
            "التشخيص: ${report.overall.labelAr} — $ok سليم • $warn تحذير • $err خطأ"
        }
    }

    /** بوابة سلامة قبل تحميل النموذج: تعيد رسالة خطأ عربية أو null إن كان التحميل مسموحاً. */
    private suspend fun integrityGuardForLoad(model: ModelEntity, onStage: (String) -> Unit = {}): String? {
        if (!settings.verifyModelBeforeLoad) return null
        onStage("التحقق من سلامة النموذج (SHA-256 + GGUF)…")
        val report = try {
            integrityService.verify(model, useCache = true, persist = true, logEvent = false) { frac ->
                onStage("التحقق من سلامة النموذج: ${(frac * 100).toInt()}%")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            return "تعذّر التحقق من سلامة النموذج: ${e.message ?: e.javaClass.simpleName}"
        }
        _modelHealth.update { it + (model.id to report) }
        return if (report.loadable) null else
            "فشل فحص سلامة النموذج: ${report.summaryAr()}.\n\nأعد تنزيل النموذج أو استورد ملف GGUF سليماً من مختبر التدريب."
    }

    val isEngineLoaded: Boolean get() = inference.isLoaded
    val engineBackendName: String get() = inference.backendName
    val engineMemoryMB: Long get() = inference.memoryMB

    // ===== مختبر التدريب v3: التقطير + التقييم على val =====
    private val _distillationProgress = MutableStateFlow<DistillationService.Progress?>(null)
    val distillationProgress: StateFlow<DistillationService.Progress?> = _distillationProgress.asStateFlow()
    private val _distillationResult = MutableStateFlow<String?>(null)
    val distillationResult: StateFlow<String?> = _distillationResult.asStateFlow()

    fun startDistillation(request: DistillationService.Request): JobStartResult {
        if (jobManager.activeJob(JobKind.DISTILLATION) != null) {
            return JobStartResult.AlreadyActive(jobManager.activeJob(JobKind.DISTILLATION)!!)
        }
        _distillationResult.value = null
        return jobManager.start(JobKind.DISTILLATION, "جارٍ تجهيز التقطير…") {
            try {
                val r = distillationService.distill(request) { p ->
                    _distillationProgress.value = p
                    update(
                        progress = if (p.total > 0) p.done.toFloat() / p.total else null,
                        message = p.stage + if (p.total > 0) " (${p.done}/${p.total})" else ""
                    )
                }
                r.fold(
                    onSuccess = { s ->
                        val msg = "تم إنشاء مجموعة #${s.datasetId}: مقبول ${s.accepted} (مرفوض ${s.rejected}) — train ${s.train} / val ${s.valCount} — متوسط الجودة ${"%.2f".format(s.avgQuality)}"
                        _distillationResult.value = msg
                        msg
                    },
                    onFailure = { e ->
                        val msg = "فشل: ${e.message}"
                        _distillationResult.value = msg
                        throw e
                    }
                )
            } catch (ce: CancellationException) {
                _distillationResult.value = "أُلغيت العملية"
                _distillationProgress.value = _distillationProgress.value?.copy(running = false)
                throw ce
            } finally {
                _distillationProgress.value = _distillationProgress.value?.copy(running = false)
            }
        }
    }

    fun cancelDistillation(): Boolean = jobManager.cancelActive(JobKind.DISTILLATION)

    fun clearDistillationStatus() {
        if (_distillationProgress.value?.running != true) {
            _distillationProgress.value = null
            _distillationResult.value = null
        }
    }

    // ===== التقييم عبر JobManager (استيعاب / val / استرجاع RAG) =====

    private suspend fun runEvaluation(
        ctx: JobManager.JobContext,
        model: ModelEntity,
        datasetId: Long,
        retrievalOnly: Boolean
    ): String {
        if (!retrievalOnly && !inference.isLoaded) {
            throw IllegalStateException("حمّل النموذج أولاً من ساحة النموذج لإجراء التقييم.")
        }
        val startMsg = if (retrievalOnly) "جارٍ تقييم الاسترجاع…" else "جارٍ تقييم النموذج على val…"
        ctx.update(progress = 0f, message = startMsg)
        val onProgress: (Int, Int) -> Unit = { done, total ->
            ctx.update(
                progress = if (total > 0) done.toFloat() / total else null,
                message = "السؤال $done/$total"
            )
        }
        val r = if (retrievalOnly) {
            evalService.evalRetrieval(model.id, datasetId, ragService, onProgress = onProgress)
        } else {
            evalService.evalDataset(model.id, datasetId, onProgress = onProgress)
        }
        if (r.total > 0) {
            val type = if (retrievalOnly) "retrieval" else "dataset_val"
            evalService.saveResult(model.id, model.version, r, type)
            evolutionRepo.log(
                model.id, "eval_$type", if (retrievalOnly) "تقييم استرجاع RAG" else "تقييم على مجموعة التحقق",
                "النتيجة: ${r.correct}/${r.total} = ${(r.accuracy * 100).toInt()}%${if (r.failures.isNotEmpty()) " — ${r.failures.size} نقطة ضعف مسجلة" else ""}${r.note?.let { " — $it" } ?: ""}",
                severity = if (r.passed) "success" else "warning"
            )
        }
        return buildEvalMessage(r)
    }

    private fun buildEvalMessage(r: EvaluationService.EvalResult): String {
        return if (r.total == 0) (r.note ?: "لا توجد أمثلة تحقق")
        else "النتيجة: ${r.correct}/${r.total} = ${(r.accuracy * 100).toInt()}% — " +
            "${if (r.passed) "نجح وفق بوابة الجودة (${(settings.minAccuracyGate * 100).toInt()}%)" else "لم يجتز بوابة الجودة (${(settings.minAccuracyGate * 100).toInt()}%)"}" +
            "\nمقاييس مرجعية: exact ${((r.exactRate * 1000).toInt() / 10.0)}% • token-F1 ${"%.3f".format(r.avgTokenF1)} • keyword-recall ${((r.avgKeywordRecall * 1000).toInt() / 10.0)}%" +
            (if (!r.sufficientSample) "\n⚠ عينة غير كافية للبوابة العلمية (الحد الأدنى ${com.ainucleus.studio.data.eval.EvalLogic.MIN_EVAL_SAMPLES} أسئلة)" else "") +
            (r.note?.let { "\n$it" } ?: "") +
            (if (r.failures.isNotEmpty()) "\nسُجّلت ${r.failures.size} نقطة ضعف — استخدم «تقطير علاجي» أو «مسار التعلّم»." else "")
    }

    /** ملف التخصص الحالي للتداول (يُستخدم في التقطير ومسار التعلّم). */
    fun tradingProfile(model: ModelEntity): SpecializationProfile = _specialization.value ?: SpecializationProfile.default(model).copy(
        domain = "التداول",
        subSpecializations = listOf("الذهب XAUUSD", "إدارة المخاطر", "Heikin Ashi", "التحليل الفني")
    )

    // ===== المعلم الخارجي: حالة ثابتة للواجهة + عمليات غير محجوزة في الشاشة =====
    private val _teacherUi = MutableStateFlow(TeacherUiState())
    val teacherUi: StateFlow<TeacherUiState> = _teacherUi.asStateFlow()

    /** التخصص المحفوظ إن وُجد وإلا ملف التداول الافتراضي المرتبط بالنموذج. */
    private fun teacherProfile(model: ModelEntity): SpecializationProfile =
        _specialization.value ?: tradingProfile(model)

    fun clearTeacherUi() {
        if (!_teacherUi.value.busy) _teacherUi.value = TeacherUiState()
    }

    fun resetTeacherRequests() {
        teacherService.resetRequestCount()
        _teacherUi.value = _teacherUi.value.copy(message = "صُفّر عدّاد طلبات المعلم", ok = true)
    }

    fun testTeacherConnection() {
        if (_teacherUi.value.busy) return
        _teacherUi.value = TeacherUiState(busy = true, progress = 0f, message = "جارٍ اختبار اتصال المعلم…")
        viewModelScope.launch {
            try {
                val r = teacherService.testConnection()
                _teacherUi.value = r.fold(
                    onSuccess = { s ->
                        val shown = s.take(80).trim().ifBlank { "تم الاتصال" }
                        TeacherUiState(message = "متصل ✓: $shown", ok = true)
                    },
                    onFailure = { e ->
                        TeacherUiState(message = "فشل الاتصال: ${com.ainucleus.studio.data.teacher.TeacherErrorMessages.describe(e)}", ok = false)
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _teacherUi.value = TeacherUiState(
                    message = "فشل الاتصال: ${com.ainucleus.studio.data.teacher.TeacherErrorMessages.describe(e)}",
                    ok = false
                )
            }
        }
    }

    /** توليد أمثلة عبر المعلم ببوابة جودة ثم حفظها في Dataset وتقرير تدقيقها العلمي. */
    fun generateTeacherDataset(
        model: ModelEntity,
        topic: String,
        subTopics: List<String>,
        count: Int,
        category: String,
        datasetName: String
    ) {
        if (topic.isBlank()) {
            _teacherUi.value = TeacherUiState(message = "اكتب الموضوع أولاً.", ok = false)
            return
        }
        if (_teacherUi.value.busy) return
        _teacherUi.value = TeacherUiState(busy = true, progress = 0f, message = "جارٍ تجهيز طلب المعلم…")
        viewModelScope.launch {
            try {
                val profile = teacherProfile(model)
                val examples = teacherService.generateExamples(
                    topic = topic,
                    subTopics = subTopics,
                    count = count.coerceIn(1, 100),
                    category = category.ifBlank { "عام" },
                    profile = profile
                ) { done, total, accepted, rejected ->
                    _teacherUi.value = TeacherUiState(
                        busy = true,
                        progress = if (total > 0) done.toFloat() / total else null,
                        message = "توليد أمثلة المعلم: $done/$total (مقبول $accepted — مرفوض $rejected)"
                    )
                }
                _teacherUi.value = TeacherUiState(busy = true, progress = 0.95f, message = "حفظ الأمثلة وتدقيق التقسيم العلمي…")
                val name = datasetName.ifBlank { "مجموعة المعلم ${topic.take(30)}" }
                val dsId = teacherService.saveDataset(model.id, name, topic, examples)
                val audit = trainingRepo.auditDataset(dsId)
                val avg = examples.map { it.qualityScore }.average().let { if (it.isNaN()) 0.0 else it }
                val auditNote = if (audit.ok) "التدقيق العلمي ✓ (train ${audit.trainCount} / val ${audit.valCount})"
                else "⚠ التدقيق العلمي: ${audit.issues.joinToString("؛ ")} — لا يُسمح بالتصدير/التقييم قبل الاجتياز"
                _teacherUi.value = TeacherUiState(
                    busy = false,
                    message = "تم حفظ ${examples.size} مثالاً معتمداً (متوسط الجودة ${"%.2f".format(avg)}) في مجموعة #$dsId — $auditNote",
                    ok = audit.ok
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _teacherUi.value = TeacherUiState(
                    busy = false,
                    message = "فشل التوليد: ${com.ainucleus.studio.data.teacher.TeacherErrorMessages.describe(e)}",
                    ok = false
                )
            }
        }
    }

    /** جلب معرفة من المعلم وتخزينها وفهرستها محلياً (وفق التخصص المحفوظ). */
    fun fetchTeacherKnowledge(model: ModelEntity, topic: String, count: Int) {
        if (topic.isBlank()) {
            _teacherUi.value = TeacherUiState(message = "اكتب موضوع المعرفة أولاً.", ok = false)
            return
        }
        if (_teacherUi.value.busy) return
        _teacherUi.value = TeacherUiState(busy = true, progress = 0f, message = "جارٍ جلب المعرفة من المعلم…")
        viewModelScope.launch {
            try {
                val profile = teacherProfile(model)
                val r = teacherService.fetchKnowledge(model.id, topic, count, profile)
                r.fold(
                    onSuccess = { n ->
                        if (n <= 0) {
                            _teacherUi.value = TeacherUiState(
                                busy = false,
                                message = "لم يُرجع المعلم فقرات معرفية صالحة (0). جرّب موضوعاً أوضح أو أعد المحاولة.",
                                ok = false
                            )
                            return@fold
                        }
                        var msg = "خُزّنت $n وحدة معرفية في قاعدة المعرفة المحلية."
                        if (inference.isLoaded) {
                            val p = ragService.indexAll(model.id) { pr ->
                                _teacherUi.value = TeacherUiState(
                                    busy = true,
                                    progress = if (pr.total > 0) pr.done.toFloat() / pr.total else null,
                                    message = "فهرسة ذاكرة النموذج: ${pr.done}/${if (pr.total > 0) pr.total else "…"}"
                                )
                            }
                            msg += " وفُهرست ${p.done} من ${p.total} مقطعاً" +
                                if (p.failed > 0) " (فشل ${p.failed})." else "."
                        } else {
                            msg += " حمّل النموذج ثم ابنِ الفهرس من صفحة المعرفة."
                        }
                        loadKnowledgeStats(model.id)
                        _teacherUi.value = TeacherUiState(busy = false, message = msg, ok = true)
                    },
                    onFailure = { e ->
                        _teacherUi.value = TeacherUiState(
                            busy = false,
                            message = "فشل جلب المعرفة: ${com.ainucleus.studio.data.teacher.TeacherErrorMessages.describe(e)}",
                            ok = false
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _teacherUi.value = TeacherUiState(
                    busy = false,
                    message = "فشل جلب المعرفة: ${com.ainucleus.studio.data.teacher.TeacherErrorMessages.describe(e)}",
                    ok = false
                )
            }
        }
    }

    // ===== مسار التعلّم المغلق (LearningPipeline) =====

    fun startLearningPipeline(profile: SpecializationProfile, config: PipelineConfig): JobStartResult {
        val active = jobManager.activeJob(JobKind.LEARNING_PIPELINE) ?: jobManager.activeJob(JobKind.PIPELINE_CANDIDATE)
        if (active != null) return JobStartResult.AlreadyActive(active)
        if (!inference.isLoaded) return jobManager.start(JobKind.LEARNING_PIPELINE, "تحضير مسار التعلّم…") {
            throw IllegalStateException("حمّل النموذج الأساس أولاً من ساحة النموذج.")
        }
        return jobManager.start(JobKind.LEARNING_PIPELINE, "تحضير مسار التعلّم…") {
            val model = modelRepo.getActive() ?: throw IllegalStateException("فعّل نموذجاً أولاً من ساحة النموذج.")
            val r = pipelineService.prepare(model, profile, config.copy(autoPromote = settings.autoPromoteModel)) { stage, frac ->
                update(progress = frac?.coerceIn(0f, 1f), message = stage)
            }
            r.fold(
                onSuccess = { st ->
                    "اكتمل التحضير: مجموعة #${st.datasetId} — الأساس ${(st.baseline?.accuracy ?: 0f).times(100).toInt()}% — الحزمة جاهزة وبانتظار استيراد المرشح"
                },
                onFailure = { throw it }
            )
        }
    }

    /** استيراد GGUF كمرشح، وإن كان هناك مسار تعلّم بانتظاره يُقيَّم تلقائياً ويُقارن بالأساس. */
    fun importCandidateAndEvaluate(model: ModelEntity, uri: Uri, fileName: String, method: String = "qlora"): JobStartResult {
        val active = jobManager.activeJob(JobKind.PIPELINE_CANDIDATE) ?: jobManager.activeJob(JobKind.LEARNING_PIPELINE)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(JobKind.PIPELINE_CANDIDATE, "جارٍ استيراد المرشح…") {
            update(progress = null, message = "جارٍ نسخ والتحقق من GGUF…")
            val dsId = pipelineState.value?.datasetId
            val version = trainingRepo.importTrainedModel(model, uri, fileName, method, datasetId = dsId)
                .getOrElse { throw it }
            val st = pipelineService.state.value
            if (st != null && st.isWaitingForCandidate && st.modelId == model.id) {
                update(progress = 0f, message = "بدأ تقييم المرشح ${version.versionLabel}…")
                val r = pipelineService.evaluateCandidate(model, version, tradingProfile(model)) { stage, frac ->
                    update(progress = frac?.coerceIn(0f, 1f), message = stage)
                }
                r.fold(onSuccess = { s -> s.message ?: "انتهى تقييم المرشح" }, onFailure = { throw it })
            } else {
                "تم استيراد المرشح ${version.versionLabel} — قيّم المرشح أو رقّه من تبويب «التصدير والاستيراد»."
            }
        }
    }

    fun approvePipelinePromotion() {
        val active = jobManager.activeJob(JobKind.LEARNING_PIPELINE) ?: jobManager.activeJob(JobKind.PIPELINE_CANDIDATE)
        if (active != null) return
        jobManager.start(JobKind.LEARNING_PIPELINE, "اعتماد الترقية…") {
            val model = modelRepo.getActive() ?: throw IllegalStateException("لا يوجد نموذج نشط.")
            val r = pipelineService.approvePromotion(model)
            r.fold(onSuccess = { it.message ?: "تمت الترقية" }, onFailure = { throw it })
        }
    }

    fun rejectPipelinePromotion() = viewModelScope.launch {
        val model = modelRepo.getActive() ?: return@launch
        pipelineService.rejectPromotion(model)
    }

    fun clearPipelineState() {
        if (jobManager.activeJob(JobKind.LEARNING_PIPELINE) != null || jobManager.activeJob(JobKind.PIPELINE_CANDIDATE) != null) return
        pipelineService.dismiss()
    }

    fun cancelWaitingPipeline() {
        if (jobManager.activeJob(JobKind.LEARNING_PIPELINE) != null || jobManager.activeJob(JobKind.PIPELINE_CANDIDATE) != null) return
        pipelineService.cancelWaiting()
    }

    /** ترقية مرشح مستورد يدوياً (من تبويب التصدير والاستيراد) وإعادة تحميله إن كان المحرك يعمل. */
    fun promoteVersion(model: ModelEntity, versionId: Long) = viewModelScope.launch {
        try {
            val v = trainingRepo.promoteVersion(model.id, versionId)
            val active = modelRepo.getActive()
            val wasLoadedHere = inference.isLoaded && active?.id == model.id
            if (wasLoadedHere) {
                try {
                    val path = v.filePath
                    if (!path.isNullOrBlank() && java.io.File(path).exists()) {
                        inference.unload()
                        val ok = inference.load(path, settings.contextLength, settings.threadCount)
                        _engineStatus.value = if (ok) "تمت ترقية النموذج إلى ${v.versionLabel} وأُعيد تحميله (${inference.backendName})"
                        else "تمت الترقية إلى ${v.versionLabel} لكن فشل إعادة التحميل — جرّب من ساحة النموذج"
                    } else {
                        _engineStatus.value = "تمت الترقية إلى ${v.versionLabel} لكن ملف المرشح غير موجود"
                    }
                } catch (e: Exception) {
                    _engineStatus.value = "تمت الترقية إلى ${v.versionLabel} — فشل إعادة التحميل: ${e.message}"
                }
            } else {
                _engineStatus.value = "تمت الترقية إلى ${v.versionLabel} — شغّل النموذج من ساحة النموذج"
            }
        } catch (e: Exception) {
            _engineStatus.value = "فشل الترقية: ${e.message}"
        }
    }

    fun rejectVersion(model: ModelEntity, versionId: Long) = viewModelScope.launch {
        try {
            trainingRepo.rejectVersion(model.id, versionId, "رفض يدوي من شاشة التدريب")
        } catch (_: Exception) {}
    }

    /** تقييم نموذج على مجموعة تحقق (val) أو تقييم استرجاع RAG عبر مهمة مركزية. */
    fun evaluateDataset(model: ModelEntity, datasetId: Long, retrievalOnly: Boolean): JobStartResult {
        val kind = if (retrievalOnly) JobKind.EVAL_RETRIEVAL else JobKind.EVAL_VAL
        val initial = if (retrievalOnly) "جارٍ تقييم الاسترجاع…" else "جارٍ تقييم النموذج على val…"
        return jobManager.start(kind, initial) {
            runEvaluation(this, model, datasetId, retrievalOnly)
        }
    }

    /** تقييم الاستيعاب بأسئلة يحددها المستخدم عبر مهمة مركزية. */
    fun evaluateComprehension(model: ModelEntity, questions: List<EvaluationService.EvalQuestion>): JobStartResult {
        return jobManager.start(JobKind.EVAL_COMPREHENSION, "جارٍ تقييم الاستيعاب…") {
            if (questions.isEmpty()) throw IllegalArgumentException("أضف سؤالاً واحداً على الأقل بالصيغة: سؤال|كلمات_مفتاحية")
            if (!inference.isLoaded) throw IllegalStateException("حمّل النموذج أولاً من ساحة النموذج لإجراء التقييم.")
            update(progress = 0f, message = "جارٍ تقييم الاستيعاب…")
            val r = evalService.evalComprehension(
                model.id, questions,
                onProgress = { done, total ->
                    update(
                        progress = if (total > 0) done.toFloat() / total else null,
                        message = "السؤال $done/$total"
                    )
                }
            )
            if (r.total > 0) {
                evalService.saveResult(model.id, model.version, r, "comprehension")
                evolutionRepo.log(
                    model.id, "eval_comprehension", "تقييم استيعاب",
                    "النتيجة: ${r.correct}/${r.total} = ${(r.accuracy * 100).toInt()}%${if (r.failures.isNotEmpty()) " — ${r.failures.size} نقطة ضعف مسجلة" else ""}",
                    severity = if (r.passed) "success" else "warning"
                )
            }
            buildEvalMessage(r)
        }
    }

    val models: StateFlow<List<ModelEntity>> = modelRepo.observeAll().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val activeModel: StateFlow<ModelEntity?> = modelRepo.observeActive().stateIn(viewModelScope, SharingStarted.Lazily, null)

    private val _engineStatus = MutableStateFlow("غير محمّل")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    // حالة تحميل النموذج — لمنع المستخدم من التنقل قبل اكتمال التحميل
    private val _isLoadingModel = MutableStateFlow(false)
    val isLoadingModel: StateFlow<Boolean> = _isLoadingModel.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()

    /** النص الجزئي أثناء البث التدريجي للرد الحالي. */
    private val _chatPartial = MutableStateFlow("")
    val chatPartial: StateFlow<String> = _chatPartial.asStateFlow()

    /** مشتقة من JobManager: لا توجد حالة توليد محلية منفصلة. */
    val isGenerating: StateFlow<Boolean> = jobManager.jobs
        .map { map -> map.values.any { it.kind == JobKind.CHAT_GENERATION && it.isActive } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _specialization = MutableStateFlow<SpecializationProfile?>(null)
    val specialization: StateFlow<SpecializationProfile?> = _specialization.asStateFlow()

    val portfolio: StateFlow<Portfolio> = tradingRepo.portfolio
    val backtestProgress: StateFlow<Float> = tradingRepo.backtestProgress
    val backtestResult: StateFlow<BacktestResult?> = tradingRepo.backtestResult
    val backtestPortfolio: StateFlow<Portfolio> = tradingRepo.backtestPortfolio
    val backtestTrades: StateFlow<List<Trade>> = tradingRepo.backtestTrades
    val backtestFrame: StateFlow<BacktestFrame> = tradingRepo.backtestFrame
    val tradingCandles: StateFlow<List<Candle>> = tradingRepo.tradingCandles
    val wsConnected: StateFlow<Boolean> = tradingRepo.wsConnected
    val trades: StateFlow<List<Trade>> = tradingRepo.trades

    fun addModel(name: String, version: String, url: String, sizeBytes: Long, sha256: String?, quant: String) = viewModelScope.launch { modelRepo.addModel(name, version, url, sizeBytes, sha256, quant) }
    fun setActive(id: Long) = viewModelScope.launch { modelRepo.setActive(id) }
    fun startDownload(id: Long) = modelRepo.startDownload(id)
    fun pauseDownload(id: Long) = modelRepo.pauseDownload(id)
    fun resumeDownload(id: Long) = modelRepo.resumeDownload(id)
    fun deleteModel(model: ModelEntity) = viewModelScope.launch { modelRepo.deleteModel(model) }
    fun observeDownload(id: Long) = modelRepo.observeDownload(id)

    /**
     * يحمل النموذج عبر بوابة الاستدلال (أولوية CONTROL) في خيط خلفي.
     * لا يسمح بالتحميل المتزامن لنموذجين.
     */
    fun loadModel(model: ModelEntity) = viewModelScope.launch {
        if (_isLoadingModel.value) return@launch  // منع التحميل المتزامن
        if (model.status != "verified") { _engineStatus.value = "النموذج غير مُتحقق منه."; return@launch }
        if (model.filePath.isBlank()) { _engineStatus.value = "ملف النموذج غير موجود."; return@launch }
        val memCheck = checkMemoryBeforeLoad(model)
        if (memCheck != null) { _engineStatus.value = memCheck; return@launch }

        _isLoadingModel.value = true
        _engineStatus.value = "جارٍ تحميل النموذج… (${model.name})"
        try {
            val guardError = integrityGuardForLoad(model) { msg -> _engineStatus.value = msg }
            if (guardError != null) {
                _engineStatus.value = guardError
                return@launch
            }
            _engineStatus.value = "جارٍ تحميل النموذج… (${model.name})"
            val ok = inference.load(model.filePath, settings.contextLength, settings.threadCount)
            if (ok) {
                _engineStatus.value = "محرك: ${inference.backendName} | ذاكرة: ${inference.memoryMB}MB"
            } else {
                _engineStatus.value = "فشل التحميل — تأكد من أن الملف بصيغة GGUF صحيحة"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            _engineStatus.value = "خطأ: ${e.message}"
        } finally {
            _isLoadingModel.value = false
        }
    }

    fun refreshEngineStatus() {
        if (inference.isLoaded) {
            _engineStatus.value = "محرك: ${inference.backendName} | ذاكرة: ${inference.memoryMB}MB"
        }
    }

    fun unloadModel() = viewModelScope.launch {
        if (_isLoadingModel.value) {
            _engineStatus.value = "انتظر انتهاء تحميل النموذج أولاً"
            return@launch
        }
        try {
            _engineStatus.value = "جارٍ إلغاء تحميل النموذج…"
            inference.unload()
            _engineStatus.value = "غير محمّل"
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            _engineStatus.value = "خطأ: ${e.message}"
        }
    }

    /**
     * المحادثة تمر عبر JobManager (نوع CHAT_GENERATION) وبوابة الاستدلال بأولوية CHAT.
     * الضغط المزدوج لا يبدأ إلا مهمة واحدة، والتحميل التلقائي للنموذج يتم بنفس الأولوية العالية.
     */
    fun sendChat(message: String, useRag: Boolean) {
        if (message.isBlank()) return
        _chatPartial.value = ""
        jobManager.start(JobKind.CHAT_GENERATION, "جارٍ تجهيز الرد…") {
            val startedAt = System.currentTimeMillis()
            _chatMessages.value = _chatMessages.value + ChatMessage("user", message, startedAt)
            val allowTokens = java.util.concurrent.atomic.AtomicBoolean(true)
            var lastProgressUpdate = 0L
            val onToken: (String) -> Unit = { piece ->
                if (allowTokens.get() && piece.isNotEmpty()) {
                    _chatPartial.value = _chatPartial.value + piece
                    val now = System.currentTimeMillis()
                    if (now - lastProgressUpdate >= 150) {
                        lastProgressUpdate = now
                        update(message = "جارٍ توليد الرد… ${_chatPartial.value.length} حرفاً")
                    }
                }
            }
            try {
                val model = modelRepo.getActive()
                    ?: throw IllegalStateException("لا يوجد نموذج نشط. فعّل نموذجاً من ساحة النموذج أولاً.")

                // إذا لم يكن المحرك محمّلاً، حمّله الآن عبر البوابة ذات الأولوية العليا
                if (!inference.isLoaded) {
                    if (model.filePath.isBlank()) {
                        throw IllegalStateException("ملف النموذج غير موجود. ارفع النموذج أو نزّله من المكتبة.")
                    }
                    val guardError = integrityGuardForLoad(model) { msg -> update(message = msg) }
                    if (guardError != null) {
                        _engineStatus.value = guardError
                        throw IllegalStateException(guardError)
                    }
                    checkMemoryBeforeLoad(model)?.let { throw IllegalStateException(it) }
                    update(message = "جارٍ تحميل النموذج…")
                    _engineStatus.value = "جارٍ تحميل النموذج…"
                    _isLoadingModel.value = true
                    val loaded = try {
                        inference.load(model.filePath, settings.contextLength, settings.threadCount)
                    } finally {
                        _isLoadingModel.value = false
                    }
                    if (!loaded) {
                        _engineStatus.value = "فشل التحميل"
                        throw IllegalStateException(
                            "فشل تحميل النموذج.\n\nأسباب محتملة:\n• الملف ليس بصيغة GGUF صحيحة\n• ذاكرة الهاتف غير كافية\n• الملف تالف\n\nجرّب نموذجاً أصغر مثل Qwen2.5-0.5B."
                        )
                    }
                    _engineStatus.value = "محرك: ${inference.backendName}"
                }

                update(message = "جارٍ توليد الرد…")
                val profile = _specialization.value ?: tradingProfile(model)
                // سجل المحادثة ينتهي برسالة المستخدم الحالية — نستبعدها من السجل ونأخذ آخر 6 أدوار
                val history = _chatMessages.value.dropLast(1).filter { it.role == "user" || it.role == "assistant" }
                    .takeLast(6).map { (if (it.role == "assistant") "assistant" else "user") to it.content }
                val result = if (useRag) {
                    ragService.answerWithSources(model.id, message, history = history, profile = profile, onToken = onToken)
                } else {
                    val msgs = listOf("system" to RagService.buildSystemPrompt(profile)) + history + ("user" to message)
                    val ans = inference.chat(
                        msgs,
                        maxTokens = RagService.ANSWER_MAX_TOKENS,
                        temperature = settings.temperature,
                        priority = InferencePriority.CHAT,
                        onToken = onToken
                    )
                    RagService.AnswerWithSources(ans, emptyList(), false)
                }
                val elapsed = System.currentTimeMillis() - startedAt
                allowTokens.set(false)
                _chatMessages.value = _chatMessages.value + ChatMessage(
                    role = "assistant",
                    content = result.answer,
                    ts = System.currentTimeMillis(),
                    usedRag = result.usedRag,
                    sources = result.sources,
                    sourceScores = result.sourceScores,
                    grounding = result.grounding,
                    elapsedMs = elapsed,
                    literal = result.literal
                )
                _chatPartial.value = ""
                "تم توليد الرد (${result.answer.length} حرفاً في ${elapsed / 1000.0} ث)"
            } catch (ce: CancellationException) {
                allowTokens.set(false)
                val partial = _chatPartial.value
                val elapsed = System.currentTimeMillis() - startedAt
                _chatPartial.value = ""
                val body = if (partial.isNotBlank()) "$partial\n\n⏹ أُوقف التوليد عند طلبك" else "⏹ أُوقف التوليد عند طلبك"
                _chatMessages.value = _chatMessages.value + ChatMessage("assistant", body, System.currentTimeMillis(), useRag, elapsedMs = elapsed, cancelled = true)
                throw ce
            } catch (e: Throwable) {
                allowTokens.set(false)
                val elapsed = System.currentTimeMillis() - startedAt
                val partial = _chatPartial.value
                _chatPartial.value = ""
                val body = if (partial.isNotBlank()) "$partial\n\nخطأ: ${e.message}" else "خطأ: ${e.message}"
                _chatMessages.value = _chatMessages.value + ChatMessage("assistant", body, System.currentTimeMillis(), useRag, elapsedMs = elapsed)
                throw e
            } finally {
                allowTokens.set(false)
            }
        }
    }

    /** يوقف توليد الرد الجاري فوراً (طلب إيقاف أصلي + إلغاء المهمة). */
    fun stopChat(): Boolean {
        inference.requestStop()
        return jobManager.cancelActive(JobKind.CHAT_GENERATION)
    }

    fun clearChat() { _chatMessages.value = emptyList(); _chatPartial.value = "" }

    /**
     * فحص الذاكرة المتاحة قبل تحميل النموذج — يمنع قتل العملية بواسطة النظام
     * (LMK) الذي يبدو للمستخدم كأنه «التطبيق أُغلق فوراً».
     * يعيد null إذا كانت الذاكرة كافية، أو رسالة عربية إذا كانت غير كافية.
     */
    private fun checkMemoryBeforeLoad(model: ModelEntity): String? {
        return try {
            val file = java.io.File(model.filePath)
            val modelBytes = if (file.exists()) file.length() else model.expectedSizeBytes
            if (modelBytes <= 0) return null
            val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val needed = modelBytes + 400L * 1024 * 1024  // النموذج + سياق التوليد + سياق التمثيلات + مخازن الحساب
            val avail = mi.availMem
            if (avail < needed) {
                val availMb = avail / (1024 * 1024)
                val needMb = needed / (1024 * 1024)
                val sizeMb = modelBytes / (1024 * 1024)
                "الذاكرة المتاحة غير كافية لتحميل هذا النموذج بأمان.\n\n" +
                "متاح الآن: ${availMb}MB | مطلوب تقريباً: ${needMb}MB (حجم النموذج ${sizeMb}MB + مساحة السياق)\n\n" +
                "الحلول:\n• أغلق التطبيقات الأخرى وحاول مجدداً\n• استخدم نموذجاً أصغر (مثل Qwen2.5-0.5B بضغط Q4 بدلاً من Q8)\n• أعد تشغيل الهاتف لتحرير الذاكرة"
            } else null
        } catch (_: Throwable) { null }
    }

    // ===== فهرسة المعرفة المحلية (تعلّم من PDF وغيره) =====
    private val _ragIndexProgress = MutableStateFlow<RagService.IndexProgress?>(null)
    val ragIndexProgress: StateFlow<RagService.IndexProgress?> = _ragIndexProgress.asStateFlow()

    fun indexRag(model: ModelEntity): JobStartResult {
        val active = jobManager.activeJob(JobKind.KNOWLEDGE_INDEXING)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(JobKind.KNOWLEDGE_INDEXING, "جارٍ فهرسة المعرفة…") {
            _ragIndexProgress.value = RagService.IndexProgress(0, -1, 0) // -1 = جارٍ العد
            try {
                if (!inference.isLoaded) throw IllegalStateException("حمّل النموذج أولاً حتى تستطيع بناء الفهرس.")
                val result = ragService.indexAll(model.id) { p ->
                    _ragIndexProgress.value = p
                    update(
                        progress = if (p.total > 0) p.done.toFloat() / p.total else null,
                        message = "فهرسة المعرفة: ${p.done}/${p.total}" + if (p.failed > 0) " (فشل ${p.failed})" else ""
                    )
                }
                _ragIndexProgress.value = result
                loadKnowledgeStats(model.id)
                "فُهرست ${result.done} من ${result.total} مقطعاً" + if (result.failed > 0) " (فشل ${result.failed})" else ""
            } catch (ce: CancellationException) {
                _ragIndexProgress.value = null
                throw ce
            }
        }
    }

    // ===== التحقق من المعرفة المُتعلَّمة (دليل أن النموذج «تلقى» البيانات) =====

    /** إحصاءات المعرفة: (إجمالي المقاطع، المقاطع المفهرسة بتمثيلات) */
    private val _knowledgeStats = MutableStateFlow<Pair<Int, Int>?>(null)
    val knowledgeStats: StateFlow<Pair<Int, Int>?> = _knowledgeStats.asStateFlow()

    fun loadKnowledgeStats(modelId: Long) = viewModelScope.launch {
        _knowledgeStats.value = knowledgeRepo.getChunks(modelId).size to app.database.knowledgeDao().countIndexed(modelId)
    }

    data class RetrievalHit(
        val docName: String,
        val page: Int,
        val heading: String?,
        val score: Float,
        val snippet: String,
        val hasEmbedding: Boolean
    )

    private val _retrievalTest = MutableStateFlow<List<RetrievalHit>?>(null)
    val retrievalTest: StateFlow<List<RetrievalHit>?> = _retrievalTest.asStateFlow()

    private val _retrievalTesting = MutableStateFlow(false)
    val retrievalTesting: StateFlow<Boolean> = _retrievalTesting.asStateFlow()

    /** معلومات آخر استرجاع: (الزمن بالمللي ثانية، هل استُخدم التضمين الدلالي). */
    private val _retrievalInfo = MutableStateFlow<Pair<Long, Boolean>?>(null)
    val retrievalInfo: StateFlow<Pair<Long, Boolean>?> = _retrievalInfo.asStateFlow()

    /**
     * اختبار الاسترجاع: يجيب على «ماذا يعرف النموذج فعلياً؟»
     * يعرض المقاطع التي سيُدمجها في برومبت المحادثة لهذا السؤال بالضبط،
     * مع درجة الارتباط والمصدر والصفحة — إثبات مباشر للتغذية.
     */
    fun testRetrieval(modelId: Long, query: String) = viewModelScope.launch {
        if (query.isBlank()) return@launch
        _retrievalTesting.value = true
        try {
            val r = ragService.retrieve(modelId, query)
            _retrievalInfo.value = r.elapsedMs to r.denseUsed
            _retrievalTest.value = r.chunks.mapIndexed { i, c ->
                val doc = app.database.knowledgeDao().getDocument(c.documentId)
                RetrievalHit(
                    docName = doc?.fileName ?: "مستند",
                    page = c.pageNumber,
                    heading = c.heading,
                    score = r.scores.getOrElse(i) { 0f },
                    snippet = c.content,
                    hasEmbedding = !c.embedding.isNullOrBlank()
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            _retrievalTest.value = emptyList()
            _retrievalInfo.value = null
        } finally {
            _retrievalTesting.value = false
        }
    }

    /** استيراد مستند ثم فهرسته فوراً — التعلم المحلي من الملفات */
    fun importAndIndex(model: ModelEntity, uri: Uri, fileName: String, onDone: (String) -> Unit) = viewModelScope.launch {
        try {
            val imported = knowledgeRepo.importDocument(model.id, uri, fileName)
            var msg = "تم استيراد $fileName\nالصفحات: ${imported.pages} • المقاطع: ${imported.chunks}"
            if (imported.warning != null) msg += "\n⚠ ${imported.warning}"
            if (inference.isLoaded && settings.ragDenseEnabled) {
                val p = ragService.indexAll(model.id) { pr -> _ragIndexProgress.value = pr }
                msg += "\nفُهرست ${p.done} مقطعاً بتمثيلات دلالية" + if (p.failed > 0) " (فشل ${p.failed})" else ""
            } else if (!inference.isLoaded) {
                msg += "\nالاسترجاع المعجمي جاهز فوراً. حمّل النموذج ثم اضغط «بناء فهرس المعرفة» لإضافة التمثيلات الدلالية اختيارياً"
            } else {
                msg += "\nالاسترجاع المعجمي (BM25) جاهز فوراً — التمثيلات الدلالية اختيارية من الإعدادات"
            }
            evolutionRepo.log(model.id, "knowledge_index", "تغذية معرفية محلية", "$fileName → ${imported.chunks} مقطعاً" + (imported.warning?.let { " — $it" } ?: ""))
            loadKnowledgeStats(model.id)
            onDone(msg)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            onDone("فشل الاستيراد: ${e.message}")
        }
    }

    /** حذف مستند معرفي وكل مقاطعه ثم تحديث الإحصاءات — لتقليل الضجيج ورفع دقة الاسترجاع. */
    fun deleteKnowledgeDocument(
        model: ModelEntity,
        doc: com.ainucleus.studio.data.db.entity.DocumentEntity,
        onDone: (String) -> Unit
    ) = viewModelScope.launch {
        try {
            val removed = knowledgeRepo.deleteDocument(doc)
            _retrievalTest.value = null
            evolutionRepo.log(model.id, "knowledge_delete", "حذف مستند معرفي", "${doc.fileName} — أُزيل $removed مقطعاً")
            loadKnowledgeStats(model.id)
            onDone("حُذف المستند ${doc.fileName} مع $removed مقطعاً ✓")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            onDone("فشل حذف المستند: ${e.message}")
        }
    }

    fun setSpecialization(profile: SpecializationProfile) { _specialization.value = profile }
    fun loadSpecialization(model: ModelEntity) { _specialization.value = SpecializationProfile.default(model) }

    fun connectWebSocket(symbol: String, timeframe: Timeframe) = tradingRepo.connectWebSocket(symbol, timeframe)
    fun disconnectWebSocket() = tradingRepo.disconnectWebSocket()

    // ===== الباكتيست عبر JobManager =====

    /** يبني إعدادات الباكتيست وفق الوضع: تقني فوري بلا LLM، أو LLM بسقف استدعاءات وفصل عن ذاكرة المحفظة. */
    private fun backtestConfig(mode: BacktestMode, maxLlmCalls: Int): BacktestConfig =
        if (mode == BacktestMode.TECHNICAL) {
            BacktestConfig(
                mode = BacktestMode.TECHNICAL,
                analysisInterval = 1,
                maxCandlesPerTimeframe = 100,
                warmupBars = 30,
                minBars = 25,
                eventCooldown = 3,
                maxSignalCalls = 0,
                maxLessonCalls = 0
            )
        } else {
            BacktestConfig(
                mode = BacktestMode.LLM,
                analysisInterval = 30,
                maxCandlesPerTimeframe = 50,
                warmupBars = 20,
                minBars = 10,
                maxSignalCalls = maxLlmCalls.coerceIn(1, 200),
                maxLessonCalls = (maxLlmCalls / 2).coerceAtLeast(1),
                eventCooldown = 10
            )
        }

    /** تقدير تقريبي لعدد الشموع المُقيَّمة واستدعاءات LLM قبل البدء (للعرض للمستخدم). */
    fun estimateBacktest(mode: BacktestMode, maxLlmCalls: Int, candlesByTimeframe: Map<Timeframe, List<Candle>>): Pair<Int, Int> {
        val cfg = backtestConfig(mode, maxLlmCalls)
        val exec = Timeframe.values().firstOrNull { !candlesByTimeframe[it].isNullOrEmpty() }
            ?.let { candlesByTimeframe[it] }.orEmpty()
        if (exec.size < 2) return 0 to 0
        val n = exec.size
        val start = if (n > cfg.maxCandlesPerTimeframe) cfg.maxCandlesPerTimeframe else cfg.warmupBars.coerceAtMost(n - 1)
        val evaluated = (n - 1 - start).coerceAtLeast(0)
        val rawCalls = 1 + evaluated / cfg.analysisInterval.coerceAtLeast(1)
        val calls = if (cfg.maxSignalCalls > 0) rawCalls.coerceAtMost(cfg.maxSignalCalls) else rawCalls
        return evaluated to calls
    }

    private suspend fun runBacktestJob(
        ctx: JobManager.JobContext,
        candlesByTimeframe: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        mode: BacktestMode = BacktestMode.TECHNICAL,
        maxLlmCalls: Int = 20
    ): String {
        tradingRepo.resetBacktestState()
        val technical = mode == BacktestMode.TECHNICAL
        val config = backtestConfig(mode, maxLlmCalls)
        if (!technical && !inference.isLoaded) {
            throw IllegalStateException("وضع LLM يتطلب تحميل النموذج أولاً من ساحة النموذج، أو اختر «تقني سريع» الذي لا يحتاج LLM.")
        }
        if (candlesByTimeframe.isEmpty()) throw IllegalArgumentException("لا توجد شموع لتشغيل الباكتيست. ارفع ملفات CSV أولاً.")
        ctx.update(
            progress = 0f,
            message = if (technical) "بدء الباكتيست التقني السريع (بلا LLM)…"
            else "بدء الباكتيست بالـ LLM (سقف ${config.maxSignalCalls} استدعاء)…"
        )
        val startedAt = System.currentTimeMillis()
        var signalCalls = 0
        val result = tradingRepo.startBacktest(
            candlesByTimeframe = candlesByTimeframe,
            modelId = modelId,
            symbol = symbol,
            config = config,
            onProgress = { cur, total, _ ->
                val pct = if (total > 0) cur.toFloat() / total else 0f
                val elapsed = (System.currentTimeMillis() - startedAt) / 1000L
                val msg = if (technical) {
                    "تحليل تقني سريع: $cur/$total شمعة (${(pct.coerceIn(0f, 1f) * 100).toInt()}%) — ${elapsed}ث"
                } else {
                    val calls = signalCalls
                    val left = (config.maxSignalCalls - calls).coerceAtLeast(0)
                    val estTotalSec = if (pct > 0.03f) (elapsed / pct) else left * 25f
                    val remSec = (estTotalSec * (1f - pct)).coerceAtLeast(0f).toLong()
                    "LLM: $calls/${config.maxSignalCalls} استدعاء — شموع $cur/$total — متبقٍ ~${remSec / 60}د ${remSec % 60}ث"
                }
                ctx.update(progress = if (total > 0) cur.toFloat() / total else null, message = msg)
            },
            onCalls = { s, _ -> signalCalls = s }
        )
        val elapsedSec = (System.currentTimeMillis() - startedAt) / 1000L
        val failuresNote = if (result.failedAnalyses > 0) " — فشل تحليل ${result.failedAnalyses}" else ""
        return "اكتمل الباكتيست (${if (technical) "تقني سريع" else "LLM"}) في ${elapsedSec}ث: ${result.totalTrades} صفقة — PnL ${"%.2f".format(result.totalPnl)} — الرصيد ${"%.2f".format(result.finalBalance)} — استدعاءات ${result.signalCalls}$failuresNote"
    }

    /** يقرأ ملفات CSV داخل المهمة ثم يشغّل الباكتيست — كل شيء قابل للإلغاء والتقدم. */
    fun startBacktestFromUris(
        uris: Map<Timeframe, Uri>,
        modelId: Long,
        symbol: String,
        mode: BacktestMode = BacktestMode.TECHNICAL,
        maxLlmCalls: Int = 20
    ): JobStartResult {
        val active = jobManager.activeJob(JobKind.BACKTEST)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(JobKind.BACKTEST, "جارٍ قراءة ملفات CSV…") {
            tradingRepo.resetBacktestState()
            if (mode == BacktestMode.LLM && !inference.isLoaded) throw IllegalStateException("وضع LLM يتطلب تحميل النموذج أولاً، أو اختر «تقني سريع».")
            if (uris.isEmpty()) throw IllegalArgumentException("ارفع ملفات CSV أولاً.")
            update(progress = 0f, message = "جارٍ قراءة ملفات CSV…")
            val reader = CsvReader()
            val failures = mutableListOf<String>()
            val candles = withContext(Dispatchers.IO) {
                val map = mutableMapOf<Timeframe, List<Candle>>()
                for ((tf, uri) in uris) {
                    ensureActive()
                    val res = reader.read(uri, app)
                    if (res.error != null || res.candles.isEmpty()) {
                        val skipped = if (res.skippedRows > 0) " (تجاهل ${res.skippedRows} صفاً)" else ""
                        failures += "إطار ${tf.label}: ${res.error ?: "لا شموع صالحة"}$skipped"
                    } else {
                        map[tf] = res.candles
                    }
                }
                map
            }
            if (failures.isNotEmpty()) {
                throw IllegalArgumentException("تعذّر قراءة ملفات CSV:\n" + failures.joinToString("\n"))
            }
            if (candles.isEmpty()) throw IllegalArgumentException("تعذّر قراءة أي شموع من الملفات المرفوعة. تأكد من بنية CSV.")
            runBacktestJob(this, candles, modelId, symbol, mode, maxLlmCalls)
        }
    }

    /** نسخة مباشرة تستقبل الشموع جاهزة (للاختبارات أو الاستدعاء البرمجي). */
    fun startBacktest(
        candles: Map<Timeframe, List<Candle>>,
        modelId: Long,
        symbol: String,
        mode: BacktestMode = BacktestMode.TECHNICAL,
        maxLlmCalls: Int = 20
    ): JobStartResult {
        val active = jobManager.activeJob(JobKind.BACKTEST)
        if (active != null) return JobStartResult.AlreadyActive(active)
        return jobManager.start(JobKind.BACKTEST, "بدء الباكتيست…") {
            runBacktestJob(this, candles, modelId, symbol, mode, maxLlmCalls)
        }
    }

    fun stopBacktest(): Boolean = jobManager.cancelActive(JobKind.BACKTEST)
    fun cancelJob(jobId: String): Boolean = jobManager.cancel(jobId)
    fun activeJob(kind: JobKind): JobState? = jobManager.activeJob(kind)

    // ===== إعادة تشغيل الباكتيست الحي على الشارت =====
    fun replayBacktest(speed: Float): Boolean = tradingRepo.startBacktestReplay(speed)
    fun pauseBacktestReplay() = tradingRepo.pauseBacktestReplay()
    fun resumeBacktestReplay(speed: Float): Boolean = tradingRepo.resumeBacktestReplay(speed)
    fun seekBacktestEnd() = tradingRepo.seekBacktestEnd()
    fun setBacktestReplaySpeed(speed: Float): Float = tradingRepo.setBacktestReplaySpeed(speed)

    fun loadPortfolio(modelId: Long) = viewModelScope.launch { tradingRepo.loadPortfolio(modelId) }

    // ===== التنفيذ الذاتي + حلقة التعلم الدائرية =====
    val autoTrading: StateFlow<Boolean> = tradingRepo.autoTrading
    val autoTradeStatus: StateFlow<String> = tradingRepo.autoTradeStatus

    /** منح/سحب صلاحية تنفيذ الصفقات للنموذج المحلي */
    fun setAutoTrading(enabled: Boolean) = viewModelScope.launch {
        val modelId = activeModel.value?.id ?: modelRepo.getActive()?.id ?: -1L
        if (enabled && modelId < 0) { _autoTradeError.value = "فعّل نموذجاً أولاً" ; return@launch }
        if (enabled && !inference.isLoaded) { _autoTradeError.value = "حمّل المحرك أولاً من ساحة النموذج"; return@launch }
        _autoTradeError.value = null
        tradingRepo.setAutoTrading(enabled, modelId)
        if (enabled) {
            val m = activeModel.value ?: modelRepo.getActive()
            if (m != null) evolutionRepo.log(m.id, "auto_trade", "منح صلاحية التنفيذ الذاتي", "حد الثقة: ${settings.autoTradeConfidenceGate}")
        }
    }
    private val _autoTradeError = MutableStateFlow<String?>(null)
    val autoTradeError: StateFlow<String?> = _autoTradeError.asStateFlow()
    fun setAutoTradeGate(gate: Float) { settings.autoTradeConfidenceGate = gate }
    val autoTradeGate get() = settings.autoTradeConfidenceGate
}

class AppViewModelFactory(private val app: AIApplication) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app) as T
}
