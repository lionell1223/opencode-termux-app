#!/usr/bin/env python3
"""Black-box tests for the `mem` CLI.

These tests exercise argument validation, JSON errors, scan-session
persistence, and a real self-scan of the mem process. They do not require
root, a game, or a second process.

Run:
    MEM_BIN=/path/to/mem python3 tests/test_mem_cli.py
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def find_binary() -> str:
    explicit = os.environ.get("MEM_BIN")
    if explicit:
        path = Path(explicit)
        if path.is_file() and os.access(path, os.X_OK):
            return str(path)
        raise SystemExit(f"MEM_BIN is not executable: {explicit}")
    found = shutil.which("mem")
    if found:
        return found
    for candidate in (ROOT / "build" / "mem", ROOT / "mem"):
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    raise SystemExit("mem binary not found; set MEM_BIN=/path/to/mem")


MEM_BIN = find_binary()
FAILURES: list[str] = []
CHECKS = 0


def check(name: str, condition: bool, detail: str = "") -> None:
    global CHECKS
    CHECKS += 1
    if condition:
        print(f"  [PASS] {name}")
        return
    FAILURES.append(name)
    print(f"  [FAIL] {name}" + (f": {detail}" if detail else ""))


def run_mem(args: list[str], state_dir: str) -> tuple[int, dict, str]:
    env = os.environ.copy()
    env["MEM_STATE_DIR"] = state_dir
    proc = subprocess.run(
        [MEM_BIN, *args],
        capture_output=True,
        text=True,
        timeout=120,
        env=env,
    )
    stdout = proc.stdout.strip()
    try:
        payload = json.loads(stdout)
    except json.JSONDecodeError:
        payload = {
            "ok": False,
            "error": f"non-JSON stdout: {stdout[:400]!r} stderr={proc.stderr[:400]!r}",
        }
    return proc.returncode, payload, stdout


def expect_error(name: str, args: list[str], needle: str, state_dir: str) -> None:
    code, payload, _ = run_mem(args, state_dir)
    ok = code != 0 and payload.get("ok") is False and needle.lower() in str(payload.get("error", "")).lower()
    check(name, ok, f"rc={code} payload={payload}")


def test_processes(state_dir: str) -> None:
    code, payload, _ = run_mem(["processes"], state_dir)
    processes = payload.get("processes")
    check("processes exits 0", code == 0)
    check("processes ok:true", payload.get("ok") is True)
    check("processes returns a non-empty list", isinstance(processes, list) and len(processes) > 0)
    if isinstance(processes, list) and processes:
        first = processes[0]
        check(
            "process entries have pid/name",
            isinstance(first.get("pid"), int) and isinstance(first.get("name"), str),
            str(first),
        )


def test_self_scan_and_persistence(state_dir: str) -> None:
    magic = "MEMTEST_" + uuid.uuid4().hex
    env = os.environ.copy()
    env["MEM_STATE_DIR"] = state_dir
    env["MEM_TEST_MAGIC"] = magic
    # The shell execs mem with the same PID, so mem scans itself. The magic
    # value is present in its environment/argv and must be found.
    command = 'exec "$0" scan --pid $$ --type string --value "$MEM_TEST_MAGIC"'
    proc = subprocess.run(
        ["sh", "-c", command, MEM_BIN],
        capture_output=True,
        text=True,
        timeout=120,
        env=env,
    )
    try:
        scan = json.loads(proc.stdout.strip())
    except json.JSONDecodeError:
        check("self scan emits JSON", False, f"stdout={proc.stdout[:300]!r} stderr={proc.stderr[:300]!r}")
        return

    scan_id = scan.get("scan_id")
    check("self scan ok:true", scan.get("ok") is True, str(scan.get("error")))
    check("self scan found its magic value", int(scan.get("count", 0)) >= 1, str(scan))
    check("self scan returns a positive scan_id", isinstance(scan_id, int) and scan_id > 0)

    if not isinstance(scan_id, int) or scan_id <= 0:
        return

    # This is a new mem process: the target from the scan is gone, but the
    # session file must still be readable.
    code, results, _ = run_mem(["results", "--scan-id", str(scan_id), "--limit", "50"], state_dir)
    check("results reads a persisted session", code == 0 and results.get("ok") is True, str(results))
    rows = results.get("results") or []
    check("results keeps the stored matches", len(rows) >= 1, str(results))
    check("stored values match the magic", any(row.get("value") == magic for row in rows), str(rows[:3]))

    code, limited, _ = run_mem(["results", "--scan-id", str(scan_id), "--limit", "1"], state_dir)
    check(
        "results honors --limit",
        code == 0 and limited.get("ok") is True and len(limited.get("results") or []) == 1,
        str(limited),
    )


def main() -> int:
    print(f"mem binary: {MEM_BIN}")

    with tempfile.TemporaryDirectory(prefix="memtest-") as tmp:
        process_state = os.path.join(tmp, "process-state")
        scan_state = os.path.join(tmp, "scan-state")
        error_state = os.path.join(tmp, "error-state")
        for path in (process_state, scan_state, error_state):
            os.makedirs(path, exist_ok=True)

        print("\n[processes]")
        test_processes(process_state)

        print("\n[self scan + session persistence]")
        test_self_scan_and_persistence(scan_state)

        print("\n[argument and error handling]")
        expect_error("unknown command", ["nonsense"], "unknown command", error_state)
        expect_error(
            "attach rejects unknown mode",
            ["attach", "--pid", "1", "--mode", "bogus"],
            "unknown --mode",
            error_state,
        )
        expect_error(
            "attach rejects non-numeric pid",
            ["attach", "--pid", "abc"],
            "--pid required",
            error_state,
        )
        expect_error(
            "scan rejects unknown type",
            ["scan", "--pid", "1", "--type", "bogus", "--value", "1"],
            "unknown --type",
            error_state,
        )
        expect_error(
            "scan rejects trailing garbage in value",
            ["scan", "--pid", "1", "--type", "dword", "--value", "12abc"],
            "cannot parse value",
            error_state,
        )
        expect_error(
            "scan reports unimplemented range",
            ["scan", "--range", "1:2", "--pid", "1", "--type", "dword", "--value", "1"],
            "--range",
            error_state,
        )
        expect_error(
            "results rejects unknown scan id",
            ["results", "--scan-id", "2147483646"],
            "unknown scan-id",
            error_state,
        )
        expect_error(
            "refine rejects unknown scan id",
            ["refine", "--scan-id", "2147483646", "--state", "changed"],
            "unknown scan-id",
            error_state,
        )
        expect_error(
            "fuzzy rejects unknown state",
            ["fuzzy", "--pid", "1", "--type", "dword", "--state", "bogus"],
            "unknown --state",
            error_state,
        )
        expect_error(
            "refine rejects both value and state",
            ["refine", "--scan-id", "1", "--value", "1", "--state", "changed"],
            "either --value or --state",
            error_state,
        )
        expect_error(
            "read requires an attachment",
            ["read", "--address", "0x1", "--type", "dword"],
            "not attached",
            error_state,
        )
        expect_error(
            "write requires an attachment",
            ["write", "--address", "0x1", "--type", "dword", "--value", "1"],
            "not attached",
            error_state,
        )
        expect_error(
            "dump requires an attachment",
            ["dump", "--address", "0x1", "--length", "16", "--out", os.path.join(tmp, "dump.bin")],
            "not attached",
            error_state,
        )
        expect_error(
            "freeze explains stateless CLI limitation",
            ["freeze", "--address", "0x1", "--type", "dword", "--value", "1"],
            "freeze cannot persist",
            error_state,
        )
        expect_error(
            "read rejects a bad address",
            ["read", "--address", "0xzz", "--type", "dword"],
            "invalid --address",
            error_state,
        )
        expect_error(
            "results rejects zero limit",
            ["results", "--scan-id", "1", "--limit", "0"],
            "--limit",
            error_state,
        )

    if FAILURES:
        print(f"\n{len(FAILURES)} of {CHECKS} check(s) failed:")
        for name in FAILURES:
            print(f"  - {name}")
        return 1
    print(f"\nAll {CHECKS} checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
