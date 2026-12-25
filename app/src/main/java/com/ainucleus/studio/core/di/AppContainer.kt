package com.ainucleus.studio.core.di

import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.jobs.JobManager
import com.ainucleus.studio.data.diagnostics.DiagnosticsService
import com.ainucleus.studio.data.eval.EvaluationService
import com.ainucleus.studio.data.evolution.EvolutionRepository
import com.ainucleus.studio.data.integrity.ModelIntegrityService
import com.ainucleus.studio.data.knowledge.KnowledgeRepository
import com.ainucleus.studio.data.model.ModelRepository
import com.ainucleus.studio.data.pipeline.LearningPipelineService
import com.ainucleus.studio.data.rag.RagService
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.data.teacher.TeacherService
import com.ainucleus.studio.data.trading.TradingRepository
import com.ainucleus.studio.data.training.DistillationService
import com.ainucleus.studio.data.training.TrainingRepository
import com.ainucleus.studio.engine.LlmEngineFactory

/**
 * حاوية التبعيات المشتركة على مستوى التطبيق.
 * تُنشأ مرة واحدة داخل [AIApplication]، وكل الشاشات و[AppViewModel] تستعمل
 * الخدمات نفسها بدل إنشاء نسخ جديدة. البوابة [InferenceGateway] تحتفظ بكائن
 * المحرك الوحيد مدى حياة التطبيق، فلا تفسد الخدمات بعد unload/reload.
 */
class AppContainer(private val app: AIApplication) {
    val database = app.database
    val settings: SettingsRepository = app.settings
    val llmFactory: LlmEngineFactory = app.llmFactory
    val inference: InferenceGateway = llmFactory.gateway
    val jobManager: JobManager = JobManager()

    val modelRepo: ModelRepository = ModelRepository(app)
    val integrityService: ModelIntegrityService = ModelIntegrityService(app)
    val knowledgeRepo: KnowledgeRepository = KnowledgeRepository(app)
    val trainingRepo: TrainingRepository = TrainingRepository(app)
    val evolutionRepo: EvolutionRepository = EvolutionRepository(app)
    val teacher: TeacherService = TeacherService(app, settings)
    val ragService: RagService = RagService(app, inference, settings)
    val evalService: EvaluationService = EvaluationService(app, inference, settings)
    val distillationService: DistillationService = DistillationService(app, teacher, ragService, inference, settings)
    val pipelineService: LearningPipelineService = LearningPipelineService(app, trainingRepo, distillationService, ragService, evalService, inference, settings, teacher, integrityService)
    val diagnosticsService: DiagnosticsService = DiagnosticsService(app, modelRepo, integrityService, inference, jobManager, settings, pipelineService)
    val tradingRepo: TradingRepository = TradingRepository(app, inference)
}
