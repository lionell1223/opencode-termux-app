package dev.opencode.termux

/**
 * Guest-side bootstrap: install Node.js + npm into the Alpine rootfs so the
 * Android-side `npx`/`node` shims (libguestcmd → proot) can run REA MCP.
 */
object NodeBootstrap {
    const val GUEST_PATH = "/home/opencode/.opencode/bootstrap-node.sh"

    val SCRIPT: String = buildString {
        appendLine("#!/bin/bash")
        appendLine("set -u")
        appendLine("echo '== OpenCode Termux Node + REA bootstrap =='")
        appendLine("have() { command -v \"\$1\" >/dev/null 2>&1; }")
        appendLine("")
        appendLine("install_node() {")
        appendLine("  if have apk; then")
        appendLine("    apk add --no-cache nodejs npm || apk add --no-cache nodejs-current npm || return 1")
        appendLine("    return 0")
        appendLine("  fi")
        appendLine("  if have apt-get; then")
        appendLine("    apt-get update && apt-get install -y nodejs npm || return 1")
        appendLine("    return 0")
        appendLine("  fi")
        appendLine("  return 1")
        appendLine("}")
        appendLine("")
        appendLine("if ! have node || ! have npx; then")
        appendLine("  echo 'Node/npm missing — installing into rootfs...'")
        appendLine("  if ! install_node; then")
        appendLine("    echo 'Node install failed. From Linux shell: apk add nodejs npm' >&2")
        appendLine("    exit 1")
        appendLine("  fi")
        appendLine("fi")
        appendLine("")
        appendLine("echo \"node: \$(node --version 2>&1)\"")
        appendLine("echo \"npm:  \$(npm --version 2>&1)\"")
        appendLine("echo \"npx:  \$(command -v npx)\"")
        appendLine("")
        appendLine("# Pre-install REA so MCP does not run slow npx -y download on every connect")
        appendLine("if ! have rea-agents || ! (rea-agents --version 2>/dev/null | grep -q '7.1.0'); then")
        appendLine("  echo 'Installing rea-agents@7.1.0 globally (one-time, avoids MCP timeout)...'")
        appendLine("  npm install -g rea-agents@7.1.0 || {")
        appendLine("    echo 'npm install -g rea-agents failed — check network in Linux shell' >&2")
        appendLine("    exit 1")
        appendLine("  }")
        appendLine("fi")
        appendLine("RA=\$(command -v rea-agents || true)")
        appendLine("if [ -n \"\$RA\" ] && [ \"\$RA\" != /usr/bin/rea-agents ]; then")
        appendLine("  ln -sf \"\$RA\" /usr/bin/rea-agents 2>/dev/null || cp -f \"\$RA\" /usr/bin/rea-agents 2>/dev/null || true")
        appendLine("fi")
        appendLine("echo \"rea-agents: \$(command -v rea-agents || true)\"")
        appendLine("rea-agents --version 2>/dev/null || npx --no-install rea-agents --version 2>/dev/null || true")
        appendLine("echo 'Node + REA bootstrap complete.'")
    }

}
