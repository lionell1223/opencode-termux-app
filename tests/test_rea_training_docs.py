#!/usr/bin/env python3
"""Ensure the imported REA training is documented and bundled with the app."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DOCS = ROOT / "docs"
ASSETS = ROOT / "app/src/main/assets/opencode-agent"

PAIRS = [
    ("REA_TRAINING.md", "rea_training.md"),
    ("REA_GHIDRA_ANDROID.md", "rea_ghidra_android.md"),
    ("REA_REPORT_TEMPLATE.md", "rea_report_template.md"),
    ("REA_ARCHIVE_IMPORT.md", "rea_archive_import.md"),
]

REQUIRED_TRAINING_SECTIONS = [
    "Evidence intake",
    "Format and architecture triage",
    "ELF load map and address discipline",
    "Entry points and function inventory",
    "Imports, strings, and capability mapping",
    "Function-level analysis",
    "Data structures and metadata",
    "Obfuscation and protection observations",
    "APK and JavaScript workflow",
    "Completion checklist",
]


def main() -> int:
    failures = []
    for doc_name, asset_name in PAIRS:
        doc = DOCS / doc_name
        asset = ASSETS / asset_name
        if not doc.is_file():
            failures.append(f"missing documentation: {doc}")
            continue
        if not asset.is_file():
            failures.append(f"missing bundled agent asset: {asset}")
            continue
        if doc.read_bytes() != asset.read_bytes():
            failures.append(f"bundled asset is stale: {asset_name}")

    training = (DOCS / "REA_TRAINING.md").read_text(encoding="utf-8")
    for heading in REQUIRED_TRAINING_SECTIONS:
        if heading not in training:
            failures.append(f"training section missing: {heading}")

    prompt = (ROOT / "prompts/reverse_agent.md").read_text(encoding="utf-8")
    if "rea_training.md" not in prompt:
        failures.append("reverse prompt does not load bundled REA training")
    if "authorized" not in prompt.lower():
        failures.append("reverse prompt is missing authorization scope")

    if failures:
        for failure in failures:
            print(f"FAIL: {failure}")
        return 1

    print(f"OK: {len(PAIRS)} REA docs mirrored into app assets; "
          f"{len(REQUIRED_TRAINING_SECTIONS)} training sections verified")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
