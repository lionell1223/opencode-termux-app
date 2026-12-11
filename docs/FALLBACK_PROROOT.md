# PRoot fallback decision

The default app architecture is native execution. This document records why a
PRoot fallback is documented but not bundled.

## Native path

OpenCode is shipped as an Android/aarch64 executable named `libopencode.so` in
the APK's native library directory. Android extracts native libraries to an
executable location even when writable app-data execution is blocked by W^X.
The companion `libopencode-crhandler.so` is shipped beside it and found through
`LD_LIBRARY_PATH`. The executable is launched directly with `--standalone` by
`TerminalSession`'s PTY/fork/exec implementation.

This is smaller, faster, and simpler than a PRoot rootfs. It was exercised on
the aarch64 build host, including the TUI and the companion-library requirement.

## PRoot fallback considered

A fallback would bundle a small Alpine/Debian rootfs and an aarch64 PRoot
loader, then execute a dynamically linked OpenCode build inside that rootfs.
FluxLinux was reviewed as a design reference:

- `https://github.com/zenithblue-oss/fluxlinux`
- GPL-3.0
- PRoot plus a Linux userland for Android terminal workloads

## Trade-offs

| Concern | Native path | PRoot fallback |
| --- | --- | --- |
| Download size | One 348 MB executable in the APK | Executable plus rootfs/loader; often larger |
| Startup | Direct exec | PRoot translation plus guest init |
| CPU/memory | Native arm64 | Extra syscall interception overhead |
| Android integration | Uses nativeLibraryDir and bionic | Runs a Linux guest under ptrace; OEM restrictions vary |
| Debugging | Android linker/exec diagnostics | PRoot, guest libc, and guest filesystem layers |
| Licensing | MIT payload plus GPL app/terminal libraries | Rootfs and PRoot licenses add compliance work |
| Maintenance | Pinned release update | Rootfs, loader, guest libs, and package updates |
| Security | Smaller trusted surface | More moving parts and a full guest userland |

## Decision

Do not bundle PRoot while the native path remains viable. If a reproducible
device/OEM failure shows that executing the native library is blocked, the
fallback should be implemented as a separate, clearly labeled mode:

1. Keep the native attempt as the default.
2. Add a user-visible "compatibility mode" that installs a rootfs into app
   storage only on explicit action.
3. Pin and checksum the rootfs and PRoot loader.
4. Preserve all upstream licenses and notices.
5. Measure startup time, memory, and model/network functionality against the
   native path before recommending it.

A shell fallback is already built into the app for diagnostics. It is not a
substitute for running OpenCode.
