package com.ainucleus.studio.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.evolution.EvolutionRepository
import com.ainucleus.studio.data.eval.EvaluationService
import com.ainucleus.studio.data.knowledge.KnowledgeRepository
import com.ainucleus.studio.data.model.ModelRepository
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.teacher.TeacherService
import com.ainucleus.studio.data.training.DistillationService
import com.ainucleus.studio.data.training.TrainingRepository
import com.ainucleus.studio.data.trading.*
import com.ainucleus.studio.engine.LlmEngineFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatMessage(val role: String, val content: String, val ts: Long = System.currentTimeMillis(), val usedRag: Boolean = false)

class AppViewModel(private val app: AIApplication) : ViewModel() {
    val modelRepo = ModelRepository(app)
    val knowledgeRepo = KnowledgeRepository(app)
    val trainingRepo = TrainingRepository(app)
    val evolutionRepo = EvolutionRepository(app)
    val settings = app.settings
    val llmFactory = app.llmFactory
    private val teacher = TeacherService(app, settings)
    val ragService = RagService(app, llmFactory.get(), settings)
    val evalService = EvaluationService(app, llmFactory.get(), settings)
    val teacherService get() = teacher
    val distillationService = DistillationService(app, teacher, ragService, llmFactory, settings)
    val tradingRepo = TradingRepository(app, llmFactory.get())

    // ===== مختبر التدريب v3: التقطير + التقييم على val =====
    private val _distillationProgress = MutableStateFlow<DistillationService.Progress?>(null)
    val distillationProgress: StateFlow<DistillationService.Progress?> = _distillationProgress.asStateFlow()
    private val _distillationResult = MutableStateFlow<String?>(null)
    val distillationResult: StateFlow<String?> = _distillationResult.asStateFlow()
    private var distillJob: Job? = null

    fun startDistillation(request: DistillationService.Request) {
        if (distillJob?.isActive == true) return
        _distillationResult.value = null
        distillJob = viewModelScope.launch {
            try {
                val r = distillationService.distill(request) { p -> _distillationProgress.value = p }
                _distillationResult.value = r.fold(
                    onSuccess = { s ->
                        "تم إنشاء مجموعة #${s.datasetId}: مقبول ${s.accepted} (مرفوض ${s.rejected}) — train ${s.train} / val ${s.valCount} — متوسط الجودة ${"%.2f".format(s.avgQuality)}"
                    },
                    onFailure = { "فشل: ${it.message}" }
                )
            } catch (ce: CancellationException) {
                _distillationResult.value = "أُلغيت العملية"
                throw ce
            } finally {
                _distillationProgress.value = _distillationProgress.value?.copy(running = false)
            }
        }
    }

    fun cancelDistillation() {
        distillJob?.cancel()
    }

    fun clearDistillationStatus() {
        if (_distillationProgress.value?.running != true) {
            _distillationProgress.value = null
            _distillationResult.value = null
        }
    }

    /** تقييم نموذج على مجموعة تحقق (val) أو تقييم استرجاع RAG وربط النتائج بنقاط الضعف */
    fun evaluateDataset(model: ModelEntity, datasetId: Long, retrievalOnly: Boolean, onDone: (String) -> Unit) = viewModelScope.launch {
        try {
            if (!retrievalOnly && !llmFactory.isLoaded()) {
                onDone("حمّل النموذج أولاً من ساحة النموذج لإجراء التقييم.")
                return@launch
            }
            onDone("جارٍ التقييم…")
            val r = withContext(Dispatchers.IO) {
                if (retrievalOnly) evalService.evalRetrieval(model.id, datasetId, ragService)
                else evalService.evalDataset(model.id, datasetId)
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
            val msg = if (r.total == 0) (r.note ?: "لا توجد أمثلة تحقق")
            else "النتيجة: ${r.correct}/${r.total} = ${(r.accuracy * 100).toInt()}% — ${if (r.passed) "نجح وفق بوابة الجودة (${(settings.minAccuracyGate * 100).toInt()}%)" else "لم يجتز بوابة الجودة (${(settings.minAccuracyGate * 100).toInt()}%)"}" +
                (r.note?.let { "\n$it" } ?: "") + (if (r.failures.isNotEmpty()) "\nسُجّلت ${r.failures.size} نقطة ضعف — استخدم «تقطير علاجي» في مختبر التدريب." else "")
            onDone(msg)
        } catch (e: Exception) {
            onDone("فشل التقييم: ${e.message}")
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

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _specialization = MutableStateFlow<SpecializationProfile?>(null)
    val specialization: StateFlow<SpecializationProfile?> = _specialization.asStateFlow()

    val portfolio: StateFlow<Portfolio> = tradingRepo.portfolio
    val backtestProgress: StateFlow<Float> = tradingRepo.backtestProgress
    val backtestResult: StateFlow<BacktestResult?> = tradingRepo.backtestResult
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
     * يحمل النموذج في خيط خلفي. يعرض حالة التحميل للمستخدم.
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
            val ok = withContext(Dispatchers.IO) {
                llmFactory.get().load(model.filePath, settings.contextLength, settings.threadCount)
            }
            if (ok) {
                _engineStatus.value = "محرك: ${llmFactory.get().backendName} | ذاكرة: ${llmFactory.get().memoryMB}MB"
            } else {
                _engineStatus.value = "فشل التحميل — تأكد من أن الملف بصيغة GGUF صحيحة"
            }
        } catch (e: Throwable) {
            _engineStatus.value = "خطأ: ${e.message}"
        } finally {
            _isLoadingModel.value = false
        }
    }

    fun refreshEngineStatus() {
        if (llmFactory.isLoaded()) {
            _engineStatus.value = "محرك: ${llmFactory.get().backendName} | ذاكرة: ${llmFactory.get().memoryMB}MB"
        }
    }

    fun unloadModel() { llmFactory.unloadIfLoaded(); _engineStatus.value = "غير محمّل" }

    fun sendChat(message: String, useRag: Boolean) {
        if (_isGenerating.value) return
        viewModelScope.launch {
            _isGenerating.value = true
            _chatMessages.value = _chatMessages.value + ChatMessage("user", message, System.currentTimeMillis())
            val model = modelRepo.getActive()
            if (model == null) {
                _chatMessages.value = _chatMessages.value + ChatMessage("assistant", "لا يوجد نموذج نشط. فعّل نموذجاً من ساحة النموذج أولاً.", System.currentTimeMillis())
                _isGenerating.value = false
                return@launch
            }

            try {
                // إذا لم يكن المحرك محمّلاً، حمّله الآن — مع انتظار النتيجة
                if (!llmFactory.isLoaded()) {
                    if (model.filePath.isBlank()) {
                        _chatMessages.value = _chatMessages.value + ChatMessage("assistant", "ملف النموذج غير موجود. ارفع النموذج أو نزّله من المكتبة.", System.currentTimeMillis())
                        _isGenerating.value = false
                        return@launch
                    }
                    model.let { m ->
                        val memMsg = checkMemoryBeforeLoad(m)
                        if (memMsg != null) {
                            _chatMessages.value = _chatMessages.value + ChatMessage("assistant", memMsg, System.currentTimeMillis())
                            _isGenerating.value = false
                            return@launch
                        }
                    }
                    _engineStatus.value = "جارٍ تحميل النموذج…"
                    _isLoadingModel.value = true
                    val loaded = withContext(Dispatchers.IO) {
                        llmFactory.get().load(model.filePath, settings.contextLength, settings.threadCount)
                    }
                    _isLoadingModel.value = false
                    if (!loaded) {
                        _chatMessages.value = _chatMessages.value + ChatMessage("assistant", "فشل تحميل النموذج.\n\nأسباب محتملة:\n• الملف ليس بصيغة GGUF صحيحة\n• ذاكرة الهاتف غير كافية\n• الملف تالف\n\nجرّب نموذجاً أصغر مثل Qwen2.5-0.5B.", System.currentTimeMillis())
                        _engineStatus.value = "فشل التحميل"
                        _isGenerating.value = false
                        return@launch
                    }
                    _engineStatus.value = "محرك: ${llmFactory.get().backendName}"
                }

                // التوليد — بمحادثة منظمة (قالب ChatML من GGUF) مع سجل الرسائل
                val result = withContext(Dispatchers.IO) {
                    if (useRag) {
                        ragService.answerWithSources(model.id, message)
                    } else {
                        // سجل المحادثة ينتهي برسالة المستخدم الحالية (أضيفت أعلاه) — نأخذ آخر 7 أدوار
                        val msgs = _chatMessages.value.takeLast(7)
                            .map { (if (it.role == "assistant") "assistant" else "user") to it.content }
                        val ans = llmFactory.get().chat(msgs, maxTokens = 256, temperature = settings.temperature)
                        RagService.AnswerWithSources(ans, emptyList(), false)
                    }
                }
                val sourceText = if (result.sources.isNotEmpty()) "\n\nالمصادر:\n" + result.sources.joinToString("\n") { "• ${it.documentName} — صفحة ${it.pageNumber}" } else ""
                _chatMessages.value = _chatMessages.value + ChatMessage("assistant", result.answer + sourceText, System.currentTimeMillis(), result.usedRag)
            } catch (e: Throwable) {
                _chatMessages.value = _chatMessages.value + ChatMessage("assistant", "خطأ: ${e.message}", System.currentTimeMillis())
            } finally {
                _isGenerating.value = false
            }
        }
    }

    fun clearChat() { _chatMessages.value = emptyList() }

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

    fun indexRag(model: ModelEntity) = viewModelScope.launch {
        _ragIndexProgress.value = RagService.IndexProgress(0, -1, 0) // -1 = جارٍ العد
        val result = ragService.indexAll(model.id) { p -> _ragIndexProgress.value = p }
        _ragIndexProgress.value = result
        loadKnowledgeStats(model.id)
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
            _retrievalTest.value = r.chunks.mapIndexed { i, c ->
                val doc = app.database.knowledgeDao().getDocument(c.documentId)
                RetrievalHit(
                    docName = doc?.fileName ?: "مستند",
                    page = c.pageNumber,
                    heading = c.heading,
                    score = r.scores.getOrElse(i) { 0f },
                    snippet = c.content.take(220),
                    hasEmbedding = !c.embedding.isNullOrBlank()
                )
            }
        } catch (e: Throwable) {
            _retrievalTest.value = emptyList()
        } finally {
            _retrievalTesting.value = false
        }
    }

    /** استيراد مستند ثم فهرسته فوراً — التعلم المحلي من الملفات */
    fun importAndIndex(model: ModelEntity, uri: android.net.Uri, fileName: String, onDone: (String) -> Unit) = viewModelScope.launch {
        try {
            val docId = knowledgeRepo.importDocument(model.id, uri, fileName)
            val chunks = knowledgeRepo.getChunks(model.id).size
            var msg = "تم استيراد $fileName\nالمقاطع: $chunks"
            if (llmFactory.isLoaded()) {
                val p = ragService.indexAll(model.id) { pr -> _ragIndexProgress.value = pr }
                msg += "\nفُهرست ${p.done} مقطعاً في ذاكرة النموذج" + if (p.failed > 0) " (فشل ${p.failed})" else ""
            } else {
                msg += "\nحمّل النموذج ثم اضغط «بناء فهرس المعرفة» لتغذية النموذج بها"
            }
            evolutionRepo.log(model.id, "knowledge_index", "تغذية معرفية محلية", "$fileName → $chunks مقطعاً")
            loadKnowledgeStats(model.id)
            onDone(msg)
        } catch (e: Throwable) {
            onDone("فشل الاستيراد: ${e.message}")
        }
    }

    fun setSpecialization(profile: SpecializationProfile) { _specialization.value = profile }
    fun loadSpecialization(model: ModelEntity) { _specialization.value = SpecializationProfile.default(model) }

    fun connectWebSocket(symbol: String, timeframe: Timeframe) = tradingRepo.connectWebSocket(symbol, timeframe)
    fun disconnectWebSocket() = tradingRepo.disconnectWebSocket()
    fun startBacktest(candles: Map<Timeframe, List<Candle>>, modelId: Long, symbol: String) = viewModelScope.launch { tradingRepo.startBacktest(candles, modelId, symbol) }
    fun stopBacktest() = tradingRepo.stopBacktest()
    fun loadPortfolio(modelId: Long) = viewModelScope.launch { tradingRepo.loadPortfolio(modelId) }

    // ===== التنفيذ الذاتي + حلقة التعلم الدائرية =====
    val autoTrading: StateFlow<Boolean> = tradingRepo.autoTrading
    val autoTradeStatus: StateFlow<String> = tradingRepo.autoTradeStatus

    /** منح/سحب صلاحية تنفيذ الصفقات للنموذج المحلي */
    fun setAutoTrading(enabled: Boolean) = viewModelScope.launch {
        val modelId = activeModel.value?.id ?: modelRepo.getActive()?.id ?: -1L
        if (enabled && modelId < 0) { _autoTradeError.value = "فعّل نموذجاً أولاً" ; return@launch }
        if (enabled && !llmFactory.isLoaded()) { _autoTradeError.value = "حمّل المحرك أولاً من ساحة النموذج"; return@launch }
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
