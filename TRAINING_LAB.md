# مختبر التدريب v3 — المسار الرابع (تقطير معرفة + RAG + LoRA/QLoRA)

هذا المستند يشرح ما أُضيف إلى AI Nucleus Studio (v3.0.0) لتنفيذ «المسار الرابع»:
نظام تدريب جديد يحوّل المعرفة المحلية ونقاط الضعف إلى نموذج متخصص جديد عبر حلقة مغلقة.

## 1) الخريطة الكاملة

```
        ┌─────────────────────── مكتبة المعرفة (PDF/TXT/DOCX/CSV…) ───────────────────────┐
        │                  RAG v3: استرجاع هجين (تمثيلات + معجمي) + MMR                     │
        └──────────────────────────────────────┬──────────────────────────────────────────┘
                                               ▼
   ┌──────────────┐   ┌─────────────────────────────────────────┐   ┌──────────────────┐
   │ تقييم على val │──▶│            DistillationService            │◀──│ موضوع / تخصصات   │
   │  RAG Recall@K │   │ 1) اختيار مصادر (معرفة / نقاط ضعف / موضوع) │   │  فرعية            │
   │  فشل → weaknesses│  │ 2) المعلم (API أو النموذج المحلي) يولّد JSON │   └──────────────────┘
   └──────────────┘   │ 3) QualityGate: طول/سؤال/ارتكاز/لغة/تكرار │
                      │ 4) تقطيع حتمي train 90% / val 10%         │
                      └──────────────────┬──────────────────────┘
                                         ▼
                      Dataset (Room DB) → مراجعة يدوية (اعتماد/رفض)
                                         ▼
              حزمة ZIP جاهزة: dataset/{train,val}.jsonl + card.json
              train_lora.py + merge_to_gguf.sh + requirements + README_AR
                                         ▼
                    Google Colab (T4) أو PC: LoRA/QLoRA → merge
                                         ▼
                        merge_to_gguf.sh → Q4_K_M.gguf
                                         ▼
          استيراد في التطبيق: تحقق GGUF + SHA-256 → ModelVersion (vN+1) → سجل التطور
                                         ▼
                 تقييم الإصدار الجديد على val → إما اعتماد أو إعادة توليد بيانات
```

## 2) الملفات الجديدة/المعدّلة

| الملف | الدور |
|---|---|
| `data/training/Distillation.kt` | منطق خالص: `ArabicText`, `DistillParser`, `QualityGate`, `DistillPrompts` |
| `data/training/DistillationService.kt` | محرّك التقطير: مصادر، معلم API/محلي، بوابة جودة، حفظ Dataset + train/val |
| `data/training/TrainingRepository.kt` | إدارة الأمثلة، تصدير JSONL/ChatML، توليد حزمة التدريب ZIP، استيراد GGUF مع تحقق |
| `data/rag/RagService.kt` | استرجاع هجين + MMR + برومبت مصادر مرقّمة + تقييم Recall@K/MRR |
| `data/eval/EvaluationService.kt` | تقييم على val، تقييم استرجاع، تسجيل نقاط الضعف تلقائياً |
| `data/teacher/TeacherService.kt` | ميزانية 200 طلب/جلسة، إعادة محاولة ذكية، برومبتات تقطير |
| `ui/screens/training/TrainingScreen.kt` | 4 تبويبات: التقطير • المجموعات • المراجعة • التصدير والاستيراد |
| `ui/screens/evaluation/EvaluationScreen.kt` | أزرار تقييم val وتقييم RAG |
| `app/src/main/assets/training/*` | `train_lora.py`, `merge_to_gguf.sh`, `requirements.txt`, `README_AR.md` |
| `app/src/test/.../DistillationLogicTest.kt` | اختبارات التطبيع، الـ JSON غير المثالي، بوابة الجودة، التقسيم |

قاعدة البيانات رُفعت إلى الإصدار 2 (أعمدة جديدة في `training_examples` و`datasets`)، ثم إلى الإصدار 3 في المرحلة 6 (أعمدة `models.lastVerifiedAt` و`model_versions.sizeBytes/lastVerifiedAt` و`evaluations.f1Score` مع ترحيل صريح 2→3 في `AppMigrations`).
`fallbackToDestructiveMigration` موجود مسبقاً، لذا ترقية التطبيق قد تعيد إنشاء الجداول المحلية
(النماذج الملفات تبقى على القرص).

## 3) كيف تستخدمه من التطبيق

1. **المعرفة**: استورد كتبك (PDF/TXT/DOCX) من شاشة «المعرفة» وابنِ الفهرس (يتطلب تحميل النموذج).
2. **المعلم**: من شاشة «المعلّم» أضف رابط API ومفتاحه واسم النموذج (متوافق OpenAI). أو استخدم
   «المعلم المحلي» داخل مختبر التدريب (بدون API لكن أبطأ وأقل جودة).
3. **التقطير** (تبويب التقطير):
   - «من المعرفة (RAG)»: اكتب موضوعاً للاسترجاع (أو اتركه فارغاً لتوزيع المقاطع على كل الكتب).
   - «علاج نقاط الضعف»: بعد تشغيل تقييم يفشل فيه النموذج، تُسجَّل الأسئلة الفاشلة في
     `weaknesses`؛ يولّد التقطير أمثلة مصححة لها ويحوّل حالتها إلى `trained`.
   - «من موضوع»: من موضوع حر أو التخصصات الفرعية.
   - اضبط عدد الأمثلة، الأمثلة لكل مصدر، حد الجودة (0.6 افتراضي)، ثم ابدأ. راقب التقدم.
4. **المجموعات**: راجع الإحصاءات، صدّر JSONL/ChatML، أعد تقسيم train/val، أو احذف مجموعة.
5. **المراجعة**: شاهد كل مثال (السؤال/الجواب/الدرجة/السبب/المصدر)، اعتمد أو ألغِ أو احذف.
6. **التصدير والاستيراد**:
   - اختر المجموعة، النموذج الأساس (HuggingFace ID — يُقترح تلقائياً مثل `Qwen/Qwen2.5-0.5B-Instruct`)،
     الطريقة (QLoRA/LoRA)، ثم «توليد حزمة التدريب (ZIP)» ومشاركتها.
   - افتح Colab (T4 GPU) ونفّذ الخطوات المكتوبة في تبويب Colab أو في `README_AR.md` داخل الحزمة.
   - نزّل `nucleus-specialized-Q4_K_M.gguf` واستورده من التطبيق (منتقي الملفات). يُتحقق من
     التوقيع `GGUF` وبصمة SHA-256، ويُسجّل الإصدار الجديد `vN+1` دون حذف الإصدار السابق.
7. **التقييم**: شاشة «التقييم» → «تقييم النموذج على val» و«تقييم استرجاع RAG». إن لم يجتز
   بوابة الجودة، سجّل نقاط الضعف وعد إلى الخطوة 3.

## 4) تشغيل سكربتات Python محلياً/Colab

```bash
# فحص حزمة بدون مكتبات ثقيلة (يعمل في Termux/الهاتف):
python3 train_lora.py --dataset-dir ./dataset --validate-only

# تدريب فعلي (Colab T4 / GPU):
pip install -r requirements.txt
python train_lora.py --model Qwen/Qwen2.5-0.5B-Instruct --dataset-dir ./dataset --method qlora --epochs 3 --merge
MERGED_DIR=./output/merged OUT_DIR=./gguf bash merge_to_gguf.sh
```

- `train_lora.py` يخفي الخسارة عن رسائل system/user (يتعلم النموذج على إجابة assistant فقط).
- يدعم `--lora-r`, `--lora-alpha`, `--max-seq-len`, `--batch-size`, `--grad-accum`, `--lr`, `--seed`.
- يكتشف `target_modules` تلقائياً حسب المعمارية (Qwen/Llama/Phi/TinyLlama/GPT2…).
- إن لم يتوفر GPU يعمل LoRA على CPU ببطء (fp32) ويحذّر.

## 5) قواعد ثابتة موروثة من خطتك

- ورقي/بحثي فقط — لا تنفيذ صفقات حقيقية.
- النموذج اللغوي يشرح ويولّد أسئلة/أمثلة؛ الأرقام والقرارات من المحرك الحتمي.
- منع تسريب البيانات: `val` لا يُدرَّب، وحذف الأسئلة المتطابقة بين train/val عند التصدير.
- لا اعتماد تلقائي لنموذج جديد: المقارنة عبر التقييم ثم قرار المستخدم.
