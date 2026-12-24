package com.ainucleus.studio.engine

import android.content.Context
import com.ainucleus.studio.core.inference.InferenceGateway
import java.util.concurrent.atomic.AtomicReference

/**
 * مصنع المحرك المحلي.
 * كائن المحرك يُنشأ مرة واحدة ويبقى ثابتًا مدى حياة التطبيق؛ إلغاء التحميل
 * يفرّغ الأوزان من الذاكرة فقط ولا يستبدل المرجع. البوابة [gateway] هي نفسها
 * أيضًا، لذلك تبقى كل الخدمات (RAG، التقييم، التداول، التقطير) مرتبطة
 * بالمحرك الصحيح بعد أي unload ثم load.
 */
class LlmEngineFactory(private val context: Context) {
    private val ref = AtomicReference<LlmEngine?>(null)

    fun get(): LlmEngine {
        ref.get()?.let { return it }
        synchronized(this) {
            ref.get()?.let { return it }
            // مكان سجل أعطال المحرك الأصلي (يُعرض ويُشارك من شاشة الإعدادات)
            try { com.ainucleus.studio.engine.native_.NativeLlama.setCrashLogPath(context.filesDir.absolutePath) } catch (_: Throwable) {}
            val engine = LlmEngineImpl()
            ref.set(engine)
            return engine
        }
    }

    /** البوابة الوحيدة للاستدلال؛ تُنشأ مرة واحدة فوق المحرك الثابت. */
    val gateway: InferenceGateway by lazy { InferenceGateway(get()) }

    /**
     * إلغاء تحميل متزامن للتوافق فقط — المسار المعتمد هو `gateway.unload()`.
     * لا يُسقط المرجع ولا يُنشئ محركًا جديدًا.
     */
    fun unloadIfLoaded() {
        ref.get()?.let { if (it.isLoaded) it.unload() }
    }

    fun isLoaded(): Boolean = ref.get()?.isLoaded ?: false
}
