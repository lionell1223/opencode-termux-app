package dev.opencode.termux

/**
 * Guest-side REA bootstrap. Android ARM64 uses local triage plus native
 * r2ghidra (C++/no JVM), with full Ghidra available remotely on x86_64.
 */
object ReaBootstrap {
    const val GUEST_PATH = "/home/opencode/.opencode/bootstrap-rea.sh"

    val SCRIPT: String = buildString {
        appendLine("#!/bin/bash")
        appendLine("set -u")
        appendLine("export PIP_DISABLE_PIP_VERSION_CHECK=1 PIP_NO_CACHE_DIR=1 PIP_DEFAULT_TIMEOUT=60")
        appendLine("echo '== OpenCode Termux REA bootstrap =='")
        appendLine("GHIDRA_DIR=\"\${GHIDRA_INSTALL_DIR:-/opt/ghidra12/ghidra_12.2_PUBLIC}\"")
        appendLine("have() { command -v \"\$1\" >/dev/null 2>&1; }")
        appendLine("")
        appendLine("# REA process ownership expects procps-compatible ps -axo.")
        appendLine("if ! ps -axo pid= >/dev/null 2>&1 && have apk; then apk add --no-cache procps || echo 'WARN: procps install failed' >&2; fi")
        appendLine("if [ -x /usr/bin/ps ]; then ln -sf /usr/bin/ps /bin/ps 2>/dev/null || true; fi")
        appendLine("if ps -axo pid=,ppid=,pgid=,uid=,stat=,command= >/dev/null 2>&1; then echo 'procps: OK'; else echo 'WARN: ps -axo unavailable' >&2; fi")
        appendLine("")
        appendLine("# REA MCP server")
        appendLine("if ! have node || ! have npm; then apk add --no-cache nodejs npm || echo 'WARN: Node/npm install failed' >&2; fi")
        appendLine("if have npm && { ! have rea-agents || ! (rea-agents --version 2>/dev/null | grep -q '7.1.0'); }; then npm install -g rea-agents@7.1.0 || echo 'WARN: rea-agents install failed' >&2; fi")
        appendLine("")
        appendLine("# Optional parser/disassembler enhancements; base inspector remains stdlib-only.")
        appendLine("if have apk; then apk add --no-cache py3-pyelftools py3-capstone 2>/dev/null || true; fi")
        appendLine("if have python3; then")
        appendLine("  python3 -c 'import elftools, capstone' >/dev/null 2>&1 || python3 -m pip install --break-system-packages --no-cache-dir --retries 2 pyelftools capstone || echo 'WARN: optional pyelftools/Capstone unavailable' >&2")
        appendLine("  python3 /usr/local/bin/rea_inspect.py --help >/dev/null && echo 'rea-inspect: installed'")
        appendLine("fi")
        appendLine("")
        appendLine("# Stable REA MCP environment; Ghidra runs on the remote x86_64 Actions runner.")
        appendLine("RC=\"\$HOME/.bashrc\"; touch \"\$RC\"")
        appendLine("for line in 'export REA_MCP_CLIENT=opencode' 'export REA_MCP_TOOLSET=core'; do")
        appendLine("  grep -Fqx \"\$line\" \"\$RC\" 2>/dev/null || echo \"\$line\" >> \"\$RC\"")
        appendLine("done")
        appendLine("# Native Ghidra decompiler for radare2; no Java/JDK probe or Ghidra install.")
        appendLine("unset REA_ANALYSIS_PROVIDER GHIDRA_INSTALL_DIR JAVA_HOME")
        appendLine("if [ -x /usr/local/bin/rea-native-setup ]; then /usr/local/bin/rea-native-setup || echo 'WARN: native r2ghidra setup failed; remote Ghidra remains available' >&2; else echo 'WARN: rea-native-setup asset is missing' >&2; fi")
        appendLine("if command -v r2 >/dev/null 2>&1 && r2 -q -c 'pdg?' -- /dev/null 2>&1 | grep -Fq 'Native Ghidra decompiler plugin'; then echo 'Local native decompiler: r2ghidra (pdg) ready'; else echo 'WARN: local r2ghidra unavailable; use remote Ghidra workflow' >&2; fi")
        appendLine("if have rea-agents; then rea-agents --version 2>/dev/null || true; rea-agents doctor --json 2>/dev/null || true; else echo 'WARN: rea-agents is not installed' >&2; fi")
    }
}
