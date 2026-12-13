---
name: reverse-engineer-anything
description: Route native binaries and APKs through REA MCP, local triage and native r2ghidra; use remote Ghidra for deeper analysis.
---

# Reverse Engineer Anything

Use this skill for ELF/.so, native libraries, APK/DEX, WASM, PE, Mach-O,
firmware blobs, JavaScript bundles, symbols, strings, xrefs, call graphs,
decompilation, RVA and file-offset questions.

## First-pass local triage

For files visible inside the Linux PRoot guest, run. Android shared storage is not automatically visible inside PRoot; copy or bind-mount files into a guest-visible directory first:

```sh
rea-inspect /path/to/target --json --strings 1000
rea-inspect /path/to/libtarget.so --json --disassemble 100
```

The command streams SHA-256 and strings, identifies common formats, and
inventories APK DEX/native libraries. pyelftools and Capstone enable ELF
segments/symbols and architecture-aware disassembly when installed. The local
native r2ghidra plugin adds pseudo-C function decompilation without a JVM. Do
not pretend APK inventory is full JADX decompilation.

## Provider routing

| Target | First pass | Deep analysis |
|---|---|---|
| ELF / .so | rea-inspect + r2ghidra via rea-decompile | remote Ghidra Actions for deeper analysis or if local plugin is unavailable |
| APK | rea-inspect inventory | JADX provider only when installed and verified |
| JS bundle | identify bundle, source maps, package metadata | JavaScript analyzer |
| PE / Mach-O / WASM | format and strings triage | compatible native analyzer |


## Local native decompilation

```sh
# List function addresses after analysis.
r2 -A -q -c 'afl' -- /path/to/libtarget.so
# Decompile a selected function address to pseudo-C (no JVM).
rea-decompile /path/to/libtarget.so 0x1234
```

r2ghidra is the native C++ decompiler engine integrated into radare2. Its
analysis results can differ from full Ghidra; do not describe it as a complete
Ghidra project. Full Ghidra remains available through the remote Actions
workflow.

## Native tool map

| Intent | REA MCP tool |
|---|---|
| Binary overview, ELF sections/imports/image base | `binary_overview` |
| Find/list functions | `list_procedures` |
| Function dossier by name/address | `analyze_function` |
| Decompile pseudocode | `procedure_pseudo_code` |
| Callers, callees and references | `procedure_references` |
| Search strings | `list_strings` |
| Open/load binary | `open_binary` |
| Batch decompilation | `batch_decompile` |
| Call graph | `get_call_graph` |
| Named xrefs | `find_xrefs_to_name` |

## Address and evidence rules

- Label every address as VA, RVA, image address, or file offset.
- For ELF ET_DYN, do not invent a runtime load bias.
- Convert VA to file offset only through a file-backed PT_LOAD segment.
- Preserve SHA-256, file size, tool versions, and evidence provenance.
- Never invent function names, xrefs, pseudocode, or offsets.
- Stripped native binaries may need remote Ghidra analysis.
- IL2CPP method names require matching metadata; do not infer or fabricate them.

## Remote Ghidra workflow

Open repository Actions → **REA remote Ghidra analysis** → Run workflow.
Supply a credential-free public HTTPS URL, optional expected SHA-256, and
bounded function count. The workflow returns a time-limited evidence artifact.
No GitHub token belongs in the APK, source, URL, or chat.

## Known limits

The Android ARM64 environment supports local triage and native r2ghidra
function decompilation; it does not run the full Java-based Ghidra application. Remote workflow dispatch is manual; Android-side upload,
dispatch, polling, and artifact download are not yet implemented. Full JADX
and IL2CPP pipelines require separate verified providers.


## Full REA training

Follow the phased workflow in ../../rea_training.md: authorization and evidence
intake, format triage, ELF address mapping, entry points, cross-checked
function inventory, imports/strings capability mapping, function analysis,
metadata matching, protection observations, APK/JS static inspection, and
reproducible reporting. Use ../../rea_report_template.md for reports.
Optional standalone Android Ghidra notes are in ../../rea_ghidra_android.md.

## Authorized-analysis boundaries

Analyze only software the user owns or is authorized to inspect. Do not turn
findings into game cheats, anti-cheat evasion, authentication/license bypass,
stealth, or unauthorized process tampering. Describe such mechanisms at a
defensive level without operational offsets, patches, or bypass steps.
Never execute unknown binaries or JavaScript bundles.
