# المعمارية

## الطبقات
- **UI (Compose + Material 3)**: شاشات `ui/screens/*` مع `AppViewModel` كحالة مركزية.
- **المجال/المنطق النقي**: `data/training/Distillation.kt` (تطبيع عربي، بوابة جودة، تقسيم حتمي، قوالب برومبت)، `data/trading/*` (مؤشرات، باكتست، إدارة مخاطر).
- **البيانات**: Room (`AppDatabase` إصدار 2) لتخزين المعرفة، النماذج، الأمثلة، المجموعات، نتائج التقييم، والسجلات.
- **الخدمات**: `TeacherService` (تقطير عبر API مع ميزانية وحد إعادة المحاولة)، `DistillationService` (توليد أمثلة Knowledge/Weakness/Topic)، `RagService` (بحث هجين 0.65 كثيف + 0.35 لغوي مع MMR)، `EvaluationService` (تقييم مجموعة التحقق والاسترجاع).
- **التصدير والاستيراد**: `TrainingRepository` يصدّر ZIP يحتوي `dataset/{train,val}.jsonl` + `card.json` + سكربتات QLoRA/LoRA + `README_AR.md`، ويستورد GGUF مع التحقق من الترويسة وSHA-256.

## المحلي Native
- `app/src/main/cpp/native_llama.cpp` جسر JNI صغير يُبنى عبر CMake/NDK ويرتبط بـ `libllama.so` و`libggml.so` الموجودتين في `jniLibs` لثلاث معماريات.
- لا تُبنى المكتبات الأصلية محلياً على الهاتف؛ يبنيها GitHub Actions عبر `ndk;26.3.11579264` و`cmake;3.22.1`.

## مبادئ ثابتة
- لا شبكة في منطق الاختبارات؛ منطق التقطير والتقسيم نقي وقابل للاختبار.
- كل عمليات النموذج تمر ببوابة جودة ومراجعة بشرية قبل التصدير/الترقية.
- النماذج الكبيرة تُنشر كـ Release Assets وتُسجل في `models/manifest.json` ببصمة SHA-256.
