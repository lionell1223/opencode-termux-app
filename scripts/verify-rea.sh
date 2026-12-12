#!/usr/bin/env bash
# REA health check for the OpenCode Termux Linux rootfs.
# Run inside the Linux shell (proot):  bash scripts/verify-rea.sh
set -u

ok()   { echo "  OK   $*"; }
bad()  { echo "  FAIL $*"; }
have() { command -v "$1" >/dev/null 2>&1; }

echo "== REA environment =="
echo "GHIDRA_INSTALL_DIR=${GHIDRA_INSTALL_DIR:-<unset>}"
echo "JAVA_HOME=${JAVA_HOME:-<unset>}"

# 1. procps (REA process-ownership / ADB tools)
if ps -axo pid= >/dev/null 2>&1; then
  ok "ps supports -axo ($(readlink -f /bin/ps 2>/dev/null))"
else
  bad "ps lacks -axo; run scripts/bootstrap-rea.sh (procps)"
fi

# 2. Node + REA
if have node; then ok "node $(node --version)"; else bad "node missing"; fi
if have rea-agents; then
  ok "rea-agents $(rea-agents --version 2>/dev/null) at $(command -v rea-agents)"
else
  bad "rea-agents missing; run scripts/bootstrap-rea.sh"
fi

# 3. Java + Ghidra
if have java; then ok "java $(java -version 2>&1 | head -1)"; else bad "java missing (--with-ghidra)"; fi
GH="${GHIDRA_INSTALL_DIR:-/opt/ghidra12/ghidra_12.2_PUBLIC}"
if [ -x "$GH/support/analyzeHeadless" ]; then ok "ghidra $GH"; else bad "ghidra missing at $GH"; fi
DEC="$GH/Ghidra/Features/Decompiler/os/linux_arm_64/decompile"
if [ -x "$DEC" ]; then ok "native decompiler $DEC"; else bad "arm64 decompiler missing at $DEC"; fi

# 4. REA doctor summary (name + ok), best effort
if have rea-agents; then
  echo "== rea-agents doctor =="
  rea-agents doctor --json 2>/dev/null | python3 -c '
import json,sys
try: d=json.load(sys.stdin)
except Exception: print("  (doctor output not JSON)"); sys.exit(0)
for c in d.get("checks", []):
    print(("  OK   " if c.get("ok") else "  FAIL ") + c.get("name","?") + (" - " + str(c.get("detail")) if c.get("detail") else ""))
' || echo "  (doctor failed)"
fi

echo "== done =="
