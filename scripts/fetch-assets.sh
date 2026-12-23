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
umask 022

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODE="${1:-all}"
CACHE="${CACHE_DIR:-$ROOT/.cache}"
TERMUX_REPO="https://packages.termux.dev/apt/termux-main"
ALPINE_REPO="https://dl-cdn.alpinelinux.org/alpine"
ALPINE_VER=3.25.0
ALPINE_SHA=d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672
OPENCODE_URL="https://gh-proxy.org/https://github.com/anomalyco/opencode/releases/download/v2.6.7/opencode-linux-arm64-musl.tar.gz"
OPENCODE_SHA="5395ecbc685f6ead39d783c8fbb9cbdd0fbbd09b6435283e1ca7cb15f96074cc"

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

fetch_alpine_pkg() { # package dest
    local pkg="$1" dest="$2" idx="$CACHE/APKINDEX.tar.gz" ver
    if [ ! -s "$idx" ]; then
        echo "==> fetch Alpine package index"
        curl -fsSL --retry 4 --retry-delay 2 \
            "$ALPINE_REPO/v3.25/main/aarch64/APKINDEX.tar.gz" -o "$idx.part"
        mv "$idx.part" "$idx"
    fi
    ver=$(tar -xzOf "$idx" APKINDEX | awk -v p="$pkg" '
        /^P:/ { cur = substr($0, 3) }
        cur == p && /^V:/ { ver = substr($0, 3) }
        END { print ver }')
    [ -n "$ver" ] || { echo "ERROR: Alpine package $pkg not found" >&2; exit 1; }
    if [ ! -f "$dest" ]; then
        echo "==> download Alpine $pkg $ver"
        curl -fsSL --retry 4 --retry-delay 2 \
            "$ALPINE_REPO/v3.25/main/aarch64/$pkg-$ver.apk" -o "$dest.part"
        mv "$dest.part" "$dest"
    fi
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

    local minirootfs="$CACHE/alpine-minirootfs-$ALPINE_VER.tar.gz"
    fetch "$ALPINE_REPO/v3.25/releases/aarch64/alpine-minirootfs-$ALPINE_VER-aarch64.tar.gz" \
        "$minirootfs" "$ALPINE_SHA"

    # opencode's musl binary links dynamically against libstdc++.so.6 (and
    # libgcc_s.so.1); the minirootfs does not include them, so overlay the
    # Alpine packages into the rootfs at build time. This keeps first start
    # offline-capable and avoids running apk add in the container.
    fetch_alpine_pkg libgcc "$CACHE/libgcc.apk"
    fetch_alpine_pkg libstdc++ "$CACHE/libstdc++.apk"

    local alroot="$CACHE/alpine-rootfs"
    rm -rf "$alroot" "$CACHE/alpine-apk"
    mkdir -p "$alroot"
    tar -xzf "$minirootfs" -C "$alroot" --no-same-owner
    for apk in libgcc libstdc++; do
        mkdir -p "$CACHE/alpine-apk/$apk"
        tar -xzf "$CACHE/$apk.apk" -C "$CACHE/alpine-apk/$apk" 2>/dev/null || true
    done
    mkdir -p "$alroot/usr/lib"
    cp -a "$CACHE/alpine-apk/libgcc/usr/lib/libgcc_s.so.1" "$alroot/usr/lib/"
    cp -a "$CACHE/alpine-apk/libstdc++/usr/lib/"libstdc++.so.6* "$alroot/usr/lib/"
    chmod 644 "$alroot/usr/lib/libgcc_s.so.1" "$alroot/usr/lib/libstdc++.so.6.0.34"
    chmod 755 "$alroot/usr/lib/libstdc++.so.6"
    tar -czf "$assets/alpine.tgz" -C "$alroot" .
}

fetch_opencode() {
    local assets="$ROOT/app/src/full/assets"
    mkdir -p "$assets"
    local dest="$assets/opencode.tgz"
    if [ ! -s "$dest" ]; then
        echo "==> download opencode v2.6.7 (arm64 musl)"
        for attempt in 1 2 3 4; do
            if curl -fSL --connect-timeout 20 --max-time 1200 -o "$dest.part" "$OPENCODE_URL"; then
                mv "$dest.part" "$dest"; break
            fi
            rm -f "$dest.part"; sleep 4
        done
    fi
    [ -s "$dest" ] || { echo "ERROR: opencode download failed" >&2; exit 1; }
    [ "$(wc -c < "$dest")" -gt 100000000 ] || { echo "ERROR: opencode archive truncated" >&2; exit 1; }
    if ! echo "$OPENCODE_SHA  $dest" | sha256sum -c - >/dev/null 2>&1; then
        rm -f "$dest"
        echo "ERROR: opencode SHA-256 mismatch" >&2
        exit 1
    fi
    tar -tzf "$dest" | grep -q 'opencode$' || { echo "ERROR: opencode binary missing from archive" >&2; exit 1; }
}

case "$MODE" in
    lite|all) fetch_shared ;;
esac
case "$MODE" in
    full|all) fetch_opencode ;;
    *) [ "$MODE" = lite ] || { echo "usage: $0 [lite|full|all]" >&2; exit 1; } ;;
esac
