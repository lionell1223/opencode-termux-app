#!/bin/sh
# Invoked as: sh "$HOME/bin/rea-mcp.sh"  (never rely on +x / shebang on Android /data)
# OpenCode MCP spawn has a minimal PATH; resolve npx then run rea-agents.
set -e

PATH="/usr/local/bin:/usr/bin:/bin:${PREFIX:+$PREFIX/bin:}${HOME}/.local/bin:${HOME}/bin:${PATH}"
export PATH

if [ -n "$REA_NPX" ] && [ -x "$REA_NPX" ]; then
  exec "$REA_NPX" -y rea-agents@latest mcp --toolset core "$@"
fi

NPX=$(command -v npx 2>/dev/null || true)
if [ -z "$NPX" ] && command -v node >/dev/null 2>&1; then
  CAND="$(dirname "$(command -v node)")/npx"
  [ -x "$CAND" ] && NPX="$CAND"
fi

if [ -z "$NPX" ]; then
  echo "rea-mcp: npx not found on PATH=$PATH" >&2
  echo "Install Node (^22.23.4 || ^24.22.1 || >=26.12.1) or set REA_NPX to absolute npx." >&2
  exit 127
fi

export GHIDRA_INSTALL_DIR="${GHIDRA_INSTALL_DIR:-/opt/ghidra17/ghidra_11.1.2_PUBLIC}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}"
export REA_ANALYSIS_PROVIDER="${REA_ANALYSIS_PROVIDER:-ghidra}"
export REA_MCP_CLIENT="${REA_MCP_CLIENT:-opencode}"
export REA_MCP_TOOLSET="${REA_MCP_TOOLSET:-core}"

exec "$NPX" -y rea-agents@latest mcp --toolset core "$@"
