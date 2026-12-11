# Third-party provenance

This directory preserves license texts and provenance for code and binaries
that are not original to OpenCode Termux.

## Termux terminal modules

- Upstream: `https://github.com/termux/termux-app`
- Commit: `5b657c6adf4304e5198951ce815fe0205dcac29c` (`v0.118.3`)
- Imported directories: `terminal-emulator/`, `terminal-view/`
- License: Apache License 2.0 for the terminal emulator/view libraries, with
  the upstream Termux exception. See `licenses/Apache-2.0.txt` and
  `termux-app-LICENSE.md`.
- The imported Java sources are vendored so the app can be built without a
  Termux bootstrap or a git submodule at build time.

## libtermux.so

- Origin: official Termux `v0.118.3` arm64 APK
  (`https://github.com/termux/termux-app/releases/tag/v0.118.3`)
- Location: `app/src/main/jniLibs/arm64-v8a/libtermux.so`
- SHA-256: `41fad4b73caa033dc4b3de113f743efbd0039af6889ae7dd40ecb739fef17242`
- Source: `terminal-emulator/src/main/jni/termux.c` at the same commit.
- License: Apache License 2.0 (terminal library exception).
- The matching JNI C source remains under
  `terminal-emulator/src/main/jni/termux.c` for auditing and optional rebuilds.
- The prebuilt library is 4 KB-page aligned. It has not been validated on
  16 KB page-size devices. The OpenCode executable and shim are 16 KB-aligned.

## OpenCode payload

- Upstream application: `https://github.com/anomalyco/opencode`
- Android/aarch64 packaging: `https://github.com/Hope2333/opencode-termux`
- Release: `Push261128`, OpenCode `2.3.2`
- Package: `opencode_2.3.2_aarch64.deb`
- Package SHA-256:
  `0f90b68ae3492ea7f1318e34f9d29a516a90c8d6a60a95c321e32b4fd226cedf`
- Executable SHA-256:
  `73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907`
- Shim SHA-256:
  `33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5`
- License: MIT. See `opencode/LICENSE` and `opencode-termux-hope/LICENSE`.
- The 348 MB executable is not committed. It is fetched and verified by
  `scripts/build-opencode-android.sh`.

## PRoot runtime

The app bundles the Termux PRoot 5.1.107.105 runtime, Samba talloc 2.5.0 and
Termux libandroid-shmem as Android native libraries. See
[`proot/README.md`](proot/README.md) for hashes, modifications, source links and
licenses.

- PRoot: GPL-2.0-or-later
- talloc: LGPL-3.0-or-later
- libandroid-shmem: BSD-3-Clause

License texts are in `licenses/GPL-2.0-or-later.txt`,
`licenses/LGPL-3.0-or-later.txt` and
`licenses/BSD-3-Clause-libandroid-shmem.txt`.

## Alpine Linux rootfs

The app bundles an Alpine Linux 3.25.0 aarch64 minirootfs with Python 3, pip,
bash, nano, git, curl, coreutils and dependencies. See
[`linux-rootfs/README.md`](linux-rootfs/README.md) and
[`linux-rootfs/PACKAGES.txt`](linux-rootfs/PACKAGES.txt) for the archive hash,
package versions, per-package licenses, Alpine origins and upstream sources.

Common license texts are in `licenses/`. Alpine package sources are available
from `https://gitlab.alpinelinux.org/alpine/aports` and the upstream URLs in the
package manifest.

## References consulted but not bundled

- `https://github.com/guysoft/opencode-termux` (MIT): reference for Android
  packaging and build-host experience.
- `https://github.com/zenithblue-oss/fluxlinux` (GPL-3.0): reference for the
  PRoot-based Linux environment design. No FluxLinux code is distributed here.

`../NOTICE` contains the consolidated attribution notice.
