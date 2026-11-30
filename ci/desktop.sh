#!/usr/bin/env bash
# Desktop distribution (jlink'ed JVM + app) for the current OS and its installed size against the Linux package
# budget (BUDGET_LINUX_PKG_MB in ci/budgets.env, light core; DESKTOP_LIMIT_KB overrides it). On Linux x64 the
# distribution must carry PDFium and its JNI bridge (Phase 4, P4.1).
source "$(dirname "$0")/lib.sh"
bash tools/pdfium/fetch.sh
run_gradle desktop :app:createDistributable
check_size "desktop distribution" "$(desktop_bytes)" $((${DESKTOP_LIMIT_KB:-$((BUDGET_LINUX_PKG_MB * 1024))} * 1024))

if [ "$(uname -s)" = Linux ] && [ "$(uname -m)" = x86_64 ]; then
    echo "== PDFium: libpdfium.so and libfaipdf.so in the distribution's resources"
    for lib in libpdfium.so libfaipdf.so; do
        found=$(find "$DESKTOP_DIST" -path '*/resources/*' -name "$lib" | head -1)
        if [ -z "$found" ]; then
            echo "!! $lib missing from $DESKTOP_DIST (app/build.gradle.kts stageAppResources)"
            exit 1
        fi
        printf '   %s (%d KB)\n' "${found#"$DESKTOP_DIST"/}" $(($(stat -c%s "$found") / 1024))
    done
fi
