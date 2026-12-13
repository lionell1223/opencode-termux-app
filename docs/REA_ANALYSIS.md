# REA local and remote analysis

## Local triage (Android/Alpine)

The app's on-device environment is ARM64 under PRoot. Use lightweight static
triage locally; do not try to force a Ghidra GUI or assume the upstream
Ghidra archive contains an ARM64 decompiler. Install the optional Python
packages in the guest:

```sh
python3 -m pip install --user pyelftools capstone
python3 scripts/rea_inspect.py /path/to/libtarget.so --json --strings 1000 --disassemble 100
```

The inspector hashes files incrementally, detects ELF/PE/Mach-O/WASM/APK/DEX
and JavaScript, inventories APK DEX/native libraries, extracts bounded ASCII
strings, and maps ELF symbol VAs to file offsets only through file-backed
PT_LOAD segments. pyelftools and Capstone are optional. Large targets are
streamed; strings and symbol output have explicit caps.

For ELF ET_DYN shared objects, report image-relative values and file offsets
separately. Do not invent a runtime VA or load bias. For stripped binaries,
the local inspector cannot recover semantic function names; use remote Ghidra.

## Remote Ghidra (x86_64 GitHub runner)

Run **Actions → REA remote Ghidra analysis → Run workflow**. Supply a
credential-free public HTTPS URL for the target, optional SHA-256, and a
function limit (1–1000). The workflow downloads at most 2 GiB, verifies the
checksum when supplied, uses Java 25 + Ghidra 12.2, and uploads a short-lived
evidence bundle containing triage, Ghidra function decompilations, and a
manifest. Do not place private URLs containing credentials in workflow inputs.

The workflow is manually dispatched; it does not execute on pull requests or
on every push. GitHub Actions artifacts are retained for 14 days. Large or
private targets should be hosted in a private workflow-accessible storage
system in a future integration rather than embedding credentials in source.

## Evidence contract

Every result is tied to SHA-256 and file size. Ghidra entry addresses are
image addresses, not runtime process addresses. The evidence bundle must not
be interpreted as proof of a runtime load address. APK inventory is not
equivalent to full Java/Dex decompilation; JADX integration remains a separate
provider capability. IL2CPP names require the matching global-metadata.dat and
must never be guessed from native code alone.
