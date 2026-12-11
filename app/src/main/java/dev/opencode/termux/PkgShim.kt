package dev.opencode.termux

/**
 * Termux-style `pkg` front-end backed by Alpine's `apk`. It is installed at
 * `/home/opencode/.local/bin/pkg` inside the rootfs, which is first on the guest
 * PATH. This is a compatibility shim, not the real Termux package manager.
 */
object PkgShim {
    const val GUEST_PATH = "/home/opencode/.local/bin/pkg"

    val PACKAGE_MAP = linkedMapOf(
        "python" to "python3",
        "python-pip" to "py3-pip",
        "pip" to "py3-pip",
        "python-dev" to "python3-dev",
        "build-essential" to "build-base",
        "openssl-dev" to "openssl-dev",
        "libffi" to "libffi-dev",
        "clang" to "clang",
        "cmake" to "cmake",
        "ninja" to "ninja",
        "make" to "make",
        "git" to "git",
        "nodejs" to "nodejs",
        "npm" to "npm",
        "rust" to "rust",
        "cargo" to "cargo"
    )

    val SCRIPT: String = buildString {
        appendLine("#!/bin/sh")
        appendLine("# Termux-style pkg shim backed by Alpine apk (OpenCode Termux).")
        appendLine("set -u")
        appendLine("cmd=\"\${1:-}\"")
        appendLine("[ \$# -gt 0 ] && shift")
        appendLine("map() {")
        appendLine("  case \"\$1\" in")
        PACKAGE_MAP.forEach { (from, to) ->
            appendLine("    $from) echo '$to' ;;")
        }
        appendLine("    *) echo \"\$1\" ;;")
        appendLine("  esac")
        appendLine("}")
        appendLine("case \"\$cmd\" in")
        appendLine("  update) apk update ;;")
        appendLine("  upgrade) apk upgrade ;;")
        appendLine("  install)")
        appendLine("    for p in \"\$@\"; do")
        appendLine("      case \"\$p\" in -*) continue ;; esac")
        appendLine("      m=\"\$(map \"\$p\")\"")
        appendLine("      [ \"\$p\" != \"\$m\" ] && echo \"pkg: \$p -> \$m (apk)\"")
        appendLine("      apk add \"\$m\" || exit 1")
        appendLine("    done ;;")
        appendLine("  uninstall|remove)")
        appendLine("    for p in \"\$@\"; do apk del \"\$(map \"\$p\")\" || exit 1; done ;;")
        appendLine("  list-installed) apk info ;;")
        appendLine("  search) apk search \"\$@\" ;;")
        appendLine("  *)")
        appendLine("    echo \"pkg shim: unsupported command '\$cmd'. Try: pkg install <package> (backed by apk).\" >&2")
        appendLine("    exit 2 ;;")
        appendLine("esac")
    }
}
