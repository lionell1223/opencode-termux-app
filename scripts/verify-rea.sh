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
if have r2; then
  ok "radare2 $(r2 -v 2>/dev/null | head -n1)"
  if r2 -q -c 'pdg?' -- /dev/null 2>&1 | grep -Fq 'Native Ghidra decompiler plugin'; then
    ok "r2ghidra native decompiler loaded (pdg)"
  else
    bad "r2ghidra pdg command unavailable; run /usr/local/bin/rea-native-setup"
  fi
else
  bad "radare2 missing; run /usr/local/bin/rea-native-setup"
fi
if have rea-decompile; then
  ok "rea-decompile helper installed"
else
  bad "rea-decompile helper missing; update/reopen the app"
fi
ok "No local JVM/Ghidra is required; remote Ghidra remains available for full headless analysis."
if have rea-agents; then
  echo "== rea-agents doctor =="
  rea-agents doctor --json 2>/dev/null || warn "rea-agents doctor unavailable"
fi
echo "== done =="
