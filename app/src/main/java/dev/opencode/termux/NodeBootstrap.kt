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
        appendLine("echo '== OpenCode Termux Node bootstrap =='")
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
        appendLine("if have node && have npm && have npx; then")
        appendLine("  echo \"node: \$(node --version 2>&1)\"")
        appendLine("  echo \"npm:  \$(npm --version 2>&1)\"")
        appendLine("  echo \"npx:  \$(command -v npx)\"")
        appendLine("  exit 0")
        appendLine("fi")
        appendLine("")
        appendLine("echo 'Node/npm missing — installing into rootfs...'")
        appendLine("if ! install_node; then")
        appendLine("  echo 'Node install failed. From Linux shell: pkg install nodejs npm' >&2")
        appendLine("  exit 1")
        appendLine("fi")
        appendLine("")
        appendLine("if ! have node || ! have npx; then")
        appendLine("  echo 'node/npx still missing after install' >&2")
        appendLine("  exit 1")
        appendLine("fi")
        appendLine("echo \"node: \$(node --version 2>&1)\"")
        appendLine("echo \"npm:  \$(npm --version 2>&1)\"")
        appendLine("echo 'Node bootstrap complete.'")
    }
}
