#!/usr/bin/env bash
# REA health check for the OpenCode Termux Linux rootfs.
# Run inside PRoot: bash scripts/verify-rea.sh
set -u
ok()   { echo "  OK   $*"; }
bad()  { echo "  FAIL $*"; }
warn() { echo "  WARN $*"; }
have() { command -v "$1" >/dev/null 2>&1; }
echo "== REA environment =="
if ps -axo pid= >/dev/null 2>&1; then
  ok "procps supports ps -axo ($(readlink -f /bin/ps 2>/dev/null || echo /bin/ps))"
else
  bad "ps lacks -axo; run scripts/bootstrap-rea.sh"
fi
if have node; then ok "node $(node --version)"; else bad "node missing"; fi
if have npm; then ok "npm $(npm --version)"; else bad "npm missing"; fi
if have rea-agents; then
  version="$(rea-agents --version 2>/dev/null || true)"
  ok "rea-agents $version at $(command -v rea-agents)"
  case "$version" in *7.1.0*) ;; *) warn "expected pinned rea-agents 7.1.0; run REA bootstrap" ;; esac
else
  bad "rea-agents missing; run scripts/bootstrap-rea.sh"
fi
if have rea-inspect; then
  ok "rea-inspect at $(command -v rea-inspect)"
else
  bad "rea-inspect missing; update/reopen the app so its asset is installed"
fi
if have python3; then
  ok "python $(python3 --version 2>&1)"
  if python3 -c 'import elftools, capstone' >/dev/null 2>&1; then
    ok "pyelftools + Capstone available"
  else
    warn "optional pyelftools/Capstone unavailable; base inspector still works"
  fi
else
  bad "python3 missing"
fi
GH="\${GHIDRA_INSTALL_DIR:-/opt/ghidra12/ghidra_12.2_PUBLIC}"
DEC="$GH/Ghidra/Features/Decompiler/os/linux_arm_64/decompile"
if [ -x "$GH/support/analyzeHeadless" ] && [ -x "$DEC" ] && have java && java -version >/dev/null 2>&1; then
  ok "local ARM64 Ghidra provider available"
else
  ok "local Ghidra provider disabled; use remote GitHub Actions analysis"
fi
if have rea-agents; then
  echo "== rea-agents doctor =="
  rea-agents doctor --json 2>/dev/null || warn "rea-agents doctor unavailable"
fi
echo "== done =="
