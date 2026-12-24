#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Validate a GGUF artifact and register it in models/manifest.json."""
import argparse
import hashlib
import json
import sys
from datetime import datetime, timezone
from pathlib import Path

GGUF_MAGIC = b"GGUF"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def update_manifest(manifest_path: Path, gguf: Path, version: str, base_model: str,
                    method: str, dataset_sha: str = "", notes: str = "") -> dict:
    if not gguf.is_file():
        raise ValueError(f"GGUF file not found: {gguf}")
    with gguf.open("rb") as fh:
        magic = fh.read(4)
    if magic != GGUF_MAGIC:
        raise ValueError(f"invalid GGUF magic: {magic!r} (expected {GGUF_MAGIC!r})")
    size = gguf.stat().st_size
    if size < 1024:
        raise ValueError(f"GGUF file too small: {size} bytes")

    manifest = {"schemaVersion": 1, "latest": None, "models": {}}
    if manifest_path.is_file():
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        manifest.setdefault("schemaVersion", 1)
        manifest.setdefault("latest", None)
        manifest.setdefault("models", {})

    entry = {
        "version": version,
        "file": gguf.name,
        "sha256": sha256_file(gguf),
        "sizeBytes": size,
        "baseModel": base_model,
        "method": method,
        "datasetSha256": dataset_sha,
        "notes": notes,
        "registeredAt": datetime.now(timezone.utc).isoformat(),
        "policy": "paper/educational research only - no live trading execution",
    }
    manifest["models"][version] = entry
    manifest["latest"] = version
    manifest_path.parent.mkdir(parents=True, exist_ok=True)
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return entry


def main() -> int:
    ap = argparse.ArgumentParser(description="Register a GGUF model in the app manifest")
    ap.add_argument("--manifest", default="models/manifest.json")
    ap.add_argument("--gguf", required=True)
    ap.add_argument("--version", required=True)
    ap.add_argument("--base-model", required=True)
    ap.add_argument("--method", default="qlora", choices=["qlora", "lora"])
    ap.add_argument("--dataset-sha", default="")
    ap.add_argument("--notes", default="")
    args = ap.parse_args()
    try:
        entry = update_manifest(Path(args.manifest), Path(args.gguf), args.version,
                                args.base_model, args.method, args.dataset_sha, args.notes)
    except ValueError as exc:
        print(f"MANIFEST FAILED: {exc}", file=sys.stderr)
        return 1
    print(json.dumps(entry, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
