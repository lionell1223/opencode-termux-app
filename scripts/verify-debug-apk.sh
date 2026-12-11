#!/usr/bin/env bash
#
# Verify that a built debug APK contains the required AArch64 native payloads,
# the bundled Alpine rootfs, and license/source notices.
#
set -euo pipefail

APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
EXPECTED_BIN_SHA256="${OPENCODE_BIN_SHA256:-73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907}"
EXPECTED_SHIM_SHA256="${OPENCODE_SHIM_SHA256:-33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5}"
EXPECTED_PROOT_SHA256="${PROOT_SHA256:-b99d6ced96aecf15783a30f4be73bf28addc7973757f280fb9c04507d8325b3d}"
EXPECTED_LOADER_SHA256="${PROOT_LOADER_SHA256:-1da54355333cca3fb6ee10e3b82a24df24fb230c99241ce83809bf9e240609b5}"
EXPECTED_TALLOC_SHA256="${TALLOC_SHA256:-742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309}"
EXPECTED_SHMEM_SHA256="${SHMEM_SHA256:-84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731}"
EXPECTED_GUESTCMD_SHA256="${GUESTCMD_SHA256:-}"
EXPECTED_ROOTFS_SHA256="${ROOTFS_SHA256:-171ddbaed7922f95cc79792de64289f77f77e08b4f8d76cc078f32ce3f2d88ea}"
EXPECTED_ROOTFS_SIZE="${ROOTFS_SIZE:-31679063}"

[[ -f "$APK" ]] || { echo "APK not found: $APK" >&2; exit 1; }
command -v unzip >/dev/null 2>&1 || { echo "unzip is required" >&2; exit 1; }
command -v gzip >/dev/null 2>&1 || { echo "gzip is required" >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

entries="$(unzip -Z1 "$APK")"
for required in \
    lib/arm64-v8a/libopencode.so \
    lib/arm64-v8a/libopencode-crhandler.so \
    lib/arm64-v8a/libtermux.so \
    lib/arm64-v8a/libproot.so \
    lib/arm64-v8a/libproot-loader.so \
    lib/arm64-v8a/libtalloc.so \
    lib/arm64-v8a/libandroid-shmem.so \
    lib/arm64-v8a/libguestcmd.so \
    assets/linux-rootfs.tar.gz.bin \
    assets/licenses/NOTICE.txt \
    assets/licenses/SOURCE.txt \
    assets/licenses/ROOTFS-PACKAGES.txt \
    assets/licenses/TERMUX-LICENSE.md \
    assets/licenses/0BSD.txt \
    assets/licenses/Apache-2.0.txt \
    assets/licenses/BSD-2-Clause.txt \
    assets/licenses/BSD-3-Clause-libandroid-shmem.txt \
    assets/licenses/GPL-2.0-only.txt \
    assets/licenses/GPL-2.0-or-later.txt \
    assets/licenses/GPL-3.0-only.txt \
    assets/licenses/GPL-3.0-or-later.txt \
    assets/licenses/ISC.txt \
    assets/licenses/LGPL-2.1-or-later.txt \
    assets/licenses/LGPL-3.0-or-later.txt \
    assets/licenses/MIT.txt \
    assets/licenses/MPL-2.0.txt \
    assets/licenses/PSF-Python.txt \
    assets/licenses/Public-Domain.txt \
    assets/licenses/X11.txt \
    assets/licenses/Zlib.txt \
    assets/licenses/blessing-sqlite.txt \
    assets/licenses/bzip2-1.0.6.txt \
    assets/licenses/curl.txt; do
    if ! grep -Fxq "$required" <<<"$entries"; then
        echo "MISSING from APK: $required" >&2
        exit 1
    fi
    unzip -q -o "$APK" "$required" -d "$tmp"
    echo "present: $required ($(wc -c < "$tmp/$required") bytes)"
done

if grep -Fxq "assets/linux-rootfs.tar" <<<"$entries"; then
    echo "Rootfs asset was unexpectedly decompressed by AAPT" >&2
    exit 1
fi

check_sha() {
    local path="$1" expected="$2" label="$3"
    local actual
    actual="$(sha256sum "$path" | awk '{print $1}')"
    [[ "$actual" == "$expected" ]] || {
        echo "$label checksum mismatch: $actual" >&2
        exit 1
    }
    echo "$label checksum verified"
}

check_sha "$tmp/lib/arm64-v8a/libopencode.so" "$EXPECTED_BIN_SHA256" "libopencode.so"
check_sha "$tmp/lib/arm64-v8a/libopencode-crhandler.so" "$EXPECTED_SHIM_SHA256" "libopencode-crhandler.so"
check_sha "$tmp/lib/arm64-v8a/libproot.so" "$EXPECTED_PROOT_SHA256" "libproot.so"
check_sha "$tmp/lib/arm64-v8a/libproot-loader.so" "$EXPECTED_LOADER_SHA256" "libproot-loader.so"
check_sha "$tmp/lib/arm64-v8a/libtalloc.so" "$EXPECTED_TALLOC_SHA256" "libtalloc.so"
check_sha "$tmp/lib/arm64-v8a/libandroid-shmem.so" "$EXPECTED_SHMEM_SHA256" "libandroid-shmem.so"
if [[ -n "$EXPECTED_GUESTCMD_SHA256" ]]; then
    check_sha "$tmp/lib/arm64-v8a/libguestcmd.so" "$EXPECTED_GUESTCMD_SHA256" "libguestcmd.so"
else
    echo "libguestcmd.so checksum skipped (built from source; set GUESTCMD_SHA256 to enforce)"
fi
check_sha "$tmp/assets/linux-rootfs.tar.gz.bin" "$EXPECTED_ROOTFS_SHA256" "linux rootfs"

rootfs_size="$(wc -c < "$tmp/assets/linux-rootfs.tar.gz.bin")"
[[ "$rootfs_size" == "$EXPECTED_ROOTFS_SIZE" ]] || {
    echo "Rootfs size mismatch: $rootfs_size (expected $EXPECTED_ROOTFS_SIZE)" >&2
    exit 1
}
gzip -t "$tmp/assets/linux-rootfs.tar.gz.bin"
echo "Linux rootfs size and gzip integrity verified"
echo "APK payload, Linux runtime, and notice assets verified"
