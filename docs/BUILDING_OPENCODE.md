# Building the native OpenCode payload

## Default: verified pinned release

`scripts/build-opencode-android.sh` defaults to the upstream Hope2333
Android/aarch64 release package:

- Project: `https://github.com/Hope2333/opencode-termux`
- Release: `Push261128`
- Version: OpenCode `2.3.2`
- Asset: `opencode_2.3.2_aarch64.deb`
- URL:
  `https://github.com/Hope2333/opencode-termux/releases/download/Push261128/opencode_2.3.2_aarch64.deb`
- Package SHA-256:
  `0f90b68ae3492ea7f1318e34f9d29a516a90c8d6a60a95c321e32b4fd226cedf`

The script verifies the package, extracts it with `dpkg-deb` (or `ar` plus tar),
verifies the executable and companion shim, and installs them into
`app/src/main/jniLibs/arm64-v8a/`.

```bash
bash scripts/build-opencode-android.sh
bash scripts/verify-debug-apk.sh app/build/outputs/apk/debug/app-debug.apk
```

Expected extracted checksums:

```text
opencode (installed as libopencode.so):
73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907

libopencode-crhandler.so:
33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5
```

The payload is not committed because GitHub rejects files over 100 MB. The
current executable is 347,993,760 bytes.

## Why CI does not build OpenCode from source

The Android/aarch64 OpenCode product is not a normal Android Gradle/NDK build.
The upstream packaging repo builds a Bun/WebKit-based application with a
Termux-native toolchain. That requires:

- an arm64 Termux host or equivalent bionic sysroot,
- the Termux clang/toolchain and packaging dependencies,
- downloads of Android Bun/WebKit artifacts,
- `patchelf`, Python, and the upstream seccomp/shim pipeline,
- significant disk, memory, and compute time.

GitHub's x86-64 hosted runner cannot run the upstream native Android build
without a much larger cross-build harness. The project therefore uses a
reproducible, checksum-pinned prebuilt for normal builds and keeps source-build
instructions for a dedicated Termux host.

## Source-build mode

The script includes an experimental source mode for a real arm64 Termux host:

```bash
pkg install git make clang python patchelf
OPENCODE_VERSION=2.3.2 bash scripts/build-opencode-android.sh --from-source
```

It checks out the pinned commit
`4c74c58aa6dbebd76f957691a2958eb35aa36777` of
`https://github.com/Hope2333/opencode-termux`, then runs:

```bash
make build-native VER=2.3.2
make harden-native VER=2.3.2
```

The expected products are:

```text
artifacts/build/2.3.2/opencode-native-revived
artifacts/build/2.3.2/libopencode-crhandler.so
```

Source mode refuses to run outside Termux unless
`OPENCODE_ALLOW_SOURCE_BUILD=1` is set. A source-built binary will differ from
the pinned release; it is recorded with a `.opencode-from-source` sentinel and
must not be assumed to have the published checksums. Override
`OPENCODE_BIN_SHA256`/`OPENCODE_SHIM_SHA256` for APK verification in that case.

This mode is not exercised by CI because it is not a reasonable per-push build.
It is kept so a Termux user can audit/reproduce the payload.

## Alternative cross-build projects

- `https://github.com/guysoft/opencode-termux`: cross-build approach for
  OpenCode/TUI support on Android. MIT.
- `https://github.com/zenithblue-oss/fluxlinux`: PRoot/Linux distribution
  approach. GPL-3.0. Not bundled in this app.

These are references; their outputs have not been substituted for the pinned
payload.

## Updating OpenCode

1. Pick a new upstream release and record the package URL and SHA-256.
2. Update `OPENCODE_VERSION`, `OPENCODE_RELEASE_TAG`, `OPENCODE_DEB_SHA256`, and
   the two extracted checksums in `scripts/build-opencode-android.sh`.
3. Update `scripts/verify-debug-apk.sh` and `README.md`.
4. Run the script and build the APK.
5. Run the device acceptance checks in `VALIDATION.md`.
6. Review the new upstream license and update `NOTICE` if needed.
7. Tag the release only after CI produces a verified APK.

Never weaken checksum verification to make a download pass.
