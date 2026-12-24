package com.ainucleus.studio.engine

import android.content.Context
import java.util.concurrent.atomic.AtomicReference

class LlmEngineFactory(private val context: Context) {
    private val ref = AtomicReference<LlmEngine?>(null)

    fun get(): LlmEngine {
        ref.get()?.let { return it }
        // مكان سجل أعطال المحرك الأصلي (يُعرض ويُشارك من شاشة الإعدادات)
        try { com.ainucleus.studio.engine.native_.NativeLlama.setCrashLogPath(context.filesDir.absolutePath) } catch (_: Throwable) {}
        val engine = LlmEngineImpl()
        ref.set(engine)
        return engine
    }

    fun unloadIfLoaded() {
        ref.get()?.let { it.unload(); ref.set(null) }
    }

    fun isLoaded(): Boolean = ref.get()?.isLoaded ?: false
}
