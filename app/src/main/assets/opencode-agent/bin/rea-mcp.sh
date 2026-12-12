#!/system/bin/sh
# Launch rea-agents MCP with a resolved node/npx. OpenCode spawns MCP with a
# minimal PATH; bare "npx" then fails with ChildProcess.spawn NotFound.
set -e

try_add() {
  [ -n "$1" ] && [ -d "$1" ] && PATH="$1:$PATH"
}

# Common locations: host, Termux prefix, PRoot guest, nvm
try_add /usr/local/bin
try_add /usr/bin
try_add /bin
try_add "$PREFIX/bin"
try_add /data/data/com.termux/files/usr/bin
try_add "$HOME/.local/bin"
try_add "$HOME/.nvm/versions/node/$(ls "$HOME/.nvm/versions/node" 2>/dev/null | tail -1)/bin"
try_add /opt/nodejs/bin
export PATH

resolve() {
  command -v "$1" 2>/dev/null || true
}

NPX="$(resolve npx)"
NODE="$(resolve node)"

if [ -z "$NPX" ] && [ -n "$NODE" ]; then
  # npm-bundled npx next to node
  CAND="$(dirname "$NODE")/npx"
  [ -x "$CAND" ] && NPX="$CAND"
fi

if [ -z "$NPX" ]; then
  echo "rea-mcp: npx/node not found on PATH=$PATH" >&2
  echo "Install Node (^22.23.4 || ^24.22.1 || >=26.12.1) where OpenCode runs MCP," >&2
  echo "or set REA_NPX to an absolute path." >&2
  exit 127
fi

if [ -n "$REA_NPX" ] && [ -x "$REA_NPX" ]; then
  NPX="$REA_NPX"
fi

export GHIDRA_INSTALL_DIR="${GHIDRA_INSTALL_DIR:-/opt/ghidra17/ghidra_11.1.2_PUBLIC}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}"
export REA_ANALYSIS_PROVIDER="${REA_ANALYSIS_PROVIDER:-ghidra}"
export REA_MCP_CLIENT="${REA_MCP_CLIENT:-opencode}"
export REA_MCP_TOOLSET="${REA_MCP_TOOLSET:-core}"

exec "$NPX" -y rea-agents@latest mcp --toolset core "$@"
