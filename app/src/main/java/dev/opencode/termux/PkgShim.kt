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
        "gcc" to "build-base",
        "g++" to "build-base",
        "git" to "git",
        "curl" to "curl",
        "wget" to "wget",
        "nano" to "nano",
        "vim" to "vim",
        "neovim" to "neovim",
        "nvim" to "neovim",
        "nodejs" to "nodejs",
        "node" to "nodejs",
        "npm" to "npm",
        "openssl" to "openssl",
        "sqlite" to "sqlite",
        "openssh" to "openssh-client",
        "ssh" to "openssh-client",
        "rust" to "rust",
        "cargo" to "cargo",
        "unzip" to "unzip",
        "zip" to "zip",
        "tmux" to "tmux",
        "htop" to "htop"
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
        appendLine("  install|add|reinstall)")
        appendLine("    n=0")
        appendLine("    for p in \"\$@\"; do")
        appendLine("      case \"\$p\" in -*) continue ;; esac")
        appendLine("      n=\$((n+1))")
        appendLine("      m=\"\$(map \"\$p\")\"")
        appendLine("      [ \"\$p\" != \"\$m\" ] && echo \"pkg: \$p -> \$m (apk)\"")
        appendLine("      apk add \"\$m\" || exit 1")
        appendLine("    done")
        appendLine("    [ \"\$n\" -gt 0 ] || { echo 'pkg install: no packages given' >&2; exit 2; } ;;")
        appendLine("  uninstall|remove|del)")
        appendLine("    for p in \"\$@\"; do")
        appendLine("      case \"\$p\" in -*) continue ;; esac")
        appendLine("      apk del \"\$(map \"\$p\")\" || exit 1")
        appendLine("    done ;;")
        appendLine("  list-installed|list) apk info ;;")
        appendLine("  files) apk info -L \"\$@\" ;;")
        appendLine("  search) apk search \"\$@\" ;;")
        appendLine("  *)")
        appendLine("    echo \"pkg shim: unsupported command '\$cmd'. Try: pkg install <package> (backed by apk).\" >&2")
        appendLine("    exit 2 ;;")
        appendLine("esac")
    }
}
