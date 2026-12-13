#!/usr/bin/env bash
# REA PRoot setup: install REA (+ optional Ghidra) and the opencode skill.
#   scripts/setup-rea-proot.sh [--no-ghidra] (remote Ghidra is the default)
# Run inside the Linux shell (proot), or host-side if proot wraps this script.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WITH_GHIDRA=0
for arg in "$@"; do
  case "$arg" in
    --with-ghidra) WITH_GHIDRA=1 ;;
    --no-ghidra)   WITH_GHIDRA=0 ;;
  esac
done

GHIDRA_DEFAULT="/opt/ghidra12/ghidra_12.2_PUBLIC"
JAVA_DEFAULT="/usr/lib/jvm/java-25-openjdk"
export GHIDRA_INSTALL_DIR="${GHIDRA_INSTALL_DIR:-$GHIDRA_DEFAULT}"
export JAVA_HOME="${JAVA_HOME:-$JAVA_DEFAULT}"
export REA_ANALYSIS_PROVIDER="${REA_ANALYSIS_PROVIDER:-ghidra}"
export REA_MCP_CLIENT="${REA_MCP_CLIENT:-opencode}"
export REA_MCP_TOOLSET="${REA_MCP_TOOLSET:-core}"

echo "== REA PRoot setup =="
echo "GHIDRA_INSTALL_DIR=$GHIDRA_INSTALL_DIR"
echo "JAVA_HOME=$JAVA_HOME"
command -v node >/dev/null || { echo "missing node"; exit 1; }
command -v npm >/dev/null || { echo "missing npm"; exit 1; }
echo "node $(node --version)"

if [ "$WITH_GHIDRA" = 1 ]; then
  bash "$HERE/bootstrap-rea.sh" --with-ghidra
else
  bash "$HERE/bootstrap-rea.sh" --no-ghidra
fi

mkdir -p "${HOME}/.config/opencode/skills"
# setup accepts --toolset; the MCP launch itself must be exactly: rea-agents mcp
rea-agents setup --client opencode --mode hybrid --toolset core \
  --install-skill "${HOME}/.config/opencode/skills" 2>/dev/null \
  || npx -y rea-agents@latest setup --client opencode --mode hybrid --toolset core \
    --install-skill "${HOME}/.config/opencode/skills" 2>/dev/null \
  || echo "skill install skipped; APK assets still ship the skill"
echo "Done. Restart OpenCode: opencode mcp list && opencode mcp debug rea"
