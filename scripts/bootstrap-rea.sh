#!/usr/bin/env bash
# REA + Ghidra bootstrap for the OpenCode Termux Alpine rootfs (proot guest).
#
# Usage (inside the Linux shell / proot):
#   bash bootstrap-rea.sh                 # procps + rea-agents + env (fast)
#   bash bootstrap-rea.sh --with-ghidra   # also OpenJDK 25 + Ghidra 12.2 (~600 MB)
#   bash bootstrap-rea.sh --no-ghidra     # force the fast path
#
# What it fixes:
#   1. BusyBox `ps` rejects `ps -axo ...` -> REA process-ownership provider fails
#      and every ADB / capture tool returns capability_unavailable.
#   2. rea-agents is preinstalled so MCP connect does not run `npx -y` every time.
#   3. Ghidra provider env (GHIDRA_INSTALL_DIR / JAVA_HOME / REA_ANALYSIS_PROVIDER)
#      points at paths that do not exist in the base rootfs.
set -u

WITH_GHIDRA=1
for arg in "$@"; do
  case "$arg" in
    --with-ghidra) WITH_GHIDRA=1 ;;
    --no-ghidra)   WITH_GHIDRA=0 ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
  esac
done

GHIDRA_DIR="${GHIDRA_INSTALL_DIR:-/opt/ghidra12/ghidra_12.2_PUBLIC}"
JAVA_DIR="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}"
GHIDRA_URL="https://github.com/NationalSecurityAgency/ghidra/releases/download/Ghidra_12.2_build/ghidra_12.2_PUBLIC_20261016.zip"

have() { command -v "$1" >/dev/null 2>&1; }
say()  { echo "== $*"; }
warn() { echo "WARN: $*" >&2; }

say "OpenCode Termux REA bootstrap"
echo "host=$(uname -a 2>/dev/null | cut -c1-100)"
echo "free=$(df -h / 2>/dev/null | tail -1)"

# ---------------------------------------------------------------- 1. procps
# REA process-ownership runs: /bin/ps -axo pid=,ppid=,pgid=,uid=,stat=,command=
if ! ps -axo pid= >/dev/null 2>&1; then
  say "installing procps (REA ADB/capture tools need ps -axo)"
  if have apk; then apk add --no-cache procps || warn "apk add procps failed"
  elif have apt-get; then apt-get update && apt-get install -y procps || warn "apt-get procps failed"
  fi
fi
# apk's busybox trigger can leave /bin/ps -> busybox; force the real procps binary.
if [ -x /usr/bin/ps ] && [ "$(readlink -f /bin/ps 2>/dev/null)" != "/usr/bin/ps" ]; then
  ln -sf /usr/bin/ps /bin/ps 2>/dev/null || true
fi
if ps -axo pid=,ppid=,pgid=,uid=,stat=,command= >/dev/null 2>&1; then
  echo "ps: procps OK ($(readlink -f /bin/ps 2>/dev/null))"
else
  warn "ps still lacks -axo; REA ADB/capture tools will stay limited"
fi

# ------------------------------------------------------------ 2. Node + REA
if ! have node || ! have npm; then
  say "installing Node.js + npm"
  if have apk; then apk add --no-cache nodejs npm || warn "node install failed"
  elif have apt-get; then apt-get update && apt-get install -y nodejs npm || warn "node install failed"
  fi
fi
if have node; then echo "node: $(node --version 2>&1)  npm: $(npm --version 2>&1)"; fi

if have npm; then
  say "installing rea-agents@latest"
  npm install -g rea-agents@latest || warn "npm install -g rea-agents failed"
  REA_BIN="$(command -v rea-agents || true)"
  if [ -n "$REA_BIN" ] && [ "$REA_BIN" != /usr/bin/rea-agents ]; then
    ln -sf "$REA_BIN" /usr/bin/rea-agents 2>/dev/null || true
  fi
  # REPAIR: /usr/bin/rea-agents -> /usr/local/bin/rea-agents -> ../lib/node_modules/...
  if [ -L /usr/bin/rea-agents ] && [ ! -e /usr/bin/rea-agents ]; then
    ln -sf /usr/local/lib/node_modules/rea-agents/scripts/rea.mjs /usr/bin/rea-agents 2>/dev/null || true
  fi
  echo "rea-agents: $(command -v rea-agents 2>/dev/null || echo missing)"
fi

# ------------------------------------------------------- 3. JDK 17 + Ghidra
if [ "$WITH_GHIDRA" = 1 ]; then
  if ! have java; then
    say "installing OpenJDK 25 + unzip + curl"
    if have apk; then apk add --no-cache openjdk25-jdk unzip curl || warn "jdk install failed"
    elif have apt-get; then apt-get update && apt-get install -y openjdk-25-jdk unzip curl || warn "jdk install failed"
    fi
  fi
  if [ -x "$GHIDRA_DIR/support/analyzeHeadless" ]; then
    echo "ghidra: already installed at $GHIDRA_DIR"
  else
    say "downloading Ghidra 12.2 (about 400 MB)"
    mkdir -p /opt/ghidra12 /tmp/ghidra-dl && cd /tmp/ghidra-dl || exit 1
    if have curl; then curl -fL --retry 3 -o ghidra.zip "$GHIDRA_URL"
    elif have wget; then wget -O ghidra.zip "$GHIDRA_URL"
    else warn "no curl/wget available"; fi
    if [ -s ghidra.zip ]; then
      if have unzip; then unzip -q -o ghidra.zip -d /opt/ghidra12
      else busybox unzip -o ghidra.zip -d /opt/ghidra12 2>/dev/null || warn "unzip failed"; fi
      rm -f ghidra.zip
    fi
  fi
  # Official Ghidra archives ship no linux/arm64 native decompiler; REA requires
  # one (doctor: ghidra-native_decompiler -> executable_missing).
  case "$(uname -m)" in
    aarch64|arm64)
      DEC="$GHIDRA_DIR/Ghidra/Features/Decompiler/os/linux_arm_64/decompile"
      if [ ! -x "$DEC" ] && [ -d "$GHIDRA_DIR/Ghidra/Features/Decompiler/src/decompile/cpp" ]; then
        say "building Ghidra native decompiler for linux/arm64 (few minutes)"
        if have apk; then apk add --no-cache build-base cmake bison flex || warn "build deps failed"
        elif have apt-get; then apt-get update && apt-get install -y build-essential cmake bison flex || warn "build deps failed"; fi
        (
          cd "$GHIDRA_DIR/Ghidra/Features/Decompiler/src/decompile/cpp" || exit 1
          JOBS=$(nproc 2>/dev/null || echo 2); [ "$JOBS" -gt 4 ] && JOBS=4; make ARCH_TYPE= -j"$JOBS" ghidra_opt >/tmp/decompiler-build.log 2>&1
        )
        if [ -x "$GHIDRA_DIR/Ghidra/Features/Decompiler/src/decompile/cpp/ghidra_opt" ]; then
          mkdir -p "$(dirname "$DEC")"
          cp "$GHIDRA_DIR/Ghidra/Features/Decompiler/src/decompile/cpp/ghidra_opt" "$DEC"
          chmod +x "$DEC"
          echo "decompiler: $DEC"
        else
          warn "decompiler build failed; see /tmp/decompiler-build.log"
        fi
      fi
      ;;
  esac
  if have java; then java -version 2>&1 | head -1; fi
else
  echo "ghidra: skipped (--with-ghidra to install)"
fi

# -------------------------------------------------------------- 4. Env
RC="$HOME/.bashrc"
touch "$RC"
for line in \
  "export GHIDRA_INSTALL_DIR=$GHIDRA_DIR" \
  "export JAVA_HOME=$JAVA_DIR" \
  "export REA_ANALYSIS_PROVIDER=ghidra" \
  "export REA_MCP_CLIENT=opencode" \
  "export REA_MCP_TOOLSET=core"
do
  grep -Fqx "$line" "$RC" 2>/dev/null || echo "$line" >>"$RC"
done
# shellcheck disable=SC1090
. "$RC" 2>/dev/null || true

# -------------------------------------------------------------- 5. Verify
say "verification"
if have rea-agents; then
  rea-agents --version 2>/dev/null || true
  rea-agents doctor --json 2>/dev/null | head -40 || true
else
  warn "rea-agents not on PATH"
fi

say "done. Restart OpenCode, then: opencode mcp debug rea"
