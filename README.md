# OpenCode Termux

[![Android CI](https://github.com/lionell1223/opencode-termux-app/actions/workflows/android.yml/badge.svg)](https://github.com/lionell1223/opencode-termux-app/actions/workflows/android.yml)

Repository: <https://github.com/lionell1223/opencode-termux-app>

OpenCode Termux is an Android app that runs the native Android/aarch64
[OpenCode](https://github.com/anomalyco/opencode) terminal UI inside an embedded
Termux-style terminal. It also includes an optional PRoot-based Alpine Linux
environment with Python 3, pip, bash, nano, git and curl.

The app does not require the Termux app or root. It is arm64-only and currently
ships as a debug APK. It is an independent project, not an official Termux or
OpenCode release.

## Status

- Version 1.2.0 adds dual runtime modes (PRoot by default, real chroot when
  `su` is available), a one-command Python bootstrap, and ADB/Shizuku process
  listing. Version 1.1.0 added the embedded Linux environment, device file
  access, Python, shell-script execution and a terminal editor.
- The Gradle debug APK builds locally and contains the verified native payloads,
  PRoot runtime, Alpine rootfs and license/source notices.
- The native OpenCode executable, PRoot, Python, pip, bash, script execution and
  `/sdcard` bind were exercised on the aarch64 build host.
- Installing and exercising the APK on a physical Android device is still
  pending, because the build environment cannot install packages through its
  Android package manager. See [docs/VALIDATION.md](docs/VALIDATION.md).
- CI builds a debug APK for every push to `main` and publishes an artifact.
- A full OpenCode source build is not part of CI. The default build uses
  checksum-verified upstream payloads; see
  [docs/BUILDING_OPENCODE.md](docs/BUILDING_OPENCODE.md).
- 16 KB page-size devices and vendor-specific PRoot restrictions remain
  unvalidated; see [docs/VALIDATION.md](docs/VALIDATION.md).

## What it does

- Opens a terminal with the Termux terminal emulator and view modules.
- Launches the native OpenCode TUI as the terminal process using
  `libopencode.so --standalone`.
- Loads the companion `libopencode-crhandler.so` through
  `LD_LIBRARY_PATH`, directly from `applicationInfo.nativeLibraryDir`.
- Uses app-private `HOME`, `TMPDIR`, XDG directories, project directory, and
  environment.
- Provides an optional Linux shell and a dedicated Python REPL.
- Exposes Linux commands (`python3`, `pip`, `pkg`, `bash`, `git`, ...) on
  OpenCode's PATH as PRoot-backed shims, so OpenCode and the AI can use the
  Linux environment from the normal shell without opening a separate session.
- Provides a Termux-style `pkg` front-end inside the Linux environment, backed
  by Alpine's `apk` (a compatibility shim, not the real Termux manager).
- Includes Python 3.14, pip, bash, nano, git, curl, coreutils and common
  shell tools inside an Alpine Linux 3.25 rootfs.
- Mounts shared storage at `/sdcard` (and `/mnt/sdcard`) when all-files access
  is granted. Python scripts, `.sh` scripts and nano can then work directly on
  device files.
- Provides an Android shell fallback, diagnostics, restart, selectable/copyable
  terminal text, clipboard paste, extra keys, and font-size controls.
- Turns on `FLAG_KEEP_SCREEN_ON` while a terminal is open.

## Development environment features

| Capability | Non-root mode (PRoot, default) | Root mode (chroot, opt-in) | Termux-native path |
| --- | --- | --- | --- |
| POSIX shell (`sh`/`bash`) | Yes | Yes | Yes |
| Python 3, pip, venv | Yes | Yes | Yes |
| pycryptodome and curated packages | Yes, via bootstrap | Yes, via bootstrap | Yes, via bootstrap |
| Package manager | `apk` (bundled Alpine) or `apt` (Debian/Ubuntu rootfs) | same | `pkg` |
| Common build tools | `build-base`, clang, cmake, git | same | clang, cmake, ninja, git |
| Full process listing (`ps -A`) | ADB or Shizuku (`rish`) | Yes, chroot `/proc` with `hidepid=0` | ADB or Shizuku |
| Real privileges | No (simulated uid 0) | Yes (`su`) | No |

### Python and package commands

Termux-native path:

```sh
pkg update && pkg upgrade -y
pkg install python python-pip clang cmake ninja git -y
python3 -m pip install --upgrade pip setuptools
python3 -m pip install pycryptodome
```

Debian/Ubuntu container path (PRoot or chroot):

```sh
apt update
apt install -y python3 python3-pip python3-venv build-essential git clang cmake
python3 -m pip install --upgrade pip
python3 -m pip install pycryptodome
```

The bundled Alpine rootfs uses `apk`:

```sh
apk update
apk add python3 py3-pip python3-dev build-base git clang cmake
python3 -m pip install --upgrade pip
python3 -m pip install pycryptodome
```

Or tap **Bootstrap Python + packages**. It detects `pkg`, `apt-get` or `apk`,
then installs `requests, pycryptodome, cryptography, beautifulsoup4, numpy,
pandas, python-dotenv` with `python3 -m pip` and verifies the interpreter,
`Crypto` and `requests` imports.

From the OpenCode shell, the `pkg` shim maps common Termux names to Alpine
packages, for example `pkg install python` runs `apk add python3` and
`pkg install python-pip` runs `apk add py3-pip`. Unknown names are passed
through unchanged.

## Requirements

- Android 9 (API 28) or newer is recommended. The app installs on API 26, but
  the pinned OpenCode 2.3.2 build targets API 28 and may fail on older devices;
  the app shows a warning and a shell fallback.
- An arm64-v8a Android device.
- Roughly 700 MB of free app storage: the APK contains a compressed 348 MB
  OpenCode executable plus a 31 MB compressed Linux rootfs. At install/first
  use they expand to roughly 348 MB and 89 MB respectively.
- Internet access for OpenCode model/API traffic and for installing Python
  packages.
- Shared-storage access is optional. OpenCode and the Linux shell still work
  without it; `/sdcard` is mounted only after the user grants file access.
- No Termux installation and no root are required.

## Install

Download `opencode-termux-debug-apk` from a GitHub Actions run, or download the
APK from a tagged release. The APK is debug-signed, so Android will show the
usual sideloading warning:

```bash
adb install -r app-debug.apk
```

The binary is large; installation can take a while. If Android rejects the
install for space, free storage and retry.

## First use

1. Launch the app and let it open OpenCode, or return to the main screen.
2. Optional: tap **Grant file access for /sdcard** and enable all-files access
   for OpenCode Termux in system settings. On Android 10 and older, grant the
   storage runtime permission instead.
3. Tap **Open Linux shell (Python/nano)**. The first launch extracts the bundled
   rootfs into private app storage; later launches reuse it.
4. Try:

```sh
python3 --version
python3
pip install requests
bash /sdcard/Download/example.sh
nano /sdcard/Download/notes.txt
```

The Linux shell starts in `/home/opencode`. The user-writable home is private to
the app; `/sdcard` is the shared device storage. Python packages install into
`/home/opencode/.local` by default.

The terminal menu also provides **Python REPL**, **Open Linux shell**, **Open
Android shell**, **Grant file access**, diagnostics and terminal settings.

## Android file access

The manifest declares:

- `INTERNET`
- `MANAGE_EXTERNAL_STORAGE` for Android 11+
- `READ_EXTERNAL_STORAGE` and `WRITE_EXTERNAL_STORAGE` for Android 10 and older
- `requestLegacyExternalStorage="true"` for Android 10 compatibility

All-files access is a powerful, restricted permission. Google Play restricts its
use; this project is distributed as a debug/sideload APK. You can revoke access
from system settings at any time.

The Linux environment binds the granted shared-storage directory into the guest
at `/sdcard` and `/mnt/sdcard`. If access is denied, the bind is omitted and the
app shows a warning; Linux still works with private storage.

## Architecture

```text
MainActivity
  |  status, storage permission, diagnostics
  v
TerminalActivity
  |  TerminalView + Termux TerminalSession (libtermux.so)
  |  PTY, IME, extra keys, copy/paste
  |
  +--> $nativeLibraryDir/libopencode.so --standalone
  |      private HOME / TMPDIR / XDG / projects cwd
  |      LD_LIBRARY_PATH=$nativeLibraryDir
  |      $nativeLibraryDir/libopencode-crhandler.so
  |
  +--> $nativeLibraryDir/libproot.so
         --kill-on-exit --link2symlink -0
         -r $filesDir/linux/rootfs
         -w /home/opencode
         -b /sdcard:/sdcard (when granted)
         /bin/bash -l   or   /usr/bin/python3
           |
           +--> PRoot loader from $nativeLibraryDir/libproot-loader.so
                maps and runs Alpine/musl guest binaries itself
```

`libopencode.so` and the PRoot runtime are packaged as Android native libraries
with `android:extractNativeLibs` / `useLegacyPackaging` semantics. Android
extracts them into the app's native library directory, which remains executable
under modern W^X restrictions. Guest binaries are executed by the PRoot loader
from the rootfs; the kernel does not `execve()` them from writable app data.

More detail: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Bundled payload provenance

### OpenCode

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

The executable is deliberately not committed to git because it exceeds GitHub's
100 MB per-file limit. `scripts/build-opencode-android.sh` downloads the
package, verifies its SHA-256, extracts it, verifies both output checksums, and
installs the binaries into `jniLibs` during the build.

### PRoot runtime

| Item | Value |
| --- | --- |
| PRoot | Termux `proot` 5.1.107.105, GPL-2.0-or-later |
| PRoot loader | Termux PRoot loader, GPL-2.0-or-later |
| talloc | 2.5.0, LGPL-3.0-or-later |
| libandroid-shmem | Termux build, BSD-3-Clause |
| PRoot SHA-256 | `b99d6ced96aecf15783a30f4be73bf28addc7973757f280fb9c04507d8325b3d` |
| Loader SHA-256 | `1da54355333cca3fb6ee10e3b82a24df24fb230c99241ce83809bf9e240609b5` |
| talloc SHA-256 | `742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309` |
| libandroid-shmem SHA-256 | `84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731` |

PRoot's `DT_NEEDED` talloc entry and `DT_RUNPATH` were adjusted for native
library packaging. Details: [third_party/proot/README.md](third_party/proot/README.md).

### Alpine Linux rootfs

| Item | Value |
| --- | --- |
| Distribution | Alpine Linux 3.25.0 aarch64 minirootfs |
| Rootfs archive | `app/src/main/assets/linux-rootfs.tar.gz.bin` |
| Rootfs SHA-256 | `171ddbaed7922f95cc79792de64289f77f77e08b4f8d76cc078f32ce3f2d88ea` |
| Rootfs size | 31,679,063 bytes compressed, about 89 MB installed |
| Included tools | Python 3.14, pip, bash, nano, git, curl, coreutils, busybox |
| Package manifest | [third_party/linux-rootfs/PACKAGES.txt](third_party/linux-rootfs/PACKAGES.txt) |

The `.bin` suffix prevents Android Gradle Plugin from automatically
decompressing the gzip archive during packaging. Details and regeneration
instructions: [third_party/linux-rootfs/README.md](third_party/linux-rootfs/README.md).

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

On an aarch64 Android/PRoot build host, AGP's default `aapt2` from Maven is an
x86-64 binary and may not execute. Supply an aarch64 `aapt2` explicitly:

```bash
./gradlew assembleDebug \
  -Pandroid.aapt2FromMavenOverride=/path/to/android-tools/build-tools/aapt2
```

This override is not needed on the x86-64 GitHub Actions runner.

Run the rootfs extraction test and lint locally:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

## Runtime environment

The native OpenCode/shell path sets:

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
`--standalone`. Without `--standalone` the pinned build prints
`Starting background server...` and does not start the TUI.

The Linux path additionally sets `PROOT_LOADER`, `PROOT_TMP_DIR`, guest
`HOME=/home/opencode`, guest `PATH`, `PIP_BREAK_SYSTEM_PACKAGES=1` and
`SSL_CERT_FILE`. It runs with `--kill-on-exit --link2symlink -0`, binds `/dev`,
`/proc` and `/sys`, and optionally binds shared storage at `/sdcard` and
`/mnt/sdcard`.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Building the native OpenCode payload](docs/BUILDING_OPENCODE.md)
- [PRoot Linux environment](docs/LINUX_ENVIRONMENT.md)
- [Process visibility (ADB/Shizuku/root)](docs/PROCESS_VISIBILITY.md)
- [Validation status](docs/VALIDATION.md)
- [Third-party provenance and licenses](third_party/README.md)
- [Bundled Linux rootfs](third_party/linux-rootfs/README.md)
- [Bundled PRoot runtime](third_party/proot/README.md)

## Known Issues & Fixes

- **Fresh install reported "Linux rootfs is incomplete after extraction; missing: bin/sh".**
  Root cause: the bundled Alpine rootfs ships `bin/sh -> /bin/busybox`, an
  absolute symlink whose target only resolves inside PRoot. The installer and
  the command shims checked `bin/sh` with `File.exists()` / `[ -x ]` on the
  Android host, which followed the symlink to a nonexistent `/bin/busybox` and
  aborted the install. Fixed by checking the regular executable `bin/busybox`
  for readiness and by testing guest entries with
  `Files.exists(path, LinkOption.NOFOLLOW_LINKS)` so absolute guest symlinks are
  accepted at install time.
- **Rootfs installation was tied to the Activity lifecycle and was cancelled on
  `onDestroy()`.** Fixed: extraction runs in a process-scoped `LinuxInstaller`
  executor, state and last error are persisted in
  `shared_prefs/linux_install`, and a persisted `running` state after a restart
  is retried.
- **DNS was not configured inside PRoot**, so `apk update`, `pip install` and
  `curl` failed after install. Fixed: `prepare()` writes
  `rootfs/etc/resolv.conf` from Android DNS (`net.dns1`/`net.dns2`) with
  `1.1.1.1` and `8.8.8.8` fallback, and sets `SSL_CERT_FILE`.
- **Rootfs extraction rejected absolute symlinks** (for example under
  `/etc/ssl/certs`) and deleted staging on hard-link ordering issues. Fixed:
  containment is checked lexically without resolving symlinks, absolute symlink
  targets are preserved, late hard-link targets are deferred to a second pass,
  and devices/FIFOs are skipped.

## Known limitations

- The APK is debug-signed, not a Play Store or production-signed release.
- All-files access is restricted by Google Play policy; this project is intended
  for sideloading/debug use.
- Native OpenCode is only supplied for arm64-v8a.
- The pinned OpenCode build is a snapshot; updating it means updating the
  checksums and re-running validation.
- The Linux environment is PRoot, not a security sandbox. Guest root is faked
  by user-space emulation and shares the Android app's UID and kernel. Do not
  treat it as isolation from the host app.
- Android mounts `/proc` with `hidepid=2`. Inside PRoot you normally see only
  this app's/container's processes. PRoot's simulated root cannot bypass that.
  Use ADB (`adb shell ps -A`), Shizuku (`rish -c 'ps -A'`), or root mode.
- ADB and Shizuku are **not root**. They grant the `shell` user's visibility.
- Root mode requires `su` and gives everything you run full device access. It is
  opt-in for a reason; disable it when you do not need it.
- SELinux may block bind mounts or the `hidepid=0` remount in root mode. The app
  reports a clear error and never runs `setenforce 0`.
- `python3 -m venv` may need `python3-venv` (apt) or `py3-pip` (Alpine) before it
  works. The bootstrap installs them where the package manager provides them.
- PATH shims (`python3`, `pkg`, `bash`, ...) execute through PRoot, so they are
  slower than native binaries and need the Linux rootfs. The rootfs is extracted
  in the background on first app start; until then the shims print an
  instruction instead of running.
- The `pkg` shim is a best-effort Termux compatibility layer over `apk`. Only a
  subset of Termux package names are mapped; everything else is passed through.

## Troubleshooting

- **"Managed service port 49374 ... already in use"**: the app stops stale
  OpenCode servers that it owns before launch. If the message persists, another
  instance or app holds the port; close it or run
  `opencode service set port <free-port>` in the terminal.
- **`python` or `pkg` not found in the OpenCode shell**: wait for the first-run
  rootfs extraction, or open the Linux shell once. Shims are generated in
  `$filesDir/bin` and `$filesDir/usr/bin`.
- **Root mode toggle is greyed out**: `su` was not detected. PRoot still works
  with simulated root, but cannot bypass `hidepid=2` or change SELinux.
- Some OEM kernels or app-seccomp configurations may restrict PRoot. The app
  includes an Android shell fallback and diagnostics.
- The Linux rootfs is extracted from a 31 MB asset and needs about 89 MB. First
  use takes several seconds.
- Packages that need a C compiler may require `apk add build-base` inside the
  Linux environment. Many PyPI packages with prebuilt wheels install directly.
- Updating the bundled rootfs version replaces the private Linux rootfs. Keep
  important scripts and projects on `/sdcard` or back them up.
- A 16 KB page-size Android device is not validated. The vendored Termux JNI
  library is 4 KB-page aligned. The OpenCode payload and shim are 16 KB-aligned.
- The native OpenCode source build is not reproducible in ordinary CI; it
  requires a Termux arm64 toolchain and substantial compute.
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
- Shared storage is mounted only after the user grants all-files access. The
  permission can be revoked from system settings.
- The PRoot guest is not a security boundary. Programs run with the same Android
  app UID as OpenCode and the terminal.
- Root mode is a real root shell. Anything you run there can modify the device,
  including system partitions. The app itself never escalates privileges: it only
  uses `su` when you explicitly enable Root mode on a device where `su` exists.
- ADB wireless debugging and Shizuku expose powerful debugging interfaces. Turn
  them off when you are done, and never pair with an untrusted computer.
- The native binaries, PRoot runtime and rootfs are pinned and checked during
  build/APK verification. The rootfs is unsigned package data; only install APKs
  from sources you trust.
- The parser, terminal, PRoot and Linux userland are third-party code; review
  the licenses and source before relying on the app for sensitive work.

## License

This application is licensed under **GPL-3.0-only**. See [LICENSE](LICENSE).

The embedded Termux terminal modules are used under their upstream Apache-2.0
exception; Termux itself is GPL-3.0. OpenCode and the Hope2333/opencode-termux
packaging are MIT-licensed. PRoot is GPL-2.0-or-later. talloc is
LGPL-3.0-or-later. libandroid-shmem is BSD-3-Clause. The Alpine userland
includes packages under GPL, LGPL, MIT, BSD, Apache-2.0, MPL-2.0, PSF and other
licenses. See [NOTICE](NOTICE) and [third_party/](third_party/) for attribution,
license texts, package manifests and source links.

OpenCode Termux is not affiliated with Termux, OpenCode, Hope2333, FluxLinux,
Alpine Linux, PRoot, or the talloc project.
