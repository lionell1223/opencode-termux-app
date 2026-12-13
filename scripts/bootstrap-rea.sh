#!/usr/bin/env bash
# REA bootstrap for the Alpine PRoot guest.
# Local ARM64 triage is lightweight; Ghidra decompilation is delegated to CI.
set -u
export PIP_DISABLE_PIP_VERSION_CHECK=1 PIP_NO_CACHE_DIR=1 PIP_DEFAULT_TIMEOUT=60

have() { command -v "$1" >/dev/null 2>&1; }
say() { printf '== %s\n' "$*"; }
warn() { printf 'WARN: %s\n' "$*" >&2; }

say "OpenCode Termux REA bootstrap"
GHIDRA_DIR="${GHIDRA_INSTALL_DIR:-/opt/ghidra12/ghidra_12.2_PUBLIC}"
printf 'architecture: %s\n' "$(uname -m 2>/dev/null || echo unknown)"

if ! ps -axo pid= >/dev/null 2>&1 && have apk; then
  apk add --no-cache procps || warn "procps install failed"
fi
if [ -x /usr/bin/ps ]; then ln -sf /usr/bin/ps /bin/ps 2>/dev/null || true; fi
ps -axo pid=,ppid=,pgid=,uid=,stat=,command= >/dev/null 2>&1 \
  && say "procps: OK" || warn "ps -axo unavailable; REA process tools may be limited"

if ! have node || ! have npm; then
  apk add --no-cache nodejs npm || warn "Node/npm install failed"
fi
if have npm && { ! have rea-agents || ! (rea-agents --version 2>/dev/null | grep -q '7.1.0'); }; then
  npm install -g rea-agents@7.1.0 || warn "rea-agents install failed"
fi

if have apk; then
  apk add --no-cache py3-pyelftools py3-capstone 2>/dev/null || true
fi
if have python3; then
  python3 -c 'import elftools, capstone' >/dev/null 2>&1 || \
    python3 -m pip install --break-system-packages --no-cache-dir --retries 2 pyelftools capstone \
    || warn "optional pyelftools/Capstone unavailable; base inspector still works"
  if [ -x /usr/local/bin/rea-inspect ]; then
    /usr/local/bin/rea-inspect --help >/dev/null && say "rea-inspect: ready"
  else
    warn "rea-inspect not installed by app asset installer"
  fi
fi

RC="$HOME/.bashrc"
touch "$RC"
for line in \
  'export REA_MCP_CLIENT=opencode' \
  'export REA_MCP_TOOLSET=core'
do
  grep -Fqx "$line" "$RC" 2>/dev/null || echo "$line" >> "$RC"
done

if [ -x "$GHIDRA_DIR/support/analyzeHeadless" ] && [ -x "$GHIDRA_DIR/Ghidra/Features/Decompiler/os/linux_arm_64/decompile" ] && have java && java -version >/dev/null 2>&1; then export REA_ANALYSIS_PROVIDER=ghidra; say "Local Ghidra provider: available"; else unset REA_ANALYSIS_PROVIDER GHIDRA_INSTALL_DIR JAVA_HOME; sed -i '/^export REA_ANALYSIS_PROVIDER=ghidra$/d' "$RC" 2>/dev/null || true; say "Local triage ready. Ghidra is remote on x86_64 GitHub Actions."; fi
if have rea-agents; then
  rea-agents --version 2>/dev/null || true
  rea-agents doctor --json 2>/dev/null || true
else
  warn "rea-agents missing; check Node/npm network access"
fi
