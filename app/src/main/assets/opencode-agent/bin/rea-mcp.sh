#!/bin/sh
# Invoked as: sh "$HOME/bin/rea-mcp.sh"  (never rely on +x / shebang on Android /data)
# OpenCode MCP spawn has a minimal PATH; resolve npx then run rea-agents.
set -e

PATH="/usr/local/bin:/usr/bin:/bin:${PREFIX:+$PREFIX/bin:}${HOME}/.local/bin:${HOME}/bin:${PATH}"
export PATH

if [ -n "$REA_NPX" ] && [ -x "$REA_NPX" ]; then
  exec "$REA_NPX" -y rea-agents@latest mcp "$@"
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

GHIDRA_DIR="${GHIDRA_INSTALL_DIR:-/opt/ghidra12/ghidra_12.2_PUBLIC}"
JAVA_DIR="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}"
GHIDRA_DEC="$GHIDRA_DIR/Ghidra/Features/Decompiler/os/linux_arm_64/decompile"
if [ -x "$GHIDRA_DIR/support/analyzeHeadless" ] && [ -x "$GHIDRA_DEC" ] && [ -x "$JAVA_DIR/bin/java" ] && "$JAVA_DIR/bin/java" -version >/dev/null 2>&1; then
  export GHIDRA_INSTALL_DIR="$GHIDRA_DIR" JAVA_HOME="$JAVA_DIR" REA_ANALYSIS_PROVIDER=ghidra
else
  unset REA_ANALYSIS_PROVIDER GHIDRA_INSTALL_DIR JAVA_HOME
fi
export REA_MCP_CLIENT="${REA_MCP_CLIENT:-opencode}"
export REA_MCP_TOOLSET="${REA_MCP_TOOLSET:-core}"

exec "$NPX" -y rea-agents@latest mcp "$@"
