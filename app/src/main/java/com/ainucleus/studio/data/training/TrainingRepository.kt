package com.ainucleus.studio.data.training

import android.net.Uri
import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.integrity.GgufInspector
import com.ainucleus.studio.data.db.entity.DatasetEntity
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.db.entity.ModelVersionEntity
import com.ainucleus.studio.data.db.entity.TrainingExampleEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * مستودع التدريب v3:
 *  - إدارة الأمثلة (اعتماد/رفض/حذف) وإحصاءات المجموعة
 *  - تصدير JSONL (instruction) و ChatML
 *  - توليد حزمة تدريب ZIP كاملة (بيانات train/val + سكربت QLoRA + دمج + GGUF + README)
 *  - استيراد نموذج GGUF مدرّب كإصدار جديد مع التحقق من التوقيع وبصمة SHA-256
 */
class TrainingRepository(private val app: AIApplication) {
    private val dao get() = app.database.trainingDao()
    private val versionDao get() = app.database.versionDao()

    fun observeDatasets(modelId: Long) = dao.observeDatasets(modelId)
    fun observeExamples(dsId: Long) = dao.observeExamples(dsId)
    suspend fun getDataset(id: Long) = dao.getDataset(id)
    suspend fun getApprovedExamples(dsId: Long) = dao.getApprovedExamples(dsId)
    fun listVersions(modelId: Long) = versionDao.observe(modelId)

    // ==================== التصدير ====================

    private fun systemFor(ds: DatasetEntity): String {
        val spec = ds.specialization.ifBlank { "التداول" }.take(120)
        return "أنت مساعد ذكاء اصطناعي متخصص في $spec. أجب بالعربية بدقة واعتماداً على المعرفة والمصادر، وإن لم تعلم فقل لا أعلم."
    }

    /**
     * تصدير المجموعة (الأمثلة المعتمدة فقط).
     * format = "jsonl" (instruction/input/output) أو "chatml" (messages)
     */
    suspend fun exportDataset(dsId: Long, format: String = "jsonl"): File = withContext(Dispatchers.IO) {
        val ds = dao.getDataset(dsId) ?: error("Dataset غير موجود")
        val examples = dao.getApprovedExamples(dsId)
        require(examples.isNotEmpty()) { "لا توجد أمثلة معتمدة للتصدير" }
        val audit = auditDataset(dsId)
        require(audit.ok) {
            "لا يمكن التصدير قبل اجتياز التدقيق العلمي (val ≥ ${ScientificSplit.MIN_EVAL_SAMPLES}، train ≥ ${ScientificSplit.MIN_TRAIN_SAMPLES}، بلا تسرّب): " +
                audit.issues.joinToString("؛ ")
        }
        val dir = File(app.filesDir, "exports").apply { mkdirs() }
        val safeFormat = if (format.equals("chatml", true)) "chatml" else "jsonl"
        val file = File(dir, "dataset_${ds.id}_$safeFormat.jsonl")
        val system = systemFor(ds)
        val lines = examples.map { ex ->
            if (safeFormat == "chatml") chatLine(system, ex) else instructionLine(ex)
        }
        file.writeText(lines.joinToString("\n"))
        ds.copy(exportPath = file.absolutePath, updatedAt = System.currentTimeMillis()).let { dao.updateDataset(it) }
        file
    }

    private fun instructionLine(ex: TrainingExampleEntity): String = JSONObject().apply {
        put("instruction", ex.prompt)
        put("input", "")
        put("output", ex.response)
        put("category", ex.category)
        put("sourceRef", ex.sourceRef ?: "")
        put("qualityScore", ex.qualityScore.toDouble())
        put("split", ex.split)
    }.toString()

    private fun chatLine(system: String, ex: TrainingExampleEntity): String = JSONObject().apply {
        put("messages", JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", system))
            put(JSONObject().put("role", "user").put("content", ex.prompt))
            put(JSONObject().put("role", "assistant").put("content", ex.response))
        })
        put("metadata", JSONObject().apply {
            put("category", ex.category)
            put("sourceRef", ex.sourceRef ?: "")
            put("qualityScore", ex.qualityScore.toDouble())
            put("grounded", ex.grounded)
            put("split", ex.split)
        })
    }.toString()

    /** لقطة مباشرة للإصدار 2.9.3 (سكربت QLoRA مبسّط) — تُرجع سكربت train_lora.py الحديث */
    suspend fun exportTrainingScript(dsId: Long, baseModelName: String, method: String = "qlora"): File = withContext(Dispatchers.IO) {
        val ds = dao.getDataset(dsId) ?: error("Dataset غير موجود")
        val dir = File(app.filesDir, "exports").apply { mkdirs() }
        val m = normalizeMethod(method)
        val base = normalizeBase(baseModelName)
        val script = File(dir, "train_${ds.id}_$m.py")
        script.writeText(renderAsset("train_lora.py", mapOf(
            "BASE_MODEL" to base, "METHOD" to m
        )))
        script
    }

    /**
     * حزمة تدريب كاملة قابلة للرفع إلى Google Colab:
     * ZIP يحتوي dataset/{train,val}.jsonl + card.json + train_lora.py + merge_to_gguf.sh + requirements.txt + README_AR.md
     */
    suspend fun exportTrainingPackage(dsId: Long, baseModel: String, method: String = "qlora", epochs: Int = 3): File = withContext(Dispatchers.IO) {
        var ds = dao.getDataset(dsId) ?: error("Dataset غير موجود")
        var approved = dao.getApprovedExamples(dsId)
        require(approved.isNotEmpty()) { "لا توجد أمثلة معتمدة. ولّد أمثلة أو اعتمدها أولاً." }
        // تقسيم علمي حتمي حسب المصدر قبل كل تصدير: val ≥ 10 وtrain ≥ 10 عند ≥ 20 مثالاً
        regenerateSplit(dsId, valRatio = 0.1f)
        val audit = auditDataset(dsId)
        require(audit.ok) {
            "لا يمكن تصدير حزمة التدريب قبل اجتياز التدقيق العلمي (val ≥ ${ScientificSplit.MIN_EVAL_SAMPLES}، train ≥ ${ScientificSplit.MIN_TRAIN_SAMPLES}، بلا تسرّب): " +
                audit.issues.joinToString("؛ ")
        }
        approved = dao.getApprovedExamples(dsId)
        ds = dao.getDataset(dsId) ?: ds
        val valSet = approved.filter { it.split == "val" }
        val trainAll = approved.filter { it.split == "train" }
        val valPromptNorms = valSet.map { ArabicText.normalize(it.prompt) }.filter { it.isNotBlank() }.toSet()
        val valChunks = valSet.mapNotNull { it.sourceChunkId }.toSet()
        val train = trainAll.filter { ex ->
            ArabicText.normalize(ex.prompt) !in valPromptNorms &&
                (ex.sourceChunkId == null || ex.sourceChunkId !in valChunks)
        }
        val removedLeakage = trainAll.size - train.size
        require(train.isNotEmpty()) { "لا توجد أمثلة train معتمدة" }

        val m = normalizeMethod(method)
        val base = normalizeBase(baseModel)
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val zipName = "nucleus_train_ds${ds.id}_${m}_$ts.zip"
        val dir = File(app.filesDir, "exports").apply { mkdirs() }
        val zipFile = File(dir, zipName)

        val system = systemFor(ds)
        val trainText = train.joinToString("\n") { chatLine(system, it) }
        val valText = valSet.joinToString("\n") { chatLine(system, it) }
        val trainHash = sha256Text(trainText)
        val valHash = sha256Text(valText)
        val keywordList = topKeywords(approved)
        val avgQuality = approved.map { it.qualityScore }.average()

        val card = JSONObject().apply {
            put("app", "AI Nucleus Studio")
            put("appVersion", com.ainucleus.studio.BuildConfig.VERSION_NAME)
            put("dataset", JSONObject().apply {
                put("id", ds.id); put("name", ds.name); put("specialization", ds.specialization)
                put("createdAt", ds.createdAt); put("sourceModel", ds.modelId)
            })
            put("baseModel", base)
            put("method", m)
            put("trainCount", train.size)
            put("valCount", valSet.size)
            put("approvedCount", approved.size)
            put("splitPolicy", "source_grouped_deterministic")
            put("crossSplitLeakageRemoved", removedLeakage)
            put("minEvalSamples", ScientificSplit.MIN_EVAL_SAMPLES)
            put("minTrainSamples", ScientificSplit.MIN_TRAIN_SAMPLES)
            put("valSufficient", valSet.size >= ScientificSplit.MIN_EVAL_SAMPLES)
            put("trainSufficient", train.size >= ScientificSplit.MIN_TRAIN_SAMPLES)
            put("avgQuality", avgQuality)
            put("groundedCount", approved.count { it.grounded })
            put("categories", JSONArray(approved.map { it.category }.distinct()))
            put("keywords", JSONArray(keywordList))
            put("teacherModels", JSONArray(approved.mapNotNull { it.teacherModel }.distinct()))
            put("trainSha256", trainHash)
            put("valSha256", valHash)
            put("exportedAt", System.currentTimeMillis())
            put("policy", "paper/educational research only — no live trading execution")
        }.toString(2)

        val replacements = mapOf(
            "BASE_MODEL" to base,
            "METHOD" to m,
            "SPECIALIZATION" to ds.specialization.ifBlank { "التداول" },
            "TRAIN_COUNT" to train.size.toString(),
            "VAL_COUNT" to valSet.size.toString(),
            "ZIP_NAME" to zipName,
            "EPOCHS" to epochs.toString()
        )

        ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
            writeEntry(zos, "dataset/train.jsonl", trainText)
            writeEntry(zos, "dataset/val.jsonl", valText)
            writeEntry(zos, "dataset/card.json", card)
            writeEntry(zos, "train_lora.py", renderAsset("train_lora.py", replacements))
            writeEntry(zos, "merge_to_gguf.sh", renderAsset("merge_to_gguf.sh", replacements))
            writeEntry(zos, "requirements.txt", readAsset("requirements.txt"))
            writeEntry(zos, "README_AR.md", renderAsset("README_AR.md", replacements))
        }

        dao.updateDataset(ds.copy(exportPath = zipFile.absolutePath, status = "exported", updatedAt = System.currentTimeMillis()))
        app.database.evolutionDao().insert(
            EvolutionLogEntity(
                modelId = ds.modelId, eventType = "dataset_exported",
                title = "تصدير حزمة تدريب: ${ds.name.take(40)}",
                description = "$zipName — train ${train.size} / val ${valSet.size} — $m — $base",
                severity = "success"
            )
        )
        zipFile
    }

    private fun topKeywords(examples: List<TrainingExampleEntity>): List<String> {
        val freq = HashMap<String, Int>()
        for (ex in examples.take(500)) {
            for (t in ArabicText.tokens(ex.response).distinct()) freq[t] = (freq[t] ?: 0) + 1
        }
        return freq.entries.sortedByDescending { it.value }.take(30).map { it.key }
    }

    private fun normalizeMethod(method: String): String = if (method.contains("lora", true) && !method.contains("q", true)) "lora" else if (method.contains("qlora", true)) "qlora" else "lora"

    private fun normalizeBase(name: String): String = if (name.contains("/")) name.trim() else suggestHfBaseModel(name)

    private fun readAsset(name: String): String = app.assets.open("training/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun renderAsset(name: String, replacements: Map<String, String>): String {
        var text = readAsset(name)
        for ((k, v) in replacements) text = text.replace("{{$k}}", v)
        return text
    }

    private fun writeEntry(zos: ZipOutputStream, name: String, text: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(text.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    // ==================== إدارة الأمثلة والاعتماد ====================

    suspend fun refreshCounts(dsId: Long, statusOverride: String? = null): DatasetEntity? = withContext(Dispatchers.IO) {
        val ds = dao.getDataset(dsId) ?: return@withContext null
        val total = dao.countExamples(dsId)
        val approved = dao.countApproved(dsId)
        val train = dao.countTrain(dsId)
        val valC = dao.countVal(dsId)
        val status = statusOverride ?: when {
            ds.status == "exported" -> "exported"
            approved > 0 -> "ready"
            else -> "draft"
        }
        dao.updateDatasetCounts(dsId, total, approved, train, valC, status)
        dao.getDataset(dsId)
    }

    suspend fun setApproved(exampleId: Long, dsId: Long, approved: Boolean) = withContext(Dispatchers.IO) {
        dao.approve(exampleId, approved)
        refreshCounts(dsId)
    }

    suspend fun setAllApproved(dsId: Long, approved: Boolean) = withContext(Dispatchers.IO) {
        dao.approveAll(dsId, approved)
        refreshCounts(dsId)
    }

    suspend fun deleteExample(exampleId: Long, dsId: Long) = withContext(Dispatchers.IO) {
        dao.deleteExample(exampleId)
        refreshCounts(dsId)
    }

    suspend fun deleteDataset(dsId: Long) = withContext(Dispatchers.IO) {
        dao.deleteExamples(dsId)
        dao.deleteDataset(dsId)
    }

    private fun TrainingExampleEntity.toInfo(): ScientificSplit.ExampleInfo = ScientificSplit.ExampleInfo(
        prompt = prompt, response = response, split = split,
        sourceChunkId = sourceChunkId, sourceDocId = sourceDocId,
        isApproved = isApproved, isDuplicate = isDuplicate
    )

    /**
     * إعادة توليد تقسيم train/val علمياً وبشكل حتمي:
     * تجميع حسب وحدة المصدر (مقطع/مستند) وضمان حد أدنى لـ val/train دون كسر التجميع.
     */
    suspend fun regenerateSplit(
        dsId: Long,
        valRatio: Float = 0.1f,
        minVal: Int = ScientificSplit.MIN_EVAL_SAMPLES,
        minTrain: Int = ScientificSplit.MIN_TRAIN_SAMPLES
    ) = withContext(Dispatchers.IO) {
        val all = dao.getExamples(dsId, limit = 5000).filter { !it.isDuplicate }
        if (all.isEmpty()) return@withContext
        val approved = all.filter { it.isApproved }
        if (approved.isEmpty()) { refreshCounts(dsId); return@withContext }
        val keys = approved.map { ScientificSplit.sourceGroupKey(it.sourceChunkId, it.sourceDocId, it.prompt, it.category) }
        val splits = ScientificSplit.assign(keys, valRatio, minVal, minTrain)
        val assignedMap = approved.mapIndexed { i, ex ->
            ex.id to splits.getOrElse(i) { ex.split }
        }.toMap()
        for (ex in all) {
            if (!ex.isApproved) continue
            val newSplit = assignedMap[ex.id] ?: ex.split
            if (newSplit != ex.split) dao.setSplit(ex.id, newSplit)
        }
        refreshCounts(dsId)
    }

    /** تدقيق التقسيم العلمي للمجموعة (كفاية العينات ومنع التسرّب). */
    suspend fun auditDataset(
        dsId: Long,
        minVal: Int = ScientificSplit.MIN_EVAL_SAMPLES,
        minTrain: Int = ScientificSplit.MIN_TRAIN_SAMPLES
    ): ScientificSplit.AuditResult = withContext(Dispatchers.IO) {
        val approved = dao.getApprovedExamples(dsId)
        ScientificSplit.audit(approved.map { it.toInfo() }, minVal, minTrain)
    }

    // ==================== الاستيراد ====================

    /** استيراد GGUF من منتقي الملفات (SAF) — ينسخ الملف إلى مساحة التطبيق ثم يتحقق منه */
    suspend fun importTrainedModel(
        model: ModelEntity,
        uri: Uri,
        fileName: String,
        method: String = "lora",
        datasetId: Long? = null
    ): Result<ModelVersionEntity> = withContext(Dispatchers.IO) {
        var dest: File? = null
        try {
            val dir = File(app.filesDir, "models").apply { mkdirs() }
            val safe = "imported_${model.id}_${System.currentTimeMillis()}.gguf"
            val outFile = File(dir, safe)
            dest = outFile
            val input = app.contentResolver.openInputStream(uri) ?: error("تعذر فتح الملف المحدد")
            input.use { ins -> outFile.outputStream().buffered().use { out -> ins.copyTo(out, 256 * 1024) } }
            finalizeImport(model, outFile, method, datasetId, originalName = fileName)
        } catch (e: Exception) {
            try { dest?.delete() } catch (_: Exception) {}
            Result.failure(e)
        }
    }

    /** استيراد GGUF من مسار مباشر على التخزين */
    suspend fun importTrainedModel(
        model: ModelEntity,
        newPath: String,
        method: String,
        datasetId: Long?
    ): Result<ModelVersionEntity> = withContext(Dispatchers.IO) {
        try {
            val file = File(newPath.trim())
            require(file.exists() && file.isFile && file.length() > 1024) { "ملف غير موجود أو غير صالح: $newPath" }
            finalizeImport(model, file, method, datasetId, originalName = file.name)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** يسجّل الإصدار الأساس (النشط حالياً) في السجل إن لم يكن مسجلاً بعد ليكون مرجعاً للمقارنة والرجوع. */
    private suspend fun ensureBaselineVersion(model: ModelEntity) {
        if (versionDao.latest(model.id) != null) return
        if (model.filePath.isBlank()) return
        val f = File(model.filePath)
        if (!f.exists() || !f.isFile) return
        versionDao.insert(
            ModelVersionEntity(
                modelId = model.id, versionLabel = model.version, versionCode = 0,
                trainingMethod = "base", datasetId = null, filePath = model.filePath,
                sha256 = model.sha256Actual ?: runCatching { sha256File(f) }.getOrNull(),
                status = "current", notes = "الإصدار الأساس قبل أول استيراد",
                sizeBytes = f.length()
            )
        )
    }

    /**
     * استيراد GGUF **كمرشح** (status = candidate): لا يستبدل النموذج النشط ولا ملفه.
     * الترقية تتم فقط عبر [promoteVersion] بعد التقييم المقارن مع الأساس وموافقة المستخدم.
     */
    private suspend fun finalizeImport(
        model: ModelEntity, file: File, method: String, datasetId: Long?, originalName: String
    ): Result<ModelVersionEntity> {
        val gguf = GgufInspector.inspect(file)
        require(gguf.ok) { "ملف GGUF غير صالح: ${gguf.messageAr ?: "بنية تالفة"}" }
        val ggufSummary = gguf.info?.summaryAr() ?: "GGUF"
        val sha = sha256File(file)
        ensureBaselineVersion(model)
        val latest = versionDao.latest(model.id)
        val newCode = (latest?.versionCode ?: 0) + 1
        val v = ModelVersionEntity(
            modelId = model.id, versionLabel = "v$newCode", versionCode = newCode,
            parentVersion = latest?.versionCode, trainingMethod = method, datasetId = datasetId,
            filePath = file.absolutePath, sha256 = sha, status = "candidate",
            notes = "مرشح مستورد من مختبر التدريب: $originalName — $ggufSummary",
            sizeBytes = file.length()
        )
        val id = versionDao.insert(v)
        app.database.evolutionDao().insert(
            EvolutionLogEntity(
                modelId = model.id, eventType = "model_candidate_imported",
                title = "استيراد مرشح ${v.versionLabel}",
                description = "$originalName — الطريقة: $method — الحجم: ${file.length() / (1024 * 1024)}MB — $ggufSummary — SHA-256: ${sha.take(12)}… — بانتظار التقييم والمقارنة",
                severity = "info"
            )
        )
        return Result.success(v.copy(id = id))
    }

    /** ترقية مرشح إلى الإصدار النشط (بعد التقييم وموافقة المستخدم). */
    suspend fun promoteVersion(modelId: Long, versionId: Long): ModelVersionEntity = withContext(Dispatchers.IO) {
        val model = app.database.modelDao().getById(modelId) ?: error("النموذج غير موجود")
        val version = versionDao.getById(versionId) ?: error("الإصدار غير موجود")
        require(version.modelId == modelId) { "الإصدار لا يتبع هذا النموذج" }
        require(version.status == "candidate") { "الإصدار ليس مرشحاً (الحالة: ${version.status})" }
        val path = version.filePath ?: error("ملف الإصدار غير مسجل")
        val file = File(path)
        require(file.exists() && file.length() > 1024) { "ملف المرشح مفقود أو غير صالح: $path" }
        val gguf = GgufInspector.inspect(file)
        require(gguf.ok) { "ملف المرشح GGUF غير صالح: ${gguf.messageAr ?: "بنية تالفة"}" }
        val sha = sha256File(file)
        version.sha256?.takeIf { it.isNotBlank() }?.let { expected ->
            require(sha.equals(expected, ignoreCase = true)) { "بصمة ملف المرشح غير مطابقة للبصمة المسجلة — الملف تغيّر بعد الاستيراد" }
        }
        val now = System.currentTimeMillis()
        versionDao.update(version.copy(sizeBytes = file.length(), lastVerifiedAt = now))
        versionDao.supersedeOthers(modelId, versionId)
        versionDao.setStatus(versionId, "current")
        app.database.modelDao().update(
            model.copy(
                filePath = file.absolutePath, sha256Actual = sha, expectedSizeBytes = file.length(),
                downloadedBytes = file.length(), version = version.versionLabel, status = "verified",
                errorMessage = null, lastVerifiedAt = now, updatedAt = now
            )
        )
        app.database.evolutionDao().insert(
            EvolutionLogEntity(
                modelId = modelId, eventType = "model_promoted",
                title = "ترقية النموذج إلى ${version.versionLabel}",
                description = "اعتماد المرشح ${version.versionLabel} (${version.trainingMethod ?: "lora"}) بعد المقارنة مع الإصدار السابق",
                severity = "success"
            )
        )
        version.copy(status = "current", sizeBytes = file.length(), lastVerifiedAt = now)
    }

    /** رفض مرشح: يبقى الإصدار النشط (الأساس) كما هو ويُحفظ المرشح في السجل بحالة rejected. */
    suspend fun rejectVersion(modelId: Long, versionId: Long, reason: String = ""): ModelVersionEntity = withContext(Dispatchers.IO) {
        val version = versionDao.getById(versionId) ?: error("الإصدار غير موجود")
        require(version.modelId == modelId) { "الإصدار لا يتبع هذا النموذج" }
        require(version.status == "candidate") { "الإصدار ليس مرشحاً (الحالة: ${version.status})" }
        versionDao.setStatus(versionId, "rejected")
        app.database.evolutionDao().insert(
            EvolutionLogEntity(
                modelId = modelId, eventType = "model_candidate_rejected",
                title = "رفض المرشح ${version.versionLabel}",
                description = reason.ifBlank { "لم يجتز المقارنة مع الإصدار الأساس" },
                severity = "warning"
            )
        )
        version.copy(status = "rejected")
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Text(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "TrainingRepository"

        /** اقتراح معرّف النموذج الأساس على HuggingFace انطلاقاً من اسم النموذج المحلي */
        fun suggestHfBaseModel(localName: String): String {
            val n = localName.trim()
            val rules = listOf(
                "qwen2.5-0.5b" to "Qwen/Qwen2.5-0.5B-Instruct",
                "qwen2.5-1.5b" to "Qwen/Qwen2.5-1.5B-Instruct",
                "qwen2.5-3b" to "Qwen/Qwen2.5-3B-Instruct",
                "tinyllama" to "TinyLlama/TinyLlama-1.1B-Chat-v1.0",
                "llama-3.2-1b" to "unsloth/Llama-3.2-1B-Instruct",
                "llama-3.2-3b" to "unsloth/Llama-3.2-3B-Instruct",
                "phi-3.5" to "microsoft/Phi-3.5-mini-instruct",
                "lfm2.5-350m" to "LiquidAI/LFM2.5-350M",
                "lfm2-350m" to "LiquidAI/LFM2-350M"
            )
            for ((key, hf) in rules) if (n.contains(key, ignoreCase = true)) return hf
            return n.ifBlank { "Qwen/Qwen2.5-0.5B-Instruct" }
        }
    }
}
