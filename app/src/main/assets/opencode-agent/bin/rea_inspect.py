#!/usr/bin/env python3
"""Bounded, offline-first binary triage for REA on Android/Alpine.

Uses streaming I/O for hashing and strings. pyelftools and Capstone are optional
enhancements; format detection and APK inventory work with the Python stdlib.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import struct
import sys
import zipfile
from pathlib import Path
from typing import Any, BinaryIO

CHUNK = 1024 * 1024
MAX_STRINGS = 5000
MAX_STRING_OUTPUT = 8 * 1024 * 1024
MAX_APK_ENTRIES = 20000
STRING_RE = re.compile(rb"[\x20-\x7e]{5,}")


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(CHUNK), b""):
            digest.update(block)
    return digest.hexdigest()


def detect_format(head: bytes, path: Path) -> tuple[str, str | None]:
    if head.startswith(b"\x7fELF"):
        if len(head) < 20:
            return "ELF/invalid", None
        bits = {1: "32", 2: "64"}.get(head[4], "unknown")
        endian = {1: "little", 2: "big"}.get(head[5], "unknown")
        machine = None
        if len(head) >= 20:
            order = "<" if head[5] == 1 else ">"
            machine_id = struct.unpack(order + "H", head[18:20])[0]
            machine = {3: "x86", 40: "arm", 62: "x86_64", 183: "aarch64", 243: "riscv"}.get(machine_id, f"elf-machine-{machine_id}")
        return f"ELF{bits}-{endian}", machine
    if head.startswith(b"MZ"):
        if len(head) >= 0x40:
            pe_offset = struct.unpack("<I", head[0x3c:0x40])[0]
            if pe_offset + 26 <= len(head) and head[pe_offset:pe_offset + 4] == b"PE\x00\x00":
                machine_id = struct.unpack("<H", head[pe_offset + 4:pe_offset + 6])[0]
                optional_magic = struct.unpack("<H", head[pe_offset + 24:pe_offset + 26])[0]
                arch = {0x014c: "x86", 0x8664: "x86_64", 0x01c4: "arm", 0xaa64: "aarch64"}.get(machine_id, f"pe-machine-{machine_id}")
                return ("PE32+" if optional_magic == 0x20b else "PE32"), arch
        return "DOS executable", None
    macho_magic = head[:4]
    if macho_magic in (b"\xfe\xed\xfa\xce", b"\xce\xfa\xed\xfe", b"\xfe\xed\xfa\xcf", b"\xcf\xfa\xed\xfe"):
        order = ">" if macho_magic in (b"\xfe\xed\xfa\xce", b"\xfe\xed\xfa\xcf") else "<"
        cpu = struct.unpack(order + "I", head[4:8])[0] if len(head) >= 8 else 0
        arch = {7: "x86", 0x01000007: "x86_64", 12: "arm", 0x0100000c: "arm64"}.get(cpu, f"macho-cpu-{cpu}")
        return ("Mach-O-64" if macho_magic in (b"\xfe\xed\xfa\xcf", b"\xcf\xfa\xed\xfe") else "Mach-O-32"), arch
    if macho_magic in (b"\xca\xfe\xba\xbe", b"\xbe\xba\xfe\xca", b"\xca\xfe\xba\xbf", b"\xbf\xba\xfe\xca"):
        return "Mach-O universal", None
    if head.startswith(b"\x00asm"):
        return "WebAssembly", None
    if zipfile.is_zipfile(path):
        try:
            with zipfile.ZipFile(path) as zf:
                names = set(zf.namelist()[:MAX_APK_ENTRIES])
            if any(n.startswith("classes") and n.endswith(".dex") for n in names) or "AndroidManifest.xml" in names:
                return "APK/ZIP", "android"
        except (OSError, zipfile.BadZipFile):
            pass
        return "ZIP", None
    suffix = path.suffix.lower()
    if suffix in {".js", ".mjs", ".cjs", ".jsbundle", ".bundle"}:
        return "JavaScript", None
    if head and b"\x00" not in head:
        printable = sum(1 for value in head if value in (9, 10, 13) or 0x20 <= value <= 0x7e)
        js_markers = (b"__webpack_require__", b"metroRequire", b"module.exports", b"require(", b"sourceMappingURL=", b"import ", b"export ")
        if printable / len(head) > 0.85 and any(marker in head for marker in js_markers):
            return "JavaScript", None
    if suffix == ".dex" or head.startswith(b"dex\n"):
        return "DEX", None
    return "raw/unknown", None


def inspect_javascript(path: Path, report: dict[str, Any]) -> None:
    """Extract bounded bundler/module hints without parsing or executing JavaScript."""
    sample_limit = 4 * 1024 * 1024
    size = path.stat().st_size
    with path.open("rb") as stream:
        sample = stream.read(sample_limit)
        stream.seek(max(0, size - 16 * 1024))
        tail = stream.read(16 * 1024)
    source = sample.decode("utf-8", "replace")
    tail_text = tail.decode("utf-8", "replace")
    markers = {
        "webpack": "webpack" in source or "__webpack_require__" in source,
        "metro": "__d(" in source or "__r(" in source or "metroRequire" in source,
        "vite": "vite/modulepreload" in source or "import.meta.env" in source,
        "rollup": "Object.defineProperty(exports" in source,
        "hermes": "Hermes" in source[:4096] or "HBC" in source[:4096],
    }
    imports = re.findall(
        r"""(?:require\s*\(\s*|from\s+|import\s*\(\s*)['"]([^'"]+)['"]""",
        source
    )
    map_match = re.search(r"sourceMappingURL=([^\s*]+)", tail_text)
    report["javascript"] = {
        "sampled_bytes": len(sample),
        "sample_truncated": size > sample_limit,
        "bundle_markers": [name for name, present in markers.items() if present],
        "module_specifiers": list(dict.fromkeys(imports))[:200],
        "module_specifiers_truncated": len(imports) > 200,
        "source_map_reference": map_match.group(1) if map_match else None,
        "note": "Static bounded heuristics only; JavaScript was not executed."
    }


def file_offset_for_va(load_segments: list[dict[str, int]], address: int) -> int | None:
    for seg in load_segments:
        start = seg["vaddr"]
        end = start + seg["filesz"]
        if start <= address < end:
            return seg["offset"] + (address - start)
    return None


def inspect_elf(path: Path, report: dict[str, Any], disasm_count: int) -> None:
    try:
        from elftools.elf.elffile import ELFFile
    except ImportError:
        report["capabilities"]["elf_parser"] = "unavailable: install pyelftools"
        return

    segments: list[dict[str, int]] = []
    symbols: list[dict[str, Any]] = []
    with path.open("rb") as stream:
        elf = ELFFile(stream)
        report["elf"] = {
            "class": elf.elfclass,
            "endianness": elf.little_endian and "little" or "big",
            "machine": elf.header["e_machine"],
            "type": elf.header["e_type"],
            "entry": int(elf.header["e_entry"]),
        }
        for segment in elf.iter_segments():
            if segment["p_type"] == "PT_LOAD":
                segments.append({
                    "offset": int(segment["p_offset"]),
                    "vaddr": int(segment["p_vaddr"]),
                    "filesz": int(segment["p_filesz"]),
                    "memsz": int(segment["p_memsz"]),
                    "flags": int(segment["p_flags"]),
                })
        for section in elf.iter_sections():
            if section.header["sh_type"] in ("SHT_SYMTAB", "SHT_DYNSYM"):
                for symbol in section.iter_symbols():
                    if symbol.name and symbol["st_info"]["type"] == "STT_FUNC":
                        value = int(symbol["st_value"])
                        symbols.append({
                            "name": symbol.name,
                            "value": value,
                            "size": int(symbol["st_size"]),
                            "file_offset": file_offset_for_va(segments, value),
                            "binding": symbol["st_info"]["bind"],
                        })
                        if len(symbols) >= MAX_STRINGS:
                            break
        report["elf"]["load_segments"] = segments
        report["elf"]["function_symbols"] = symbols[:MAX_STRINGS]
        report["elf"]["symbol_count_capped"] = len(symbols) >= MAX_STRINGS
        report["elf"]["address_note"] = (
            "ET_DYN addresses are image-relative values; runtime VA needs the actual load bias. "
            "File offsets are mapped only through PT_LOAD file-backed ranges."
        )

    try:
        from capstone import Cs, CS_ARCH_ARM64, CS_ARCH_ARM, CS_ARCH_X86, CS_MODE_ARM, CS_MODE_LITTLE_ENDIAN, CS_MODE_32, CS_MODE_64
        machine = report["elf"]["machine"]
        arch_map = {
            "EM_AARCH64": (CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN),
            "EM_ARM": (CS_ARCH_ARM, CS_MODE_ARM),
            "EM_X86_64": (CS_ARCH_X86, CS_MODE_64),
            "EM_386": (CS_ARCH_X86, CS_MODE_32),
        }
        if machine in arch_map and disasm_count > 0:
            arch, mode = arch_map[machine]
            md = Cs(arch, mode)
            with path.open("rb") as stream:
                for seg in segments:
                    if not (seg["flags"] & 1) or seg["filesz"] <= 0:
                        continue
                    stream.seek(seg["offset"])
                    code = stream.read(min(seg["filesz"], 1024 * 1024))
                    instructions = []
                    for ins in md.disasm(code, seg["vaddr"]):
                        instructions.append({
                            "address": ins.address,
                            "file_offset": file_offset_for_va(segments, ins.address),
                            "mnemonic": ins.mnemonic,
                            "operands": ins.op_str,
                        })
                        if len(instructions) >= disasm_count:
                            break
                    report["elf"]["disassembly_sample"] = instructions
                    break
        else:
            report["capabilities"]["disassembly"] = f"unsupported architecture or disabled: {machine}"
    except ImportError:
        report["capabilities"]["disassembly"] = "unavailable: install capstone"
    except Exception as exc:
        report["capabilities"]["disassembly"] = f"failed: {type(exc).__name__}: {exc}"


def collect_strings(path: Path, limit: int) -> list[dict[str, Any]]:
    """Extract printable ASCII runs across chunks with bounded count and output size."""
    found: list[dict[str, Any]] = []
    run = bytearray()
    run_start = 0
    absolute = 0
    max_run = 64 * 1024
    total_bytes = 0

    def flush() -> None:
        nonlocal total_bytes
        remaining = MAX_STRING_OUTPUT - total_bytes
        if len(run) >= 5 and len(found) < limit and remaining >= 5:
            value = run[:remaining]
            found.append({"file_offset": run_start, "text": value.decode("ascii", "replace")})
            total_bytes += len(value)
        run.clear()

    with path.open("rb") as stream:
        while len(found) < limit and total_bytes < MAX_STRING_OUTPUT:
            block = stream.read(CHUNK)
            if not block:
                break
            for index, value in enumerate(block):
                position = absolute + index
                if 0x20 <= value <= 0x7e:
                    if not run:
                        run_start = position
                    if len(run) < max_run:
                        run.append(value)
                else:
                    flush()
                    run_start = position + 1
                    if total_bytes >= MAX_STRING_OUTPUT:
                        break
            absolute += len(block)
    flush()
    return found

def inspect_apk(path: Path, report: dict[str, Any]) -> None:
    try:
        with zipfile.ZipFile(path) as zf:
            infos = zf.infolist()
            report["apk"] = {
                "entry_count": len(infos),
                "dex_files": [i.filename for i in infos if re.fullmatch(r"classes(?:\d+)?\.dex", i.filename)][:128],
                "native_libraries": [i.filename for i in infos if i.filename.startswith("lib/") and i.filename.endswith(".so")][:512],
                "assets": [i.filename for i in infos if i.filename.startswith("assets/")][:512],
                "javascript_assets": [i.filename for i in infos if i.filename.lower().endswith((".js", ".jsbundle", ".bundle", ".hbc", ".map"))][:256],
                "manifest_present": "AndroidManifest.xml" in zf.namelist(),
                "entry_list_truncated": len(infos) > MAX_APK_ENTRIES,
            }
    except (OSError, zipfile.BadZipFile) as exc:
        report["apk_error"] = str(exc)


def analyze(path: Path, strings_limit: int = 500, disasm_count: int = 0) -> dict[str, Any]:
    if not path.is_file():
        raise FileNotFoundError(path)
    size = path.stat().st_size
    with path.open("rb") as stream:
        head = stream.read(4096)
    fmt, arch = detect_format(head, path)
    report: dict[str, Any] = {
        "schema": "rea-inspection/v1",
        "target": {"name": path.name, "size": size, "sha256": sha256_file(path), "format": fmt, "architecture_hint": arch},
        "capabilities": {"streaming_hash": "available", "strings": "available"},
    }
    if fmt.startswith("ELF") and fmt != "ELF/invalid":
        try:
            inspect_elf(path, report, disasm_count)
        except Exception as exc:
            report["elf_error"] = f"{type(exc).__name__}: {exc}"
    if fmt == "APK/ZIP":
        inspect_apk(path, report)
    if fmt == "JavaScript":
        inspect_javascript(path, report)
    if strings_limit > 0:
        report["strings"] = collect_strings(path, min(strings_limit, MAX_STRINGS))
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description="Offline binary/APK triage for REA")
    parser.add_argument("target", type=Path)
    parser.add_argument("--json", action="store_true", help="emit structured JSON")
    parser.add_argument("--strings", type=int, default=500, help="maximum printable strings (0 disables)")
    parser.add_argument("--disassemble", type=int, default=0, help="maximum instructions in the first executable ELF segment")
    args = parser.parse_args()
    try:
        result = analyze(args.target, args.strings, args.disassemble)
    except (OSError, ValueError) as exc:
        print(f"rea-inspect: {exc}", file=sys.stderr)
        return 2
    if args.json:
        print(json.dumps(result, indent=2))
    else:
        t = result["target"]
        print(f"{t['format']}  {t['architecture_hint'] or 'architecture unknown'}  {t['size']} bytes")
        print(f"SHA-256: {t['sha256']}")
        if "elf" in result:
            e = result["elf"]
            print(f"ELF {e['class']}-bit {e['machine']} {e['type']} entry=0x{e['entry']:x}")
            print(f"PT_LOAD segments: {len(e['load_segments'])}; function symbols: {len(e['function_symbols'])}")
        if "apk" in result:
            print(f"APK entries: {result['apk']['entry_count']}; DEX: {len(result['apk']['dex_files'])}; native libs: {len(result['apk']['native_libraries'])}")
        print(f"Strings collected: {len(result.get('strings', []))}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
