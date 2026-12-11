# Validation status

## Performed in the build environment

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
- Built the complete debug APK locally with Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21,
  Java 17, compileSdk 34. Local APK SHA-256:
  `363dbbb2ca8686d9037081d6b5be376b60c60f03b5ac69db5c667d0513b55251`
  (125 MB debug APK).
- Ran `lintDebug` successfully after fixing the API-26-incompatible
  `windowLightNavigationBar` style item. No lint errors remain; warnings are
  advisory (orientation restriction, overdraw, RTL margins, icon monochrome tag,
  and data-extraction rules).
- Verified the debug APK entries and checksums for:
  - `lib/arm64-v8a/libopencode.so`
  - `lib/arm64-v8a/libopencode-crhandler.so`
  - `lib/arm64-v8a/libtermux.so`
- The public GitHub Actions `Android CI` workflow ran successfully on commit
  `dd969d59a6824d7692bf0afe4f54ee0539ca783b`, built the APK, verified its native
  payload, and uploaded it as the `opencode-termux-debug-apk` artifact.

## Not yet performed

- Installation on a physical Android device or emulator from this environment.
  The available `/system/bin/pm` runs as an unprivileged app UID under PRoot and
  package installation is denied by `INTERACT_ACROSS_USERS_FULL`. No adb device
  is connected.
- First-run UI verification, keyboard behavior, clipboard behavior, OEM W^X
  behavior, and OpenCode API/login flow on a device.
- 16 KB page-size device testing.
- Android 8.0/8.1 (API 26/27) behavior. The native OpenCode build targets API 28.

## Acceptance checks for a device run

1. Install the debug APK and open it.
2. Confirm the diagnostics panel shows the expected `nativeLibraryDir`, binary
   size (347,993,760 bytes), and shim size (8,384 bytes).
3. Confirm the terminal title becomes OpenCode and the TUI is interactive.
4. Run a non-destructive command or open the model picker and verify input.
5. Exercise Ctrl+C, paste, selection copy, extra keys, font sizing, restart, and
   the Android shell fallback.
6. Rotate/resume the activity and confirm the session remains usable.
7. Force-stop and relaunch; confirm the app recreates its private directories.
8. Capture logcat output for any `exec`, `linker`, or `W^X` failure and file an
   issue with the diagnostics text.
