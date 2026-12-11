# Architecture

## Components

### `:app`

- `SessionHost`: a foreground service that owns every `TerminalSession`.
  `TerminalActivity` is a view over that service. Back finishes the activity
  and leaves the processes running. One OpenCode session is reused; Linux and
  Android shells stack as tabs. The service restarts itself from
  `onTaskRemoved` when a session is still running.
- `MainActivity`: launcher, environment status, storage-permission control,
  diagnostics, About, and buttons to open OpenCode, the Linux shell, or the
  Android shell. It auto-opens OpenCode once after a fresh launch.
- `TerminalActivity`: owns one `TerminalSession` at a time and implements both
  `TerminalViewClient` and `TerminalSessionClient`. It handles the IME, extra
  keys, clipboard, font size, menus, error banners, storage prompts, Linux
  preparation, and diagnostics.
- `OpenCodeEnvironment`: creates the private directory layout and environment,
  locates the executable/shim in `applicationInfo.nativeLibraryDir`, checks ELF
  magic and executability, and prepares a convenience symlink in
  `$filesDir/bin/opencode`.
- `LinuxEnvironment`: validates the bundled PRoot runtime, extracts/caches the
  Alpine rootfs, detects shared-storage access, and builds the guest
  environment and PRoot argument list.
- `RootfsArchive`: extracts the gzip-compressed tar rootfs with Commons
  Compress, preserving symlinks, hard links and executable bits.
- `StorageAccess`: checks and requests all-files access (Android 11+) or legacy
  read/write storage permission (Android 10 and older).
- `SessionManager`: starts the native OpenCode executable, `/system/bin/sh`, or
  the PRoot Linux environment through the Termux terminal session API.
- `Diagnostics`: produces copyable device/binary/environment/Linux/storage
  details without exposing credentials.

### `:terminal-emulator`

Vendored Termux `terminal-emulator` Java sources. It creates a PTY, forks, sets
the environment, and execs the requested command. The JNI implementation is
provided by prebuilt `libtermux.so`; the C source is retained but not rebuilt in
the default build.

### `:terminal-view`

Vendored Termux `terminal-view` Java sources. It renders the terminal, handles
touch/key input, selection, and cursor blinking.

## Native OpenCode launch path

```text
MainActivity
  -> TerminalActivity(MODE_OPENCODE)
     -> OpenCodeEnvironment.prepare()
     -> SessionManager.startOpenCode()
     -> TerminalSession(
          cmd=$nativeLibraryDir/libopencode.so,
          args=["--standalone"],
          cwd=$filesDir/projects,
          env=private environment
        )
     -> fork/exec through libtermux.so
```

The binary is intentionally launched by absolute path rather than by relying on
`PATH`. `PATH` still contains the native directory and `$filesDir/bin` for any
child processes started from the OpenCode shell.

## Why `--standalone`

The pinned OpenCode build's normal startup path starts a background server and
does not enter the TUI in this single-process terminal context. With
`--standalone`, the TUI starts directly and remains attached to the PTY.

## Why `LD_LIBRARY_PATH`

The executable has a dynamic dependency on `libopencode-crhandler.so`, which is
shipped as a native library. Android's linker does not search a sibling directory
by default. `LD_LIBRARY_PATH=$nativeLibraryDir` is set for the child process and
for the fallback shell. Without it, the linker reports that the companion
library is missing.

## Linux launch path

```text
MainActivity or TerminalActivity menu
  -> TerminalActivity(MODE_LINUX or MODE_PYTHON)
     -> worker thread: LinuxEnvironment.prepare()
        -> validate $nativeLibraryDir/libproot.so, loader, talloc, shmem
        -> extract homepage rootfs if the version marker is absent
        -> StorageAccess.storageRoot()
     -> SessionManager.startLinux()
     -> TerminalSession(
          cmd=$nativeLibraryDir/libproot.so,
          args=PRoot rootfs/cwd/binds + /bin/bash -l or /usr/bin/python3,
          env=guest HOME/PATH/TERM + PROOT_LOADER/PROOT_TMP_DIR
        )
```

The PRoot loader is executed from `nativeLibraryDir`; guest ELF programs are
mapped by PRoot. The kernel does not execute guest binaries from writable app
data, so Android's W^X policy does not block the Linux environment. See
[LINUX_ENVIRONMENT.md](LINUX_ENVIRONMENT.md).

## Why native libraries are extracted

The app uses:

```groovy
packaging.jniLibs.useLegacyPackaging = true
```

This preserves extracted native libraries in `applicationInfo.nativeLibraryDir`,
which is executable on modern Android. The generated manifest therefore has
`android:extractNativeLibs="true"`. Executing from app-private writable storage
would be blocked by W^X on modern Android and is intentionally avoided.

`libopencode.so` is 348 MB uncompressed. The APK is compressed (about 160 MB in
the local 1.1.0 debug build), but installation extracts the payload and needs
roughly half a gigabyte of free space. The Linux rootfs adds a 31 MB compressed
asset and about 89 MB extracted.

## Private environment

All mutable state is under the app sandbox:

- `filesDir/home`: OpenCode config, credentials, history, and state
- `filesDir/projects`: working directory for OpenCode and the fallback shell
- `filesDir/linux/rootfs`: extracted Alpine environment and `/home/opencode`
- `cacheDir/tmp`: temporary files; `TMPDIR`
- `cacheDir/linux-tmp`: PRoot temporary files
- `cacheDir/run`: `XDG_RUNTIME_DIR`
- `filesDir/bin`: convenience symlink `opencode` -> native binary

`android:allowBackup="false"` prevents automatic backup of this state.

## Shared storage

The app declares `MANAGE_EXTERNAL_STORAGE` for Android 11+ and legacy
read/write storage permissions for Android 10 and older. Shared storage is
optional. When granted, the Linux environment adds bind arguments:

```text
-b <shared-storage>:/sdcard
-b <shared-storage>:/mnt/sdcard
```

OpenCode runs under the same Android UID and can also access shared storage via
absolute paths once all-files access is granted. The app never mounts shared
storage into the guest without permission.

## Failure handling

- Missing/incorrect ABI, binary, shim, or ELF magic: the app displays the fatal
  issue and opens `/system/bin/sh` with diagnostics.
- OpenCode exits: the tab stays, marked exited, and the menu offers a new
  session. The service does not automatically restart it, to avoid a crash loop.
- Leaving the terminal activity does not finish the session.
- Linux rootfs extraction fails: the staging directory is removed, the previous
  rootfs (if any) is left in place, and the error is shown with a diagnostics
  action.
- Linux storage access is denied: Linux starts without `/sdcard` and displays a
  warning.
- API 26/27: a warning is shown because the pinned native payload targets API
  28; the Linux environment uses targetSdk 34 PRoot behavior.
- No adb/device UI testing is available in the build environment; see
  `VALIDATION.md`.

## Security boundaries

- No root and no Termux dependency.
- The app requests `INTERNET` and optional shared-storage access.
- The PRoot guest is not a sandbox: it runs under the app UID and can access what
  the app can access.
- The binary, shim, PRoot runtime and rootfs are fixed at build time and
  checksum-verified in CI.
- No secrets are injected into the repository or APK.
- OpenCode itself is a large third-party program and can read/write its private
  home. Review its upstream security model before storing sensitive credentials.
