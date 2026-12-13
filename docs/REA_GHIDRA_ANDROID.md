# Optional standalone Ghidra on Android ARM64 + PRoot

## Purpose and status

The primary local Android decompiler in this project is radare2 + native
r2ghidra. It uses a native C++ decompiler engine and does not start a JVM.
Full Ghidra remains available through the x86_64 GitHub Actions workflow.

This guide preserves the optional manual standalone-Ghidra notes from the
supplied REA archive. It is not part of the automatic bootstrap and is not a
claim that every Android ROM/PRoot combination can run HotSpot. The archive
reports that OpenJDK 11 and 17 started in its tested rootfs while OpenJDK 21
failed with an executable-memory mapping error. Your current device/rootfs
may behave differently; test `java -version` before attempting this route.

## 1. Check the local JDK matrix

The supplied notes report this compatibility mapping:

| JDK | Ghidra versions in the supplied notes | Device observation in the archive |
|---|---|---|
| 21 | 11.3–12.x | HotSpot failed under the tested PRoot W^X policy |
| 17 | 10.3–11.2.x | Started; Ghidra 10.4 was tested |
| 11 | 10.0–10.2 | Started |

These are historical observations, not universal compatibility guarantees.
Ghidra's own release requirements take precedence. Check the installed runtime:

```sh
for j in /usr/lib/jvm/java-*-openjdk/bin/java; do
  [ -x "$j" ] || continue
  echo "== $j"
  "$j" -version 2>&1 | head -2
done
```

If Java cannot start in the current PRoot, stop here and use local r2ghidra
or remote Ghidra Actions. Do not repeatedly retry a JVM that aborts.

## 2. Optional install and launch

Inside the PRoot guest, install only a JDK that actually starts and matches
the selected Ghidra release. For the archive's Ghidra 10.4 / JDK 17 test:

```sh
apk add openjdk17 fontconfig ttf-dejavu
java -version
```

Download the official Ghidra release from the
[NSA Ghidra releases](https://github.com/NationalSecurityAgency/ghidra/releases)
page. Verify the archive checksum/signature where provided before extracting.
Do not use an unverified mirror.

If headless launch cannot find the JDK in a non-interactive shell, set
`JAVA_HOME` explicitly for that command/session. The supplied archive's
Ghidra 10.4 example used:

```sh
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
export PATH="$JAVA_HOME/bin:$PATH"
"$GHIDRA_INSTALL_DIR/support/analyzeHeadless"
```

Avoid editing a vendor launcher in place unless necessary. Prefer a wrapper
script or a documented patch so updates do not silently overwrite local
changes.

## 3. ARM64 decompiler availability

The supplied archive reports that its official Ghidra package lacked the
Linux ARM64 native decompiler executable and that it built the decompiler from
the matching Ghidra source tree. That is a manual, version-sensitive build;
it is not required for the app's r2ghidra path.

Only attempt a source build when:
- Java and the selected Ghidra release already pass the launch test.
- The exact Ghidra source tag matches the installed distribution.
- The required compiler/build dependencies are available.
- There is sufficient free storage and memory.
- You are prepared to keep the generated binary outside the app's managed
  bootstrap paths and revalidate it after every Ghidra update.

The archive lists a C++ compiler, make, bison, and flex as build prerequisites.
For the exact matching source checkout, the documented build command is:

```sh
cd "$GHIDRA_SOURCE/Ghidra/Features/Decompiler/src/decompile/cpp"
make -j2 ARCH_TYPE= ghidra_opt
install -d "$GHIDRA_INSTALL_DIR/Ghidra/Features/Decompiler/os/linux_arm_64"
install -m 755 ghidra_opt "$GHIDRA_INSTALL_DIR/Ghidra/Features/Decompiler/os/linux_arm_64/decompile"
```

Verify the path expected by the selected Ghidra build before launching. Do not
copy a decompiler binary from a different Ghidra release or architecture.

## 4. Headless analysis and address conventions

The general headless invocation is:

```sh
"$GHIDRA_INSTALL_DIR/support/analyzeHeadless" \
  <project_dir> <project_name> \
  -import <authorized-target> -overwrite
```

Add scripts and post-scripts only when they are part of an authorized,
reproducible analysis. Keep the project directory separate from the original
sample.

Some ELF files are rebased by Ghidra to a non-zero image base. Record the
program image base and convert addresses explicitly. In a Ghidra script,
`toAddr(offset)` is an address in the current program's address space; do not
assume that a file VA and Ghidra image address are interchangeable.

## 5. Memory, fonts, and troubleshooting

The supplied archive reported a headless Fontconfig failure when fonts were
missing. Its tested remedy was installing Fontconfig and DejaVu fonts:

```sh
apk add fontconfig ttf-dejavu
```

| Symptom | Possible cause | Safe next step |
|---|---|---|
| Java fails with executable-memory mapping error | Android/PRoot W^X restriction | Stop local JVM attempts; use r2ghidra or remote Ghidra |
| Launcher prompts for JDK without a TTY | JDK discovery failed | Set a verified `JAVA_HOME` in the session |
| Unsupported class version | Ghidra/JDK mismatch | Select a supported pair from official release requirements |
| Fontconfig abort | Missing font configuration/fonts | Install Fontconfig and DejaVu fonts |
| No pseudocode | Missing/mismatched architecture decompiler | Use a matching official build or remote Ghidra |
| Function lookup misses | Image-base/address convention mismatch | Recheck program image base and address conversion |
| Process is killed | Memory pressure | Reduce analysis scope or use remote Actions |

## 6. Project recommendation

For routine Android PRoot use, keep the supported path simple:

1. Bootstrap REA.
2. Verify `r2` and `pdg`.
3. Use `rea-inspect` for triage.
4. Use `rea-decompile FILE ADDRESS` for local function pseudocode.
5. Use the remote Ghidra workflow for deeper analysis.

Standalone Ghidra is an optional manual experiment, not a bootstrap
requirement or a device-compatibility guarantee.
