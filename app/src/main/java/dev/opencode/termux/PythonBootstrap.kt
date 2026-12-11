package dev.opencode.termux

object PythonBootstrap {
    const val GUEST_PATH = "/home/opencode/.opencode/bootstrap-python.sh"

    val PACKAGES = listOf(
        "requests",
        "pycryptodome",
        "cryptography",
        "beautifulsoup4",
        "numpy",
        "pandas",
        "python-dotenv"
    )

    /**
     * One-command baseline. The same script runs in Termux (`pkg`), in a
     * Debian/Ubuntu container (`apt`) and in the bundled Alpine rootfs (`apk`).
     * Every Python invocation uses `python3 -m pip` to avoid PATH ambiguity.
     */
    val SCRIPT: String = buildString {
        appendLine("#!/bin/sh")
        appendLine("# Python bootstrap: interpreter, pip, build tools and a package baseline.")
        appendLine("# Supported package managers: pkg (Termux), apt (Debian/Ubuntu), apk (Alpine).")
        appendLine("set -eu")
        appendLine("export PIP_BREAK_SYSTEM_PACKAGES=1")
        appendLine("export PIP_ROOT_USER_ACTION=ignore")
        appendLine("echo '== OpenCode Termux Python bootstrap =='")
        appendLine("if command -v pkg >/dev/null 2>&1 && [ -n \"\${PREFIX:-}\" ]; then")
        appendLine("  echo '-- Termux path (pkg)'")
        appendLine("  pkg update && pkg upgrade -y")
        appendLine("  pkg install python python-pip clang cmake ninja git -y")
        appendLine("elif command -v apt-get >/dev/null 2>&1; then")
        appendLine("  echo '-- Debian/Ubuntu path (apt)'")
        appendLine("  apt update")
        appendLine("  apt install -y python3 python3-pip python3-venv build-essential git clang cmake")
        appendLine("elif command -v apk >/dev/null 2>&1; then")
        appendLine("  echo '-- Alpine path (apk, bundled rootfs)'")
        appendLine("  apk update")
        appendLine("  apk add python3 py3-pip python3-dev build-base git clang cmake")
        appendLine("else")
        appendLine("  echo 'No supported package manager (pkg, apt or apk).' >&2")
        appendLine("  exit 1")
        appendLine("fi")
        appendLine("# Remove leftovers from interrupted pip upgrades (BUG 4)")
        appendLine("rm -rf /usr/lib/python3.14/site-packages/~* 2>/dev/null || true")
        appendLine("python3 -m pip install --upgrade pip || true")
        appendLine("python3 -m pip install --upgrade setuptools wheel || true")
        appendLine("python3 -m pip install pycryptodome")
        appendLine("python3 -m pip install requests pycryptodome cryptography beautifulsoup4 python-dotenv")
        appendLine("python3 -m pip install numpy pandas || {")
        appendLine("  echo 'numpy/pandas wheel install failed; trying distro packages'")
        appendLine("  if command -v apk >/dev/null 2>&1; then apk add py3-numpy py3-pandas || true; fi")
        appendLine("  if command -v apt-get >/dev/null 2>&1; then apt install -y python3-numpy python3-pandas || true; fi")
        appendLine("}")
        appendLine("echo '== Verification =='")
        appendLine("python3 -c \"print('ok')\"")
        appendLine("python3 -c \"import Crypto; print('pycryptodome', Crypto.__version__)\"")
        appendLine("python3 -c \"import requests; print('requests', requests.__version__)\"")
        appendLine("if python3 -m venv --help >/dev/null 2>&1; then echo 'venv: available'; else echo 'venv: unavailable (install python3-venv or py3-pip)'; fi")
        appendLine("echo 'Python bootstrap complete.'")
    }
}
