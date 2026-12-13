# REA local and remote analysis

Canonical training: [REA_TRAINING.md](REA_TRAINING.md). Optional manual
standalone-Ghidra notes: [REA_GHIDRA_ANDROID.md](REA_GHIDRA_ANDROID.md).
Use [REA_REPORT_TEMPLATE.md](REA_REPORT_TEMPLATE.md) for evidence reports.
Source archive import decisions: [REA_ARCHIVE_IMPORT.md](REA_ARCHIVE_IMPORT.md).

## Android ARM64: local triage and native decompilation

The Android app installs `rea-inspect` into the Alpine PRoot guest at
`/usr/local/bin/rea-inspect`. Tap **Bootstrap REA analysis tools** on the
app home screen to install/update Node, the REA MCP server, procps, optional
Python parser/disassembler packages, radare2, and the native r2ghidra plugin.
r2ghidra embeds Ghidra's C++ decompiler engine in radare2; it does not start
a JVM or require standalone Ghidra.

Examples from the Linux shell:

```sh
mkdir -p "$HOME/targets"
# Copy or bind-mount the target into a guest-visible path first.
rea-inspect "$HOME/targets/libtarget.so" --json --strings 1000 --disassemble 100
rea-inspect "$HOME/targets/target.apk" --json --strings 0
rea-inspect "$HOME/targets/index.android.bundle" --json --strings 500
# List functions, then decompile one function by its image address.
r2 -A -q -c 'afl' -- "$HOME/targets/libtarget.so"
rea-decompile "$HOME/targets/libtarget.so" 0x1234
```

Android shared storage is not automatically visible inside PRoot. Copy or bind-mount targets into a guest-visible directory such as `$HOME/targets` first. The inspector streams SHA-256 and printable-string extraction, detects
ELF/PE/Mach-O/WASM/APK/ZIP/DEX/JavaScript, inventories APK DEX/native-library
and JavaScript assets, and uses bounded static heuristics to identify common
JS bundlers/imports/source maps. Optional pyelftools and Capstone provide ELF
segments/symbols and architecture-aware instruction samples. The native
r2ghidra integration adds function-level pseudo-C decompilation with radare2's
pdg command (no JVM). It does not execute JavaScript or treat APK inventory
as decompilation.

For ELF ET_DYN shared objects, addresses are image-relative unless a runtime
load bias is measured. File offsets are mapped only through file-backed
PT_LOAD ranges. Never present a static address as a runtime VA. Stripped
binaries do not yield semantic names from symbols alone.

## Remote deep analysis: GitHub Actions

Open **Actions → REA remote analysis → Run workflow**. Supply a public,
credential-free HTTPS URL, optional original filename (to identify extensionless JS bundles), optional expected SHA-256, and a function limit
(1–1000). The downloader validates redirects and rejects non-public IP
addresses, limits the target to 2 GiB, and verifies the digest when supplied.

- ELF, PE, DOS and Mach-O: full Ghidra 12.2 headless analysis on x86_64.
  This remains available when local r2ghidra is missing or insufficient.
- APK: JADX 1.5.1 Java/Dex decompilation plus bounded extraction and Ghidra
  analysis of up to 8 native libraries (maximum 512 MiB extracted). APK ZIP expansion is preflighted and capped at 4 GiB.
- JavaScript: bounded static bundle/import/source-map triage; no execution.
- WASM and unknown formats: metadata/strings triage only until a compatible
  deep-analysis provider is integrated.

Evidence artifacts include triage JSON, hashes, manifests, and applicable
decompilation output. Artifacts are retained for 14 days. Do not place tokens
or credentials in workflow inputs or URLs. Private targets require an
authenticated storage/dispatch integration; never embed a GitHub token in
the APK.

## Capability boundaries

REA follows the authorized-analysis scope and phased procedure in
[REA_TRAINING.md](REA_TRAINING.md). Game-cheat, anti-cheat, or
authentication-bypass mechanisms are characterized at a defensive level;
the agent does not generate operational bypass instructions.



- The remote workflow is manually dispatched. The Android app does not yet
  upload files, dispatch/poll Actions runs, or download artifacts automatically.
- JADX is used in the remote APK workflow; the local inspector only inventories
  APK DEX/native/JavaScript entries.
- IL2CPP method names require the matching `global-metadata.dat`; names must
  never be guessed from native code.
- The report includes SHA-256 and file size. Ghidra addresses are image
  addresses, not proof of runtime process addresses.
