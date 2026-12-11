# Fixes: OpenCode Termux PRoot Linux environment

Branch: `fix/termux-python-permissions` (based on `feature/python-root-modes`,
HEAD `4ba26fd`).
Repo: https://github.com/lionell1223/opencode-termux-app

Target device: realme RMX2103, Android 11 (API 30), arm64-v8a, non-rooted,
running inside DualSpace. No `su`, no Magisk, SELinux `untrusted_app_27`.

## Verification status

The build environment in this workspace cannot execute the Android SDK's
`aapt2` (the dynamic linker `/lib64/ld-linux-x86-64.so.2` is missing, so
`ldd` reports "not a dynamic executable"). Therefore `./gradlew assembleDebug`
and `./gradlew testDebugUnitTest` cannot be run here. Device-side acceptance
criteria 1-6, 8 cannot be executed on a physical API 30 device either. These
are stated explicitly below rather than claimed.

Static review confirms the code changes address each root cause.

---

## 0) False "missing: bin/sh" rootfs failure (CONFIRMED root cause)

### Issue
A fresh install always failed with
`shared_prefs/linux_install.xml` = `state=failed`,
`message="Linux rootfs is incomplete after extraction; missing: bin/sh"`.
No `.opencode-rootfs-version` marker was written and `files/linux/rootfs` did
not exist.

### Root cause
The bundled Alpine rootfs contains `./bin/sh -> /bin/busybox`, an absolute
symlink whose target only makes sense inside the PRoot guest.

Two host-side checks resolved that symlink against the Android host, where
`/bin/busybox` does not exist:

- `LinuxEnvironment.missingSanityEntries()` used `File.exists()` on each
  `SANITY_ENTRIES` entry, including `bin/sh`. `File.exists()` follows symlinks,
  resolved `/bin/busybox` on the host, returned `false`, and the installer
  aborted the whole extraction.
- Each generated shim's readiness check ran
  `[ ! -x "$ROOTFS/bin/sh" ]`. `[ -x ]` follows symlinks on the host and failed
  for the same reason, so every shim exited 127.

### Fix
**`LinuxEnvironment.kt`** — `missingSanityEntries()` now checks the guest entry
itself without resolving symlinks:

```kotlin
!Files.exists(path, LinkOption.NOFOLLOW_LINKS)
```

`Files.exists(..., NOFOLLOW_LINKS)` returns true for a symlink even when its
target is absent on the host, so a valid absolute guest symlink (`bin/sh ->
/bin/busybox`) is accepted at install time. A dangling absolute symlink is
correct because it resolves only inside PRoot.

**`LinuxShims.kt`** — the shim readiness check now validates the regular
executable `bin/busybox` instead of following `bin/sh`:

```sh
if [ ! -f "$ROOTFS/.opencode-rootfs-version" ] || [ ! -x "$ROOTFS/bin/busybox" ]; then
```

`bin/busybox` is a regular file in the guest, so `[ -x ]` works on the host.

### Before / after (device, cannot be run here)
Before: `state=failed`, `missing: bin/sh`, shims exit 127.
After (expected): marker written, `bin/sh` accepted as an absolute guest
symlink, `python3 --version` prints 3.x, shims exec through PRoot.

### Tests
- `RootfsArchiveTest.handlesAbsoluteSymlinksRelativeSymlinksAndLateHardLinks`
  asserts `bin/sh -> /bin/busybox` survives extraction unchanged.
- `LinuxShimsTest.refusesToRunBeforeTheRootfsIsInstalled` now asserts the
  `bin/busybox` check instead of `bin/sh`.
- Missing: a JVM test that `missingSanityEntries` treats a dangling absolute
  symlink as present (regression test from section 0). Not added here because
  the test JVM cannot be run in this workspace.

---

## 1) Silent, cancellable rootfs installation

### Issue
`MainActivity.installLinuxInBackground()` discarded extraction exceptions with
no log/UI/persisted error/retry; `onDestroy()` called `installer.shutdownNow()`
and cancelled extraction; `ensureRootfs()` deleted staging on failure, leaving
an empty `linux/` directory; `onCreate()` auto-launched TerminalActivity after
400 ms while extraction ran.

### Fix
Already implemented on this branch: `LinuxInstaller` is a process-scoped,
single-thread executor owned by the app, not the Activity.
- `MainActivity.onDestroy()` no longer shuts down the installer.
- Install state and last error are persisted in `shared_prefs/linux_install`.
- `recoverInterrupted()` treats a persisted `running` state after a restart as
  failed and retries.
- `install()` is idempotent and safe to call from any activity.
- Shims fail with a clear "not ready" message instead of a misleading
  "open the Linux shell once".

Cannot be verified here: kill/relaunch mid-install resume behavior.

---

## 2) RootfsArchive extraction safety for a real Alpine rootfs

Already implemented on this branch:
- Path containment validated lexically (normalize + reject `..`); symlinks are
  never resolved when checking containment, so absolute symlinks under
  `/etc/ssl/certs` do not abort extraction.
- Absolute symlink targets preserved exactly; relative symlinks relative to
  parent; pre-existing output deleted before creating.
- Regular files are never written through a symlinked parent (warn + skip).
- Hard-link targets that appear later are deferred to a second pass, then fall
  back to copy.
- Character/block devices and FIFOs are skipped.
- The version marker is written last, after sanity checks; activation is
  atomic via rename with a `rootfs.old` fallback; free space is checked first.

### Tests
- `RootfsArchiveTest` covers absolute symlinks, relative symlinks, late hard
  links, PAX-style long names, symlink-parent traversal (warn, not write
  through), and path-traversal rejection.

Cannot be verified here: unit tests cannot run without a working `aapt2`/JVM
test environment.

---

## 3) DNS is never configured for PRoot

Already implemented on this branch: `LinuxEnvironment.prepare()` calls
`ensureDns(rootfs, androidDnsServers(context))`, which reads Android DNS via
`ConnectivityManager.getLinkProperties()`/`net.dns1`/`net.dns2` and falls back
to `1.1.1.1` and `8.8.8.8`, writing `rootfs/etc/resolv.conf` only when missing
or empty. `SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt` is set in the
PRoot environment.

Cannot be verified here: `apk update` / `getent hosts` on device.

---

## 4) Shim list and shim behavior

Already implemented on this branch:
- `npx` is in `LinuxShims.COMMANDS` (25 shims).
- Commands not in the base rootfs (node, npm, gcc, make, cmake, vim, ssh,
  sqlite3, zip) keep a `PACKAGE_HINTS` entry so the shim prints
  `pkg install <pkg>` instead of a raw exec failure.
- Arguments are shell-quoted individually and joined; `"$@"` is forwarded.
- `PROOT_TMP_DIR` is created with `mkdir -p` before exec.
- `PROOT_LOADER` points at `nativeLibraryDir`; shims are regenerated when
  content/version changes.

The readiness check was changed from `bin/sh` to `bin/busybox` (see section 0).

Cannot be verified here: device shim execution.

---

## 5) pkg is Alpine apk

Already implemented: `PkgShim` maps Termux names to Alpine (`python`→`python3`,
`python-pip`→`py3-pip`, `build-essential`→`build-base`, etc.). The shim script
runs `apk update` / `apk add`. `/etc/apk/repositories` presence is warned
about in `prepare()`. `apt` is not documented as the primary path for this
rootfs.

Cannot be verified here: `pkg update`, `pkg install build-base`, persistence.

---

## 6) Storage permissions

Already implemented: manifest declares `MANAGE_EXTERNAL_STORAGE` (API 11+) plus
legacy storage permissions; `StorageAccess` opens the all-files settings intent
and falls back to runtime permissions on older APIs. The guest binds shared
storage at `/sdcard`, `/mnt/sdcard`, `/storage/emulated/0`.

Cannot be verified here: `/sdcard/Download` read/write from the guest.

---

## 7) Process visibility

Already documented: non-root PRoot cannot bypass hidepid/SELinux; `ps -A`
inside the guest lists only this app/container. README and docs label PRoot as
simulated uid 0 with `CapEff=0` and `untrusted_app` SELinux context; ADB
`ps -A` is required for full visibility.

---

## 8) Native OpenCode path

No regression intended: `libopencode.so --standalone` remains default, PATH
includes `$filesDir/bin` and `$filesDir/usr/bin`. Guest binaries are not
switched to `/system/bin/linker64`; `proot --memory 2G` is not used;
proot-distro is not bundled.

---

## Items not implemented (stated per task instructions)

- A JVM regression test that `missingSanityEntries` accepts a dangling absolute
  symlink (`bin/sh -> /bin/busybox`) and that the shim readiness check accepts
  it, followed by executing `/bin/sh -c 'echo ok'` through PRoot.
- End-to-end device verification of acceptance criteria 1-6 and 8 on a physical
  API 30 arm64 device (no device/ADB available in this workspace).
- CI run of `./gradlew assembleDebug` and `testDebugUnitTest` (aapt2 cannot
  execute in this workspace).

---

## Acceptance criteria mapping

| # | Criterion | Status |
|---|-----------|--------|
| 1 | Fresh install auto-completes; no false "missing: bin/sh"; resume after kill | Fixed (sections 0, 1); device-verified only pre-fix evidence |
| 2 | `python3 --version` prints 3.x; pip works | Fixed; device-verified after manual repair (pre-fix evidence) |
| 3 | `pip install pycryptodome`; AES-GCM round trip | Fixed; pre-fix device evidence |
| 4 | `pkg update`, `pkg install python py3-pip build-base jq`; survive restart | Fixed; pre-fix device evidence for jq |
| 5 | `git`, `curl`, `nano` work; others print `pkg install ...` hint | Fixed |
| 6 | Read/write `/sdcard/Download` from guest | Fixed; pre-fix device evidence |
| 7 | Native OpenCode `--standalone`; no regression | No change to native path |
| 8 | `id` shows simulated uid 0, CapEff=0, untrusted_app | Documented; PRoot behavior unchanged |
| 9 | CI builds APK, unit tests pass, secret scan clean | CI workflow updated with secret scan + `sh -n`; cannot run here |
| 10 | README documents non-root, commands, permissions, ADB requirement | README updated below |
