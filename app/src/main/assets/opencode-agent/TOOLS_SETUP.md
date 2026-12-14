# RE toolchain on this device (OpenCode Termux)

Everything lives in `/data/data/dev.opencode.termux/files/projects/tools`.

## Why things are unusual

- The app runs as `untrusted_app` on Android with SELinux enforcing and a
  modern target SDK: executing ELF binaries from the app data dir is denied,
  and anonymous executable memory is denied (W^X).
- The bundled Alpine rootfs (via proot, reached through `bash`) has the native
  Linux tools. A stock musl JVM cannot run there for the same exec-memory
  reason.
- The Android-patched Termux OpenJDK uses memfd-backed code cache, which is
  allowed. It is started through `/system/bin/linker64`, which maps the binary
  instead of `exec`'ing it. `bash` and `javac` run the same way.

## Java

- Prefix: `tools/tx/prefix` (Termux aarch64 debs extracted, no dpkg needed)
- JDK: `tools/tx/prefix/usr/lib/jvm/java-25-openjdk` (Java 25, full JDK)
- Launcher: `sh tools/tx/java -version`
  (sets `LD_LIBRARY_PATH`, `HOME`, `-Djava.io.tmpdir`, runs via `linker64`)

## Java-based RE tools

| Tool | Invocation |
|---|---|
| apktool 3.0.3 | `sh tools/tx/apktool d <apk> -o <dir> -f` |
| jadx 1.5.7 | `sh tools/tx/jadx -d <outdir> --no-res -j 4 <apk-or-dex>` |
| dex2jar 2.4 | `sh tools/tx/dex2jar <classes.dex> -o out.jar` |

All three verified against a real APK (decode to smali/resources, 1810 Java
files, dex → jar). apktool can decode but not rebuild APKs here because
`aapt`/`aapt2` binaries cannot be exec'd from the data dir.

## Native tools (inside the Alpine rootfs)

Run via `bash -c '...'`:

- radare2 6.2.6 + **r2ghidra** (`pdg` = Ghidra decompiler pseudo-C)
  - plugins at `/home/opencode/.local/share/radare2/plugins`
- gdb, strace, file, elfutils (`readelf`, `eu-*`), patchelf, upx, yara, openssl,
  bison, flex, gcc/g++, make, cmake, meson, ninja

Example: `bash -c 'r2 -A -q -c "aaa; afl; s <addr>; pdg" /path/to/lib.so'`

## Ghidra 12.2 (works, including the decompiler)

- Install: `tools/ghidra`
- Wrapper: `sh tools/ghidra-headless.sh <AnalyzeHeadless args...>`
  e.g. `sh tools/ghidra-headless.sh tools/ghidra_proj myproj -import tools/sample-wget -deleteProject`

How it is wired (important if anything is ever reset):

1. `support/launch.sh` was patched: `jrun()` runs the Termux JDK 25 via
   `linker64`; the JDK lookup/LaunchSupport validation is stubbed because it
   tries to exec the JDK binary.
2. The VM arg `-Djdk.lang.Process.launchMechanism=FORK` is required: the JDK's
   `jspawnhelper` cannot be exec'd either.
3. Ghidra ships its native decompiler only for x86_64. The aarch64 binary was
   built from the matching `Ghidra_12.2_build` source
   (`tools/ghidra-src`, sparse checkout) into
   `tools/ghidra/Ghidra/Features/Decompiler/os/linux_arm_64/decompile`.
4. Ghidra launches the decompiler as a subprocess, which SELinux also blocks.
   `ghidra/app/decompiler/DecompileProcess.class` in
   `Ghidra/Features/Decompiler/lib/Decompiler.jar` was patched to exec
   `<app-data>/files/bin/bash -c 'exec /root/decompile'` instead. The proot
   shim is exec-allowed (it lives in the APK lib dir), and the decompiler runs
   natively inside the Alpine guest.
5. `/root/decompile` (inside the rootfs at `files/linux/rootfs`) is the
   decompiler build, and `/data/data` inside that rootfs is a symlink to
   `/data/user/0` so Ghidra's absolute sleigh-spec paths resolve.
6. A patched copy of `DecompileProcess.java` is kept in `tools/ghidra-src`.

Verified: headless import, full auto-analysis, and a post-script that
decompiled functions to C (`int _init(EVP_PKEY_CTX *ctx) { ... }`).

## REA MCP

The REA server provides provider-backed tools (`binary_overview`,
`list_procedures`, `analyze_function`, `procedure_pseudo_code`,
`procedure_references`, `batch_decompile`, `inspect_android_package`, ...).
Use those when local tooling is unavailable or for cross-checking counts.
