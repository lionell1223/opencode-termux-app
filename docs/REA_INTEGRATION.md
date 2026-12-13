# REA Integration — Android triage + remote deep analysis

Primary training (full method + field experience):
[CHEAT_LIB_TRAINING.md](CHEAT_LIB_TRAINING.md),
[EXPERIENCE_GUIDE_2_SO.md](EXPERIENCE_GUIDE_2_SO.md),
[GHIDRA_SETUP.md](GHIDRA_SETUP.md).

Older sanitized set (secondary): [REA_TRAINING.md](REA_TRAINING.md),
[REA_ARCHIVE_IMPORT.md](REA_ARCHIVE_IMPORT.md),
[REA_GHIDRA_ANDROID.md](REA_GHIDRA_ANDROID.md).
Use [REA_REPORT_TEMPLATE.md](REA_REPORT_TEMPLATE.md) for formal reports.

## Architecture

- The APK is the OpenCode client and ships the reverse-engineering skill plus
  the local `rea-inspect` Python tool.
- The Alpine PRoot guest hosts Node.js, the pinned `rea-agents@7.1.0` MCP
  server, procps, and optional pyelftools/Capstone.
- Android ARM64 uses radare2 plus r2ghidra for local native decompilation.
  r2ghidra embeds the Ghidra decompiler engine as C++ and does not need Java.
  Standalone Ghidra remains remote on x86_64 GitHub Actions because the local
  Android/PRoot JVM can fail under Android executable-memory restrictions.
- Deep analysis runs on an x86_64 GitHub Actions runner: Ghidra 12.2 for
  native binaries, JADX 1.5.1 for APK Java/DEX, and static-only heuristics
  for JavaScript bundles.

## Bootstrap

Tap **Bootstrap REA analysis tools** in the app. This installs Node/npm,
`rea-agents@7.1.0`, procps, optional Python analysis packages, radare2,
native build dependencies, and r2ghidra. The app also copies `rea-inspect`,
`rea-native-setup`, and `rea-decompile` into `/usr/local/bin` in the PRoot guest.

Verify from the Linux shell:

```sh
rea-agents --version
rea-agents doctor --json
rea-inspect --help
bash scripts/verify-rea.sh
```

Android shared storage is not automatically visible inside PRoot. Copy or
bind-mount targets into a guest-visible folder (for example
`$HOME/targets`) before using local analysis.

## Local triage

```sh
rea-inspect "$HOME/targets/libtarget.so" --json --strings 1000 --disassemble 100
rea-inspect "$HOME/targets/target.apk" --json --strings 0
rea-inspect "$HOME/targets/index.android.bundle" --json --strings 500
r2 -A -q -c 'afl' -- "$HOME/targets/libtarget.so"
rea-decompile "$HOME/targets/libtarget.so" 0x1234
```

The inspector streams SHA-256 and strings with output caps; identifies ELF,
PE, Mach-O, WASM, DEX, APK/ZIP and JavaScript; inventories APK DEX/native/JS
assets; optionally reports ELF symbols/segments and architecture-aware
disassembly; and extracts bounded JS bundle/import/source-map hints. It does
not execute JavaScript or claim that APK inventory is JADX decompilation.

## Remote deep analysis

Merge the PR so the workflow is available on the default branch. Then use
**Actions → REA remote analysis → Run workflow**. Provide a public,
credential-free HTTPS URL, original filename if the URL has no useful
extension, optional SHA-256, and a function limit (1–1000).

- Native ELF/PE/DOS/Mach-O: Ghidra 12.2 headless.
- APK: JADX 1.5.1 plus bounded native-library extraction/Ghidra analysis.
- JavaScript: bounded static triage only; never executed.
- WASM and unknown files: triage only until a compatible deep provider exists.

The downloader rejects non-public IPs and unsafe redirects, caps downloads at
2 GiB, verifies optional SHA-256, and records evidence manifests. APK ZIP
expansion is capped at 4 GiB; at most 8 native libraries / 512 MiB are sent
through Ghidra. Artifacts are retained for 14 days.

The Android **Open remote REA analysis** button opens the Actions workflow.
It does not upload files, dispatch/poll a run, or download artifacts
automatically. Private-file upload requires a separate authenticated storage
integration. Never embed a GitHub token in the APK, source, workflow URL, or
chat.

## Agent training and authorization

The installed reverse-engineering agent and skill route through the phased
training in docs/REA_TRAINING.md. They preserve hashes, tool versions, address
conventions, confidence, and evidence provenance. Analyze only software the
user owns or is authorized to inspect. The training does not operationalize
game cheats, anti-cheat evasion, auth/license bypasses, or unauthorized
process tampering.

## MCP routing tools

Use the configured REA core toolset for supported local provider operations:
`binary_overview`, `analyze_function`, `procedure_pseudo_code`,
`list_procedures`, `procedure_references`, `list_strings`, `open_binary`,
`batch_decompile`, `get_call_graph`, and `find_xrefs_to_name`.

Use `rea-decompile FILE ADDRESS` or radare2's `pdg` command for local native
function decompilation. If local r2ghidra is not available or deeper project
analysis is needed, use the remote Actions workflow for full Ghidra analysis. Do not claim that remote
Actions results are available as live MCP tools.

## Evidence and address rules

- Tie reports to target SHA-256 and file size.
- Label addresses as VA, RVA, image address, or file offset.
- For ELF ET_DYN, do not invent runtime load bias.
- Convert VA to file offset only through a file-backed PT_LOAD segment.
- IL2CPP names require matching `global-metadata.dat`; never guess names.
- Stripped binaries may require remote Ghidra analysis.
