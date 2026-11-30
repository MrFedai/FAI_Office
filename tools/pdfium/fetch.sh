#!/usr/bin/env bash
# This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
# not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
#
# Fetches the pinned PDFium prebuilt (tools/pdfium/pdfium.lock) into the build cache, checks its SHA-256 and unpacks
# it: <cache>/<release>/<target>/ with include/, lib/ (bin/ on Windows), licenses/, LICENSE.
#   tools/pdfium/fetch.sh               every target of PDFIUM_TARGETS (Linux x64, Android arm64)
#   tools/pdfium/fetch.sh linux-x64     only the named targets
# Cache root: $FAI_PDFIUM_CACHE, default ~/dev/cache/fai-office/pdfium. A target already unpacked with the pinned
# hash is not downloaded again. Deferred targets (PDFIUM_DEFERRED, Windows) are listed and skipped unless
# FAI_PDFIUM_DEFERRED=1. Build and CI time only: the app never touches the network.
# A hash mismatch stops the target, prints the expected and the actual value and leaves the cache untouched.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=pdfium.lock
source "$HERE/pdfium.lock"
CACHE=${FAI_PDFIUM_CACHE:-$HOME/dev/cache/fai-office/pdfium}/$PDFIUM_DIR_NAME

targets=("$@")
PDFIUM_TARGETS=${PDFIUM_TARGETS//,/ }
PDFIUM_DEFERRED=${PDFIUM_DEFERRED//,/ }
[ ${#targets[@]} -gt 0 ] || read -r -a targets <<<"$PDFIUM_TARGETS $PDFIUM_DEFERRED"

echo "== PDFium $PDFIUM_RELEASE (bblanchon/pdfium-binaries, no V8 / XFA) -> $CACHE"
mkdir -p "$CACHE"
failed=0
n=0
for t in "${targets[@]}"; do
    n=$((n + 1))
    step="[$n/${#targets[@]}] $t"
    key="PDFIUM_SHA256_${t//-/_}"
    want=${!key:-}
    if [ -z "$want" ]; then
        echo "!! $step: unknown target (known: $PDFIUM_TARGETS $PDFIUM_DEFERRED)"
        failed=1
        continue
    fi
    if [[ " $PDFIUM_DEFERRED " == *" $t "* ]] && [ "${FAI_PDFIUM_DEFERRED:-0}" != 1 ]; then
        echo "   $step: deferred (Windows paused, owner 2026-11-30), not fetched"
        continue
    fi
    dest="$CACHE/$t"
    if [ -f "$dest/.fai-sha256" ] && [ "$(cat "$dest/.fai-sha256")" = "$want" ]; then
        echo "   $step: cached ($dest)"
        continue
    fi

    work=$(mktemp -d "$CACHE/.fetch-$t-XXXXXX")
    url="$PDFIUM_URL/pdfium-$t.tgz"
    echo "   $step: downloading $url"
    start=$SECONDS
    if [ -t 2 ]; then progress=(--progress-bar); else progress=(-sS); fi
    if ! curl -fL --retry 3 --connect-timeout 20 "${progress[@]}" -o "$work/pdfium.tgz" "$url"; then
        echo "!! $step: download failed"
        rm -rf "$work"
        failed=1
        continue
    fi
    bytes=$(stat -c%s "$work/pdfium.tgz")
    secs=$((SECONDS - start))
    echo "   $step: $((bytes / 1024)) KB in ${secs} s ($((bytes / 1024 / (secs > 0 ? secs : 1))) KB/s)"

    got=$(sha256sum "$work/pdfium.tgz" | cut -d' ' -f1)
    if [ "$got" != "$want" ]; then
        echo "!! $step: SHA-256 mismatch"
        echo "   expected $want ($key in tools/pdfium/pdfium.lock)"
        echo "   actual   $got"
        rm -rf "$work"
        failed=1
        continue
    fi
    echo "   $step: SHA-256 ok"

    mkdir "$work/tree"
    tar -xzf "$work/pdfium.tgz" -C "$work/tree" --no-same-owner --no-same-permissions
    # The variant must be the one without V8 and XFA (Decisions): args.gn records the build flags.
    if [ -f "$work/tree/args.gn" ] && grep -Eq '^\s*pdf_enable_(v8|xfa)\s*=\s*true' "$work/tree/args.gn"; then
        echo "!! $step: archive was built with V8 or XFA (args.gn); the pinned variant must have neither"
        rm -rf "$work"
        failed=1
        continue
    fi
    lib=$(cd "$work/tree" && ls lib/libpdfium.so bin/pdfium.dll 2>/dev/null | head -1 || true)
    if [ -z "$lib" ]; then
        echo "!! $step: no lib/libpdfium.so or bin/pdfium.dll in the archive"
        rm -rf "$work"
        failed=1
        continue
    fi
    echo "$want" >"$work/tree/.fai-sha256"
    rm -rf "$dest"
    mv "$work/tree" "$dest"
    rm -rf "$work"
    licenses=$(cd "$dest" && find licenses -type f 2>/dev/null | sort | tr '\n' ' ')
    echo "   $step: unpacked: $lib ($(($(stat -c%s "$dest/$lib") / 1024)) KB), version $(tr '\n' ' ' <"$dest/VERSION" 2>/dev/null || echo '?')"
    echo "   $step: license files: ${licenses:-none}"
done

if [ "$failed" -ne 0 ]; then
    echo "!! PDFium fetch failed (see above)"
    exit 1
fi
echo "== PDFium ready: $CACHE"
