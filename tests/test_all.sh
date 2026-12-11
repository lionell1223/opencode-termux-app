#!/bin/sh
# OpenCode Termux device-side checks.
#
# Run from the app terminal (Android shell with the Linux shims) or from inside
# the Linux environment:
#   sh /sdcard/Download/test_all.sh
#
# It only reads packages and writes one temporary file in Downloads; it never
# installs anything and never needs root. Missing tools are reported as SKIP.
set -u

PASS=0
FAIL=0
SKIP=0

pass() { PASS=$((PASS + 1)); printf 'PASS  %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf 'FAIL  %s\n' "$1"; }
skip() { SKIP=$((SKIP + 1)); printf 'SKIP  %s\n' "$1"; }

echo "== OpenCode Termux environment checks =="
echo "id:   $(id 2>/dev/null || echo unknown)"
echo "PATH: $PATH"
echo

echo "-- Python --"
if command -v python3 >/dev/null 2>&1; then
    if [ "$(python3 -c "print('ok')" 2>/dev/null)" = "ok" ]; then
        pass "python3 -c print('ok')"
    else
        fail "python3 -c print('ok')"
    fi
    if python3 -m pip --version >/dev/null 2>&1; then
        pass "python3 -m pip --version ($(python3 -m pip --version 2>/dev/null | cut -d' ' -f1-2))"
    else
        fail "python3 -m pip --version (run the Python bootstrap)"
    fi
    if python3 -c "import requests" >/dev/null 2>&1; then
        pass "import requests"
    else
        skip "import requests (python3 -m pip install requests)"
    fi
    if python3 -c "import Crypto; print(Crypto.__version__)" >/dev/null 2>&1; then
        pass "import Crypto (pycryptodome $(python3 -c 'import Crypto; print(Crypto.__version__)' 2>/dev/null))"
        if python3 - <<'PY' >/dev/null 2>&1
from Crypto.Cipher import AES
key = b'0123456789abcdef0123456789abcdef'
nonce = b'0123456789ab'
cipher = AES.new(key, AES.MODE_GCM, nonce=nonce)
text = b'opencode termux'
encrypted, tag = cipher.encrypt_and_digest(text)
decipher = AES.new(key, AES.MODE_GCM, nonce=nonce)
assert decipher.decrypt_and_verify(encrypted, tag) == text
PY
        then
            pass "pycryptodome AES-GCM round trip"
        else
            fail "pycryptodome AES-GCM round trip"
        fi
    else
        skip "import Crypto (python3 -m pip install pycryptodome)"
    fi
else
    skip "python3 (open the Linux shell or run Bootstrap Python)"
fi
echo

echo "-- Package manager --"
if command -v pkg >/dev/null 2>&1; then
    pass "pkg available ($(command -v pkg))"
elif command -v apk >/dev/null 2>&1; then
    pass "apk available (Alpine rootfs without the pkg shim)"
elif command -v apt-get >/dev/null 2>&1; then
    pass "apt-get available (Debian/Ubuntu rootfs)"
else
    skip "no pkg/apk/apt on PATH"
fi
echo

echo "-- Shared storage --"
STORAGE_DIR=""
for candidate in /sdcard/Download /storage/emulated/0/Download "${HOME:-/nonexistent}/storage/downloads"; do
    if [ -d "$candidate" ]; then
        STORAGE_DIR="$candidate"
        break
    fi
done
if [ -n "$STORAGE_DIR" ]; then
    TEST_FILE="$STORAGE_DIR/.opencode-write-test-$$"
    if printf 'opencode-storage-test\n' >"$TEST_FILE" 2>/dev/null &&
        grep -q 'opencode-storage-test' "$TEST_FILE" 2>/dev/null; then
        pass "read/write $STORAGE_DIR"
        rm -f "$TEST_FILE"
    else
        fail "read/write $STORAGE_DIR (grant All files access in settings)"
        rm -f "$TEST_FILE" 2>/dev/null
    fi
else
    skip "no Downloads directory visible (grant All files access and reopen)"
fi
echo

echo "-- Process visibility (advisory) --"
if ps -A >/dev/null 2>&1; then
    pass "ps -A runs ($(ps -A 2>/dev/null | wc -l) lines visible)"
else
    skip "ps -A is unavailable"
fi
echo "NOTE: Android hides other apps' processes (hidepid=2). For the full list use"
echo "      ADB:     adb shell ps -A"
echo "      Shizuku: rish -c 'ps -A'"
echo "      Root:    Root mode (chroot) when su is available."
echo

echo "== Summary: $PASS passed, $FAIL failed, $SKIP skipped =="
[ "$FAIL" -eq 0 ] || exit 1
exit 0
