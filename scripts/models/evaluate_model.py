#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Deterministic evaluation gate for a model candidate (stdlib only).

Two modes (can be combined):
1. Gate mode (always): validates the validation split quality and, when
   --manifest is given, validates the model manifest schema and GGUF hash.
2. Scoring mode (--predictions): compares JSONL predictions
   {"prompt": "...", "prediction": "..."} against val assistant answers using
   normalized exact-match and token-level F1. Missing predictions count as 0.
"""
import argparse
import hashlib
import json
import re
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/training"))
from validate_dataset import load_split, norm_prompt, validate_split  # noqa: E402

TOKEN_RE = re.compile(r"[^\W_]+", re.UNICODE)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def assistant_of(row: dict) -> str:
    messages = row.get("messages") or []
    for msg in reversed(messages):
        if isinstance(msg, dict) and msg.get("role") == "assistant":
            return str(msg.get("content", ""))
    return ""


def user_of(row: dict) -> str:
    for msg in row.get("messages") or []:
        if isinstance(msg, dict) and msg.get("role") == "user":
            return str(msg.get("content", ""))
    return ""


def tokens(text: str) -> list[str]:
    return TOKEN_RE.findall(norm_prompt(text))


def token_f1(pred: str, ref: str) -> float:
    p_tokens, r_tokens = tokens(pred), tokens(ref)
    if not p_tokens or not r_tokens:
        return 0.0
    counts: dict[str, int] = {}
    for t in r_tokens:
        counts[t] = counts.get(t, 0) + 1
    overlap = 0
    for t in p_tokens:
        if counts.get(t, 0) > 0:
            counts[t] -= 1
            overlap += 1
    if overlap == 0:
        return 0.0
    precision = overlap / len(p_tokens)
    recall = overlap / len(r_tokens)
    return 2 * precision * recall / (precision + recall)


def load_predictions(path: Path) -> dict[str, str]:
    if not path.is_file():
        raise ValueError(f"predictions file not found: {path}")
    out: dict[str, str] = {}
    for lineno, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        raw = raw.strip()
        if not raw:
            continue
        try:
            obj = json.loads(raw)
        except Exception as exc:
            raise ValueError(f"predictions:{lineno}: invalid JSON: {exc}") from exc
        prompt = obj.get("prompt")
        prediction = obj.get("prediction")
        if not isinstance(prompt, str) or not prompt.strip():
            raise ValueError(f"predictions:{lineno}: missing prompt")
        if not isinstance(prediction, str):
            raise ValueError(f"predictions:{lineno}: prediction must be a string")
        key = norm_prompt(prompt)
        if key in out:
            raise ValueError(f"predictions:{lineno}: duplicate prediction for prompt")
        out[key] = prediction
    return out


def validate_manifest(path: Path, gguf: Path | None, version: str | None) -> dict:
    if not path.is_file():
        raise ValueError(f"manifest not found: {path}")
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or not isinstance(data.get("models"), dict):
        raise ValueError("manifest must contain a 'models' object")
    latest = data.get("latest")
    if latest is not None and latest not in data["models"]:
        raise ValueError(f"manifest latest '{latest}' not present in models")
    for ver, entry in data["models"].items():
        if not isinstance(entry, dict):
            raise ValueError(f"manifest model '{ver}' is not an object")
        sha = entry.get("sha256", "")
        if not isinstance(sha, str) or len(sha) != 64:
            raise ValueError(f"manifest model '{ver}' has invalid sha256")
        size = entry.get("sizeBytes")
        if not isinstance(size, int) or size <= 0:
            raise ValueError(f"manifest model '{ver}' has invalid sizeBytes")
    verified = None
    if gguf is not None:
        if version is None:
            version = latest
        if not version or version not in data["models"]:
            raise ValueError(f"version '{version}' not found in manifest")
        entry = data["models"][version]
        if not gguf.is_file():
            raise ValueError(f"GGUF file not found: {gguf}")
        actual = sha256_file(gguf)
        if actual != entry["sha256"]:
            raise ValueError(f"GGUF sha256 mismatch for {version}: {actual} != {entry['sha256']}")
        if gguf.stat().st_size != entry["sizeBytes"]:
            raise ValueError(f"GGUF size mismatch for {version}")
        verified = {"version": version, "sha256": actual, "sizeBytes": entry["sizeBytes"]}
    return {"models": len(data["models"]), "latest": latest, "ggufVerified": verified}


def score_predictions(dataset_dir: Path, predictions_path: Path) -> dict:
    val_rows = load_split(dataset_dir / "val.jsonl")
    _, _, _ = validate_split(val_rows, "val")
    preds = load_predictions(predictions_path)

    val_prompts: dict[str, str] = {}
    for row in val_rows:
        key = norm_prompt(user_of(row))
        if key in val_prompts:
            raise ValueError("duplicate normalized prompt in val split")
        val_prompts[key] = assistant_of(row)

    exact = 0
    f1_sum = 0.0
    matched = 0
    missing = 0
    details = []
    for key, ref in val_prompts.items():
        if key not in preds:
            missing += 1
            f1 = 0.0
            is_exact = False
        else:
            matched += 1
            pred = preds[key]
            f1 = token_f1(pred, ref)
            is_exact = norm_prompt(pred) == norm_prompt(ref)
        if is_exact:
            exact += 1
        f1_sum += f1
        details.append({"prompt": key[:80], "matched": key in preds, "exact": is_exact, "tokenF1": round(f1, 4)})

    unknown = sum(1 for k in preds if k not in val_prompts)
    total = len(val_prompts)
    return {
        "valCount": total,
        "predictionCount": len(preds),
        "matchedPredictions": matched,
        "missingPredictions": missing,
        "unknownPredictions": unknown,
        "exactMatch": round(exact / total, 4) if total else 0.0,
        "avgTokenF1": round(f1_sum / total, 4) if total else 0.0,
        "details": details,
    }


def main() -> int:
    ap = argparse.ArgumentParser(description="Evaluate model candidate (gate + optional predictions)")
    ap.add_argument("--dataset-dir", default="datasets/sample")
    ap.add_argument("--predictions", default="")
    ap.add_argument("--manifest", default="")
    ap.add_argument("--gguf", default="")
    ap.add_argument("--version", default="")
    ap.add_argument("--min-exact", type=float, default=0.0)
    ap.add_argument("--min-token-f1", type=float, default=0.0)
    ap.add_argument("--out", default="")
    args = ap.parse_args()

    try:
        dataset = Path(args.dataset_dir)
        train_rows = load_split(dataset / "train.jsonl")
        val_rows = load_split(dataset / "val.jsonl")
        train_prompts, _, _ = validate_split(train_rows, "train")
        val_prompts, _, _ = validate_split(val_rows, "val")
        leakage = set(train_prompts) & set(val_prompts)
        if leakage:
            raise ValueError(f"train/val leakage detected on {len(leakage)} prompt(s)")

        report = {
            "mode": "gate+scoring" if args.predictions else "gate",
            "dataset": {"trainCount": len(train_rows), "valCount": len(val_rows), "leakage": 0},
            "evaluatedAt": datetime.now(timezone.utc).isoformat(),
            "policy": "paper/educational research only - no live trading execution",
        }
        if args.manifest:
            report["manifest"] = validate_manifest(
                Path(args.manifest),
                Path(args.gguf) if args.gguf else None,
                args.version or None,
            )
        if args.predictions:
            scores = score_predictions(dataset, Path(args.predictions))
            report["scores"] = {k: v for k, v in scores.items() if k != "details"}
            if scores["exactMatch"] < args.min_exact:
                raise ValueError(f"exact match {scores['exactMatch']} < required {args.min_exact}")
            if scores["avgTokenF1"] < args.min_token_f1:
                raise ValueError(f"avg token F1 {scores['avgTokenF1']} < required {args.min_token_f1}")
            report["gate"] = "passed"
        else:
            report["gate"] = "passed"
    except ValueError as exc:
        print(f"EVALUATION FAILED: {exc}", file=sys.stderr)
        return 1

    text = json.dumps(report, ensure_ascii=False, indent=2)
    if args.out:
        Path(args.out).parent.mkdir(parents=True, exist_ok=True)
        Path(args.out).write_text(text + "\n", encoding="utf-8")
    print(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
