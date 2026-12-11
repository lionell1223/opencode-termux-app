# PRoot Linux environment

Version 1.1.0 adds an optional Linux environment alongside the native OpenCode
path. It is implemented with PRoot and an Alpine Linux rootfs, and is designed
for Python work, shell scripts, and editing files on shared storage.

## Runtime modes

| Mode | Backend | Privilege | Process visibility |
| --- | --- | --- | --- |
| Non-root (default) | PRoot | Simulated uid 0 | Container + app processes; ADB/Shizuku for all |
| Root (opt-in) | chroot via `su` | Real root | Full `ps -A` after a `hidepid=0` remount |

`RuntimeManager` selects the backend. Root mode is only selected when the user
enabled it **and** `su` is present; otherwise the app falls back to PRoot with a
warning. PRoot fakes root by intercepting system calls: it cannot change kernel
settings, SELinux state, or bypass `hidepid=2`. Root mode runs a real chroot
from a root shell and bind-mounts `/proc`, `/sys`, `/dev`, `/dev/pts` and shared
storage. It tries to remount `/proc` with `hidepid=0`; if SELinux blocks that,
the app prints an error and never runs `setenforce 0`.

See [PROCESS_VISIBILITY.md](PROCESS_VISIBILITY.md) for ADB/Shizuku instructions.

## Command shims on the Android PATH

OpenCode's shell runs as the Android app, not inside the Linux guest. To make
Python, pip, pkg and common tools usable there, the app creates PATH shims as
symlinks `$filesDir/bin/<name> -> $nativeLibraryDir/libguestcmd.so`. The
dispatcher is a native ELF living in `nativeLibraryDir`, which is W^X-safe on
Android API 29+ (unlike shell scripts in app data). Each shim execs PRoot into
the bundled rootfs with `/proc`, `/sys`, `/dev`, the app's projects/home/cache
directories bind-mounted at identical paths, shared storage binds, and a working
directory derived from `$PWD`. Nothing is emulated at the command level:
`python3` is the guest Python, and installed packages persist in the rootfs.

The shims include `python`, `python3`, `pip`, `pip3`, `pkg`, `bash`, `git`,
`nano`, `curl`, `wget`, `tar`, `unzip`, `vi`, `gcc`, `make` and `cmake`. Each
maps to a binary present in the rootfs; none exit 127 for a missing guest binary.
DNS resolution is configured once at environment preparation time (see
`GuestDns`), not per-command.

Root mode uses the same guest home (`/home/opencode`) and the same
`.local/bin` PATH entry as PRoot, and bind-mounts shared storage at `/sdcard`,
`/mnt/sdcard` and `/storage/emulated/0`.

Inside the rootfs, `/home/opencode/.local/bin/pkg` is a Termux-style shim over
Alpine `apk`. `pkg install python` maps to `apk add python3`, `python-pip` to
`py3-pip`, `build-essential` to `build-base`, and so on. Unmapped names pass
through unchanged. It is a convenience layer, not the Termux package manager.

## Python bootstrap

**Bootstrap Python + packages** (main screen or terminal menu) installs the
interpreter, pip, build tools and a baseline package set. Every Python command
uses `python3 -m pip`:

```sh
# Termux-native path
pkg update && pkg upgrade -y
pkg install python python-pip clang cmake ninja git -y

# Debian/Ubuntu container path
apt update
apt install -y python3 python3-pip python3-venv build-essential git clang cmake

# Bundled Alpine rootfs path (this APK's default rootfs)
apk update
apk add python3 py3-pip python3-dev build-base git clang cmake

# All paths
python3 -m pip install --upgrade pip
python3 -m pip install pycryptodome
python3 -m pip install requests pycryptodome cryptography beautifulsoup4 numpy pandas python-dotenv
```

The script detects `pkg`, `apt-get` or `apk` automatically. The baseline is
`requests, pycryptodome, cryptography, beautifulsoup4, numpy, pandas,
python-dotenv`. It finishes by verifying `python3 -c "print('ok')"`,
`import Crypto` and `import requests`.

## Goals

- Run Python 3 and pip without a separate Termux app or root.
- Run `.sh` scripts with bash and common Alpine tools.
- Provide an editor (`nano`) and normal tools such as git and curl.
- Work with device files under `/sdcard` after the user grants file access.
- Keep the existing native OpenCode path as the default and fastest option.

## Why PRoot works under Android W^X

Android 10+ blocks apps that target API 29+ from `execve()`-ing files in
writable app data. A normal PRoot setup that extracts a rootfs and executes its
dynamic loader from app data can therefore fail.

This app does not ask the kernel to execute guest binaries from app data. It
packages the PRoot executable, PRoot loader and support libraries as Android
native libraries in `applicationInfo.nativeLibraryDir`, which remains
executable. PRoot then maps guest ELF programs and emulates their system calls
from user space. The PRoot loader path is passed explicitly:

```text
PROOT_LOADER=$nativeLibraryDir/libproot-loader.so
```

This is the same mechanism that makes the native OpenCode payload work. It
avoids lowering `targetSdk` and does not require Termux.

## Runtime layout

```text
$nativeLibraryDir/
  libproot.so              PRoot executable (patched DT_NEEDED/DT_RUNPATH)
  libproot-loader.so       PRoot loader (ELF executable)
  libtalloc.so             talloc runtime
  libandroid-shmem.so      Android shared-memory shim

$filesDir/linux/
  rootfs/                  extracted Alpine 3.25 userland
    home/opencode/         private user home and pip --user installs
    bin/, usr/, etc/       Alpine packages
    .opencode-rootfs-version

$cacheDir/linux-tmp/       PROOT_TMP_DIR
```

The rootfs archive is stored at
`app/src/main/assets/linux-rootfs.tar.gz.bin`. The unusual `.bin` suffix
prevents Android Gradle Plugin from auto-decompressing it during asset
packaging.

## Launch path

```text
TerminalActivity(MODE_LINUX or MODE_PYTHON)
  -> LinuxEnvironment.prepare()
     -> validate native runtime
     -> extract/cache rootfs if needed
     -> check shared-storage access
  -> SessionManager.startLinux()
  -> TerminalSession(
       cmd=$nativeLibraryDir/libproot.so,
       args=[
         --kill-on-exit --link2symlink -0
         -r $filesDir/linux/rootfs
         -w /home/opencode
         -b /dev -b /proc -b /sys
         -b /sdcard:/sdcard -b /sdcard:/mnt/sdcard   (when granted)
         /bin/bash -l   or   /usr/bin/python3
       ],
       env=PRoot environment
     )
```

The rootfs is extracted into private app storage, not into native library
storage. Extraction happens on a worker thread; the terminal shows a preparation
banner during the first run.

## Shared storage

The app requests all-files access on Android 11+ and legacy read/write storage
permission on Android 10 and older. When access is granted, the host shared
storage directory is bind-mounted into the guest at `/sdcard` and
`/mnt/sdcard`.

When access is missing, PRoot starts without the storage bind and the terminal
shows a warning. The Linux environment still works, but only with private app
storage. The user can grant access later and reopen the Linux shell.

All-files access is restricted by Google Play policy; this project is distributed
as a sideloaded debug APK.

## Trade-offs

| Concern | Native OpenCode path | PRoot Linux path |
| --- | --- | --- |
| Startup | Direct exec | PRoot setup and guest startup |
| CPU/memory | Native arm64 | Syscall interception overhead |
| Size | 348 MB executable | Adds 31 MB compressed / 89 MB installed rootfs |
| Android integration | nativeLibraryDir | nativeLibraryDir + PRoot mapping |
| Debugging | bionic/linker | PRoot, musl, guest filesystem layers |
| Isolation | App sandbox | Same app UID; guest root is fake |
| Maintenance | Pinned release | Rootfs packages and PRoot runtime |

PRoot is a compatibility layer, not a security boundary. A malicious or buggy
guest program can access everything the Android app can access.

## Rootfs updates

`LinuxEnvironment.ROOTFS_VERSION` controls whether the bundled rootfs is
installed. Bumping it causes the private rootfs to be replaced on the next
Linux launch. Keep important scripts and data on `/sdcard` or back them up before
updating across a rootfs version change.

Python packages installed with `pip --user` live in
`/home/opencode/.local` inside the rootfs and are therefore affected by a rootfs
replacement.

## History

The earlier version of this project documented PRoot as a rejected fallback.
The native path was retained as the default, but PRoot was subsequently
implemented as the explicitly selected Linux/Python mode because the app now
needs Python, script execution, editing, and shared-storage access that the
pinned native OpenCode binary does not provide by itself.

FluxLinux (<https://github.com/zenithblue-oss/fluxlinux>, GPL-3.0) remains a
design reference. No FluxLinux code is bundled.

## Licenses

- PRoot: GPL-2.0-or-later; see `third_party/licenses/GPL-2.0-or-later.txt`.
- talloc: LGPL-3.0-or-later.
- libandroid-shmem: BSD-3-Clause.
- Alpine package manifest: `third_party/linux-rootfs/PACKAGES.txt`.
- Full notices: `NOTICE`, `third_party/linux-rootfs/README.md`,
  `third_party/proot/README.md`.
