#!/bin/sh
# Build and install the native Ghidra decompiler plugin for radare2.
# No JVM, Java, or standalone Ghidra installation is used on Android.
set -eu

say() { printf '== %s\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

if ! have apk; then
  fail "This installer expects the Alpine PRoot guest (apk was not found)."
fi

arch="$(uname -m 2>/dev/null || echo unknown)"
case "$arch" in
  aarch64|arm64) ;;
  *) fail "Native Android build is intended for ARM64; detected $arch." ;;
esac

say "Installing radare2 and native build dependencies"
apk add --no-cache radare2 || fail "Could not install radare2 from the configured Alpine repositories."
apk add --no-cache radare2-dev build-base pkgconf git patch meson ninja python3 \
  || fail "Could not install r2ghidra build dependencies (radare2-dev, C/C++ toolchain, Meson/Ninja, git, patch, Python)."

have r2 || fail "radare2 package installed but the r2 command is unavailable."
have git || fail "git is required to build r2ghidra."
have make || fail "make is required to build r2ghidra."
have c++ || have g++ || have clang++ || fail "No C++ compiler is available."

version="$(r2 -v 2>/dev/null | sed -n '1{s/^radare2[[:space:]]\+//; s/^v//; s/\([0-9][0-9.]*\).*/\1/p;}')"
[ -n "$version" ] || fail "Could not determine the installed radare2 version."
major="${version%%.*}"
rest="${version#*.}"
minor="${rest%%.*}"
case "$major.$minor" in
  5.9|6.0) plugin_ref="6.0.8" ;;
  6.1) plugin_ref="6.1.8" ;;
  6.2) plugin_ref="6.2.2" ;;
  *)
    fail "radare2 $version is not covered by the tested r2ghidra release map. Use remote Ghidra analysis rather than installing a mismatched plugin."
    ;;
esac

if r2 -q -c 'pdg?' -- /dev/null 2>&1 | grep -Fq 'Native Ghidra decompiler plugin'; then
  say "r2ghidra is already installed and its pdg command is available (radare2 $version)."
  exit 0
fi

build_root="${TMPDIR:-/tmp}/rea-r2ghidra-build"
rm -rf "$build_root"
mkdir -p "$build_root"
say "Building r2ghidra $plugin_ref for radare2 $version (native C++; no JVM)"
git clone --depth 1 --branch "$plugin_ref" https://github.com/radareorg/r2ghidra.git "$build_root/source" \
  || fail "Could not fetch the pinned r2ghidra $plugin_ref source."
r2_prefix="$(r2 -H R2_PREFIX 2>/dev/null | tail -n1)"
[ -n "$r2_prefix" ] || r2_prefix=/usr
(
  cd "$build_root/source"
  ./preconfigure
  ./configure --prefix="$r2_prefix"
  make -j"${REA_BUILD_JOBS:-2}"
  make install
) || fail "r2ghidra compilation or installation failed. See the build output above."

if ! r2 -q -c 'pdg?' -- /dev/null 2>&1 | grep -Fq 'Native Ghidra decompiler plugin'; then
  fail "Build completed but radare2 does not expose the pdg command. Check plugin paths and ABI compatibility."
fi

say "r2ghidra ready: radare2 $version + native pdg decompiler."
