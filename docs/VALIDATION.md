# Validation status

## Performed in the build environment

### Native OpenCode payload

- Downloaded the pinned `opencode_2.3.2_aarch64.deb` from the Hope2333 release.
- Verified the package SHA-256:
  `0f90b68ae3492ea7f1318e34f9d29a516a90c8d6a60a95c321e32b4fd226cedf`.
- Extracted the executable and companion shim and verified:
  - `73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907`
  - `33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5`
- Confirmed the executable is an ELF64 AArch64 `DYN` file with interpreter
  `/system/bin/linker64`.
- Ran `opencode --version` in a PTY as a Termux-like Android environment; it
  reported `opencode v2.3.2`.
- Ran the executable with `--standalone`; the OpenCode TUI started and emitted
  terminal output. Without `--standalone`, it printed
  `Starting background server...` and did not start the TUI.
- Confirmed the companion library is required: direct execution without
  `LD_LIBRARY_PATH` pointing at the payload directory failed to link with
  `library "libopencode-crhandler.so" not found`.

### PRoot Linux environment

- Downloaded Alpine Linux 3.25.0 aarch64 minirootfs and verified its SHA-256.
- Installed Python 3.14.11, pip 26.2.1, bash 5.3.9, nano 9.3, git 2.56.1,
  curl 8.23.0, coreutils and 52 dependent packages.
- Ran the packaged PRoot runtime from a native-library-style directory with
  `PROOT_LOADER` and `PROOT_TMP_DIR`; verified `python3`, `bash`, `.sh` script
  execution, and writes to a bind-mounted host directory.
- Verified pip installs a PyPI package with the bundled CA certificates and pip
  configuration (`cowsay` and `six` were used in disposable test homes).
- Verified the rootfs archive extracts with the production `RootfsArchive`
  JUnit test, including executable bits and absolute symlinks.
- Verified the final APK's PRoot runtime hashes, rootfs hash, rootfs size, and
  gzip integrity with `scripts/verify-debug-apk.sh`.
- The `--sysvipc` PRoot option caused a hang in the build-host kernel and was
  deliberately omitted.

### Dual runtime modes, Python bootstrap and process visibility (1.2.0)

- Added JVM unit tests for `RuntimeManager` backend selection (PRoot default,
  chroot only when root is requested **and** `su` exists, PRoot fallback
  otherwise), the chroot launch script (`/proc`, `/sys`, `/dev`, `/dev/pts` and
  storage binds, `hidepid=0` attempt, mount cleanup, no `setenforce`), the
  Python bootstrap script (`pkg`, `apt` and `apk` paths, curated packages,
  `python3 -m pip`), and the ADB/Shizuku process-listing command.
- `:app:testDebugUnitTest` covers rootfs extraction, PATH shims (including the
  missing-binary check), the `pkg`-to-`apk` mapping, chroot launch into
  `/home/opencode`, session-tab focus, pinch-zoom font steps, link extraction,
  dynamic `-w` and project binds, and the `/proc/net/tcp` port-owner parsing
  used for stale-server cleanup.
- Built the 1.2.0 debug APK locally and verified the native payloads, PRoot
  runtime, rootfs and notice assets with `scripts/verify-debug-apk.sh`.
- `:app:lintDebug` passes.

### Build

- Built the complete debug APK locally with Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21,
  Java 17, compileSdk 34. The 1.1.0 debug APK is approximately 160 MB.
- Ran `lintDebug`; no lint errors remain. Warnings are advisory (orientation
  restriction, overdraw, RTL margins, icon monochrome tag, data-extraction
  rules).
- Ran `:app:testDebugUnitTest` successfully.
- Verified debug APK entries and checksums for all native payloads, PRoot,
  rootfs, and license assets.
- The public GitHub Actions `Android CI` workflow built and uploaded the original
  1.0.0 APK. The 1.1.0 workflow runs after the feature commit.

### Shim dispatcher fixes (guestcmd.c)

- Reproduced on device: direct shim execution failed without host `PROOT_LOADER`
  and `PROOT_TMP_DIR`; the guest cwd was always `/home/opencode`; `wget`, `tar`,
  `unzip` and `vi` were falsely reported missing; an empty `OPENCODE_STORAGE`
  produced `can't sanitize binding ""` warnings.
- The rewritten dispatcher resolves guest executables inside the rootfs (absolute
  busybox symlinks included), maps `getcwd()` to the bound guest path, exports the
  proot host environment itself, creates the proot temp dir when the Android cache
  was cleared, and ignores empty storage.
- Verified with a 21-scenario harness comparing the old and new dispatcher inside
  the bundled rootfs (all pass); the final APK-level checks still require a device.

## Not yet performed

- Installation on a physical Android device or emulator from this environment.
  The available `/system/bin/pm` runs as an unprivileged app UID under PRoot and
  package installation is denied by `INTERACT_ACROSS_USERS_FULL`. No adb device
  is connected.
- First-run UI verification, keyboard behavior, clipboard behavior, OEM W^X
  behavior, and OpenCode API/login flow on a device.
- Android all-files access UI on Android 11+ and legacy storage permission on
  Android 10 and older.
- PRoot execution with a real app targetSdk 34 sandbox and its seccomp filter.
  W^X-safe shims now use a native dispatcher in `nativeLibraryDir` (see BUG 1 fix).
- 16 KB page-size device testing.
- Android 8.0/8.1 (API 26/27) behavior. The native OpenCode build targets API 28.
- Real `su`/chroot root mode, `hidepid=0` remounting and SELinux behavior on a
  rooted device. These need real root and a device; they are not run in CI.
- `rish`/Shizuku and ADB process listing on a device.
- The Python bootstrap end to end (`python3`, pycryptodome, requests, numpy,
  pandas) inside the Android app. The script verifies its own imports when run;
  CI cannot execute aarch64 guest binaries.

## Acceptance checks for a device run

1. Install the debug APK and open it.
2. Confirm diagnostics show the expected `nativeLibraryDir`, binary size
   (347,993,760 bytes), shim size (8,384 bytes), PRoot runtime, and rootfs.
3. Confirm the terminal title becomes OpenCode and the TUI is interactive.
4. Run a non-destructive command or open the model picker and verify input.
5. Exercise Ctrl+C, paste, selection copy, extra keys, font sizing, restart, and
   the Android shell fallback.
6. Grant all-files access, open the Linux shell, and confirm `/sdcard` is
   readable and writable.
7. Run `python3 --version`, `pip install --user cowsay`, and a `.sh` script from
   `/sdcard`. Note: `/sdcard` is mounted `noexec`, so run scripts with
   `sh /sdcard/script.sh`, never `./script.sh` (which returns Permission denied).
8. Open `nano /sdcard/test.txt`, edit, save, and verify the file from another
   app.
9. Restart the Linux shell and confirm the rootfs is not re-extracted and the
   Python package remains installed.
10. Force-stop and relaunch; confirm the app recreates its private directories
    and reuses the installed rootfs.
11. Capture logcat output for any `exec`, `linker`, `PRoot`, or `W^X` failure and
    file an issue with the diagnostics text.
