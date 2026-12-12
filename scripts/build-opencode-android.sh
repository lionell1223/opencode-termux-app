#!/usr/bin/env bash
#
# Fetch, verify, and install the pinned native Android/aarch64 OpenCode runtime.
#
# Default mode uses the upstream Hope2333/opencode-termux release package and
# verifies both the package checksum and the extracted binary checksums. This is
# the mode used by CI because a full OpenCode-on-Android source build requires a
# Termux arm64 toolchain plus multi-hour Bun/WebKit builds.
#
# --from-source clones the pinned Hope2333/opencode-termux build tree and runs
# its native build. That mode intentionally refuses to run outside Termux unless
# OPENCODE_ALLOW_SOURCE_BUILD=1 is set, because the upstream Makefile requires a
# Termux bash and native Android build prerequisites.
#
set -euo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
DEST_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
DEST_BIN="$DEST_DIR/libopencode.so"
DEST_SHIM="$DEST_DIR/libopencode-crhandler.so"
SOURCE_MARKER="$DEST_DIR/.opencode-from-source"

OPENCODE_VERSION="${OPENCODE_VERSION:-2.3.2}"
OPENCODE_RELEASE_TAG="${OPENCODE_RELEASE_TAG:-Push261128}"
OPENCODE_DEB_NAME="${OPENCODE_DEB_NAME:-opencode_${OPENCODE_VERSION}_aarch64.deb}"
OPENCODE_DEB_URL="${OPENCODE_DEB_URL:-https://github.com/Hope2333/opencode-termux/releases/download/${OPENCODE_RELEASE_TAG}/${OPENCODE_DEB_NAME}}"
OPENCODE_DEB_SHA256="${OPENCODE_DEB_SHA256:-0f90b68ae3492ea7f1318e34f9d29a516a90c8d6a60a95c321e32b4fd226cedf}"
OPENCODE_BIN_SHA256="${OPENCODE_BIN_SHA256:-73a156b695be06c77f4dc1c75b2242403b28c65825d188fe0116bd1afbbf2907}"
OPENCODE_SHIM_SHA256="${OPENCODE_SHIM_SHA256:-33f51725ce36bde431a971e9b0fa9a19d71737aec38d8161f3365a36032280f5}"
OPENCODE_HOPE_COMMIT="${OPENCODE_HOPE_COMMIT:-4c74c58aa6dbebd76f957691a2958eb35aa36777}"

CACHE_DIR="${OPENCODE_CACHE_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/opencode-termux-app}"
mkdir -p "$CACHE_DIR"

log() { printf '[opencode] %s\n' "$*"; }
die() { printf '[opencode] ERROR: %s\n' "$*" >&2; exit 1; }

sha256() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{print $1}'
    else
        die "sha256sum or shasum is required"
    fi
}

verify_sha() {
    local file="$1" expected="$2" label="$3"
    [[ -f "$file" ]] || die "$label not found: $file"
    local actual
    actual="$(sha256 "$file")"
    if [[ "$actual" != "$expected" ]]; then
        die "$label checksum mismatch\n  expected: $expected\n  actual:   $actual\n  file:     $file"
    fi
}

is_safe_existing_binary() {
    [[ -f "$DEST_BIN" ]] && [[ "$(sha256 "$DEST_BIN")" == "$OPENCODE_BIN_SHA256" ]]
}

extract_deb() {
    local deb="$1" tmp="$2"
    mkdir -p "$tmp"
    if command -v dpkg-deb >/dev/null 2>&1; then
        # The package records Termux uids. Plain `dpkg-deb -x` asks tar to
        # chown those ids, and tar exits 2 when the kernel refuses (rootless
        # containers, some CI sandboxes) even though the files were written.
        dpkg-deb --fsys-tarfile "$deb" | tar -x --no-same-owner -C "$tmp"
        return
    fi
    command -v ar >/dev/null 2>&1 || die "dpkg-deb or ar is required to extract $deb"
    (
        cd "$tmp"
        ar x "$deb"
    )
    local data_archive
    data_archive="$(find "$tmp" -maxdepth 1 -type f -name 'data.tar.*' -print -quit)"
    [[ -n "$data_archive" ]] || die "No data.tar.* found inside $deb"
    case "$data_archive" in
        *.tar.xz) tar -xJf "$data_archive" -C "$tmp" --no-same-owner ;;
        *.tar.gz) tar -xzf "$data_archive" -C "$tmp" --no-same-owner ;;
        *.tar.bz2) tar -xjf "$data_archive" -C "$tmp" --no-same-owner ;;
        *.tar.zst) tar --zstd -xf "$data_archive" -C "$tmp" --no-same-owner ;;
        *.tar) tar -xf "$data_archive" -C "$tmp" --no-same-owner ;;
        *) die "Unsupported Debian archive format: $data_archive" ;;
    esac
}

install_verified() {
    local extracted="$1"
    local source_bin="$extracted/data/data/com.termux/files/usr/bin/opencode"
    local source_shim="$extracted/data/data/com.termux/files/usr/lib/opencode/libopencode-crhandler.so"

    verify_sha "$source_bin" "$OPENCODE_BIN_SHA256" "OpenCode executable"
    verify_sha "$source_shim" "$OPENCODE_SHIM_SHA256" "OpenCode seccomp shim"

    local magic
    magic="$(od -An -tx1 -N4 "$source_bin" | tr -d ' \n')"
    [[ "$magic" == "7f454c46" ]] || die "Extracted OpenCode payload is not an ELF file"

    mkdir -p "$DEST_DIR"
    install -m 0755 "$source_bin" "$DEST_BIN"
    install -m 0644 "$source_shim" "$DEST_SHIM"
    verify_sha "$DEST_BIN" "$OPENCODE_BIN_SHA256" "Installed libopencode.so"
    verify_sha "$DEST_SHIM" "$OPENCODE_SHIM_SHA256" "Installed libopencode-crhandler.so"
    rm -f "$SOURCE_MARKER"
    log "installed libopencode.so ($(wc -c < "$DEST_BIN") bytes)"
    log "installed libopencode-crhandler.so ($(wc -c < "$DEST_SHIM") bytes)"
}

build_from_source() {
    if [[ -z "${TERMUX_VERSION:-}" && "${OPENCODE_ALLOW_SOURCE_BUILD:-0}" != "1" ]]; then
        die "--from-source requires a Termux arm64 environment. CI uses the pinned verified prebuilt because the full Bun/WebKit Android build needs a Termux native toolchain and hours of compute."
    fi
    command -v git >/dev/null 2>&1 || die "git is required for --from-source"
    command -v make >/dev/null 2>&1 || die "make is required for --from-source"
    command -v clang >/dev/null 2>&1 || die "clang is required for --from-source"

    local source_dir="$CACHE_DIR/opencode-termux-source"
    if [[ ! -d "$source_dir/.git" ]]; then
        log "cloning Hope2333/opencode-termux at $OPENCODE_HOPE_COMMIT"
        git clone --filter=blob:none https://github.com/Hope2333/opencode-termux.git "$source_dir"
    fi
    git -C "$source_dir" fetch --depth 1 origin "$OPENCODE_HOPE_COMMIT"
    git -C "$source_dir" checkout --detach "$OPENCODE_HOPE_COMMIT"

    log "running upstream native build for OpenCode $OPENCODE_VERSION (this may take a long time)"
    (
        cd "$source_dir"
        make build-native VER="$OPENCODE_VERSION"
        make harden-native VER="$OPENCODE_VERSION"
    )

    local source_bin="$source_dir/artifacts/build/$OPENCODE_VERSION/opencode-native-revived"
    local source_shim="$source_dir/artifacts/build/$OPENCODE_VERSION/libopencode-crhandler.so"
    [[ -f "$source_bin" ]] || die "Source build did not produce a native OpenCode product. See docs/BUILDING_OPENCODE.md."
    [[ -f "$source_shim" ]] || die "Source build did not produce libopencode-crhandler.so. See docs/BUILDING_OPENCODE.md."

    mkdir -p "$DEST_DIR"
    install -m 0755 "$source_bin" "$DEST_BIN"
    install -m 0644 "$source_shim" "$DEST_SHIM"
    printf 'source-built %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$SOURCE_MARKER"
    log "installed source-built libopencode.so ($(wc -c < "$DEST_BIN") bytes)"
    log "source-built binary sha256: $(sha256 "$DEST_BIN")"
    log "source-built shim sha256:   $(sha256 "$DEST_SHIM")"
}

main() {
    case "${1:-}" in
        --help|-h)
            cat <<EOF
Usage: scripts/build-opencode-android.sh [--prebuilt|--from-source|--verify]

  --prebuilt     Download, checksum-verify and install the pinned OpenCode $OPENCODE_VERSION
                 Android/aarch64 runtime (default).
  --from-source  Run the pinned Hope2333/opencode-termux native build on Termux.
  --verify       Verify that the installed jniLibs payloads match the pinned checksums.

Environment:
  OPENCODE_CACHE_DIR        Cache directory (default: ~/.cache/opencode-termux-app)
  OPENCODE_DEB_URL          Override the verified .deb URL
  OPENCODE_DEB_SHA256       Override the expected .deb checksum
  OPENCODE_BIN_SHA256       Override the expected executable checksum
  OPENCODE_SHIM_SHA256      Override the expected shim checksum
  OPENCODE_ALLOW_SOURCE_BUILD=1  Allow --from-source outside Termux (expert use)
EOF
            ;;
        --verify)
            verify_sha "$DEST_BIN" "$OPENCODE_BIN_SHA256" "Installed libopencode.so"
            verify_sha "$DEST_SHIM" "$OPENCODE_SHIM_SHA256" "Installed libopencode-crhandler.so"
            log "installed payloads are verified"
            ;;
        --from-source)
            build_from_source
            ;;
        ""|--prebuilt)
            if [[ -f "$SOURCE_MARKER" ]] && [[ -f "$DEST_BIN" ]] && [[ -f "$DEST_SHIM" ]]; then
                log "using source-built OpenCode payload recorded in $SOURCE_MARKER"
                log "binary sha256: $(sha256 "$DEST_BIN")"
                exit 0
            fi

            if is_safe_existing_binary && [[ -f "$DEST_SHIM" ]] && [[ "$(sha256 "$DEST_SHIM")" == "$OPENCODE_SHIM_SHA256" ]]; then
                log "verified OpenCode $OPENCODE_VERSION payload already installed"
                log "binary sha256: $OPENCODE_BIN_SHA256"
                exit 0
            fi

            local deb="${OPENCODE_DEB:-$CACHE_DIR/$OPENCODE_DEB_NAME}"
            if [[ ! -f "$deb" ]]; then
                command -v curl >/dev/null 2>&1 || die "curl is required to download $OPENCODE_DEB_URL"
                log "downloading OpenCode $OPENCODE_VERSION package"
                curl --fail --location --retry 3 --retry-delay 2 \
                    --proto '=https' --tlsv1.2 \
                    --output "$deb.part" "$OPENCODE_DEB_URL"
                mv "$deb.part" "$deb"
            else
                log "using cached package $deb"
            fi

            verify_sha "$deb" "$OPENCODE_DEB_SHA256" "OpenCode upstream package"
            local extract_dir="$CACHE_DIR/extract-$OPENCODE_VERSION-$$"
            trap 'rm -rf "${extract_dir:-}"' EXIT
            extract_deb "$deb" "$extract_dir"
            install_verified "$extract_dir"
            ;;
        *)
            die "Unknown argument: $1 (use --help)"
            ;;
    esac
}

main "$@"
