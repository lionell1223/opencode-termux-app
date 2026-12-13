#!/usr/bin/env bash
# REA PRoot setup. Android ARM64 uses native r2ghidra (no JVM) and remote Ghidra.
#   scripts/setup-rea-proot.sh [--no-ghidra]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
for arg in "$@"; do
  case "$arg" in
    --no-ghidra) ;;
    --with-ghidra)
      echo "Local Ghidra ARM64 decompilation is unsupported by the standard distribution."
      echo "Use the remote GitHub Actions workflow instead."
      exit 2
      ;;
    *) echo "Unknown option: $arg" >&2; exit 2 ;;
  esac
done
export REA_MCP_CLIENT="\${REA_MCP_CLIENT:-opencode}"
export REA_MCP_TOOLSET="\${REA_MCP_TOOLSET:-core}"
echo "== REA PRoot setup =="
command -v node >/dev/null || { echo "missing node" >&2; exit 1; }
command -v npm >/dev/null || { echo "missing npm" >&2; exit 1; }
echo "node $(node --version)"
echo "npm $(npm --version)"
bash "$HERE/bootstrap-rea.sh"
mkdir -p "\${HOME}/.config/opencode/skills"
if command -v rea-agents >/dev/null 2>&1; then
  rea-agents setup --client opencode --mode hybrid --toolset core \
    --install-skill "\${HOME}/.config/opencode/skills" 2>/dev/null \
    || echo "skill install skipped; APK assets still ship the skill"
else
  npx -y rea-agents@7.1.0 setup --client opencode --mode hybrid --toolset core \
    --install-skill "\${HOME}/.config/opencode/skills" 2>/dev/null \
    || echo "skill install skipped; APK assets still ship the skill"
fi
echo "Done. Local triage: rea-inspect. Local native decompilation: rea-decompile FILE ADDRESS (r2ghidra). Full Ghidra: GitHub Actions > REA remote analysis."
