#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Quality gate for train/val chat JSONL datasets (stdlib only)."""
import argparse
import hashlib
import json
import re
import sys
from datetime import datetime, timezone
from pathlib import Path

REQUIRED_ROLES = {"system", "user", "assistant"}
ARABIC_RE = re.compile(r"[\u0600-\u06FF]")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def norm_prompt(text: str) -> str:
    text = text.lower()
    text = re.sub(r"[\u064B-\u065F\u0670\u0640]", "", text)
    text = re.sub(r"[أإآٱ]", "ا", text)
    text = text.replace("ى", "ي").replace("ة", "ه")
    text = re.sub(r"[^\w\u0600-\u06FF]+", " ", text)
    return re.sub(r"\s+", " ", text).strip()


def load_split(path: Path) -> list[dict]:
    if not path.is_file():
        raise ValueError(f"missing file: {path}")
    rows = []
    for lineno, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        raw = raw.strip()
        if not raw:
            continue
        try:
            obj = json.loads(raw)
        except Exception as exc:
            raise ValueError(f"{path.name}:{lineno}: invalid JSON: {exc}") from exc
        rows.append(obj)
    return rows


def prompt_of(row: dict) -> str:
    messages = row.get("messages")
    if not isinstance(messages, list) or not messages:
        return ""
    for msg in messages:
        if isinstance(msg, dict) and msg.get("role") == "user":
            return str(msg.get("content", ""))
    return ""


def validate_row(row: dict, where: str) -> None:
    messages = row.get("messages")
    if not isinstance(messages, list) or len(messages) < 2:
        raise ValueError(f"{where}: messages must be a list with at least 2 entries")
    roles = set()
    for idx, msg in enumerate(messages):
        if not isinstance(msg, dict):
            raise ValueError(f"{where}: message #{idx} is not an object")
        role = msg.get("role")
        content = msg.get("content")
        if not isinstance(role, str) or role not in REQUIRED_ROLES:
            raise ValueError(f"{where}: invalid role {role!r}")
        if not isinstance(content, str) or not content.strip():
            raise ValueError(f"{where}: empty content for role {role}")
        roles.add(role)
    if not {"user", "assistant"} <= roles:
        raise ValueError(f"{where}: missing user or assistant role")


def validate_split(rows: list[dict], name: str) -> tuple[list[str], int, int]:
    prompts = []
    seen = set()
    arabic = 0
    for i, row in enumerate(rows, 1):
        validate_row(row, f"{name}[{i}]")
        p = prompt_of(row)
        if not p.strip():
            raise ValueError(f"{name}[{i}]: empty user prompt")
        key = norm_prompt(p)
        if key in seen:
            raise ValueError(f"{name}[{i}]: duplicate prompt: {p[:60]}")
        seen.add(key)
        prompts.append(key)
        if ARABIC_RE.search(p):
            arabic += 1
    return prompts, arabic, len(rows)


def main() -> int:
    ap = argparse.ArgumentParser(description="Validate train/val chat JSONL dataset")
    ap.add_argument("--dataset-dir", default="datasets/current")
    ap.add_argument("--min-train", type=int, default=10)
    ap.add_argument("--min-val", type=int, default=1)
    ap.add_argument("--max-val-ratio", type=float, default=0.35)
    ap.add_argument("--out-card", default="")
    args = ap.parse_args()

    d = Path(args.dataset_dir)
    train_rows = load_split(d / "train.jsonl")
    val_rows = load_split(d / "val.jsonl")
    train_prompts, train_ar, _ = validate_split(train_rows, "train")
    val_prompts, val_ar, _ = validate_split(val_rows, "val")

    if len(train_rows) < args.min_train:
        raise ValueError(f"train split too small: {len(train_rows)} < {args.min_train}")
    if len(val_rows) < args.min_val:
        raise ValueError(f"val split too small: {len(val_rows)} < {args.min_val}")
    leakage = set(train_prompts) & set(val_prompts)
    if leakage:
        raise ValueError(f"train/val leakage detected on {len(leakage)} prompt(s)")
    total = len(train_rows) + len(val_rows)
    ratio = len(val_rows) / total if total else 0.0
    if ratio > args.max_val_ratio:
        raise ValueError(f"val ratio too high: {ratio:.2%} > {args.max_val_ratio:.0%}")

    summary = {
        "datasetDir": str(d),
        "trainCount": len(train_rows),
        "valCount": len(val_rows),
        "valRatio": round(ratio, 6),
        "arabicPromptRatio": {
            "train": round(train_ar / len(train_rows), 4) if train_rows else 0,
            "val": round(val_ar / len(val_rows), 4) if val_rows else 0,
        },
        "trainSha256": sha256_file(d / "train.jsonl"),
        "valSha256": sha256_file(d / "val.jsonl"),
        "validatedAt": datetime.now(timezone.utc).isoformat(),
        "policy": "paper/educational research only - no live trading execution",
    }
    if args.out_card:
        Path(args.out_card).parent.mkdir(parents=True, exist_ok=True)
        Path(args.out_card).write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ValueError as exc:
        print(f"VALIDATION FAILED: {exc}", file=sys.stderr)
        raise SystemExit(1)
