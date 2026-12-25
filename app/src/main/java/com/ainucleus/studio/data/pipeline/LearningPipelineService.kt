package com.ainucleus.studio.data.pipeline

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.db.entity.ModelVersionEntity
import com.ainucleus.studio.data.eval.EvalLogic
import com.ainucleus.studio.data.eval.EvaluationService
import com.ainucleus.studio.data.integrity.ModelIntegrityService
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.teacher.TeacherService
import com.ainucleus.studio.data.training.DistillationService
import com.ainucleus.studio.data.training.TrainingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * مسار التعلّم المغلق (LearningPipeline):
 *   فهرسة RAG → تقطير بالمعلم → بوابة جودة → تقسيم علمي حسب المصدر (بلا تسرّب) → تدقيق
 *   → تقييم الأساس (Baseline) بمقاييس حسابية/مرجعية → تصدير حزمة LoRA/QLoRA (التدريب خارج الهاتف)
 *   → [بانتظار المرشح] → استيراد GGUF كمرشح → تحميله وتقييمه على نفس val بنفس البذرة
 *   → مقارنة مقترنة + فترة ثقة bootstrap → ترقية بموافقة المستخدم (أو تلقائية اختيارية)
 *   → عند الفشل: رفض المرشح + تقطير علاجي لنقاط الضعف + حزمة جديدة (حتى maxRemedialRounds)
 *
 * الحالة تُحفظ في pipeline_state.json لتصمد بعد إغلاق التطبيق أثناء التدريب في Colab.
 */
class LearningPipelineService(
    private val app: AIApplication,
    private val trainingRepo: TrainingRepository,
    private val distillation: DistillationService,
    private val rag: RagService,
    private val eval: EvaluationService,
    private val gateway: InferenceGateway,
    private val settings: SettingsRepository,
    private val teacher: TeacherService,
    private val integrity: ModelIntegrityService
) {
    private val stateFile = File(app.filesDir, "pipeline_state.json")
    private val _state = MutableStateFlow<PipelineState?>(loadPersisted())
    val state: StateFlow<PipelineState?> = _state.asStateFlow()

    private fun loadPersisted(): PipelineState? = try {
        if (!stateFile.exists()) null else {
            val loaded = PipelineCodec.decode(stateFile.readText())
            if (loaded != null && loaded.isActiveStage) {
                loaded.copy(
                    stage = PipelineStage.FAILED,
                    message = "انقطع تشغيل سابق (أُغلق التطبيق أثناء العمل). يمكنك بدء مسار جديد.",
                    updatedAt = System.currentTimeMillis()
                )
            } else loaded
        }
    } catch (_: Exception) { null }

    private fun save(state: PipelineState?) {
        _state.value = state
        try {
            if (state == null) stateFile.delete() else stateFile.writeText(PipelineCodec.encode(state))
        } catch (e: Exception) {
            Log.w(TAG, "persist pipeline state failed: ${e.message}")
        }
    }

    private fun append(st: PipelineState, line: String): PipelineState =
        st.copy(history = (st.history + line).takeLast(25), updatedAt = System.currentTimeMillis())

    private suspend fun log(modelId: Long, type: String, title: String, description: String, severity: String = "info") {
        try {
            app.database.evolutionDao().insert(EvolutionLogEntity(modelId = modelId, eventType = type, title = title, description = description, severity = severity))
        } catch (_: Exception) {}
    }

    private fun snapshotOf(result: EvaluationService.EvalResult, label: String, retrievalRecall: Float?): EvalLogic.EvalSnapshot =
        EvalLogic.EvalSnapshot(
            versionLabel = label, total = result.total, correct = result.correct, accuracy = result.accuracy,
            exactRate = result.exactRate, avgTokenF1 = result.avgTokenF1, avgKeywordRecall = result.avgKeywordRecall,
            retrievalRecall = retrievalRecall, outcomes = result.outcomes, avgLatencyMs = result.avgLatencyMs,
            timestamp = System.currentTimeMillis()
        )

    private fun pct(x: Float): String = "${((x * 1000).toInt() / 10.0)}%"

    private suspend fun reloadEngine(path: String) {
        try {
            gateway.unload()
            if (path.isNotBlank() && File(path).exists()) {
                gateway.load(path, settings.contextLength, settings.threadCount)
            }
        } catch (ce: CancellationException) { throw ce } catch (e: Exception) { Log.w(TAG, "reloadEngine failed: ${e.message}") }
    }

    // ==================== المرحلة الأولى: التحضير (فهرسة → تقطير → تقسيم → أساس → حزمة) ====================

    suspend fun prepare(
        model: ModelEntity,
        profile: SpecializationProfile,
        config: PipelineConfig,
        onStage: (String, Float?) -> Unit
    ): Result<PipelineState> = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        var st = PipelineState(
            runId = "run-$startedAt", modelId = model.id, stage = PipelineStage.PREPARING,
            config = config, updatedAt = startedAt
        )
        try {
            require(gateway.isLoaded) { "حمّل النموذج الأساس أولاً من ساحة النموذج." }
            save(st)

            // 1) فهرسة RAG عند الحاجة (وضع المعرفة فقط)
            val mode = runCatching { DistillationService.Mode.valueOf(config.mode) }.getOrDefault(DistillationService.Mode.KNOWLEDGE_GROUNDED)
            val chunks = app.database.knowledgeDao().getChunks(model.id)
            val unindexed = chunks.count { it.embedding.isNullOrBlank() }
            if (mode == DistillationService.Mode.KNOWLEDGE_GROUNDED && chunks.isNotEmpty() && unindexed > 0) {
                onStage("فهرسة المعرفة: 0/$unindexed", 0f)
                val ip = rag.indexAll(model.id) { p ->
                    onStage("فهرسة المعرفة: ${p.done}/${p.total}", if (p.total > 0) p.done.toFloat() / p.total * 0.2f else null)
                }
                st = append(st, "فُهرست ${ip.done}/${ip.total} مقطعاً (فشل ${ip.failed})")
                save(st)
            }

            // 2) التقطير
            onStage("تقطير أمثلة التدريب…", 0.2f)
            val tsLabel = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            val req = DistillationService.Request(
                modelId = model.id, mode = mode, profile = profile,
                topic = config.topic.trim(),
                targetCount = config.targetCount.coerceIn(20, 500),
                perUnit = config.perUnit.coerceIn(1, 10),
                useLocalTeacher = config.useLocalTeacher,
                threshold = config.threshold.coerceIn(0.2f, 0.95f),
                datasetName = "مسار التعلّم — ${config.topic.ifBlank { profile.domain }.take(30)} — $tsLabel",
                category = config.category.ifBlank { "تداول" }
            )
            val distill = distillation.distill(req) { p ->
                val frac = if (p.total > 0) p.done.toFloat() / p.total else 0f
                onStage("التقطير: ${p.stage}", 0.2f + frac * 0.35f)
            }
            val dsId = distill.getOrElse { throw IllegalStateException("فشل التقطير: ${it.message}") }.datasetId
            st = append(st.copy(datasetId = dsId), "وُلّدت المجموعة #$dsId")
            save(st)

            // 3) تقسيم علمي حسب المصدر + تدقيق
            onStage("تقسيم علمي حسب المصدر…", 0.58f)
            trainingRepo.regenerateSplit(dsId, config.valRatio, config.minVal, config.minTrain)
            val audit = trainingRepo.auditDataset(dsId, config.minVal, config.minTrain)
            st = append(st, "المجموعة #$dsId: train=${audit.trainCount} / val=${audit.valCount} — تداخل مصادر=${audit.valSourceOverlap} — تكرار=${audit.crossSplitDuplicates}")
            if (!audit.ok) {
                throw IllegalStateException("بوابة الجودة العلمية لم تجتز: ${audit.issues.joinToString("؛ ")}")
            }
            save(st)

            // 4) تقييم الأساس (Baseline) بمقاييس مرجعية
            onStage("تقييم الأساس على val…", 0.62f)
            val sampleLimit = max(config.minVal, 20)
            val baseResult = eval.evalDataset(model.id, dsId, sampleLimit = sampleLimit, saveWeaknesses = false) { done, total ->
                onStage("تقييم الأساس: $done/$total", 0.62f + 0.18f * (if (total > 0) done.toFloat() / total else 0f))
            }
            val baseRetrieval = runCatching { eval.evalRetrieval(model.id, dsId, rag) }.getOrNull()?.takeIf { it.total > 0 }
            val baseline = snapshotOf(baseResult, model.version, baseRetrieval?.accuracy)
            eval.saveResult(model.id, model.version, baseResult, "baseline_val")
            if (baseRetrieval != null) eval.saveResult(model.id, model.version, baseRetrieval, "baseline_retrieval")
            st = append(st.copy(baseline = baseline), "الأساس ${model.version}: ${baseline.correct}/${baseline.total} (${pct(baseline.accuracy)}) F1=${"%.3f".format(baseline.avgTokenF1)}")
            save(st)

            // 5) تصدير حزمة LoRA/QLoRA (التدريب الفعلي خارج الهاتف: Colab/PC)
            onStage("توليد حزمة التدريب LoRA/QLoRA…", 0.85f)
            val baseModel = config.baseModel.ifBlank { TrainingRepository.suggestHfBaseModel(model.name) }
            val pkg = trainingRepo.exportTrainingPackage(dsId, baseModel, config.method, config.epochs)
            st = append(st, "الحزمة: ${pkg.name}")
            st = st.copy(
                stage = PipelineStage.WAITING_FOR_CANDIDATE, packagePath = pkg.absolutePath,
                message = "الحزمة جاهزة (${pkg.name}). درّب النموذج على Colab ثم استورد GGUF المرشح لتقييمه ومقارنته بالأساس.",
                updatedAt = System.currentTimeMillis()
            )
            save(st)
            log(model.id, "pipeline_prepared", "تحضير مسار التعلّم",
                "مجموعة #$dsId — train ${audit.trainCount} / val ${audit.valCount} — أساس ${pct(baseline.accuracy)} — ${pkg.name}", "info")
            onStage("بانتظار استيراد النموذج المرشح", 1f)
            Result.success(st)
        } catch (ce: CancellationException) {
            save(append(st.copy(stage = PipelineStage.FAILED, message = "أُلغيت العملية"), "أُلغيت العملية"))
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "prepare failed", e)
            val msg = e.message ?: "خطأ غير معروف"
            save(append(st.copy(stage = PipelineStage.FAILED, message = "فشل التحضير: $msg"), "فشل: $msg"))
            Result.failure(e)
        }
    }

    // ==================== المرحلة الثانية: تقييم المرشح ومقارنته بالأساس ====================

    suspend fun evaluateCandidate(
        model: ModelEntity,
        version: ModelVersionEntity,
        profile: SpecializationProfile,
        onStage: (String, Float?) -> Unit
    ): Result<PipelineState> = withContext(Dispatchers.IO) {
        val current = _state.value
        var st = current ?: return@withContext Result.failure(IllegalStateException("لا توجد حالة مسار تعلّم."))
        try {
            if (current.modelId != model.id || !current.isWaitingForCandidate) {
                return@withContext Result.failure(IllegalStateException("لا يوجد مسار تعلّم بانتظار مرشح. ابدأ مسار التعلّم أو استورد المرشح ثم قيّمه من شاشة التقييم."))
            }
            val dsId = current.datasetId ?: error("لا توجد مجموعة مرتبطة بالمسار")
            val baseline = current.baseline ?: error("لا يوجد تقييم أساس محفوظ")
            val candidatePath = version.filePath ?: error("ملف المرشح غير مسجل")
            val baselinePath = model.filePath

            st = append(current.copy(
                stage = PipelineStage.EVALUATING_CANDIDATE, candidateVersionId = version.id,
                candidateVersionLabel = version.versionLabel, candidate = null, comparison = null,
                message = "جارٍ تقييم المرشح ${version.versionLabel}…"
            ), "بدء تقييم المرشح ${version.versionLabel}")
            save(st)

            // فحص سلامة ملف المرشح (SHA-256 مقابل البصمة المسجلة + GGUF) قبل تحميله
            onStage("التحقق من سلامة ملف المرشح…", 0f)
            val check = integrity.verifyVersionFile(version) { frac -> onStage("التحقق من سلامة ملف المرشح… ${(frac * 100).toInt()}%", frac * 0.08f) }
            if (!check.ok) {
                runCatching { trainingRepo.rejectVersion(model.id, version.id, "ملف المرشح تالف: ${check.messageAr}") }
                reloadEngine(baselinePath)
                st = append(st.copy(
                    stage = PipelineStage.REJECTED,
                    message = "رُفض المرشح ${version.versionLabel}: ملفه تالف أو مبتور (${check.messageAr}). بقي النموذج الأساس نشطاً."
                ), "رفض المرشح ${version.versionLabel}: فشل فحص السلامة — ${check.messageAr}")
                log(model.id, "pipeline_candidate_rejected", "رفض المرشح ${version.versionLabel} — ملف تالف", check.messageAr, "error")
                save(st)
                onStage("رُفض المرشح (ملف تالف)", 1f)
                return@withContext Result.success(st)
            }

            // تحميل المرشح (الأساس يبقى مسجلاً في ModelEntity حتى قرار الترقية)
            onStage("تحميل النموذج المرشح…", 0.08f)
            gateway.unload()
            val loaded = gateway.load(candidatePath, settings.contextLength, settings.threadCount)
            if (!loaded) {
                reloadEngine(baselinePath)
                throw IllegalStateException("فشل تحميل ملف المرشح ${version.versionLabel}")
            }

            // تقييم على نفس val وبنفس البذرة الثابتة (عينة الأساس)
            val sampleLimit = max(baseline.total, EvalLogic.MIN_EVAL_SAMPLES)
            val result = eval.evalDataset(model.id, dsId, sampleLimit = sampleLimit, saveWeaknesses = true) { done, total ->
                onStage("تقييم المرشح: $done/$total", 0.1f + 0.6f * (if (total > 0) done.toFloat() / total else 0f))
            }
            val candRetrieval = if (baseline.retrievalRecall != null) runCatching { eval.evalRetrieval(model.id, dsId, rag) }.getOrNull()?.takeIf { it.total > 0 } else null
            val candidate = snapshotOf(result, version.versionLabel, candRetrieval?.accuracy)
            eval.saveResult(model.id, version.versionLabel, result, "candidate_val")
            if (candRetrieval != null) eval.saveResult(model.id, version.versionLabel, candRetrieval, "candidate_retrieval")

            val comparison = EvalLogic.compareSnapshots(baseline, candidate, minAccGate = settings.minAccuracyGate)
            st = append(
                st.copy(candidate = candidate, comparison = comparison),
                "المرشح ${version.versionLabel}: ${candidate.correct}/${candidate.total} (${pct(candidate.accuracy)}) F1=${"%.3f".format(candidate.avgTokenF1)} — ${comparison.reason}"
            )

            if (comparison.decision == EvalLogic.PromotionDecision.PROMOTE) {
                if (st.config.autoPromote) {
                    onStage("ترقية تلقائية للمرشح…", 0.85f)
                    val promoted = trainingRepo.promoteVersion(model.id, version.id)
                    reloadEngine(candidatePath)
                    st = append(st.copy(
                        stage = PipelineStage.PROMOTED,
                        message = "تمت الترقية تلقائياً إلى ${promoted.versionLabel}. النموذج النشط الآن ${promoted.versionLabel}."
                    ), "ترقية تلقائية إلى ${promoted.versionLabel}")
                    log(model.id, "pipeline_promoted", "ترقية تلقائية إلى ${promoted.versionLabel}", comparison.reason, "success")
                } else {
                    reloadEngine(baselinePath)
                    st = append(st.copy(
                        stage = PipelineStage.READY_TO_PROMOTE,
                        message = "المرشح ${version.versionLabel} اجتاز المقارنة مع الأساس — بانتظار موافقتك على الترقية."
                    ), "جاهز للترقية (بانتظار موافقة المستخدم)")
                    log(model.id, "pipeline_candidate_evaluated", "المرشح ${version.versionLabel} جاهز للترقية", comparison.reason, "info")
                }
                save(st)
                onStage("انتهى تقييم المرشح", 1f)
                return@withContext Result.success(st)
            }

            // عينة غير كافية/غير متطابقة: لا نحكم على المرشح ولا نرقّيه — نعيد الأساس ونطلب بيانات تحقق أكبر
            if (comparison.decision == EvalLogic.PromotionDecision.NEEDS_MORE_DATA) {
                reloadEngine(baselinePath)
                st = append(st.copy(
                    stage = PipelineStage.FAILED,
                    message = "تعذّر الحكم على المرشح ${version.versionLabel}: ${comparison.reason}. بقي النموذج الأساس نشطاً ولم يُرفض المرشح — أضف أمثلة تحقق ثم أعد الاستيراد/التقييم."
                ), "حكم معلّق: ${comparison.reason}")
                save(st)
                log(model.id, "pipeline_needs_data", "تقييم المرشح ${version.versionLabel} غير حاسم", comparison.reason, "warning")
                onStage("بيانات تحقق غير كافية", 1f)
                return@withContext Result.success(st)
            }

            // فشل المقارنة: رفض المرشح واستعادة الأساس
            runCatching { trainingRepo.rejectVersion(model.id, version.id, comparison.reason) }
            reloadEngine(baselinePath)
            st = st.copy(stage = PipelineStage.REJECTED, message = "رُفض المرشح ${version.versionLabel}: ${comparison.reason}. بقي النموذج الأساس نشطاً.")
            log(model.id, "pipeline_rejected", "رفض المرشح ${version.versionLabel}", comparison.reason, "warning")

            // تقطير علاجي تلقائي عند الفشل (إن وُجدت نقاط ضعف ومعلم متاح)
            if (st.remedialRound < st.config.maxRemedialRounds) {
                val active = app.database.evolutionDao().weaknessesByStatus(model.id, "open")
                val canTeacher = if (st.config.useLocalTeacher) gateway.isLoaded else (settings.teacherApiKey.isNotBlank() && teacher.canAutoRequest())
                if (active.isNotEmpty() && canTeacher) {
                    onStage("تقطير علاجي لنقاط الضعف (${active.size})…", 0.86f)
                    val rts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                    val req = DistillationService.Request(
                        modelId = model.id, mode = DistillationService.Mode.WEAKNESS_DRIVEN, profile = profile,
                        topic = "", targetCount = max(20, st.config.targetCount / 2).coerceIn(20, 500),
                        perUnit = st.config.perUnit.coerceIn(1, 10), useLocalTeacher = st.config.useLocalTeacher,
                        threshold = st.config.threshold.coerceIn(0.2f, 0.95f),
                        datasetName = "مسار التعلّم — علاجي ${st.remedialRound + 1} — $rts",
                        category = st.config.category.ifBlank { "تداول" }
                    )
                    val rd = distillation.distill(req) { p ->
                        val frac = if (p.total > 0) p.done.toFloat() / p.total else 0f
                        onStage("تقطير علاجي: ${p.stage}", 0.86f + frac * 0.04f)
                    }
                    val remedialDsId = rd.getOrNull()?.datasetId
                    if (remedialDsId != null) {
                        trainingRepo.regenerateSplit(remedialDsId, st.config.valRatio, st.config.minVal, st.config.minTrain)
                        val ra = trainingRepo.auditDataset(remedialDsId, st.config.minVal, st.config.minTrain)
                        if (ra.ok) {
                            onStage("إعادة تقييم الأساس على المجموعة العلاجية…", 0.92f)
                            val br = eval.evalDataset(model.id, remedialDsId, sampleLimit = max(st.config.minVal, 20), saveWeaknesses = false)
                            val brr = runCatching { eval.evalRetrieval(model.id, remedialDsId, rag) }.getOrNull()?.takeIf { it.total > 0 }
                            val newBaseline = snapshotOf(br, model.version, brr?.accuracy)
                            eval.saveResult(model.id, model.version, br, "baseline_val")
                            if (brr != null) eval.saveResult(model.id, model.version, brr, "baseline_retrieval")
                            val baseModel = st.config.baseModel.ifBlank { TrainingRepository.suggestHfBaseModel(model.name) }
                            val pkg = trainingRepo.exportTrainingPackage(remedialDsId, baseModel, st.config.method, st.config.epochs)
                            st = append(st.copy(
                                stage = PipelineStage.WAITING_FOR_CANDIDATE, datasetId = remedialDsId,
                                packagePath = pkg.absolutePath, baseline = newBaseline,
                                candidateVersionId = null, candidateVersionLabel = null,
                                candidate = null, comparison = null, remedialRound = st.remedialRound + 1,
                                message = "رُفض المرشح (${comparison.reason}) ووُلّدت مجموعة علاجية #$remedialDsId مع حزمة جديدة. درّبها واستورد المرشح التالي.",
                                updatedAt = System.currentTimeMillis()
                            ), "تقطير علاجي: مجموعة #$remedialDsId — حزمة ${pkg.name} — أساس جديد ${pct(newBaseline.accuracy)}")
                            log(model.id, "pipeline_remedial", "تقطير علاجي تلقائي — مجموعة #$remedialDsId",
                                "بعد رفض المرشح: ${comparison.reason} — train ${ra.trainCount}/val ${ra.valCount}", "info")
                            save(st)
                            onStage("بانتظار المرشح التالي", 1f)
                            return@withContext Result.success(st)
                        } else {
                            st = append(st, "المجموعة العلاجية #$remedialDsId لم تجتز البوابة العلمية: ${ra.issues.joinToString("؛ ")}")
                        }
                    } else {
                        st = append(st, "تعذّر التقطير العلاجي: ${rd.exceptionOrNull()?.message ?: "لا أمثلة مقبولة"}")
                    }
                } else {
                    st = append(st, "لم يتوفر تقطير علاجي (${if (active.isEmpty()) "لا توجد نقاط ضعف مفتوحة" else "المعلم غير متاح أو استُنفدت ميزانيته"})")
                }
            }
            st = st.copy(stage = PipelineStage.REJECTED, updatedAt = System.currentTimeMillis())
            save(st)
            onStage("رُفض المرشح", 1f)
            Result.success(st)
        } catch (ce: CancellationException) {
            withContext(NonCancellable) { reloadEngine(model.filePath) }
            save(append(st.copy(stage = PipelineStage.FAILED, message = "أُلغيت عملية تقييم المرشح — أُعيد تحميل النموذج الأساس"), "أُلغيت العملية"))
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "evaluateCandidate failed", e)
            val msg = e.message ?: "خطأ"
            withContext(NonCancellable) { reloadEngine(model.filePath) }
            save(append(st.copy(stage = PipelineStage.FAILED, message = "فشل تقييم المرشح: $msg"), "فشل: $msg"))
            Result.failure(e)
        }
    }

    // ==================== المرحلة الثالثة: قرار الترقية ====================

    suspend fun approvePromotion(model: ModelEntity): Result<PipelineState> = withContext(Dispatchers.IO) {
        val current = _state.value ?: return@withContext Result.failure(IllegalStateException("لا توجد حالة مسار تعلّم."))
        if (!current.isReadyToPromote) return@withContext Result.failure(IllegalStateException("لا يوجد مرشح جاهز للترقية."))
        val vid = current.candidateVersionId ?: return@withContext Result.failure(IllegalStateException("معرّف المرشح غير موجود."))
        try {
            val promoted = trainingRepo.promoteVersion(model.id, vid)
            promoted.filePath?.let { reloadEngine(it) }
            val st = append(current.copy(
                stage = PipelineStage.PROMOTED,
                message = "تمت ترقية النموذج إلى ${promoted.versionLabel} بموافقتك. النموذج النشط الآن ${promoted.versionLabel}.",
                updatedAt = System.currentTimeMillis()
            ), "موافقة المستخدم: ترقية ${promoted.versionLabel}")
            save(st)
            log(model.id, "pipeline_promoted", "ترقية معتمدة إلى ${promoted.versionLabel}",
                current.comparison?.reason ?: "اعتماد المرشح بعد المقارنة مع الأساس", "success")
            Result.success(st)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun rejectPromotion(model: ModelEntity): Result<PipelineState> = withContext(Dispatchers.IO) {
        val current = _state.value ?: return@withContext Result.failure(IllegalStateException("لا توجد حالة مسار تعلّم."))
        if (!current.isReadyToPromote) return@withContext Result.failure(IllegalStateException("لا يوجد مرشح جاهز للترقية."))
        val vid = current.candidateVersionId ?: return@withContext Result.failure(IllegalStateException("معرّف المرشح غير موجود."))
        try {
            runCatching { trainingRepo.rejectVersion(model.id, vid, "رفض المستخدم رغم اجتياز البوابة") }
            reloadEngine(model.filePath)
            val st = append(current.copy(
                stage = PipelineStage.REJECTED,
                message = "رفضتَ ترقية المرشح ${current.candidateVersionLabel ?: ""} — بقي النموذج الأساس نشطاً.",
                updatedAt = System.currentTimeMillis()
            ), "رفض المستخدم ترقية ${current.candidateVersionLabel ?: ""}")
            save(st)
            log(model.id, "pipeline_rejected", "رفض المستخدم ترقية المرشح ${current.candidateVersionLabel ?: ""}", "بقي الإصدار الأساس نشطاً", "info")
            Result.success(st)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** مسح الحالة المنتهية لبدء مسار جديد (لا يمسّ الحالة النشطة/المنتظرة للمرشح). */
    fun dismiss() {
        val cur = _state.value ?: return
        if (cur.isActiveStage || cur.isWaitingForCandidate || cur.isReadyToPromote) return
        save(null)
    }

    /** مسح قسري لحالة انتظار مرشح (مثلاً المستخدم يريد إلغاء المسار). */
    fun cancelWaiting() {
        val cur = _state.value ?: return
        if (cur.isActiveStage) return
        save(append(cur.copy(stage = PipelineStage.IDLE, message = "أُلغي مسار التعلّم"), "إلغاء المسار"))
    }

    companion object { private const val TAG = "LearningPipelineService" }
}
