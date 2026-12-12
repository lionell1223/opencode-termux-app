#!/usr/bin/env bash
set -euo pipefail
GHIDRA_DEFAULT="/opt/ghidra17/ghidra_11.1.2_PUBLIC"
JAVA_DEFAULT="/usr/lib/jvm/java-17-openjdk"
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
NODE_VER="$(node --version | sed 's/^v//')"
echo "node $NODE_VER"
if [[ ! -x "${GHIDRA_INSTALL_DIR}/support/analyzeHeadless" ]]; then
  echo "WARN: analyzeHeadless not found under $GHIDRA_INSTALL_DIR"
fi
RC="${HOME}/.bashrc"
touch "$RC"
for line in \
  "export GHIDRA_INSTALL_DIR=${GHIDRA_INSTALL_DIR}" \
  "export JAVA_HOME=${JAVA_HOME}" \
  "export REA_ANALYSIS_PROVIDER=${REA_ANALYSIS_PROVIDER}"
do
  grep -Fqx "$line" "$RC" 2>/dev/null || echo "$line" >>"$RC"
done
mkdir -p "${HOME}/.config/opencode/skills"
npx -y rea-agents@latest doctor --json || true
npx -y rea-agents@latest setup --client opencode --mode hybrid --toolset core \
  --install-skill "${HOME}/.config/opencode/skills" 2>/dev/null \
  || npx -y skills add morluto/rea --skill reverse-engineer-anything 2>/dev/null \
  || echo "skill install skipped; APK assets still ship the skill"
echo "Done. Restart OpenCode: opencode mcp list && opencode mcp debug rea"
