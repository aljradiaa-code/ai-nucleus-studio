package com.ainucleus.studio.engine

interface LlmEngine {
    val backendName: String
    fun load(modelPath: String, contextLength: Int, threadCount: Int): Boolean
    fun generate(prompt: String, maxTokens: Int = 256, temperature: Float = 0.7f, onToken: (String) -> Unit = {}): String
    /** توليد بمحادثة منظمة (role/content) — يطبّق قالب المحادثة المدمج في النموذج (ChatML) */
    fun chat(messages: List<Pair<String, String>>, maxTokens: Int = 256, temperature: Float = 0.7f): String
    fun embed(text: String): FloatArray?
    fun countTokens(text: String): Int
    fun unload()
    val isLoaded: Boolean
    val memoryMB: Long
}
