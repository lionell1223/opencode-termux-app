---
name: reverse-engineer-anything
description: Route reverse-engineering requests to the correct REA MCP tool (Ghidra/JADX via rea-agents). Full ELF/.so offset and RVA recovery.
---

# Reverse Engineer Anything (REA) routing skill

Use this skill whenever the user asks to reverse, decompile, analyze a `.so`/ELF,
inspect an APK, list strings, find xrefs, recover callers/callees, or extract
offsets / RVA / file offsets from a native library (including ImGui / ESP style .so).

## Provider selection
| Target | Provider / tool family |
|--------|------------------------|
| `.so` / ELF / native binary | Ghidra (REA core toolset) |
| `.apk` | JADX Android tools |
| JS / Electron tree | analyze-javascript-application |

## Native tool map (core toolset)
| User intent | REA tool | Typical args |
|-------------|----------|--------------|
| File info, arch, segments, imports, image base | `binary_overview` | path, optional `--json` |
| List functions | `list_procedures` | path |
| Function dossier by name/address | `analyze_function` | path, name_or_address |
| Decompile / pseudocode | `procedure_pseudo_code` | path, name_or_address |
| Callers / xrefs | `procedure_references` | path, name_or_address |
| Strings / pattern search | `list_strings` | path, optional `--pattern` |
| Open / load binary | `open_binary` | path |
| Batch decompile | `batch_decompile` | path, symbols[] |
| Call graph | `get_call_graph` | path, root |
| Xrefs by name | `find_xrefs_to_name` | path, name |

CLI mapping (when user speaks CLI):
- `analyze` → `binary_overview`
- `function` → `analyze_function`
- `decompile` → `procedure_pseudo_code`
- `xrefs` → `procedure_references`

## Offsets / RVA rules
- Prefer tool Evidence. Label each address as VA, RVA, or file offset.
- RVA = VA − preferred image base when base is present in binary_overview.
- Android .so is usually PIE: report RVA + file offset; do not invent a fixed load base.
- For “offset of X” answers include: name, VA, RVA (if known), file offset (if known), size.

## APK tool map
| User intent | REA tool |
|-------------|----------|
| Package overview | `inspect-android-package` |
| Class search | `search-android-classes` |
| Method body | `inspect-android-method` |

## Rules
1. Prefer REA MCP tools over shelling out to `ghidra`/`jadx` directly.
2. Always request structured/JSON output and preserve Evidence fields.
3. Cite Evidence in every answer. Never invent decompilation or offsets.
4. On error (missing Ghidra, bad JAVA_HOME, unsupported format): explain once, suggest the concrete env fix, retry at most once.
5. Prerequisites live in the PRoot rootfs: Node ^22.23.4 / ^24.22.1 / >=26.12.1, **Java 25**, `GHIDRA_INSTALL_DIR`, optional JADX. Ghidra 12.2 requires JDK 25.

## Environment
```
GHIDRA_INSTALL_DIR=/opt/ghidra12/ghidra_12.2_PUBLIC
JAVA_HOME=/usr/lib/jvm/java-25-openjdk
REA_ANALYSIS_PROVIDER=ghidra
REA_MCP_CLIENT=opencode
REA_MCP_TOOLSET=core
```
