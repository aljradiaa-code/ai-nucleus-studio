package com.ainucleus.studio.data.training

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.data.db.entity.ChunkEntity
import com.ainucleus.studio.data.db.entity.DatasetEntity
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import com.ainucleus.studio.data.db.entity.TrainingExampleEntity
import com.ainucleus.studio.data.db.entity.WeaknessEntity
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.teacher.TeacherService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * محرّك تقطير المعرفة (Knowledge Distillation) داخل الهاتف:
 *   1) اختيار مصادر: مقاطع معرفة (RAG) / نقاط ضعف من التقييم / موضوع حر
 *   2) المعلم (API متوافق OpenAI أو النموذج المحلي المحمّل) يولّد أمثلة JSON
 *   3) بوابة الجودة: تكرار، طول، لغة، ارتكاز على المصدر (grounding)، درجة جودة
 *   4) حفظ Dataset مع تقسيم train/val حتمي + سجل تطور
 * الناتج يُصدَّر كحزمة تدريب LoRA/QLoRA جاهزة (انظر TrainingRepository).
 */
class DistillationService(
    private val app: AIApplication,
    private val teacher: TeacherService,
    private val rag: RagService,
    private val gateway: InferenceGateway,
    private val settings: SettingsRepository
) {
    enum class Mode { KNOWLEDGE_GROUNDED, WEAKNESS_DRIVEN, TOPIC }

    data class Request(
        val modelId: Long,
        val mode: Mode,
        val profile: SpecializationProfile,
        val topic: String = "",
        val targetCount: Int = 20,
        val perUnit: Int = 2,
        val useLocalTeacher: Boolean = false,
        val threshold: Float = 0.6f,
        val datasetName: String = "",
        val category: String = "تداول"
    )

    data class Progress(
        val stage: String,
        val done: Int,
        val total: Int,
        val accepted: Int,
        val rejected: Int,
        val running: Boolean = true,
        val message: String? = null,
        val datasetId: Long? = null
    )

    data class ResultSummary(val datasetId: Long, val accepted: Int, val rejected: Int, val train: Int, val valCount: Int, val avgQuality: Float)

    private data class WorkUnit(
        val prompt: String,
        val sourceChunk: ChunkEntity? = null,
        val sourceDocTitle: String = "",
        val category: String,
        val weakness: WeaknessEntity? = null
    )

    suspend fun distill(request: Request, onProgress: (Progress) -> Unit): Result<ResultSummary> = withContext(Dispatchers.IO) {
        val target = request.targetCount.coerceIn(1, 500)
        val perUnit = request.perUnit.coerceIn(1, 10)
        val modeLabel = when (request.mode) {
            Mode.KNOWLEDGE_GROUNDED -> "من المعرفة"
            Mode.WEAKNESS_DRIVEN -> "علاج نقاط الضعف"
            Mode.TOPIC -> "من موضوع"
        }
        var done = 0
        var rejected = 0
        var acceptedCount = 0
        var lastError: String? = null
        var callSuccess = 0
        val dao = app.database.trainingDao()

        try {
            onProgress(Progress("تجهيز المصادر… ($modeLabel)", 0, 0, 0, 0))
            val units = when (request.mode) {
                Mode.KNOWLEDGE_GROUNDED -> buildKnowledgeUnits(request, target, perUnit)
                Mode.WEAKNESS_DRIVEN -> buildWeaknessUnits(request, target)
                Mode.TOPIC -> buildTopicUnits(request, target, perUnit)
            }
            if (units.isEmpty()) {
                val msg = when (request.mode) {
                    Mode.KNOWLEDGE_GROUNDED -> "لا توجد مقاطع معرفية صالحة. استورد كتاباً/ملفاً في شاشة المعرفة أولاً أو غذِّ من المعلم."
                    Mode.WEAKNESS_DRIVEN -> "لا توجد نقاط ضعف مفتوحة. شغّل تقييماً أولاً من شاشة التقييم."
                    Mode.TOPIC -> "اكتب موضوعاً أو أضف تخصصات فرعية في شاشة التخصص."
                }
                return@withContext Result.failure(IllegalStateException(msg))
            }
            if (!request.useLocalTeacher && settings.teacherApiKey.isBlank()) {
                return@withContext Result.failure(IllegalStateException("مفتاح API للمعلم غير مُعد. أضفه من شاشة المعلّم، أو فعّل «المعلم المحلي» بعد تحميل النموذج."))
            }
            if (request.useLocalTeacher && !gateway.isLoaded) {
                return@withContext Result.failure(IllegalStateException("المعلم المحلي غير محمّل. حمّل النموذج من ساحة النموذج أولاً أو استخدم معلم API."))
            }

            val system = DistillPrompts.systemPrompt(request.profile)
            val teacherName = if (request.useLocalTeacher) "local:${gateway.backendName}" else settings.teacherModel
            val existingPrompts = mutableListOf<String>()
            val seenResponses = mutableSetOf<String>()
            val examples = mutableListOf<TrainingExampleEntity>()
            val resolvedWeaknessIds = mutableSetOf<Long>()
            val totalUnits = units.size

            for ((idx, unit) in units.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (acceptedCount >= target) break
                val remaining = target - acceptedCount
                val askCount = min(perUnit, max(1, remaining))
                onProgress(Progress("توليد الأمثلة: وحدة ${idx + 1}/$totalUnits", done, totalUnits, acceptedCount, rejected))

                val userPrompt = when {
                    unit.weakness != null -> DistillPrompts.weaknessExamples(
                        question = unit.weakness.sampleQuestion ?: unit.prompt,
                        expected = unit.weakness.expectedAnswer ?: "",
                        actual = unit.weakness.actualAnswer ?: "",
                        context = unit.prompt, // هنا prompt يحمل سياق RAG
                        profile = request.profile,
                        category = unit.category
                    )
                    unit.sourceChunk != null -> DistillPrompts.groundedExamples(
                        chunkText = unit.sourceChunk.content.take(3500),
                        docTitle = unit.sourceDocTitle,
                        count = askCount,
                        profile = request.profile,
                        category = unit.category
                    )
                    else -> DistillPrompts.topicExamples(
                        topic = unit.prompt,
                        count = askCount,
                        profile = request.profile,
                        category = unit.category,
                        subTopics = request.profile.subSpecializations
                    )
                }

                val raw = try {
                    if (request.useLocalTeacher) {
                        gateway.chat(
                            listOf("system" to system, "user" to userPrompt),
                            maxTokens = 512,
                            temperature = 0.5f,
                            priority = InferencePriority.DISTILLATION
                        )
                    } else {
                        teacher.chat(
                            listOf(TeacherService.ChatMessage("system", system), TeacherService.ChatMessage("user", userPrompt)),
                            temperature = 0.55
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "unit ${idx + 1} generation failed: $lastError")
                    rejected += askCount
                    done++
                    val fatal = lastError?.let { em ->
                        em.contains("ميزانية") || em.contains("مفتاح API") || em.contains("API 401") || em.contains("API 403") || em.contains("API 404")
                    } == true
                    if (fatal) break
                    continue
                }

                callSuccess++
                val parsed = DistillParser.parse(raw)
                if (parsed.isEmpty()) {
                    rejected += askCount
                    done++
                    continue
                }
                val parsedCount = parsed.size
                val sourceText = when {
                    unit.weakness != null -> null // سياق RAG ليس مصدراً حرفياً كاملاً للإجابة المصححة
                    else -> unit.sourceChunk?.content
                }
                var usedForUnit = 0
                for (rawEx in parsed) {
                    if (acceptedCount >= target) break
                    val promptText = cleanText(rawEx.prompt)
                    val responseText = cleanText(rawEx.response)
                    val cat = rawEx.category?.takeIf { it.isNotBlank() && it.length <= 60 } ?: unit.category
                    if (promptText.isBlank() || responseText.isBlank()) { rejected++; continue }

                    val normResp = ArabicText.normalize(responseText)
                    if (normResp.isNotBlank() && !seenResponses.add(normResp)) {
                        rejected++
                        continue
                    }
                    val q = QualityGate.evaluate(
                        prompt = promptText,
                        response = responseText,
                        sourceText = sourceText,
                        existingPrompts = existingPrompts,
                        threshold = request.threshold,
                        language = request.profile.language,
                        category = cat
                    )
                    if (!q.accepted) {
                        rejected++
                        continue
                    }
                    existingPrompts.add(promptText)
                    val chunk = unit.sourceChunk
                    val srcRef = buildString {
                        if (chunk != null) {
                            append(unit.sourceDocTitle.ifBlank { "مستند" })
                            if (chunk.pageNumber > 0) append(" — ص ${chunk.pageNumber}")
                            append(" — مقطع ${chunk.id}")
                        } else if (unit.weakness != null) append("علاج ضعف #${unit.weakness.id}") else append(rawEx.sourceRef ?: "تقطير موضوع: ${unit.prompt.take(40)}")
                    }
                    examples.add(
                        TrainingExampleEntity(
                            modelId = request.modelId,
                            datasetId = 0L,
                            category = cat,
                            prompt = promptText,
                            response = responseText,
                            sourceRef = srcRef,
                            teacherModel = teacherName,
                            isApproved = true,
                            isDuplicate = false,
                            qualityScore = q.score,
                            sourceChunkId = chunk?.id,
                            sourceDocId = chunk?.documentId,
                            grounded = q.grounded,
                            qualityFlags = q.flags.joinToString(",").takeIf { it.isNotBlank() },
                            split = q.split,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    acceptedCount++
                    usedForUnit++
                }
                if (usedForUnit > 0 && unit.weakness != null) resolvedWeaknessIds.add(unit.weakness.id)
                rejected += (max(askCount, parsedCount) - usedForUnit).coerceAtLeast(0)
                done++
                onProgress(Progress("توليد الأمثلة: ${idx + 1}/$totalUnits", done, totalUnits, acceptedCount, rejected))
            }

            if (examples.isEmpty()) {
                val why = lastError ?: "لم يجتز أي مثال بوابة الجودة (جرّب خفض الحد أو زيادة طول المصدر أو تغيير المعلم)."
                return@withContext Result.failure(IllegalStateException("لم يُقبل أي مثال. $why"))
            }

            val tsLabel = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            val defaultName = when (request.mode) {
                Mode.KNOWLEDGE_GROUNDED -> "تقطير معرفي — ${request.topic.ifBlank { "كل المعرفة" }.take(30)} — $tsLabel"
                Mode.WEAKNESS_DRIVEN -> "علاج نقاط الضعف — $tsLabel"
                Mode.TOPIC -> "تقطير موضوعي — ${request.topic.take(30)} — $tsLabel"
            }
            val dsName = request.datasetName.ifBlank { defaultName }
            val modeNote = when (request.mode) {
                Mode.KNOWLEDGE_GROUNDED -> "grounded_knowledge"
                Mode.WEAKNESS_DRIVEN -> "weakness_driven"
                Mode.TOPIC -> "topic"
            }
            val dsId = dao.insertDataset(
                DatasetEntity(
                    modelId = request.modelId, name = dsName, specialization = request.topic.ifBlank { request.profile.domain },
                    exampleCount = 0, status = "draft", notes = "mode=$modeNote; teacher=$teacherName; threshold=${request.threshold}"
                )
            )
            // تقسيم علمي حتمي حسب وحدة المصدر (مقطع/مستند) لمنع تسرّب train/val
            val groupKeys = examples.map { ScientificSplit.sourceGroupKey(it.sourceChunkId, it.sourceDocId, it.prompt, it.category) }
            val splits = ScientificSplit.assign(
                keys = groupKeys,
                valRatio = 0.1f,
                minVal = ScientificSplit.minValFor(examples.size),
                minTrain = ScientificSplit.minTrainFor(examples.size)
            )
            val withDs = examples.mapIndexed { i, ex -> ex.copy(datasetId = dsId, split = splits.getOrElse(i) { ex.split }) }
            dao.insertExamples(withDs)
            refreshCounts(dsId, "ready")

            for (wid in resolvedWeaknessIds) {
                try { app.database.evolutionDao().setWeaknessStatus(wid, "trained") } catch (ce: kotlinx.coroutines.CancellationException) { throw ce } catch (_: Exception) {}
            }
            val avgQuality = withDs.map { it.qualityScore }.average().toFloat()
            val trainC = dao.countTrain(dsId)
            val valC = dao.countVal(dsId)
            app.database.evolutionDao().insert(
                EvolutionLogEntity(
                    modelId = request.modelId, eventType = "dataset_distilled",
                    title = "تقطير معرفة: $dsName",
                    description = "مقبول $acceptedCount • مرفوض $rejected • train $trainC / val $valC • متوسط الجودة ${"%.2f".format(avgQuality)}",
                    severity = "success"
                )
            )
            onProgress(Progress("تم إنشاء المجموعة", done, totalUnits, acceptedCount, rejected, running = false, datasetId = dsId))
            Result.success(ResultSummary(dsId, acceptedCount, rejected, trainC, valC, avgQuality))
        } catch (ce: CancellationException) {
            onProgress(Progress("أُلغيت العملية", done, 0, acceptedCount, rejected, running = false, message = "أُلغيت"))
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "distill failed", e)
            onProgress(Progress("فشل التقطير", done, 0, acceptedCount, rejected, running = false, message = e.message))
            Result.failure(e)
        }
    }

    private fun cleanText(s: String): String = s.trim().trim('"').replace(Regex("\\n{3,}"), "\n\n")

    private suspend fun buildKnowledgeUnits(request: Request, target: Int, perUnit: Int): List<WorkUnit> {
        val dao = app.database.knowledgeDao()
        val chunks = dao.getChunks(request.modelId).filter { it.content.trim().length >= 120 }
        if (chunks.isEmpty()) return emptyList()
        val needed = ceil(target.toDouble() / perUnit).toInt().coerceAtLeast(1)
        val ordered = LinkedHashMap<Long, ChunkEntity>()
        val topic = request.topic.trim()
        if (topic.isNotBlank()) {
            // 1) استرجاع RAG (يعمل مع التمثيلات أو معجمياً)
            try {
                val hits = rag.retrieve(request.modelId, topic, topK = min(chunks.size, max(needed, 5)), priority = InferencePriority.DISTILLATION)
                for (c in hits.chunks) if (c.content.trim().length >= 120) ordered[c.id] = c
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) { Log.w(TAG, "rag retrieve failed: ${e.message}") }
            // 2) دعم بالكلمات المفتاحية ثم المتبقي
            val topicTokens = ArabicText.tokens(topic).toSet()
            if (topicTokens.isNotEmpty() && ordered.size < needed) {
                chunks.filter { c -> topicTokens.any { t -> ArabicText.normalize(c.content).contains(t) } }
                    .sortedByDescending { c -> topicTokens.count { t -> ArabicText.normalize(c.content).contains(t) } }
                    .forEach { if (ordered.size < needed) ordered[it.id] = it }
            }
        }
        if (ordered.size < needed) {
            // توزيع على المستندات (round-robin) بدل أخذ كل المقاطع من نفس الكتاب
            val docs = chunks.groupBy { it.documentId }.entries
                .sortedBy { QualityGate.stableHash("$topic|${it.key}") }
                .map { e -> e.value.sortedWith(compareBy<ChunkEntity>({ it.chunkIndex }, { it.id })) }
            var idx = 0
            var added = true
            while (ordered.size < needed && added) {
                added = false
                for (doc in docs) {
                    if (idx < doc.size && ordered.size < needed) {
                        val c = doc[idx]
                        ordered[c.id] = c
                        added = true
                    }
                }
                idx++
            }
        }
        val out = mutableListOf<WorkUnit>()
        for (c in ordered.values) {
            if (out.size >= needed) break
            val docTitle = dao.getDocument(c.documentId)?.fileName ?: c.heading ?: "مستند"
            out.add(WorkUnit(prompt = "", sourceChunk = c, sourceDocTitle = docTitle, category = request.category))
        }
        return out
    }

    private suspend fun buildWeaknessUnits(request: Request, target: Int): List<WorkUnit> {
        val dao = app.database.evolutionDao()
        val weaknesses = dao.weaknessesByStatus(request.modelId, "open")
        if (weaknesses.isEmpty()) return emptyList()
        val out = mutableListOf<WorkUnit>()
        for (w in weaknesses) {
            if (out.size >= target) break
            val query = w.sampleQuestion ?: w.description
            val context = try {
                rag.retrieve(request.modelId, query, topK = 3, priority = InferencePriority.DISTILLATION).chunks.joinToString("\n\n") { it.content }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) { "" }
            out.add(WorkUnit(prompt = context, category = w.category.ifBlank { "تداول" }, weakness = w))
        }
        return out
    }

    private fun buildTopicUnits(request: Request, target: Int, perUnit: Int): List<WorkUnit> {
        val topics = if (request.topic.isNotBlank()) listOf(request.topic.trim())
        else request.profile.subSpecializations.map { it.trim() }.filter { it.isNotBlank() }
        if (topics.isEmpty()) return emptyList()
        val units = ceil(target.toDouble() / perUnit).toInt().coerceAtLeast(1).coerceAtMost(30)
        return (0 until units).map { i -> WorkUnit(prompt = topics[i % topics.size], category = request.category) }
    }

    private suspend fun refreshCounts(dsId: Long, status: String) {
        val dao = app.database.trainingDao()
        dao.updateDatasetCounts(
            id = dsId,
            total = dao.countExamples(dsId),
            approved = dao.countApproved(dsId),
            train = dao.countTrain(dsId),
            valCount = dao.countVal(dsId),
            status = status
        )
    }

    companion object { private const val TAG = "DistillationService" }
}
