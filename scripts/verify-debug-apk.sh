#!/usr/bin/env bash
#
# Verify that a built debug APK contains the required AArch64 native payloads.
#
set -euo pipefail

APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
EXPECTED_BIN_SHA256="${OPENCODE_BIN_SHA256:-73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907}"
EXPECTED_SHIM_SHA256="${OPENCODE_SHIM_SHA256:-33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5}"

[[ -f "$APK" ]] || { echo "APK not found: $APK" >&2; exit 1; }
command -v unzip >/dev/null 2>&1 || { echo "unzip is required" >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

entries="$(unzip -Z1 "$APK")"
for required in \
    lib/arm64-v8a/libopencode.so \
    lib/arm64-v8a/libopencode-crhandler.so \
    lib/arm64-v8a/libtermux.so; do
    if ! grep -Fxq "$required" <<<"$entries"; then
        echo "MISSING from APK: $required" >&2
        exit 1
    fi
    unzip -q -o "$APK" "$required" -d "$tmp"
    echo "present: $required ($(wc -c < "$tmp/$required") bytes)"
done

bin_sha="$(sha256sum "$tmp/lib/arm64-v8a/libopencode.so" | awk '{print $1}')"
shim_sha="$(sha256sum "$tmp/lib/arm64-v8a/libopencode-crhandler.so" | awk '{print $1}')"
[[ "$bin_sha" == "$EXPECTED_BIN_SHA256" ]] || {
    echo "libopencode.so checksum mismatch: $bin_sha" >&2
    exit 1
}
[[ "$shim_sha" == "$EXPECTED_SHIM_SHA256" ]] || {
    echo "libopencode-crhandler.so checksum mismatch: $shim_sha" >&2
    exit 1
}
echo "APK native payload checksums verified"
