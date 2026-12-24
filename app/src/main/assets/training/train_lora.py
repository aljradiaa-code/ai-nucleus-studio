#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
تدريب LoRA / QLoRA على نموذج لغوي صغير باستخدام أمثلة بصيغة chat (messages).
مصمم ليعمل على Google Colab (GPU T4) أو حاسوب مزوّد بـ GPU، ويعمل على CPU ببطء.

الاستخدام السريع:
    pip install -r requirements.txt
    python train_lora.py --model {{BASE_MODEL}} --dataset-dir ./dataset --method qlora --merge

فحص البيانات فقط بدون مكتبات ثقيلة:
    python train_lora.py --dataset-dir ./dataset --validate-only
"""
import argparse
import inspect
import json
import os
import random
import sys


REQUIRED_ROLES = ("system", "user", "assistant")


def load_jsonl(path):
    rows = []
    with open(path, "r", encoding="utf-8") as f:
        for i, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except Exception as e:
                raise ValueError(f"{path}:{i}: JSON غير صالح: {e}")
            rows.append(obj)
    return rows


def normalize_messages(obj):
    """يقبل صيغة messages أو instruction/output ويحوّلها إلى messages."""
    if isinstance(obj, dict) and isinstance(obj.get("messages"), list):
        msgs = obj["messages"]
    elif isinstance(obj, dict) and obj.get("prompt") and obj.get("response"):
        system = obj.get("system") or "أنت مساعد خبير ودقيق. أجب بالعربية."
        msgs = [
            {"role": "system", "content": system},
            {"role": "user", "content": str(obj["prompt"])},
            {"role": "assistant", "content": str(obj["response"])},
        ]
    else:
        raise ValueError("مثال بلا messages ولا prompt/response")
    if not isinstance(msgs, list) or len(msgs) < 2:
        raise ValueError("messages يجب أن تحتوي على رسالتين على الأقل")
    clean = []
    for m in msgs:
        if not isinstance(m, dict):
            raise ValueError("رسالة غير صالحة")
        role = str(m.get("role", "")).strip()
        content = str(m.get("content", "")).strip()
        if role not in ("system", "user", "assistant") or not content:
            raise ValueError(f"رسالة فارغة أو role غير صالح: {role!r}")
        clean.append({"role": role, "content": content})
    if not any(m["role"] == "assistant" for m in clean):
        raise ValueError("لا توجد رسالة assistant")
    if not any(m["role"] == "user" for m in clean):
        raise ValueError("لا توجد رسالة user")
    return clean


def validate_dataset(dataset_dir):
    train_path = os.path.join(dataset_dir, "train.jsonl")
    val_path = os.path.join(dataset_dir, "val.jsonl")
    if not os.path.isfile(train_path):
        raise SystemExit(f"ملف مفقود: {train_path}")
    train = load_jsonl(train_path)
    val = load_jsonl(val_path) if os.path.isfile(val_path) else []
    if not train:
        raise SystemExit("train.jsonl فارغ")
    for name, rows in (("train", train), ("val", val)):
        for idx, row in enumerate(rows):
            try:
                normalize_messages(row)
            except Exception as e:
                raise SystemExit(f"{name}[{idx}]: {e}")
    # تداخل نصي بين train و val (تسريب بيانات)
    train_prompts = set()
    for row in train:
        msgs = normalize_messages(row)
        u = next((m["content"].strip() for m in reversed(msgs) if m["role"] == "user"), "")
        train_prompts.add(u)
    overlap = 0
    for row in val:
        msgs = normalize_messages(row)
        u = next((m["content"].strip() for m in reversed(msgs) if m["role"] == "user"), "")
        if u in train_prompts:
            overlap += 1
    stats = {
        "train": len(train),
        "val": len(val),
        "train_val_prompt_overlap": overlap,
    }
    print(json.dumps(stats, ensure_ascii=False, indent=2))
    if overlap:
        print("تحذير: توجد أسئلة مكررة بين train و val — يُفضّل تنظيفها.", file=sys.stderr)
    return stats


def build_tokenized(tokenizer, rows, max_seq_len):
    """يجهّز أمثلة مع قناع الخسارة على رسائل المستخدم/النظام (يتعلم على Assistant فقط)."""
    samples = []
    skipped = 0
    for row in rows:
        msgs = normalize_messages(row)
        try:
            prompt_text = tokenizer.apply_chat_template(msgs[:-1], tokenize=False, add_generation_prompt=True)
            full_text = tokenizer.apply_chat_template(msgs, tokenize=False, add_generation_prompt=False)
        except Exception:
            # احتياط لنماذج بلا قالب محادثة مدمج
            prompt_text = "\n".join(f"{m['role']}: {m['content']}" for m in msgs[:-1]) + "\nassistant: "
            full_text = prompt_text + msgs[-1]["content"]
        # نفصل تسلسل البرومبت عن تسلسل الجواب ثم نجمعهما لتفادي اندماج BPE عبر الحدود
        if full_text.startswith(prompt_text) and len(full_text) > len(prompt_text):
            answer_text = full_text[len(prompt_text):]
        else:
            answer_text = msgs[-1]["content"]
        prompt_ids = list(tokenizer(prompt_text, add_special_tokens=False)["input_ids"])
        answer_ids = list(tokenizer(answer_text, add_special_tokens=False)["input_ids"])
        if not answer_ids:
            eos = getattr(tokenizer, "eos_token", None) or ""
            answer_ids = list(tokenizer(msgs[-1]["content"] + eos, add_special_tokens=False)["input_ids"])
        if not answer_ids:
            skipped += 1
            continue
        input_ids = (prompt_ids + answer_ids)[:max_seq_len]
        labels = ([-100] * len(prompt_ids) + answer_ids)[:max_seq_len]
        if not input_ids or all(x == -100 for x in labels):
            skipped += 1
            continue
        samples.append({
            "input_ids": input_ids,
            "attention_mask": [1] * len(input_ids),
            "labels": labels,
        })
    return samples, skipped


def main():
    p = argparse.ArgumentParser(description="تدريب LoRA/QLoRA على أمثلة chat")
    p.add_argument("--model", default="{{BASE_MODEL}}", help="معرّف HuggingFace أو مسار محلي للنموذج الأساس")
    p.add_argument("--dataset-dir", default="./dataset", help="مجلد يحتوي train.jsonl و val.jsonl")
    p.add_argument("--output-dir", default="./output", help="مجلد حفظ الـ adapter")
    p.add_argument("--method", choices=["lora", "qlora"], default="{{METHOD}}", help="qlora يتطلب GPU")
    p.add_argument("--epochs", type=float, default=3.0)
    p.add_argument("--lr", type=float, default=2e-4)
    p.add_argument("--batch-size", type=int, default=2)
    p.add_argument("--grad-accum", type=int, default=8)
    p.add_argument("--max-seq-len", type=int, default=1024)
    p.add_argument("--lora-r", type=int, default=16)
    p.add_argument("--lora-alpha", type=int, default=32)
    p.add_argument("--lora-dropout", type=float, default=0.05)
    p.add_argument("--target-modules", default="", help="مفصولة بفاصلة؛ افتراضياً تُكتشف تلقائياً")
    p.add_argument("--seed", type=int, default=42)
    p.add_argument("--gradient-checkpointing", action="store_true")
    p.add_argument("--trust-remote-code", action="store_true")
    p.add_argument("--merge", action="store_true", help="دمج الـ adapter مع النموذج الأساس وحفظ نسخة merged")
    p.add_argument("--validate-only", action="store_true", help="فحص الملفات فقط بدون torch")
    args = p.parse_args()

    if args.validate_only:
        validate_dataset(args.dataset_dir)
        return

    validate_dataset(args.dataset_dir)

    # الاستيراد الثقيل بعد فحص البيانات فقط
    import torch
    from datasets import Dataset
    from peft import LoraConfig, get_peft_model, prepare_model_for_kbit_training, PeftModel
    from transformers import (
        AutoModelForCausalLM,
        AutoTokenizer,
        DataCollatorForSeq2Seq,
        Trainer,
        TrainingArguments,
    )

    random.seed(args.seed)
    torch.manual_seed(args.seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(args.seed)

    train_rows = load_jsonl(os.path.join(args.dataset_dir, "train.jsonl"))
    val_path = os.path.join(args.dataset_dir, "val.jsonl")
    val_rows = load_jsonl(val_path) if os.path.isfile(val_path) else []

    tokenizer = AutoTokenizer.from_pretrained(args.model, trust_remote_code=args.trust_remote_code)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token
    tokenizer.padding_side = "right"

    train_samples, skipped_train = build_tokenized(tokenizer, train_rows, args.max_seq_len)
    val_samples, _ = build_tokenized(tokenizer, val_rows, args.max_seq_len)
    if not train_samples:
        raise SystemExit("لم ينتج أي مثال صالح بعد التقطيع (تحقق من القالب أو max-seq-len).")
    print(f"[data] train={len(train_samples)} (skipped={skipped_train}) val={len(val_samples)}")

    train_ds = Dataset.from_list(train_samples)
    val_ds = Dataset.from_list(val_samples) if val_samples else None

    use_cuda = torch.cuda.is_available()
    use_bf16 = use_cuda and torch.cuda.is_bf16_supported()
    dtype = torch.bfloat16 if use_bf16 else (torch.float16 if use_cuda else torch.float32)
    method = args.method if use_cuda else "lora"
    if args.method == "qlora" and not use_cuda:
        print("[warn] QLoRA يتطلب GPU — سنستخدم LoRA عادي (fp32) على CPU.", file=sys.stderr)

    model_kwargs = {"trust_remote_code": args.trust_remote_code, "torch_dtype": dtype}
    if use_cuda:
        model_kwargs["device_map"] = "auto"
    if method == "qlora":
        from transformers import BitsAndBytesConfig
        bnb_compute_dtype = torch.bfloat16 if use_bf16 else torch.float16
        model_kwargs["quantization_config"] = BitsAndBytesConfig(
            load_in_4bit=True,
            bnb_4bit_quant_type="nf4",
            bnb_4bit_compute_dtype=bnb_compute_dtype,
            bnb_4bit_use_double_quant=True,
        )
    model = AutoModelForCausalLM.from_pretrained(args.model, **model_kwargs)
    if not use_cuda:
        model.to("cpu")

    if method == "qlora":
        model = prepare_model_for_kbit_training(model, use_gradient_checkpointing=args.gradient_checkpointing)

    # اكتشاف وحدات الاهتمام تلقائياً حسب المعمارية (Qwen/Llama/Phi/TinyLlama/GPT2...)
    candidates = {"q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj",
                  "c_attn", "c_proj", "w1", "w2", "w3", "query_key_value", "dense_h_to_4h", "dense_4h_to_h"}
    if args.target_modules.strip():
        targets = [t.strip() for t in args.target_modules.split(",") if t.strip()]
    else:
        found = set()
        for name, module in model.named_modules():
            tail = name.split(".")[-1]
            if tail in candidates and hasattr(module, "weight"):
                found.add(tail)
        # نُبقي القوائم الصغيرة المتماسكة فقط (لتفادي تدرّب معاملات كثيرة بلا داعٍ)
        targets = sorted(found) if found else ["q_proj", "v_proj"]
    print(f"[lora] target_modules={targets}")

    lora_cfg = LoraConfig(
        r=args.lora_r, lora_alpha=args.lora_alpha, lora_dropout=args.lora_dropout,
        bias="none", task_type="CAUSAL_LM", target_modules=targets,
    )
    model = get_peft_model(model, lora_cfg)
    model.print_trainable_parameters()
    model.config.use_cache = False

    collator = DataCollatorForSeq2Seq(tokenizer=tokenizer, model=model, padding=True, label_pad_token_id=-100)

    ta_params = inspect.signature(TrainingArguments.__init__).parameters
    eval_key = "eval_strategy" if "eval_strategy" in ta_params else "evaluation_strategy"
    ta_kwargs = dict(
        output_dir=args.output_dir,
        num_train_epochs=args.epochs,
        per_device_train_batch_size=args.batch_size,
        per_device_eval_batch_size=max(1, args.batch_size),
        gradient_accumulation_steps=args.grad_accum,
        learning_rate=args.lr,
        warmup_ratio=0.03,
        lr_scheduler_type="cosine",
        logging_steps=5,
        save_strategy="epoch",
        save_total_limit=2,
        report_to="none",
        seed=args.seed,
        fp16=use_cuda and not use_bf16,
        bf16=use_bf16,
        gradient_checkpointing=bool(args.gradient_checkpointing and use_cuda),
        optim="paged_adamw_8bit" if method == "qlora" else "adamw_torch",
    )
    if val_ds is not None:
        ta_kwargs[eval_key] = "epoch"
        if "load_best_model_at_end" in ta_params:
            ta_kwargs["load_best_model_at_end"] = True
            ta_kwargs["metric_for_best_model"] = "eval_loss"
            ta_kwargs["greater_is_better"] = False
    ta_kwargs = {k: v for k, v in ta_kwargs.items() if k in ta_params}
    training_args = TrainingArguments(**ta_kwargs)

    def compute_metrics(eval_pred):
        import math
        logits, labels = eval_pred
        # Trainer يعيد loss في metrics؛ نضيف perplexity تقريبياً من eval_loss إن توفر
        return {}

    trainer = Trainer(
        model=model,
        args=training_args,
        train_dataset=train_ds,
        eval_dataset=val_ds,
        data_collator=collator,
        compute_metrics=compute_metrics if val_ds is not None else None,
    )
    train_out = trainer.train()
    metrics = train_out.metrics
    eval_metrics = trainer.evaluate() if val_ds is not None else {}
    metrics.update({f"eval_{k}" if not k.startswith("eval_") else k: v for k, v in eval_metrics.items()})

    os.makedirs(args.output_dir, exist_ok=True)
    model.save_pretrained(args.output_dir)
    tokenizer.save_pretrained(args.output_dir)
    with open(os.path.join(args.output_dir, "training_summary.json"), "w", encoding="utf-8") as f:
        json.dump({
            "base_model": args.model,
            "method": method,
            "dataset_dir": os.path.abspath(args.dataset_dir),
            "train_examples": len(train_samples),
            "val_examples": len(val_samples),
            "epochs": args.epochs,
            "lr": args.lr,
            "lora_r": args.lora_r,
            "target_modules": targets,
            "metrics": {k: (float(v) if isinstance(v, (int, float)) else str(v)) for k, v in metrics.items()},
        }, f, ensure_ascii=False, indent=2)

    print("\n=== اكتمل التدريب ===")
    print("Adapter محفوظ في:", os.path.abspath(args.output_dir))
    for k in ("train_loss", "eval_loss", "eval_accuracy"):
        if k in metrics:
            print(f"  {k}: {metrics[k]}")
    if "eval_loss" in metrics and metrics["eval_loss"] == metrics["eval_loss"]:
        import math
        print(f"  eval_perplexity: {math.exp(min(20.0, float(metrics['eval_loss']))):.2f}")

    if args.merge:
        merged_dir = os.path.join(args.output_dir, "merged")
        print(f"[merge] دمج الـ adapter مع النموذج الأساس → {merged_dir}")
        # نُعيد تحميل النموذج الأساس بدقة fp16/bf16 وندمج الـ adapter
        base = AutoModelForCausalLM.from_pretrained(
            args.model, torch_dtype=torch.float16 if use_cuda else torch.float32,
            trust_remote_code=args.trust_remote_code, device_map="auto" if use_cuda else None,
        )
        if not use_cuda:
            base.to("cpu")
        merged = PeftModel.from_pretrained(base, args.output_dir).merge_and_unload()
        merged.save_pretrained(merged_dir, safe_serialization=True)
        tokenizer.save_pretrained(merged_dir)
        print("[merge] تم. الآن:")
        print(f"  bash merge_to_gguf.sh    # مع MERGED_DIR={merged_dir}")

    print("\nالخطوة التالية: تحويل النموذج المدمج إلى GGUF عبر merge_to_gguf.sh ثم استيراد ملف GGUF من تبويب «التصدير والاستيراد» في التطبيق.")


if __name__ == "__main__":
    main()
