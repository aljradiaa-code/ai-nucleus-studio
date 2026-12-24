#!/usr/bin/env bash
# تحويل نموذج HuggingFace مدموج (merged) إلى GGUF ثم تكميمه Q4_K_M للهاتف.
# الاستخدام:
#   MERGED_DIR=./output/merged OUT_DIR=./gguf bash merge_to_gguf.sh
# أو بعد ضبط المتغيرات داخل الملف.
set -euo pipefail

BASE_MODEL="${BASE_MODEL:-{{BASE_MODEL}}}"
MERGED_DIR="${MERGED_DIR:-./output/merged}"
OUT_DIR="${OUT_DIR:-./gguf}"
QUANT="${QUANT:-Q4_K_M}"
LLAMA_CPP_DIR="${LLAMA_CPP_DIR:-./llama.cpp}"
OUT_NAME="${OUT_NAME:-nucleus-specialized-${QUANT}.gguf}"

if [ ! -d "$MERGED_DIR" ]; then
  echo "خطأ: مجلد النموذج المدموج غير موجود: $MERGED_DIR"
  echo "شغّل أولاً: python train_lora.py --model $BASE_MODEL --dataset-dir ./dataset --method qlora --merge"
  exit 1
fi

if [ ! -d "$LLAMA_CPP_DIR" ]; then
  echo "[1/4] استنساخ llama.cpp…"
  git clone --depth 1 https://github.com/ggml-org/llama.cpp "$LLAMA_CPP_DIR"
fi

echo "[2/4] تثبيت متطلبات التحويل…"
python3 -m pip install -q -r "$LLAMA_CPP_DIR/requirements/requirements-convert_hf_to_gguf.txt" 2>/dev/null \
  || python3 -m pip install -q -r "$LLAMA_CPP_DIR/requirements.txt"

mkdir -p "$OUT_DIR"
F16_PATH="$OUT_DIR/nucleus-specialized-f16.gguf"
echo "[3/4] تحويل إلى GGUF (f16)…"
python3 "$LLAMA_CPP_DIR/convert_hf_to_gguf.py" "$MERGED_DIR" --outfile "$F16_PATH" --outtype f16

# بناء أداة التكميم (يتطلب cmake/compiler — متوفر على Colab)
if command -v cmake >/dev/null 2>&1; then
  echo "[4/4] بناء llama-quantize وتكميم إلى $QUANT…"
  cmake -S "$LLAMA_CPP_DIR" -B "$LLAMA_CPP_DIR/build" -DLLAMA_CURL=OFF -DCMAKE_BUILD_TYPE=Release >/dev/null
  cmake --build "$LLAMA_CPP_DIR/build" --target llama-quantize -j "$(nproc)" >/dev/null
  "$LLAMA_CPP_DIR/build/bin/llama-quantize" "$F16_PATH" "$OUT_DIR/$OUT_NAME" "$QUANT"
  echo "تم: $OUT_DIR/$OUT_NAME"
  ls -lh "$OUT_DIR/$OUT_NAME"
  echo "الخطوة التالية: شارك الملف إلى هاتفك ثم استورده من AI Nucleus Studio → التدريب → التصدير والاستيراد."
else
  echo "cmake غير متوفر — تم إنشاء $F16_PATH فقط."
  echo "كمّمه لاحقاً: llama-quantize $F16_PATH $OUT_DIR/$OUT_NAME $QUANT"
fi
