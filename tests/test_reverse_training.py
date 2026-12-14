#!/usr/bin/env python3
"""Routing tests for the REA reverse-engineering agent training prompt."""
from __future__ import annotations
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROMPT = ROOT / "prompts" / "reverse_agent.md"
SKILL = (
    ROOT / "app" / "src" / "main" / "assets" / "opencode-agent"
    / "skills" / "reverse-engineer-anything" / "skill.md"
)

CASES: list[tuple[str, list[str], dict]] = [
    ("Reverse this ARM64 shared library",
     ["binary_overview", "analyze_function"], {"path_hint": "libZAGll.so"}),
    ("Decompile the parser function",
     ["procedure_pseudo_code"], {"addr_hint": "0x204218"}),
    ("What calls the parser?",
     ["procedure_references"], {"addr_hint": "0x204218"}),
    ("Inspect this APK and its classes",
     ["inspect-android-package", "search-android-classes", "inspect-android-method"],
     {"apk_hint": True}),
    ("Search for anti-debug strings",
     ["list_strings"], {"pattern_hint": "ptrace"}),
    ("Show ELF sections and imports",
     ["binary_overview"], {"json_hint": True}),
]


def normalize_tool(name: str) -> str:
    return name.strip().lower().replace("_", "-").replace(" ", "-")


def extract_expected_from_prompt(text: str) -> dict[str, list[str]]:
    mapping: dict[str, list[str]] = {}
    current_key: str | None = None
    for line in text.splitlines():
        m = re.match(r'^[a-f]\)\s+"([^"]+)"', line.strip())
        if m:
            current_key = m.group(1)
            mapping[current_key] = []
            continue
        if current_key is None:
            continue
        arrow = re.match(r"^->\s+(\S+)", line.strip())
        if arrow:
            mapping[current_key].append(arrow.group(1))
    return mapping


def route(user_prompt: str) -> list[str]:
    p = user_prompt.lower()
    if "apk" in p or "login flow" in p or "classes" in p:
        return ["inspect-android-package", "search-android-classes", "inspect-android-method"]
    if "decompile" in p or "pseudocode" in p or "pseudo code" in p:
        return ["procedure_pseudo_code"]
    if "what calls" in p or "xref" in p or "callers" in p:
        return ["procedure_references"]
    if "string" in p or "anti-debug" in p or "ptrace" in p:
        return ["list_strings"]
    if "section" in p or "import" in p or "elf" in p:
        return ["binary_overview"]
    if "reverse" in p or "find the function" in p or "analyze" in p:
        return ["binary_overview", "analyze_function"]
    return ["binary_overview"]


def main() -> int:
    failures: list[str] = []
    checks = 0
    if not PROMPT.is_file():
        print(f"FAIL: missing {PROMPT}")
        return 1
    if not SKILL.is_file():
        print(f"FAIL: missing {SKILL}")
        return 1
    prompt_text = PROMPT.read_text(encoding="utf-8")
    skill_text = SKILL.read_text(encoding="utf-8")
    for tool in ("binary_overview", "analyze_function", "procedure_pseudo_code",
                 "procedure_references", "list_procedures", "list_strings"):
        checks += 1
        if tool not in prompt_text:
            failures.append(f"prompt missing tool name: {tool}")
    for target in ("binary_overview", "analyze_function", "procedure_pseudo_code",
                   "procedure_references"):
        checks += 1
        if target not in skill_text:
            failures.append(f"skill missing target tool: {target}")
    prompt_reliability_terms = (
        "Tool-call reliability and recovery",
        "Empty output is an unknown result",
        "last verified checkpoint",
    )
    skill_reliability_terms = (
        "Tool-call reliability and recovery",
        "Empty output is inconclusive",
        "last verified checkpoint",
    )
    for term in prompt_reliability_terms:
        checks += 1
        if term.lower() not in prompt_text.lower():
            failures.append(f"prompt missing recovery guidance: {term}")
    for term in skill_reliability_terms:
        checks += 1
        if term.lower() not in skill_text.lower():
            failures.append(f"skill missing recovery guidance: {term}")
    for label, source in (("prompt", prompt_text), ("skill", skill_text)):
        checks += 1
        if "Never leak tool-protocol markup" not in source:
            failures.append(f"{label} missing protocol-markup guard")
        checks += 1
        if "actual tool interface" not in source:
            failures.append(f"{label} missing real-tool-interface requirement")

    expected_from_prompt = extract_expected_from_prompt(prompt_text)
    for user, expected_tools, _ in CASES:
        checks += 1
        got = [normalize_tool(t) for t in route(user)]
        exp = [normalize_tool(t) for t in expected_tools]
        if got != exp:
            failures.append(f"route mismatch for {user!r}: got {got} expected {exp}")
        prompt_tools = expected_from_prompt.get(user)
        if prompt_tools is not None and prompt_tools:
            checks += 1
            if normalize_tool(prompt_tools[0]) != normalize_tool(expected_tools[0]):
                failures.append(
                    f"prompt few-shot first tool for {user!r} is "
                    f"{prompt_tools[0]!r}, test expects {expected_tools[0]!r}"
                )
    passed_cases = sum(
        1 for user, expected_tools, _ in CASES
        if [normalize_tool(t) for t in route(user)]
        == [normalize_tool(t) for t in expected_tools]
    )
    print(f"checks={checks} case_pass={passed_cases}/6")
    if failures:
        for f in failures:
            print(f"FAIL: {f}")
        return 1
    if passed_cases < 6:
        print(f"FAIL: only {passed_cases}/6 few-shot routes matched")
        return 1
    print("OK: reverse training 6/6")
    return 0


if __name__ == "__main__":
    sys.exit(main())
