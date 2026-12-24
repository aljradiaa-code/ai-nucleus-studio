package com.ainucleus.studio.data.settings

import com.ainucleus.studio.data.db.entity.ModelEntity

data class SpecializationProfile(val modelId: Long, val modelName: String, val domain: String, val subSpecializations: List<String>, val language: String = "Arabic", val answerRules: AnswerRules = AnswerRules(), val allowedSources: List<String> = emptyList(), val uncertaintyPolicy: String = "declare", val detailLevel: String = "medium") {
    companion object { fun default(model: ModelEntity) = SpecializationProfile(modelId = model.id, modelName = model.name, domain = "عام", subSpecializations = emptyList(), language = "Arabic", answerRules = AnswerRules(), allowedSources = listOf("knowledge_center"), uncertaintyPolicy = "declare", detailLevel = "medium") }
}
data class AnswerRules(val useSources: Boolean = true, val avoidGuessing: Boolean = true, val verifyAnswers: Boolean = true, val specializedResponses: Boolean = true, val citationFormat: String = "source_and_page")
data class KnowledgeTree(val rootDomain: String, val branches: List<KnowledgeBranch>, val generatedBy: String, val createdAt: Long = System.currentTimeMillis())
data class KnowledgeBranch(val title: String, val description: String, val subTopics: List<String>, val priority: Int = 1)
