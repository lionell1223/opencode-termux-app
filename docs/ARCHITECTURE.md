# Architecture

## Components

### `:app`

- `MainActivity`: launcher, environment status, diagnostics, About, and buttons
  to open the terminal or a fallback shell. It auto-opens the terminal once
  after a fresh launch.
- `TerminalActivity`: owns one `TerminalSession` at a time and implements both
  `TerminalViewClient` and `TerminalSessionClient`. It handles the IME, extra
  keys, clipboard, font size, menus, error banners, and diagnostics.
- `OpenCodeEnvironment`: creates the private directory layout and environment,
  locates the executable/shim in `applicationInfo.nativeLibraryDir`, checks ELF
  magic and executability, and prepares a convenience symlink in
  `$filesDir/bin/opencode`.
- `SessionManager`: starts either the native OpenCode executable or
  `/system/bin/sh` through the Termux terminal session API.
- `Diagnostics`: produces copyable device/binary/environment details without
  exposing credentials.

### `:terminal-emulator`

Vendored Termux `terminal-emulator` Java sources. It creates a PTY, forks, sets
the environment, and execs the requested command. The JNI implementation is
provided by prebuilt `libtermux.so`; the C source is retained but not rebuilt in
the default build.

### `:terminal-view`

Vendored Termux `terminal-view` Java sources. It renders the terminal, handles
touch/key input, selection, and cursor blinking.

## Launch path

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

## Why native libraries are extracted

The app uses:

```groovy
packaging.jniLibs.useLegacyPackaging = true
```

This preserves extracted native libraries in `applicationInfo.nativeLibraryDir`,
which is executable on modern Android. The generated manifest therefore has
`android:extractNativeLibs="true"`. Executing from app-private writable storage
would be blocked by W^X on modern Android and is intentionally avoided.

`libopencode.so` is 348 MB uncompressed. The APK is compressed (about 125 MB in
the local debug build), but installation extracts the payload and needs roughly
half a gigabyte of free space.

## Private environment

All mutable state is under the app sandbox:

- `filesDir/home`: OpenCode config, credentials, history, and state
- `filesDir/projects`: working directory for OpenCode and the fallback shell
- `cacheDir/tmp`: temporary files; `TMPDIR`
- `cacheDir/run`: `XDG_RUNTIME_DIR`
- `filesDir/bin`: convenience symlink `opencode` -> native binary

`android:allowBackup="false"` prevents automatic backup of this state.

## Failure handling

- Missing/incorrect ABI, binary, shim, or ELF magic: the app displays the fatal
  issue and opens `/system/bin/sh` with diagnostics.
- OpenCode exits: the terminal shows the exit status and the menu offers restart
  or an Android shell. The session is not automatically restarted to avoid a
  crash loop.
- API 26/27: a warning is shown because the pinned payload targets API 28; the
  user can still try the native path or use the shell fallback.
- No adb/device UI testing is available in the build environment; see
  `VALIDATION.md`.

## Security boundaries

- No root, no Termux dependency, no shared storage permission.
- Only `INTERNET` is requested.
- The binary and shim are fixed at build time and checksum-verified in CI.
- No secrets are injected into the repository or APK.
- OpenCode itself is a large third-party program and can read/write its private
  home. Review its upstream security model before storing sensitive credentials.
