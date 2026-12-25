package com.ainucleus.studio.data.rag

import android.util.Log
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.ChunkEntity
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.training.ArabicText
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.math.min
import kotlin.math.sqrt

/**
 * RAG v3: استرجاع هجين (تمثيلات دلالية + تغطية معجمية) + إعادة ترتيب MMR للتنويع
 * + قياس جودة الاسترجاع (Recall@K / MRR) + برومبت مصادر مرقّمة.
 */
class RagService(private val app: AIApplication, private val gateway: InferenceGateway, private val settings: SettingsRepository) {
    data class RetrievalResult(val chunks: List<ChunkEntity>, val queryEmbedding: FloatArray? = null, val scores: List<Float> = emptyList())
    data class AnswerWithSources(val answer: String, val sources: List<Source>, val usedRag: Boolean)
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

    suspend fun retrieve(
        modelId: Long,
        query: String,
        topK: Int = settings.ragTopK,
        priority: InferencePriority = InferencePriority.CHAT
    ): RetrievalResult = withContext(Dispatchers.IO) {
        val k = topK.coerceIn(1, 20)
        val all = app.database.knowledgeDao().getChunks(modelId)
        if (all.isEmpty()) return@withContext RetrievalResult(emptyList(), null)

        ensureActive()
        val queryEmb: FloatArray? = try {
            if (gateway.isLoaded) gateway.embed(query, priority) else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "query embed failed: ${e.message}"); null
        }
        val qTokens = ArabicText.tokens(query).toSet()
        val qNorm = ArabicText.normalize(query)

        val scored = all.map { c ->
            val emb = if (queryEmb != null) parseEmbedding(c.embedding) else null
            val dense = if (queryEmb != null && emb != null && emb.size == queryEmb.size) cosine(queryEmb, emb).coerceIn(0f, 1f) else null
            val toks = ArabicText.tokenSet(c.content).also { set ->
                if (c.heading != null) {
                    // عنوان المقطع جزء من سياقه الدلالي
                }
            }
            val lex = lexicalScore(qTokens, qNorm, setIfHeading(toks, c.heading), ArabicText.normalize(c.heading ?: ""))
            val score = if (dense != null) 0.65f * dense + 0.35f * lex else lex
            Scored(c, score, toks, emb)
        }.sortedByDescending { it.score }

        if (scored.isEmpty()) return@withContext RetrievalResult(emptyList(), queryEmb)

        // MMR: نوازن بين الصلة والتنويع حتى لا تعود 4 مقاطع متشابهة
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
            val b = best ?: break
            selected.add(b)
            selectedScores.add(b.score)
        }
        RetrievalResult(selected.map { it.chunk }, queryEmb, selectedScores)
    }

    private fun setIfHeading(tokens: Set<String>, heading: String?): Set<String> {
        if (heading.isNullOrBlank()) return tokens
        val h = ArabicText.tokens(heading)
        return if (h.isEmpty()) tokens else tokens + h
    }

    /** درجة معجمية 0..1: تغطية كلمات الاستعلام + مكافأة للعبارة المطابقة */
    private fun lexicalScore(qTokens: Set<String>, qNorm: String, chunkTokens: Set<String>, chunkNorm: String): Float {
        if (qTokens.isEmpty()) return if (qNorm.length > 2 && chunkNorm.contains(qNorm)) 1f else 0f
        var hit = 0
        for (t in qTokens) if (t in chunkTokens) hit++
        var score = hit.toFloat() / qTokens.size
        if (qNorm.length >= 6 && chunkNorm.contains(qNorm)) score = min(1f, score + 0.25f)
        return score
    }

    suspend fun answerWithSources(modelId: Long, query: String): AnswerWithSources = withContext(Dispatchers.IO) {
        ensureActive()
        if (!settings.ragEnabled) return@withContext AnswerWithSources(gateway.chat(listOf("user" to query), maxTokens = ANSWER_MAX_TOKENS, temperature = settings.temperature, priority = InferencePriority.CHAT), emptyList(), false)
        val retrieval = retrieve(modelId, query, priority = InferencePriority.CHAT)
        if (retrieval.chunks.isEmpty()) return@withContext AnswerWithSources(gateway.chat(listOf("user" to query), maxTokens = ANSWER_MAX_TOKENS, temperature = settings.temperature, priority = InferencePriority.CHAT) + "\n\n[لا توجد مصادر]", emptyList(), false)
        val sources = retrieval.chunks.mapIndexed { i, c ->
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
        val context = buildGroundedContext(sources)
        val userPrompt = buildGroundedPrompt(query, context)
        val ans = gateway.chat(
            listOf("system" to "أنت مساعد متخصص يجيب بالاعتماد على المصادر المرفقة فقط. اذكر أرقام المصادر [S1] [S2] عند الاستشهاد. إن لم تجد الإجابة في المصادر فقل صراحة: لا أعلم." , "user" to userPrompt),
            maxTokens = ANSWER_MAX_TOKENS, temperature = settings.temperature, priority = InferencePriority.CHAT
        )
        AnswerWithSources(ans, sources.map { s -> Source(s.fileName, s.pageNumber, s.heading, s.rawContent.take(120)) }, true)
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
        /** حد أحرف كل مصدر في سياق RAG — يقلص زمن معالجة البرومبت (prefill) على الهاتف. */
        const val PER_SOURCE_CHARS = 600
        /** الحد الإجمالي لأحرف كل المصادر في البرومبت (~3 مصادر كاملة). */
        const val MAX_CONTEXT_CHARS = 1800
        /** حد رموز إجابة RAG — يقلص زمن التوليد دون قطع الإجابة المفيدة. */
        const val ANSWER_MAX_TOKENS = 256

        /**
         * يبني سياق RAG مقتصداً: كل مصدر يُقصّ إلى [perSourceChars] ويُوقف الإلحاق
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

        /** برومبت RAG مع مصادر مرقّمة — يسمح للنموذج بالاستشهاد [S1] */
        fun buildGroundedPrompt(query: String, numberedContext: String): String = buildString {
            append("استخدم المصادر المرقّمة التالية فقط للإجابة. لا تستخدم معلومات من خارجها. ")
            append("إذا لم تكفِ المصادر فقل: «لا أعلم» ثم اذكر ما ينقصك. اذكر أرقام المصادر [S1] عند كل معلومة.\n\n")
            append("=== المصادر ===\n").append(numberedContext)
            append("\n\n=== السؤال ===\n").append(query)
            append("\n\n=== الإجابة بالعربية ===\n")
        }
    }
}
