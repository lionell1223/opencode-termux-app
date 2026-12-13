# REA local and remote analysis

## Android ARM64: local triage

The Android app installs `rea-inspect` into the Alpine PRoot guest at
`/usr/local/bin/rea-inspect`. Tap **Bootstrap REA analysis tools** on the
app home screen (the existing bootstrap action) to install/update Node, the
REA MCP server, procps, and optional Python parser/disassembler packages.

Examples from the Linux shell:

```sh
rea-inspect /sdcard/Download/libtarget.so --json --strings 1000 --disassemble 100
rea-inspect /sdcard/Download/target.apk --json --strings 0
```

The inspector streams SHA-256 and printable-string extraction, detects
ELF/PE/Mach-O/WASM/APK/ZIP/DEX/JavaScript, inventories APK DEX/native library
entries, and optionally parses ELF segments/symbols with pyelftools and
samples ARM64/ARM/x86 instructions with Capstone. It works without optional
packages; those only enable deeper ELF parsing and disassembly.

For ELF ET_DYN shared objects, addresses are image-relative unless a runtime
load bias is measured. File offsets are mapped only through file-backed
PT_LOAD ranges. Never present a static address as a runtime VA. Stripped
binaries do not yield semantic names from symbols alone.

## Ghidra decompilation: remote x86_64 GitHub Actions

Do not install or compile Ghidra's native decompiler inside Android ARM64
PRoot. The official distribution does not include a supported Android/ARM64
decompiler binary, and Android's W^X/JIT restrictions can prevent Java from
running. Use **Actions → REA remote Ghidra analysis → Run workflow** instead.

The current workflow accepts a credential-free public HTTPS URL, optional
SHA-256, and a bounded function limit (1–1000). It downloads up to 2 GiB,
checks the expected digest when supplied, runs Java 25 + Ghidra 12.2 on an
x86_64 runner, and uploads a 14-day evidence artifact. Do not put tokens or
credentials in the URL. Private targets require a future authenticated
storage/dispatch integration; never embed a GitHub token in the APK.

## Capability boundaries

- APK inventory is implemented; full JADX class/method decompilation is not.
- IL2CPP metadata analysis requires the matching `global-metadata.dat` and
  must not guess method names from native code.
- Remote Ghidra is a manual workflow at this stage; the Android UI does not
  upload binaries or dispatch/poll/download Actions runs automatically.
- The report includes SHA-256 and size; Ghidra addresses are image addresses,
  not proof of runtime process addresses.
