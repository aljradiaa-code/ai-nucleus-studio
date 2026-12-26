package com.ainucleus.studio.data.training

import com.ainucleus.studio.data.settings.SpecializationProfile
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/**
 * منطق خالص (بدون Android) لمختبر التدريب:
 *  - تطبيع النص العربي/الإنجليزي ومقاييس التشابه
 *  - استخراج أمثلة JSON من ردود المعلم (حتى لو كانت مغلّفة بنص أو ```)
 *  - بوابة الجودة: طول، سؤال، ارتكاز على المصدر (grounding)، اللغة، تكرار
 *  - تقسيم train/val حتمي
 *  - قوالب برومبتات التقطير
 */
object ArabicText {
    private val DIACRITICS = Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val ALEF = Regex("[أإآٱ]")
    private val MULTI_SPACE = Regex("\\s+")
    /** يفصل حدّ الكتابة العربية/اللاتينية داخل الرمز نفسه: "وCHoCH" → "و choch" ليصبح choch رمزاً مستقلاً. */
    private val SCRIPT_BOUNDARY = Regex("(?<=[\\u0600-\\u06FF])(?=[A-Za-z])|(?<=[A-Za-z])(?=[\\u0600-\\u06FF])")

    // كلمات وقف عربية وإنجليزية (بصيغتها المطبَّعة وبصيغتها الأصلية)
    private val STOPWORDS: Set<String> = setOf(
        "في", "من", "على", "الي", "الى", "إلى", "عن", "أن", "ان", "إن", "او", "أو", "ثم", "هو", "هي",
        "هذا", "هذه", "ذلك", "تلك", "التي", "الذي", "الذين", "كما", "مع", "بعد", "قبل", "بين", "حيث",
        "عند", "كل", "بعض", "لا", "ما", "لم", "لن", "قد", "كان", "كانت", "يكون", "تكون", "اي", "أي",
        "هل", "علي", "الا", "إلا", "لكن", "حتي", "حتى", "اذا", "إذا", "فان", "فإن", "نحو", "دون", "وهو",
        "وهي", "ومن", "وفي", "علي", "الي", "the", "and", "for", "that", "with", "this", "from", "are",
        "was", "were", "will", "have", "has", "not", "but", "you", "your", "can", "into", "than",
        "then", "when", "what", "which", "who", "how", "why", "its", "it's", "their", "there", "they",
        "them", "been", "being", "about", "such", "also", "more", "most", "very", "should", "would", "could"
    )

    fun normalize(input: String): String {
        var s = input.lowercase()
        s = DIACRITICS.replace(s, "")
        s = ALEF.replace(s, "ا")
        s = s.replace('ى', 'ي').replace('ة', 'ه').replace('ؤ', 'و').replace('ئ', 'ي').replace("ء", "")
        s = SCRIPT_BOUNDARY.replace(s, " ")
        s = NON_WORD.replace(s, " ").trim()
        return MULTI_SPACE.replace(s, " ")
    }

    fun tokens(input: String): List<String> =
        normalize(input).split(' ').filter { it.length > 1 && it !in STOPWORDS }

    fun tokenSet(input: String): Set<String> = tokens(input).toSet()

    fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var inter = 0
        for (x in a) if (x in b) inter++
        return inter.toFloat() / (a.size + b.size - inter).toFloat()
    }

    /** F1 على مستوى الكلمات (multiset) — مقياس مرجعي رخيص لصحة الإجابة */
    fun tokenF1(reference: String, candidate: String): Float {
        val ref = tokens(reference)
        val cand = tokens(candidate)
        if (ref.isEmpty() || cand.isEmpty()) return 0f
        val counts = HashMap<String, Int>()
        for (t in ref) counts[t] = (counts[t] ?: 0) + 1
        var overlap = 0
        for (t in cand) {
            val c = counts[t] ?: 0
            if (c > 0) { overlap++; counts[t] = c - 1 }
        }
        if (overlap == 0) return 0f
        val p = overlap.toFloat() / cand.size
        val r = overlap.toFloat() / ref.size
        return 2f * p * r / (p + r)
    }

    /** نسبة كلمات الإجابة التي ظهرت في المرجع (مدعومة بالمصدر) */
    fun coverage(reference: String, candidate: String): Float {
        val ref = tokenSet(reference)
        val cand = tokens(candidate)
        if (ref.isEmpty() || cand.isEmpty()) return 0f
        return cand.count { it in ref }.toFloat() / cand.size
    }

    fun containsNormalized(haystack: String, needle: String): Boolean =
        needle.isNotBlank() && normalize(haystack).contains(normalize(needle))
}

data class RawExample(
    val prompt: String,
    val response: String,
    val category: String? = null,
    val sourceRef: String? = null
)

/** استخراج أمثلة JSON من ردّ معلم قد يكون غير مثالي التنسيق */
object DistillParser {
    private val FENCE = Regex("```(?:json)?", RegexOption.IGNORE_CASE)
    private val PROMPT_KEYS = listOf("prompt", "question", "instruction", "input", "سؤال", "السؤال", "ask")
    private val RESPONSE_KEYS = listOf("response", "answer", "output", "reply", "إجابة", "الإجابة", "الجواب")
    private val CATEGORY_KEYS = listOf("category", "topic", "type", "التصنيف", "النوع")
    private val SOURCE_KEYS = listOf("sourceRef", "source", "ref", "المصدر")

    fun parse(raw: String): List<RawExample> {
        if (raw.isBlank()) return emptyList()
        val cleaned = FENCE.replace(raw, "").replace("```", "").trim()
        val objects = mutableListOf<JSONObject>()

        // 1) محاولة تفسير الرد كاملاً كـ JSON
        val first = cleaned.firstOrNull { !it.isWhitespace() }
        if (first == '{' || first == '[') {
            try {
                if (first == '[') collectArray(JSONArray(cleaned), objects)
                else collectObject(JSONObject(cleaned), objects)
            } catch (_: Exception) { /* نكمل بالماسح الضوئي */ }
            if (objects.isNotEmpty()) return objects.mapNotNull(::toRaw)
        }

        // 2) ماسح أقواس متوازنة يستخرج كل كائن JSON داخل نص حر
        var i = 0
        while (i < cleaned.length) {
            val start = cleaned.indexOf('{', i)
            if (start < 0) break
            var depth = 0
            var inStr = false
            var esc = false
            var end = -1
            var j = start
            while (j < cleaned.length) {
                val ch = cleaned[j]
                if (inStr) {
                    if (esc) esc = false
                    else if (ch == '\\') esc = true
                    else if (ch == '"') inStr = false
                } else {
                    when (ch) {
                        '"' -> inStr = true
                        '{' -> depth++
                        '}' -> { depth--; if (depth == 0) { end = j; break } }
                    }
                }
                j++
            }
            if (end < 0) break
            try {
                val obj = JSONObject(cleaned.substring(start, end + 1))
                val before = objects.size
                collectObject(obj, objects)
                if (objects.size == before) objects.add(obj)
            } catch (_: Exception) { /* كائن تالف — نتجاوزه */ }
            i = end + 1
        }
        return objects.mapNotNull(::toRaw)
    }

    private fun collectArray(arr: JSONArray, out: MutableList<JSONObject>) {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            collectObject(o, out)
        }
    }

    private fun collectObject(obj: JSONObject, out: MutableList<JSONObject>) {
        var wrapped = false
        for (key in listOf("examples", "data", "items", "pairs", "results")) {
            val arr = obj.optJSONArray(key) ?: continue
            collectArray(arr, out)
            wrapped = true
        }
        if (!wrapped) out.add(obj)
    }

    private fun toRaw(obj: JSONObject): RawExample? {
        val prompt = firstString(obj, PROMPT_KEYS).trim().trim('"').trim()
        val response = firstString(obj, RESPONSE_KEYS).trim().trim('"').trim()
        if (prompt.isBlank() || response.isBlank()) return null
        return RawExample(
            prompt = prompt,
            response = response,
            category = firstString(obj, CATEGORY_KEYS).takeIf { it.isNotBlank() },
            sourceRef = firstString(obj, SOURCE_KEYS).takeIf { it.isNotBlank() }
        )
    }

    private fun firstString(obj: JSONObject, keys: List<String>): String {
        for (k in keys) {
            val v = obj.opt(k) ?: continue
            if (v is String) return v
        }
        return ""
    }
}

/** بوابة الجودة والتقسيم */
object QualityGate {
    const val FLAG_EMPTY_PROMPT = "empty_prompt"
    const val FLAG_TOO_SHORT = "too_short"
    const val FLAG_TOO_LONG = "too_long"
    const val FLAG_DUPLICATE = "duplicate"
    const val FLAG_LOW_GROUNDING = "low_grounding"
    const val FLAG_LANGUAGE = "language_mismatch"

    data class Quality(
        val score: Float,
        val flags: List<String>,
        val grounded: Boolean,
        val accepted: Boolean,
        val split: String
    )

    fun flagLabel(flag: String): String = when (flag) {
        FLAG_EMPTY_PROMPT -> "سؤال فارغ"
        FLAG_TOO_SHORT -> "قصير جداً"
        FLAG_TOO_LONG -> "طويل جداً"
        FLAG_DUPLICATE -> "مكرر"
        FLAG_LOW_GROUNDING -> "غير مرتكز على المصدر"
        FLAG_LANGUAGE -> "لغة غير مطابقة"
        else -> flag
    }

    fun looksLikeQuestion(prompt: String): Boolean {
        if (prompt.contains('?') || prompt.contains('؟')) return true
        val norm = ArabicText.normalize(prompt)
        val first = norm.split(' ').firstOrNull() ?: return false
        return first in setOf(
            "ما", "ماذا", "كيف", "لماذا", "متي", "اين", "هل", "كم", "اي", "من",
            "اشرح", "وضح", "عرف", "عدد", "اذكر", "قارن", "ميز",
            "what", "how", "why", "when", "where", "which", "who", "explain", "define", "describe"
        )
    }

    /** درجة الارتكاز: 0..1 (نسبة كلمات الإجابة الموجودة في المصدر مع تعزيز للكلمات المشتركة) */
    fun grounding(sourceText: String?, response: String): Float {
        if (sourceText.isNullOrBlank()) return 0.65f
        val src = ArabicText.tokenSet(sourceText)
        val resp = ArabicText.tokens(response)
        if (src.isEmpty() || resp.isEmpty()) return 0f
        val overlap = resp.count { it in src }.toFloat() / resp.size
        val shared = resp.toSet().count { it in src }
        return if (shared >= 2) min(1f, 0.35f + overlap * 2.5f) else min(1f, overlap * 1.5f)
    }

    fun evaluate(
        prompt: String,
        response: String,
        sourceText: String?,
        existingPrompts: Collection<String>,
        threshold: Float = 0.6f,
        language: String = "Arabic",
        category: String = "تداول"
    ): Quality {
        val flags = mutableListOf<String>()
        val p = prompt.trim()
        val r = response.trim()

        if (p.length < 6) flags += FLAG_EMPTY_PROMPT
        if (r.length < 25) flags += FLAG_TOO_SHORT
        if (p.length > 1200 || r.length > 6000) flags += FLAG_TOO_LONG

        val nPrompt = ArabicText.normalize(p)
        val pTokens = ArabicText.tokens(p).toSet()
        var duplicate = false
        if (nPrompt.isNotBlank()) {
            for (ex in existingPrompts) {
                val en = ArabicText.normalize(ex)
                if (en == nPrompt) { duplicate = true; break }
                if (pTokens.size >= 3) {
                    val exTokens = ArabicText.tokens(en).toSet()
                    if (exTokens.size >= 3 && ArabicText.jaccard(exTokens, pTokens) >= 0.85f) { duplicate = true; break }
                }
            }
        }
        if (duplicate) flags += FLAG_DUPLICATE

        val g = grounding(sourceText, r)
        val grounded = sourceText.isNullOrBlank() || g >= 0.35f
        if (!grounded) flags += FLAG_LOW_GROUNDING

        val letters = r.count { it.isLetter() }
        val arabic = r.count { it in '\u0600'..'\u06FF' }
        val arRatio = if (letters == 0) 0f else arabic.toFloat() / letters
        val wantArabic = language.contains("arab", ignoreCase = true) || language.contains("عرب")
        val langScore: Float
        if (wantArabic) {
            langScore = (arRatio / 0.30f).coerceIn(0f, 1f)
            if (arRatio < 0.12f) flags += FLAG_LANGUAGE
        } else langScore = 1f

        val lengthScore = min(1f, r.length / 140f) * 0.15f + (if (p.length in 8..600) 0.10f else 0.03f)
        val questionScore = if (looksLikeQuestion(p)) 0.10f else 0.03f
        val groundingScore = g * 0.35f
        val languageScore = langScore * 0.15f
        val uniqueScore = if (duplicate) 0f else 0.15f
        var score = (lengthScore + questionScore + groundingScore + languageScore + uniqueScore).coerceIn(0f, 1f)
        if (duplicate || FLAG_EMPTY_PROMPT in flags || FLAG_TOO_SHORT in flags) score = 0f

        val hardBad = flags.any { it == FLAG_EMPTY_PROMPT || it == FLAG_TOO_SHORT || it == FLAG_TOO_LONG || it == FLAG_DUPLICATE || it == FLAG_LOW_GROUNDING }
        val accepted = !hardBad && score >= threshold
        return Quality(score, flags, grounded, accepted, splitFor("$category|$p"))
    }

    fun stableHash(s: String): Int {
        var h = 0x811C9DC5.toInt()
        for (c in s) {
            h = h xor c.code
            h *= 16777619
        }
        return h and 0x7fffffff
    }

    /** تقسيم حتمي: 10% تحقق افتراضياً — لا يعتمد على ترتيب البيانات */
    fun splitFor(key: String, valRatio: Float = 0.1f): String {
        val cut = (valRatio.coerceIn(0.02f, 0.5f) * 1000).toInt()
        return if (stableHash(key) % 1000 < cut) "val" else "train"
    }
}

/** برومبتات التقطير */
object DistillPrompts {
    fun systemPrompt(profile: SpecializationProfile): String {
        val subs = if (profile.subSpecializations.isNotEmpty()) " (${profile.subSpecializations.joinToString("، ")})" else ""
        return "أنت معلّم خبير وناقد دقيق في مجال ${profile.domain}$subs. " +
            "مهمتك إنتاج أمثلة تعليمية دقيقة ومباشرة باللغة ${profile.language}. " +
            "لا تختلق معلومات، والتزم بالمصدر إن وُجد. أعد JSON صالحاً فقط بدون أي شرح إضافي."
    }

    fun groundedExamples(
        chunkText: String,
        docTitle: String,
        count: Int,
        profile: SpecializationProfile,
        category: String
    ): String = """
أنت تصنع بيانات تدريب (SFT) عالية الجودة نموذجٍ محلي.
اقرأ النص المرفق ثم استخرج منه $count سؤالاً وجواباً تعليميين.

القواعد:
1. كل سؤال مستقل بذاته وواضح ومباشر (لا تقل «حسب النص»).
2. كل جواب مستند حصرياً إلى النص المرفق، ولا يضيف حقائق غير موجودة فيه.
3. نوّع الأسئلة: تعريف، كيف، لماذا، مقارنة، شرط، تطبيق عملي.
4. الجواب باللغة ${profile.language}، بين 2 و6 جمل، عملي ودقيق.
5. لا تستخدم Markdown ولا قوائم طويلة. لا تكرر نفس السؤال بصيغ مختلفة.
6. إن كان النص لا يحوي معلومات كافية لـ $count أسئلة، أعد ما يكفي فقط.
7. التصنيف (category) المقترح: "$category" — ويمكنك تخصيصه بدقة.

أعد JSON فقط بهذا الشكل:
{"examples":[{"prompt":"السؤال","response":"الجواب","category":"التصنيف"}]}

العنوان: $docTitle
النص:
$chunkText
""".trimIndent()

    fun topicExamples(
        topic: String,
        count: Int,
        profile: SpecializationProfile,
        category: String,
        subTopics: List<String> = emptyList()
    ): String = """
أنت معلّم خبير في ${profile.domain}. ولّد $count مثالاً تعليمياً (سؤال وجواب) حول الموضوع التالي: "$topic".
${if (subTopics.isNotEmpty()) "- غطِّ التخصصات الفرعية التالية عند الملاءمة: ${subTopics.joinToString("، ")}." else ""}

القواعد:
- أسئلة متنوعة ومباشرة وقابلة للتطبيق (تعريف، كيف، متى، أخطاء شائعة، مقارنة).
- أجوبة دقيقة باللغة ${profile.language} بين 2 و5 جمل، دون اختلاق أرقام أو وعود ربح.
- لا تكرر الأفكار.
- التصنيف المقترح: "$category".

أعد JSON فقط:
{"examples":[{"prompt":"...","response":"...","category":"..."}]}
""".trimIndent()

    fun weaknessExamples(
        question: String,
        expected: String,
        actual: String,
        context: String,
        profile: SpecializationProfile,
        category: String
    ): String = """
أنت معلّم تصحيحي. النموذج الطالب أخطأ في السؤال التالي:

السؤال: $question
الإجابة الصحيحة المتوقعة: $expected
إجابة الطالب الخاطئة: ${actual.take(400)}

المعرفة المسترجعة (إن وُجدت):
${context.take(1800)}

ولّد مثالين تعليميين لتصحيح هذا الضعف:
1. مثال يعيد صياغة السؤال نفسه بصورة أوضح مع الجواب الصحيح الكامل.
2. مثال جديد قريب منهجانياً يعالج نفس نقطة الضعف.
اجعل الجواب مستنداً إلى الإجابة المتوقعة/المعرفة المسترجعة، باللغة ${profile.language}، دون اختلاق.
التصنيف: "$category".

أعد JSON فقط:
{"examples":[{"prompt":"...","response":"...","category":"..."}]}
""".trimIndent()
}
