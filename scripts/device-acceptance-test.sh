#!/system/bin/sh
# Device acceptance test for the OpenCode Termux Linux shims.
# Run from the OpenCode Termux Android shell (the environment exports
# OPENCODE_* plus PROOT_LOADER/PROOT_TMP_DIR after the fix).
#
#   sh scripts/device-acceptance-test.sh
#
# On Android the root filesystem is read-only, so every temporary file goes to
# $TMPDIR (the app cache), never /tmp.

set -u

FILES_DIR="${OPENCODE_FILES_DIR:-/data/user/0/dev.opencode.termux/files}"
B="$FILES_DIR/bin"
PROJECTS="$FILES_DIR/projects"
ROOTFS="$FILES_DIR/linux/rootfs"
TMPD="${TMPDIR:-$FILES_DIR/../cache/tmp}"
mkdir -p "$TMPD" 2>/dev/null || TMPD="$PROJECTS"

PASS=0
FAIL=0

ok() { echo "PASS: $1"; PASS=$((PASS+1)); }
bad() { echo "FAIL: $1"; FAIL=$((FAIL+1)); }

echo "== OpenCode Termux shim acceptance =="
echo "FILES_DIR=$FILES_DIR"
echo "TMPD=$TMPD"
echo

# 1. direct shim execution (no `sh` prefix)
echo "--- BUG 1: direct shim execution / host proot env ---"
if out=$("$B/python3" --version 2>&1); then
    ok "python3 --version direct: $out"
else
    bad "python3 --version direct: $out"
fi
if echo "$out" | grep -q 'sanitize binding'; then
    bad "python3 emits 'can't sanitize binding' (empty OPENCODE_STORAGE)"
else
    ok "no empty-binding warnings"
fi
for cmd in "pip --version" "git --version" "bash -lc 'echo hi'" "pkg list" "curl --version"; do
    if sh -c "$B/$cmd" >/dev/null 2>&1; then
        ok "$cmd direct"
    else
        bad "$cmd direct"
    fi
done

# 2. project dir visible, cwd propagated
echo "--- BUG 2: project dir visible, cwd correct ---"
HOST_LISTING=$(ls -A "$PROJECTS" 2>/dev/null | tr '\n' ' ' | sed 's/ $//')
GUEST_LISTING=$("$B/python3" -c "import os;print(' '.join(sorted(os.listdir('$PROJECTS'))))" 2>/dev/null)
if [ "$HOST_LISTING" = "$GUEST_LISTING" ]; then
    ok "guest projects listing matches host: $GUEST_LISTING"
else
    bad "guest projects listing '$GUEST_LISTING' != host '$HOST_LISTING'"
fi

cd "$PROJECTS" 2>/dev/null || true
CWD_OUT=$("$B/python3" -c "import os;print(os.getcwd())" 2>/dev/null)
if [ "$CWD_OUT" = "$PROJECTS" ]; then
    ok "cwd from projects dir is $PROJECTS"
else
    bad "cwd from projects dir is '$CWD_OUT' (expected $PROJECTS)"
fi
mkdir -p "$PROJECTS/.cwd-probe" 2>/dev/null
cd "$PROJECTS/.cwd-probe" 2>/dev/null || true
CWD_OUT=$("$B/python3" -c "import os;print(os.getcwd())" 2>/dev/null)
if [ "$CWD_OUT" = "$PROJECTS/.cwd-probe" ]; then
    ok "cwd in subdirectory is mapped"
else
    bad "cwd in subdirectory is '$CWD_OUT'"
fi
rmdir "$PROJECTS/.cwd-probe" 2>/dev/null
cd "$PROJECTS" 2>/dev/null || true

# 3. writes land in the real host dir, not a rootfs phantom
echo "--- BUG 2 continued: writes go to real host dir ---"
TESTFILE="$PROJECTS/.opencode_shim_test_$$"
rm -f "$TESTFILE" 2>/dev/null
"$B/python3" -c "open('$TESTFILE','w').write('ok')" >/dev/null 2>&1
if [ -f "$TESTFILE" ]; then
    ok "test file created in real host projects dir"
else
    bad "test file not created in host projects dir"
fi
rm -f "$TESTFILE" 2>/dev/null

# 4. pip has no ~ip leftovers
echo "--- BUG 4: pip list clean ---"
if "$B/pip" list 2>&1 | grep -qi '~ip'; then
    bad "pip list shows ~ip warning"
else
    ok "pip list has no ~ip warning"
fi

# 5. no dead shims (absolute busybox symlinks must resolve inside the rootfs)
echo "--- BUG 3: no dead shims ---"
DEAD=0
for name in python python3 pip pip3 pkg bash git nano curl wget tar unzip vi gcc make cmake; do
    out=$("$B/$name" --version 2>&1)
    if echo "$out" | grep -qi 'not in the Linux rootfs'; then
        bad "$name: not in rootfs"
        DEAD=$((DEAD+1))
    fi
done
[ "$DEAD" -eq 0 ] && ok "no dead shims"

# 6. concurrent shims + DNS (writable temp dir!)
echo "--- BUG 5: concurrent shims + DNS ---"
"$B/python3" -c "import urllib.request;print(urllib.request.urlopen('https://pypi.org',timeout=10).status)" >"$TMPD/dns_1" 2>&1 &
P1=$!
"$B/python3" -c "import urllib.request;print(urllib.request.urlopen('https://pypi.org',timeout=10).status)" >"$TMPD/dns_2" 2>&1 &
P2=$!
wait $P1; R1=$?
wait $P2; R2=$?
if [ "$R1" -eq 0 ] && [ "$R2" -eq 0 ]; then
    ok "two concurrent python shims succeeded (DNS ok: $(cat "$TMPD/dns_1") $(cat "$TMPD/dns_2"))"
else
    bad "concurrent shims failed (rc1=$R1 rc2=$R2): $(cat "$TMPD/dns_1") $(cat "$TMPD/dns_2")"
fi
rm -f "$TMPD/dns_1" "$TMPD/dns_2" 2>/dev/null

echo
echo "== RESULT: $PASS passed, $FAIL failed =="
[ "$FAIL" -eq 0 ]
