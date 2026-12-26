package com.ainucleus.studio.engine

interface LlmEngine {
    val backendName: String
    fun load(modelPath: String, contextLength: Int, threadCount: Int): Boolean
    fun generate(prompt: String, maxTokens: Int = 256, temperature: Float = 0.7f, onToken: (String) -> Unit = {}): String
    /** توليد بمحادثة منظمة (role/content) — يطبّق قالب المحادثة المدمج في النموذج (ChatML) */
    fun chat(messages: List<Pair<String, String>>, maxTokens: Int = 256, temperature: Float = 0.7f): String
    /** نسخة بثية من [chat]: تستدعي [onToken] لكل قطعة نصية عند توفر دعم المحرك. */
    fun chatStream(messages: List<Pair<String, String>>, maxTokens: Int = 256, temperature: Float = 0.7f, onToken: (String) -> Unit = {}): String {
        val result = chat(messages, maxTokens, temperature)
        if (result.isNotEmpty()) onToken(result)
        return result
    }
    /** طلب إيقاف التوليد الجاري (تعاوني — يُنفَّذ في أول فرصة داخل المحرك). */
    fun requestStop() {}
    fun embed(text: String): FloatArray?
    fun countTokens(text: String): Int
    fun unload()
    val isLoaded: Boolean
    val memoryMB: Long
}
