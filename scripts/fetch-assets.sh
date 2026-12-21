#!/usr/bin/env bash
# Fetches assets:
#   app/src/main/assets/{bootstrap.tgz,alpine.tgz}        shared PRoot + Alpine rootfs
#   app/src/full/assets/opencode.tgz                      bundled opencode (full flavor)
#
# Only .tgz is used: AGP/aapt2 transparently gunzips assets ending in .gz and
# strips the suffix, which would bloat the full APK to ~270 MB of raw .tar.
# The app detects gzip by magic bytes, so .tgz needs no special handling.
#
# Usage: scripts/fetch-assets.sh [lite|full|all]   (default: all)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODE="${1:-all}"
CACHE="${CACHE_DIR:-$ROOT/.cache}"
TERMUX_REPO="https://packages.termux.dev/apt/termux-main"
ALPINE_REPO="https://dl-cdn.alpinelinux.org/alpine"
ALPINE_VER=3.25.0
ALPINE_SHA=d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672
OPENCODE_URL="https://gh-proxy.org/https://github.com/sst/opencode/releases/download/v2.6.6/opencode-linux-arm64-musl.tar.gz"

mkdir -p "$CACHE"

fetch() { # url dest sha
    local url="$1" dest="$2" sha="$3"
    if [ ! -f "$dest" ]; then
        echo "==> download $(basename "$dest")"
        curl -fsSL --retry 4 --retry-delay 2 -o "$dest.part" "$url"
        mv "$dest.part" "$dest"
    fi
    echo "$sha  $dest" | sha256sum -c - >/dev/null
}

extract_deb() { # deb destdir
    local deb="$1" dir="$2"
    mkdir -p "$dir"
    if command -v dpkg-deb >/dev/null 2>&1; then
        dpkg-deb -x "$deb" "$dir"
    else
        ( cd "$dir" && ar x "$deb" && tar -xf data.tar.* )
    fi
}

termux_index() {
    local idx="$CACHE/Packages.gz"
    if [ ! -s "$idx" ]; then
        echo "==> fetch Termux package index"
        curl -fsSL --retry 4 --retry-delay 2 \
            "$TERMUX_REPO/dists/stable/main/binary-aarch64/Packages.gz" -o "$idx.part"
        mv "$idx.part" "$idx"
    fi
    gzip -dc "$idx" > "$CACHE/Packages.txt"
}

fetch_termux_pkg() { # package dest [retried]
    local pkg="$1" dest="$2" line fname sha ver
    termux_index
    line=$(awk -v p="$pkg" '
        /^Package: / { cur = $2 }
        cur == p && /^Version: / { ver = $2 }
        cur == p && /^Filename: / { fn = $2 }
        cur == p && /^SHA256: / { sha = $2 }
        cur == p && /^$/ && fn != "" { print fn, sha, ver; exit }' "$CACHE/Packages.txt")
    [ -n "$line" ] || { echo "ERROR: $pkg not found in the Termux index" >&2; exit 1; }
    fname=$(echo "$line" | cut -d' ' -f1)
    sha=$(echo "$line" | cut -d' ' -f2)
    ver=$(echo "$line" | cut -d' ' -f3)
    if [ ! -f "$dest" ]; then
        echo "==> download $pkg $ver"
        if ! curl -fsSL --retry 4 --retry-delay 2 -o "$dest.part" "$TERMUX_REPO/$fname"; then
            [ "${3:-}" = retried ] && exit 1
            rm -f "$dest.part" "$CACHE/Packages.gz"
            fetch_termux_pkg "$pkg" "$dest" retried
            return
        fi
        mv "$dest.part" "$dest"
    fi
    echo "$sha  $dest" | sha256sum -c - >/dev/null
}

fetch_shared() {
    local assets="$ROOT/app/src/main/assets"
    mkdir -p "$assets"
    fetch_termux_pkg proot "$CACHE/proot.deb"
    fetch_termux_pkg libtalloc "$CACHE/libtalloc.deb"
    fetch_termux_pkg libandroid-shmem "$CACHE/libandroid-shmem.deb"

    rm -rf "$CACHE/root"
    for deb in proot libtalloc libandroid-shmem; do
        extract_deb "$CACHE/$deb.deb" "$CACHE/root"
    done
    local usr="$CACHE/root/data/data/com.termux/files/usr"
    local boot="$CACHE/bootstrap"
    rm -rf "$boot"
    mkdir -p "$boot/bin" "$boot/libexec/proot" "$boot/lib"
    cp "$usr/bin/proot" "$boot/bin/proot"
    cp "$usr/libexec/proot/loader" "$boot/libexec/proot/loader"
    local talloc
    talloc=$(find "$usr/lib" -maxdepth 1 -name 'libtalloc.so.*' ! -type l | head -1)
    [ -n "$talloc" ] || { echo "ERROR: libtalloc shared object missing" >&2; exit 1; }
    cp "$talloc" "$boot/lib/$(basename "$talloc")"
    ln -sf "$(basename "$talloc")" "$boot/lib/libtalloc.so.2"
    cp "$usr/lib/libandroid-shmem.so" "$boot/lib/libandroid-shmem.so"
    chmod 755 "$boot/bin/proot" "$boot/libexec/proot/loader"
    tar -czf "$assets/bootstrap.tgz" -C "$boot" .

    fetch "$ALPINE_REPO/v3.25/releases/aarch64/alpine-minirootfs-$ALPINE_VER-aarch64.tar.gz" \
        "$assets/alpine.tgz" "$ALPINE_SHA"
}

fetch_opencode() {
    local assets="$ROOT/app/src/full/assets"
    mkdir -p "$assets"
    local dest="$assets/opencode.tgz"
    if [ ! -s "$dest" ]; then
        echo "==> download opencode v2.6.6 (arm64 musl)"
        for attempt in 1 2 3 4; do
            if curl -fSL --connect-timeout 20 --max-time 1200 -o "$dest.part" "$OPENCODE_URL"; then
                mv "$dest.part" "$dest"; break
            fi
            rm -f "$dest.part"; sleep 4
        done
    fi
    [ -s "$dest" ] || { echo "ERROR: opencode download failed" >&2; exit 1; }
    [ "$(wc -c < "$dest")" -gt 100000000 ] || { echo "ERROR: opencode archive truncated" >&2; exit 1; }
    tar -tzf "$dest" | grep -q 'opencode$' || { echo "ERROR: opencode binary missing from archive" >&2; exit 1; }
}

case "$MODE" in
    lite|all) fetch_shared ;;
esac
case "$MODE" in
    full|all) fetch_opencode ;;
    *) [ "$MODE" = lite ] || { echo "usage: $0 [lite|full|all]" >&2; exit 1; } ;;
esac
