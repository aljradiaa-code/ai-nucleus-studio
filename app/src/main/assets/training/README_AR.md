# حزمة تدريب AI Nucleus Studio — LoRA / QLoRA

هذه الحزمة مولّدة تلقائياً من مختبر التدريب في التطبيق، تحتوي على بياناتك الجاهزة
وسكربت تدريب كامل. لا تحتاج لأي خبرة برمجية عميقة — اتبع الخطوات.

## المحتوى

| الملف | الوصف |
|---|---|
| `dataset/train.jsonl` | أمثلة التدريب (صيغة chat: system/user/assistant) |
| `dataset/val.jsonl` | أمثلة التحقق (لا تُدرَّب) — لتقييم النموذج قبل/بعد |
| `dataset/card.json` | بطاقة البيانات: الأعداد، الجودة، النموذج الأساس، البصمات |
| `train_lora.py` | سكربت التدريب (LoRA/QLoRA) + دمج الـ adapter |
| `merge_to_gguf.sh` | تحويل النموذج المدموج إلى GGUF وتكميمه Q4_K_M للهاتف |
| `requirements.txt` | المكتبات المطلوبة |

- النموذج الأساس المقترح: `{{BASE_MODEL}}`
- الطريقة: `{{METHOD}}`
- التخصص: `{{SPECIALIZATION}}`
- عدد الأمثلة: train={{TRAIN_COUNT}} • val={{VAL_COUNT}}

## الطريقة الأسهل: Google Colab (مجاني، GPU T4)

1. ارفع ملف الحزمة `{{ZIP_NAME}}` إلى Google Drive.
2. افتح [colab.research.google.com](https://colab.research.google.com) → New notebook.
3. من `Runtime → Change runtime type` اختر **T4 GPU**.
4. في خلية واحدة شغّل (استبدل مسار الملف):

```bash
!pip -q install -r requirements.txt
!unzip -o -q "/content/drive/MyDrive/{{ZIP_NAME}}" -d /content/nucleus_train
%cd /content/nucleus_train
!python train_lora.py --model {{BASE_MODEL}} --dataset-dir ./dataset --method {{METHOD}} --epochs {{EPOCHS}} --merge
!MERGED_DIR=./output/merged OUT_DIR=./gguf bash merge_to_gguf.sh
```

5. نزّل `gguf/nucleus-specialized-Q4_K_M.gguf` إلى هاتفك.
6. في التطبيق: **التدريب → التصدير والاستيراد → استيراد نموذج مدرّب (GGUF)** — سيُحفظ
   كإصدار جديد (vN+1) مع بصمة SHA-256 وسجل تطور، دون حذف النموذج السابق.

> ملاحظة: بالنسبة لنموذج 0.5B (Qwen2.5-0.5B-Instruct) التدريب على T4 المجاني سريع
> (دقائق قليلة لعشرات الأمثلة). النماذج 1.5B+ قد تحتاج وقتاً أطول أو تقليل batch-size.

## تشغيل محلي (GPU NVIDIA)

```bash
pip install -r requirements.txt
python train_lora.py --model {{BASE_MODEL}} --dataset-dir ./dataset --method qlora --epochs {{EPOCHS}} --merge
MERGED_DIR=./output/merged OUT_DIR=./gguf bash merge_to_gguf.sh
```

للتحقق من البيانات فقط (بدون تثبيت مكتبات ثقيلة):

```bash
python train_lora.py --dataset-dir ./dataset --validate-only
```

## نصائح لتحسين النتيجة

- **لا تخلط** أمثلة التحقق في التدريب؛ `train.jsonl` و`val.jsonl` منفصلان تلقائياً.
- انظر إلى `eval_loss` و`eval_perplexity` في نهاية التدريب؛ إذا ارتفع `eval_loss`
  بينما ينخفض `train_loss` فهذا إفراط في الحفظ (overfitting): قلّل epochs أو زد البيانات.
- ابدأ بـ `epochs=3` و`lr=2e-4` و`lora_r=16`؛ للنماذج الصغيرة جداً يمكن تجربة `r=8`.
- بعد الاستيراد، أعد **تقييم** النموذج الجديد من شاشة التقييم وقارن مع الإصدار السابق
  قبل اعتماده. إن لم يتحسن، تخلص من الإصدار وأعد التوليد ببيانات أفضل (المسار الورقي
  فقط، لا تنفيذ صفقات حقيقية).
- إن استعملت نموذجاً يطلب `trust_remote_code` أضف `--trust-remote-code`.

## الصيغة

- `dataset/train.jsonl` و`val.jsonl` بالصيغة:
  `{"messages":[{"role":"system",...},{"role":"user",...},{"role":"assistant",...}], ...}`
- كل سطر مثال واحد، UTF-8.
- الأسئلة المكررة بين train و val تُحذف تلقائياً عند التصدير.
