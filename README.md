# OpenCode Termux

[![Android CI](https://github.com/lionell1223/opencode-termux-app/actions/workflows/android.yml/badge.svg)](https://github.com/lionell1223/opencode-termux-app/actions/workflows/android.yml)

Repository: <https://github.com/lionell1223/opencode-termux-app>

OpenCode Termux is an Android app that runs the native Android/aarch64
[OpenCode](https://github.com/anomalyco/opencode) terminal UI inside an embedded
Termux-style terminal. The default path does not require the Termux app, PRoot,
a Linux distribution, or root.

The app is arm64-only and currently ships as a debug APK. It is an independent
project, not an official Termux or OpenCode release.

## Status

- The Gradle debug APK builds locally and contains the verified native payloads.
- The bundled OpenCode executable starts successfully in a PTY on the build host.
- Installing and exercising the APK on a physical Android device is still
  pending, because the build environment cannot install packages through its
  Android package manager. See [docs/VALIDATION.md](docs/VALIDATION.md).
- CI builds a debug APK for every push to `main` and publishes an artifact.
  The initial CI build has passed; see the Actions tab.
- A full OpenCode source build is not part of CI. The default build uses a
  pinned, checksum-verified upstream release package; see
  [docs/BUILDING_OPENCODE.md](docs/BUILDING_OPENCODE.md).

## What it does

- Opens a terminal with the Termux terminal emulator and view modules.
- Launches the native OpenCode TUI as the terminal process using
  `libopencode.so --standalone`.
- Loads the companion `libopencode-crhandler.so` through
  `LD_LIBRARY_PATH`, directly from `applicationInfo.nativeLibraryDir`.
- Uses app-private `HOME`, `TMPDIR`, XDG directories, project directory, and
  environment. It does not need shared storage access.
- Provides an Android shell fallback, diagnostics, restart, selectable/copyable
  terminal text, clipboard paste, extra keys, and font-size controls.
- Turns on `FLAG_KEEP_SCREEN_ON` while a terminal is open.

## Requirements

- Android 9 (API 28) or newer is recommended. The app installs on API 26, but
  the pinned OpenCode 2.3.2 build targets API 28 and may fail on older devices;
  the app shows a warning and a shell fallback.
- An arm64-v8a Android device.
- Roughly 500 MB of free app storage, because the APK contains a compressed
  348 MB executable that is extracted into `nativeLibraryDir` at install time.
- Internet access for OpenCode model/API traffic.
- No Termux installation and no root for the native launch path.

## Install

Download `opencode-termux-debug-apk` from a GitHub Actions run, or download the
APK from a tagged release. The APK is debug-signed, so Android will show the
usual sideloading warning:

```bash
adb install -r app-debug.apk
```

The native binary is large; installation can take a while. If Android rejects
the install for space, free storage and retry.

## Architecture

```text
MainActivity
  |  status, diagnostics, explicit shell fallback
  v
TerminalActivity
  |  TerminalView + Termux TerminalSession (libtermux.so)
  |  PTY, IME, extra keys, copy/paste
  v
$nativeLibraryDir/libopencode.so --standalone
  |  private HOME / TMPDIR / XDG / projects cwd
  |  LD_LIBRARY_PATH=$nativeLibraryDir
  v
$nativeLibraryDir/libopencode-crhandler.so
```

`libopencode.so` is packaged as an Android native library with
`android:extractNativeLibs` / `useLegacyPackaging` semantics. Android extracts
it into the app's native library directory, which remains executable under
modern W^X restrictions. The app does not copy or execute a binary from its
writable data directory.

More detail: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Native payload provenance

The app currently pins:

| Item | Value |
| --- | --- |
| Upstream | `Hope2333/opencode-termux` |
| Release | `Push261128` |
| OpenCode version | `2.3.2` |
| Package | `opencode_2.3.2_aarch64.deb` |
| Release URL | <https://github.com/Hope2333/opencode-termux/releases/download/Push261128/opencode_2.3.2_aarch64.deb> |
| Executable SHA-256 | `73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907` |
| Executable size | 347,993,760 bytes |
| Shim SHA-256 | `33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5` |
| Shim size | 8,384 bytes |

`scripts/build-opencode-android.sh` downloads the package, verifies its SHA-256,
extracts it with `dpkg-deb` or `ar`, verifies both output checksums, and installs
them as:

- `app/src/main/jniLibs/arm64-v8a/libopencode.so`
- `app/src/main/jniLibs/arm64-v8a/libopencode-crhandler.so`

The executable is approximately 348 MB. It is deliberately not committed to git
because it exceeds GitHub's 100 MB per-file limit. CI downloads and verifies it
on every clean build, then verifies the binaries again inside the final APK with
`scripts/verify-debug-apk.sh`.

The terminal JNI library `libtermux.so` is committed separately. It comes from
official Termux `v0.118.3`; see [third_party/README.md](third_party/README.md)
for provenance and the 16 KB page-size caveat.

## Build locally

Prerequisites: JDK 17, Android SDK platform 34, Android build-tools 34.0.0,
network access, and enough disk space for the 348 MB payload and the APK. No NDK
is required for the default build.

```bash
cp local.properties.example local.properties   # or set ANDROID_HOME
./scripts/build-opencode-android.sh
./gradlew assembleDebug
./scripts/verify-debug-apk.sh app/build/outputs/apk/debug/app-debug.apk
```

Gradle invokes `scripts/build-opencode-android.sh` automatically through the
`prepareOpenCodeBinary` task, so the explicit script invocation is optional but
useful for seeing checksum/provenance failures before Gradle starts.

`local.properties` is ignored and must point at the SDK:

```properties
sdk.dir=/path/to/android-sdk
```

On an aarch64 Linux/PRoot build host, AGP's default `aapt2` from Maven is an
x86-64 binary and may not execute. Supply an aarch64 `aapt2` explicitly:

```bash
./gradlew assembleDebug \
  -Pandroid.aapt2FromMavenOverride=/path/to/android-tools/build-tools/aapt2
```

This override is not needed on the x86-64 GitHub Actions runner.

## Runtime environment

The app sets these variables for OpenCode and the fallback shell:

```text
HOME=$filesDir/home
TMPDIR=$cacheDir/tmp
XDG_CONFIG_HOME=$HOME/.config
XDG_DATA_HOME=$HOME/.local/share
XDG_STATE_HOME=$HOME/.local/state
XDG_CACHE_HOME=$HOME/.cache
XDG_RUNTIME_DIR=$cacheDir/run
TERM=xterm-256color
COLORTERM=truecolor
PATH=$nativeLibraryDir:$filesDir/bin:/system/bin
LD_LIBRARY_PATH=$nativeLibraryDir
LANG=C.UTF-8
LC_ALL=C.UTF-8
SHELL=/system/bin/sh
```

The OpenCode process starts in `$filesDir/projects` and receives
`--standalone`. `--standalone` is required by the pinned build; without it the
process prints `Starting background server...` and does not start the TUI.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Building the native OpenCode payload](docs/BUILDING_OPENCODE.md)
- [PRoot fallback decision and trade-offs](docs/FALLBACK_PROROOT.md)
- [Validation status](docs/VALIDATION.md)
- [Third-party provenance and licenses](third_party/README.md)

## Known limitations

- The APK is debug-signed, not a Play Store or production-signed release.
- Native OpenCode is only supplied for arm64-v8a.
- The pinned OpenCode build is a snapshot; updating it means updating the
  checksums and re-running validation.
- A 16 KB page-size Android device is not validated. The vendored Termux JNI
  library is 4 KB-page aligned. The OpenCode payload and shim are 16 KB-aligned.
- The native source build is not reproducible in ordinary CI; it requires a
  Termux arm64 toolchain and substantial compute. See the build issue tracker and
  [docs/BUILDING_OPENCODE.md](docs/BUILDING_OPENCODE.md).
- The app does not bundle a PRoot fallback. The native path is the default and
  was exercised on the build host; if an OEM blocks native-library execution,
  the app's shell fallback and diagnostics remain available. The decision is
  documented in [docs/FALLBACK_PROROOT.md](docs/FALLBACK_PROROOT.md).
- Terminal sessions are owned by `TerminalActivity`; background sessions are not
  provided as a service.
- Some terminals/keyboards do not expose all modifier combinations. The extra
  key row covers common keys, and Ctrl/Alt toggles affect keyboard input.

## Security and privacy

- No GitHub token, signing key, or API credential is stored in the repository or
  in the APK.
- The app does not enable backups (`android:allowBackup="false"`).
- OpenCode configuration, credentials, history, and projects live under the
  app's private data directory.
- The app requests only `INTERNET`; it does not request shared-storage access.
- The binary is pinned and checked twice: package download and installed APK.
- The parser and terminal are third-party code; review the licenses and source
  before relying on the app for sensitive work.

## License

This application is licensed under **GPL-3.0-only**. See [LICENSE](LICENSE).

The embedded Termux terminal modules are used under their upstream
Apache-2.0 exception; Termux itself is GPL-3.0. OpenCode and the
Hope2333/opencode-termux packaging are MIT-licensed. See [NOTICE](NOTICE) and
[third_party/](third_party/) for the full attribution and license texts.

OpenCode Termux is not affiliated with Termux, OpenCode, Hope2333, or FluxLinux.
