package com.ainucleus.studio.data.rag

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.ChunkEntity
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.settings.SpecializationProfile
import com.ainucleus.studio.data.training.ArabicText
import com.ainucleus.studio.data.training.QualityGate
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * RAG v4: استرجاع معجمي BM25 سريع أولاً (بدون تضمين بطيء) مع تمثيلات دلالية اختيارية
 * (إعداد ragDenseEnabled، افتراضياً معطّل) وكاش لتضمينات الاستعلام + MMR للتنويع
 * + سياق موسّع (1400 حرف/مصدر، 3000 إجمالاً) + اقتباس حرفي عند تطابق السؤال
 * + درجة ارتكاز ورفض الإجابات غير المدعومة + دعم سجل المحادثة وملف التخصص والبث.
 */
class RagService(private val app: AIApplication, private val gateway: InferenceGateway, private val settings: SettingsRepository) {
    data class RetrievalResult(
        val chunks: List<ChunkEntity>,
        val queryEmbedding: FloatArray? = null,
        val scores: List<Float> = emptyList(),
        val elapsedMs: Long = 0L,
        val denseUsed: Boolean = false
    )
    data class AnswerWithSources(
        val answer: String,
        val sources: List<Source>,
        val usedRag: Boolean,
        val grounding: Float = 0f,
        val sourceScores: List<Float> = emptyList(),
        val literal: Boolean = false
    )
    data class Source(val documentName: String, val pageNumber: Int, val heading: String?, val snippet: String)
    /** مصدر مُهيّأ لبناء سياق RAG المقتصد (لاختبار الدالة النقية). */
    data class ContextSource(
        val label: String,
        val content: String,
        val fileName: String = "مستند",
        val pageNumber: Int = 0,
        val heading: String? = null,
        val rawContent: String = ""
    )
    data class IndexProgress(val done: Int, val total: Int, val failed: Int)
    data class RetrievalEvalResult(val total: Int, val hits: Int, val recallAtK: Float, val mrr: Float)
    data class RetrievalQuery(val query: String, val expectedChunkId: Long? = null, val expectedDocId: Long? = null)

    private data class Scored(val chunk: ChunkEntity, val score: Float, val tokens: Set<String>, val emb: FloatArray?)

    // كاش صغير LRU لتضمينات الاستعلام — يمنع تكرار 33 ثانية لكل سؤال متكرر عند تفعيل الوضع الدلالي
    private val queryEmbeddingCache = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean = size > 32
    }
    private val cacheLock = Any()

    private suspend fun embedQueryCached(query: String, priority: InferencePriority): FloatArray? {
        val key = ArabicText.normalize(query)
        synchronized(cacheLock) { queryEmbeddingCache[key]?.let { return it } }
        val emb = try {
            gateway.embed(query, priority)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "query embed failed: ${e.message}"); null
        } ?: return null
        synchronized(cacheLock) { queryEmbeddingCache[key] = emb }
        return emb
    }

    fun clearQueryCache() { synchronized(cacheLock) { queryEmbeddingCache.clear() } }

    suspend fun retrieve(
        modelId: Long,
        query: String,
        topK: Int = settings.ragTopK,
        priority: InferencePriority = InferencePriority.CHAT
    ): RetrievalResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val k = topK.coerceIn(1, 20)
        val all = app.database.knowledgeDao().getChunks(modelId)
        if (all.isEmpty()) return@withContext RetrievalResult(emptyList(), null, elapsedMs = System.currentTimeMillis() - startedAt)

        ensureActive()
        // الوضع الدلالي اختياري (افتراضياً معطّل): الاسترجاع المعجمي BM25 يكفي وسريع بلا تضمين 33 ثانية
        val wantDense = settings.ragDenseEnabled && gateway.isLoaded
        val queryEmb: FloatArray? = if (wantDense) embedQueryCached(query, priority) else null
        val qTokenList = ArabicText.tokens(query)
        val qTokens = qTokenList.toSet()
        val qNorm = ArabicText.normalize(query)

        // تجهيز رموز كل مقطع وإحصاءات BM25 (df / متوسط الطول)
        val prepared = all.map { c ->
            val fullText = if (c.heading.isNullOrBlank()) c.content else c.heading + " " + c.content
            val toks = ArabicText.tokens(fullText)
            val tf = HashMap<String, Int>()
            for (t in toks) tf[t] = (tf[t] ?: 0) + 1
            Triple(c, toks, tf)
        }
        val n = prepared.size.coerceAtLeast(1)
        val avgDl = (prepared.sumOf { it.second.size }.toFloat() / n).coerceAtLeast(1f)
        val df = HashMap<String, Int>()
        for ((_, toks, _) in prepared) {
            if (toks.isEmpty()) continue
            val set = toks.toSet()
            for (qt in qTokens) if (qt in set) df[qt] = (df[qt] ?: 0) + 1
        }
        val idf = HashMap<String, Float>()
        var maxLex = 0f
        for (qt in qTokens) {
            val d = df[qt] ?: 0
            val v = ln(1.0 + (n - d + 0.5) / (d + 0.5)).toFloat().coerceAtLeast(0.05f)
            idf[qt] = v
            maxLex += v
        }
        val k1 = 1.2f
        val b = 0.75f

        val scored = prepared.map { (c, toks, tf) ->
            val emb = if (queryEmb != null) parseEmbedding(c.embedding) else null
            val dense = if (queryEmb != null && emb != null && emb.size == queryEmb.size) cosine(queryEmb, emb).coerceIn(0f, 1f) else null
            var lex: Float
            if (qTokens.isEmpty()) {
                lex = if (qNorm.length > 2 && ArabicText.normalize(c.content).contains(qNorm)) 1f else 0f
            } else {
                var raw = 0f
                val dl = toks.size.toFloat().coerceAtLeast(1f)
                for (qt in qTokens) {
                    val f = tf[qt] ?: 0
                    if (f > 0) {
                        val w = idf[qt] ?: 0f
                        raw += w * (f * (k1 + 1f)) / (f + k1 * (1f - b + b * dl / avgDl))
                    }
                }
                lex = if (maxLex > 0f) (raw / maxLex).coerceIn(0f, 1f) else 0f
                // مكافأة تطابق العنوان
                val hToks = c.heading?.let { ArabicText.tokenSet(it) } ?: emptySet()
                if (hToks.isNotEmpty()) {
                    val hits = qTokens.count { it in hToks }
                    if (hits > 0) lex = min(1f, lex + 0.15f * hits / qTokens.size)
                }
                // مكافأة تطابق العبارة الكاملة (مثل "تعريف choch" أو "كنس السيولة")
                if (qNorm.length >= 4) {
                    val cNorm = ArabicText.normalize((c.heading ?: "") + " " + c.content)
                    if (cNorm.contains(qNorm)) lex = min(1f, lex + 0.25f)
                }
            }
            // الوزن المعجمي غالب عند غياب/ضعف التمثيلات: 0.65 معجمي مقابل 0.35 دلالي فقط عند تفعيل الوضع الدلالي
            val score = if (dense != null) 0.35f * dense + 0.65f * lex else lex
            Scored(c, score, if (toks.isEmpty()) emptySet() else toks.toSet(), emb)
        }.sortedByDescending { it.score }

        if (scored.isEmpty()) return@withContext RetrievalResult(emptyList(), queryEmb, elapsedMs = System.currentTimeMillis() - startedAt, denseUsed = queryEmb != null)

        // MMR: نوازن بين الصلة والتنويع حتى لا تعود مقاطع متشابهة
        val pool = scored.take((k * 4).coerceAtLeast(k))
        val selected = mutableListOf<Scored>()
        val selectedScores = mutableListOf<Float>()
        while (selected.size < k && pool.size > selected.size) {
            var best: Scored? = null
            var bestScore = Float.NEGATIVE_INFINITY
            for (cand in pool) {
                if (selected.any { it.chunk.id == cand.chunk.id }) continue
                var maxSim = 0f
                for (sel in selected) {
                    val sim = if (cand.emb != null && sel.emb != null && cand.emb.size == sel.emb.size) {
                        cosine(cand.emb, sel.emb).coerceIn(0f, 1f)
                    } else ArabicText.jaccard(cand.tokens, sel.tokens)
                    if (sim > maxSim) maxSim = sim
                }
                val mmr = 0.8f * cand.score - 0.2f * maxSim
                if (mmr > bestScore) { bestScore = mmr; best = cand }
            }
            val b2 = best ?: break
            selected.add(b2)
            selectedScores.add(b2.score)
        }
        RetrievalResult(
            selected.map { it.chunk },
            queryEmb,
            selectedScores,
            elapsedMs = System.currentTimeMillis() - startedAt,
            denseUsed = queryEmb != null
        )
    }

    suspend fun answerWithSources(
        modelId: Long,
        query: String,
        history: List<Pair<String, String>> = emptyList(),
        profile: SpecializationProfile? = null,
        onToken: (String) -> Unit = {}
    ): AnswerWithSources = withContext(Dispatchers.IO) {
        ensureActive()
        val baseMessages = buildList {
            add("system" to buildSystemPrompt(profile))
            history.takeLast(6).forEach { add(it) }
        }
        if (!settings.ragEnabled) {
            val ans = gateway.chat(
                baseMessages + ("user" to query),
                maxTokens = ANSWER_MAX_TOKENS,
                temperature = settings.temperature,
                priority = InferencePriority.CHAT,
                onToken = onToken
            )
            return@withContext AnswerWithSources(ans, emptyList(), false)
        }
        val retrieval = retrieve(modelId, query, priority = InferencePriority.CHAT)
        if (retrieval.chunks.isEmpty()) {
            val ans = gateway.chat(
                baseMessages + ("user" to query),
                maxTokens = ANSWER_MAX_TOKENS,
                temperature = settings.temperature,
                priority = InferencePriority.CHAT,
                onToken = onToken
            ) + "\n\n[لا توجد مصادر]"
            return@withContext AnswerWithSources(ans, emptyList(), false)
        }
        val contextSources = retrieval.chunks.mapIndexed { i, c ->
            val doc = app.database.knowledgeDao().getDocument(c.documentId)
            ContextSource(
                label = "S${i + 1} — ${c.heading ?: "قسم"} — صفحة ${c.pageNumber}",
                content = c.content,
                fileName = doc?.fileName ?: "مستند",
                pageNumber = c.pageNumber,
                heading = c.heading,
                rawContent = c.content
            )
        }
        val mappedSources = contextSources.map { s -> Source(s.fileName, s.pageNumber, s.heading, s.rawContent.take(240)) }

        // وضع «اقتباس حرفي»: إذا طابق السؤال سؤالاً/عنواناً في المصدر نعيد الجواب الحرفي مباشرة
        for ((i, c) in retrieval.chunks.withIndex()) {
            val literal = extractLiteralAnswer(query, c.content)
            if (literal != null) {
                val answer = "$literal\n[S${i + 1}]"
                onToken(answer)
                return@withContext AnswerWithSources(
                    answer, mappedSources, true,
                    grounding = 1f, sourceScores = retrieval.scores, literal = true
                )
            }
        }

        val context = buildGroundedContext(contextSources)
        val userPrompt = buildGroundedPrompt(query, context, profile)
        val ans = gateway.chat(
            baseMessages + ("user" to userPrompt),
            maxTokens = ANSWER_MAX_TOKENS,
            temperature = settings.temperature,
            priority = InferencePriority.CHAT,
            onToken = onToken
        )
        val g = QualityGate.grounding(context, ans)
        val refused = lookLikeRefusal(ans)
        val finalAns = if (!refused && g < LOW_GROUNDING_THRESHOLD) {
            "لا أستطيع الإجابة بثقة: إجابة النموذج غير مدعومة بما يكفي بالمصادر المسترجعة (درجة الارتكاز ${(g * 100).toInt()}%). أعد صياغة السؤال أو استورد مصدراً أوضح."
        } else ans
        AnswerWithSources(finalAns, mappedSources, true, grounding = g, sourceScores = retrieval.scores)
    }

    /**
     * فهرسة مقاطع المعرفة: تمثيل لكل مقطع مع محاولتين عند الفشل.
     */
    suspend fun indexAll(modelId: Long, onProgress: (IndexProgress) -> Unit = {}): IndexProgress = withContext(Dispatchers.IO) {
        val chunks = app.database.knowledgeDao().getChunks(modelId)
        val pending = chunks.filter { it.embedding.isNullOrBlank() }
        val total = pending.size
        var done = 0; var failed = 0
        onProgress(IndexProgress(0, total, 0))
        if (total == 0) return@withContext IndexProgress(0, 0, 0)
        if (!gateway.isLoaded) return@withContext IndexProgress(0, total, 0)
        for (c in pending) {
            ensureActive()
            try {
                val text = c.content.take(1500)
                var emb: FloatArray? = null
                var attempt = 0
                while (attempt < 2 && emb == null) {
                    ensureActive()
                    emb = try {
                        gateway.embed(text, InferencePriority.INDEXING)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.e(TAG, "embed chunk ${c.id} attempt $attempt failed: ${e.message}"); null
                    }
                    attempt++
                }
                if (emb != null && emb.isNotEmpty()) {
                    val arr = JSONArray()
                    for (v in emb) arr.put(v.toDouble())
                    app.database.knowledgeDao().setEmbedding(c.id, arr.toString())
                    done++
                } else failed++
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "embed chunk ${c.id} failed: ${e.message}")
                failed++
            }
            onProgress(IndexProgress(done, total, failed))
        }
        Log.i(TAG, "indexing done: $done/$total (failed=$failed)")
        IndexProgress(done, total, failed)
    }

    /** قياس جودة الاسترجاع: هل المصدر الصحيح ضمن أعلى K نتائج؟ + MRR */
    suspend fun evaluateRetrieval(
        modelId: Long,
        queries: List<RetrievalQuery>,
        k: Int = settings.ragTopK,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): RetrievalEvalResult = withContext(Dispatchers.IO) {
        if (queries.isEmpty()) return@withContext RetrievalEvalResult(0, 0, 0f, 0f)
        var hits = 0
        var mrrSum = 0f
        for ((qIndex, q) in queries.withIndex()) {
            ensureActive()
            val got = retrieve(modelId, q.query, k, priority = InferencePriority.EVALUATION).chunks
            var rank = -1
            for ((idx, c) in got.withIndex()) {
                val match = (q.expectedChunkId != null && c.id == q.expectedChunkId) ||
                    (q.expectedChunkId == null && q.expectedDocId != null && c.documentId == q.expectedDocId)
                if (match) { rank = idx + 1; break }
            }
            if (rank > 0) { hits++; mrrSum += 1f / rank }
            onProgress(qIndex + 1, queries.size)
        }
        RetrievalEvalResult(queries.size, hits, hits.toFloat() / queries.size, mrrSum / queries.size)
    }

    private fun parseEmbedding(json: String?): FloatArray? = if (json.isNullOrBlank()) null else try { val arr = JSONArray(json); FloatArray(arr.length()) { arr.getDouble(it).toFloat() } } catch (_: Exception) { null }
    private fun cosine(a: FloatArray, b: FloatArray): Float { if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f; var dot = 0.0; var na = 0.0; var nb = 0.0; for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }; if (na == 0.0 || nb == 0.0) return 0f; return (dot / (sqrt(na) * sqrt(nb))).toFloat() }

    companion object {
        private const val TAG = "RagService"
        /** حد أحرف كل مصدر في سياق RAG — يمرر المقطع كاملاً تقريباً (تعريف CHoCH كان يُقتطع عند 600). */
        const val PER_SOURCE_CHARS = 1400
        /** الحد الإجمالي لأحرف كل المصادر في البرومبت (~مصدران كاملان). */
        const val MAX_CONTEXT_CHARS = 3000
        /** حد رموز إجابة RAG — أطول من 256 حتى لا يُقطع الجواب المفيد، مع بث وإيقاف من الواجهة. */
        const val ANSWER_MAX_TOKENS = 384
        /** حد أدنى لارتكاز الإجابة على السياق؛ أقل منه يُرفض الرد الجاهز صراحة. */
        const val LOW_GROUNDING_THRESHOLD = 0.20f

        /**
         * يبني سياق RAG: كل مصدر يُقصّ إلى [perSourceChars] ويُوقف الإلحاق
         * عند [maxTotalChars]. دالة نقية قابلة للاختبار دون Android.
         */
        fun buildGroundedContext(
            sources: List<ContextSource>,
            perSourceChars: Int = PER_SOURCE_CHARS,
            maxTotalChars: Int = MAX_CONTEXT_CHARS
        ): String {
            if (sources.isEmpty() || perSourceChars <= 0 || maxTotalChars <= 0) return ""
            val sb = StringBuilder()
            for (s in sources) {
                val header = "[${s.label}]"
                val snippet = s.content.trim().take(perSourceChars)
                val block = "$header\n$snippet"
                val sepLen = if (sb.isEmpty()) 0 else 2
                if (sb.length + sepLen + block.length > maxTotalChars) {
                    val remaining = maxTotalChars - sb.length - sepLen
                    if (remaining >= header.length + 8) {
                        if (sepLen > 0) sb.append("\n\n")
                        sb.append(block.take(remaining))
                    }
                    break
                }
                if (sepLen > 0) sb.append("\n\n")
                sb.append(block)
            }
            return sb.toString()
        }

        fun buildPrompt(query: String, context: String): String = buildString { append("أنت نموذج ذكاء اصطناعي متخصص. استخدم المعرفة المرفقة فقط للإجابة، وإن لم تجد الإجابة فقل إنك لا تعرف. اذكر المصدر ورقم الصفحة.\n\n=== المعرفة المسترجعة ===\n").append(context).append("\n\n=== السؤال ===\n").append(query).append("\n\n=== الإجابة ===\n") }

        fun buildSystemPrompt(profile: SpecializationProfile? = null): String {
            if (profile == null) {
                return "أنت مساعد متخصص يجيب بالاعتماد على المصادر المرفقة فقط. اذكر أرقام المصادر [S1] [S2] عند الاستشهاد. إن لم تجد الإجابة في المصادر فقل صراحة: لا أعلم. أجب بالعربية."
            }
            val subs = if (profile.subSpecializations.isNotEmpty()) " (${profile.subSpecializations.joinToString("، ")})" else ""
            return "أنت مساعد متخصص في ${profile.domain}$subs. يجيب بالاعتماد على المصادر المرفقة فقط. اذكر أرقام المصادر [S1] [S2] عند الاستشهاد. إن لم تجد الإجابة في المصادر فقل صراحة: لا أعلم. أجب بلغة ${profile.language}."
        }

        /** برومبت RAG مع مصادر مرقّمة — يسمح للنموذج بالاستشهاد [S1] */
        fun buildGroundedPrompt(query: String, numberedContext: String, profile: SpecializationProfile? = null): String = buildString {
            if (profile != null) {
                val subs = if (profile.subSpecializations.isNotEmpty()) " (${profile.subSpecializations.joinToString("، ")})" else ""
                append("أنت مساعد متخصص في ${profile.domain}$subs. ")
            }
            append("استخدم المصادر المرقّمة التالية فقط للإجابة. لا تستخدم معلومات من خارجها. ")
            append("إذا لم تكفِ المصادر فقل: «لا أعلم» ثم اذكر ما ينقصك. اذكر أرقام المصادر [S1] عند كل معلومة. ")
            append("انتبه للاتجاهات والأرقام كما وردت حرفياً في المصدر (لا تقلب M5 و M15).\n\n")
            append("=== المصادر ===\n").append(numberedContext)
            append("\n\n=== السؤال ===\n").append(query)
            append("\n\n=== الإجابة بالعربية ===\n")
        }

        /**
         * يستخرج جواباً حرفياً إذا طابق السؤال سؤالاً/عنواناً داخل المقطع
         * (مثل كتب الأسئلة والأجوبة: «س: ...؟\nجواب...»). يعيد null إن لم يوجد تطابق قوي.
         * دالة نقية قابلة للاختبار.
         */
        fun extractLiteralAnswer(query: String, content: String): String? {
            val qNorm = ArabicText.normalize(query)
            val qTokens = ArabicText.tokens(query).toSet()
            if (qNorm.length < 4 || qTokens.isEmpty() || content.isBlank()) return null
            val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) return null

            fun matches(line: String): Boolean {
                val lNorm = ArabicText.normalize(line)
                if (lNorm.length < 4) return false
                if (lNorm == qNorm || (qNorm.length >= 6 && (lNorm.contains(qNorm) || qNorm.contains(lNorm)))) return true
                val lTokens = ArabicText.tokens(line).toSet()
                if (lTokens.isEmpty()) return false
                val inter = qTokens.count { it in lTokens }
                val coverage = inter.toFloat() / qTokens.size
                val jaccard = ArabicText.jaccard(qTokens, lTokens)
                return jaccard >= 0.65f || (coverage >= 0.75f && lTokens.size <= qTokens.size + 4)
            }

            // تمرير أول: سطور تبدو أسئلة، ثم أي سطر مطابق
            for (onlyQuestions in listOf(true, false)) {
                for ((i, line) in lines.withIndex()) {
                    if (i == lines.lastIndex) continue
                    val isQ = line.endsWith("?") || line.endsWith("؟")
                    if (onlyQuestions && !isQ) continue
                    if (!matches(line)) continue
                    val answerLines = mutableListOf<String>()
                    var len = 0
                    for (j in (i + 1) until lines.size) {
                        val l = lines[j]
                        if (answerLines.isNotEmpty() && (l.endsWith("?") || l.endsWith("؟")) && !l.startsWith("ج")) break
                        answerLines.add(l)
                        len += l.length + 1
                        if (len >= 500) break
                    }
                    val ans = answerLines.joinToString("\n").trim()
                    if (ans.length >= 15) return ans.take(600)
                }
            }
            // صيغة سطر واحد: "س: ... ج: ..."
            val inline = Regex("[جJ]\\s*[:：]\\s*(.+)").find(content)?.groupValues?.getOrNull(1)?.trim()
            if (inline != null && inline.length >= 15) return inline.take(600)
            return null
        }

        private fun lookLikeRefusal(answer: String): Boolean {
            val n = ArabicText.normalize(answer)
            return n.contains("لا اعلم") || n.contains("لا يوجد") || n.contains("غير موجود") || n.contains("لا تتضمن")
        }
    }
}
