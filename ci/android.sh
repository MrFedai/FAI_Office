#!/usr/bin/env bash
# Android release APK (arm64-v8a, minified, unsigned) and its size against the base download budget
# (BUDGET_APK_MB in ci/budgets.env; ANDROID_LIMIT_KB overrides it); the merged manifest asks for no storage
# permission (P3.4: files only through the Storage Access Framework).
source "$(dirname "$0")/lib.sh"

STORAGE_PERMISSIONS='android\.permission\.(READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|READ_MEDIA_[A-Z_]+)'

# storage_hits <manifest...>: every storage permission named in the given manifests, as "<file>: <permission>".
storage_hits() {
    local m
    for m in "$@"; do
        grep -oE "$STORAGE_PERMISSIONS" "$m" | sort -u | sed "s#^#$m: #" || true
    done
}

# Self-test: a planted manifest with three storage permissions must be caught, a clean one must pass.
probe_dir="$LOG_DIR/manifest-selftest"
mkdir -p "$probe_dir"
cat >"$probe_dir/bad.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" />
    <uses-permission-sdk-23 android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
    <uses-permission android:name="android.permission.READ_MEDIA_IMAGES" android:maxSdkVersion="36" />
</manifest>
XML
cat >"$probe_dir/good.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
</manifest>
XML
if [ "$(storage_hits "$probe_dir/bad.xml" | wc -l)" -ne 3 ] || [ -n "$(storage_hits "$probe_dir/good.xml")" ]; then
    echo "!! manifest permission check self-test failed"
    exit 1
fi

# PDF engine (P4.1): the pinned PDFium for Android (SHA-256 checked, skipped when cached); Gradle builds the JNI
# bridge with the NDK (engines/pdf buildPdfBridgeAndroid) and androidApp packages both. The device test APK is built
# too so it keeps compiling; it runs on a phone only (PdfiumDeviceTest, connectedDebugAndroidTest).
bash tools/pdfium/fetch.sh android-arm64
run_gradle android :androidApp:assembleRelease :androidApp:assembleDebugAndroidTest
check_size "android base APK" "$(apk_bytes)" $((${ANDROID_LIMIT_KB:-$((BUDGET_APK_MB * 1024))} * 1024))

echo "== native: PDFium, its JNI bridge and known libraries only in the APK, stored, 16 KB aligned, system deps"
apk=$(apk_file)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
ndk_version=$(sed -n 's/^android-ndk = "\(.*\)"$/\1/p' gradle/libs.versions.toml)
readelf=$(ls "$sdk/ndk/$ndk_version"/toolchains/llvm/prebuilt/*/bin/llvm-readelf 2>/dev/null | head -1 || true)
zipalign=$(ls -d "$sdk"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)zipalign
if [ -z "$readelf" ] || [ ! -x "$zipalign" ]; then
    echo "!! llvm-readelf (NDK $ndk_version) or zipalign (build-tools) not found under ANDROID_HOME='$sdk'"
    exit 1
fi
# Every native library of the APK, by name: a new one needs a look (license, size, 16 KB) before it joins.
# libandroidx.graphics.path.so: androidx.graphics:graphics-path (Compose, Apache-2.0, in the Maven license gate).
want="lib/arm64-v8a/libandroidx.graphics.path.so lib/arm64-v8a/libfaipdf.so lib/arm64-v8a/libpdfium.so"
got=$(unzip -Z1 "$apk" 'lib/*' 2>/dev/null | sort | tr '\n' ' ' || true)
if [ "${got% }" != "$want" ]; then
    echo "!! native libraries in the APK: '${got% }', expected '$want'"
    exit 1
fi
# zipinfo: permissions, version, os, size, type, method (stor = uncompressed, mapped from the APK in place).
compressed=$(unzip -Z "$apk" 'lib/*' | awk '$NF ~ /^lib\// && $6 != "stor" { print $NF }')
if [ -n "$compressed" ]; then
    echo "!! compressed in the APK (must be stored for 16 KB page mapping): $compressed"
    exit 1
fi
if ! "$zipalign" -c -P 16 4 "$apk" >"$LOG_DIR/android-zipalign.log" 2>&1; then
    echo "!! zipalign -c -P 16: the APK's native libraries are not 16 KB aligned (build/ci/android-zipalign.log)"
    tail -5 "$LOG_DIR/android-zipalign.log"
    exit 1
fi
native_dir="$LOG_DIR/apk-native"
rm -rf "$native_dir"
mkdir -p "$native_dir"
unzip -q -j "$apk" 'lib/arm64-v8a/*.so' -d "$native_dir"
# The NDK's stable system libraries; anything else (libc++_shared.so, ...) would be missing on the phone.
system_libs='^(libc|libm|libdl|liblog|libz|libandroid|libjnigraphics|libpdfium)\.so$'
for so in "$native_dir"/*.so; do
    name=$(basename "$so")
    machine=$("$readelf" -hW "$so" | sed -n 's/^ *Machine: *//p')
    aligns=$("$readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }' | sort -u | tr '\n' ' ')
    needed=$("$readelf" -dW "$so" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | tr '\n' ' ')
    printf '   %-13s %6d KB  %s  LOAD align %s NEEDED %s\n' "$name" $(($(stat -c%s "$so") / 1024)) "$machine" \
        "$aligns" "$needed"
    if [ "$machine" != "AArch64" ]; then
        echo "!! $name is not an arm64 library"
        exit 1
    fi
    for a in $aligns; do
        if [ $((a)) -lt 16384 ]; then
            echo "!! $name has a LOAD segment aligned to $a (< 16 KB): Android 15+ devices with 16 KB pages refuse it"
            exit 1
        fi
    done
    for n in $needed; do
        if ! [[ $n =~ $system_libs ]]; then
            echo "!! $name needs $n, which is neither in the APK nor a system library"
            exit 1
        fi
    done
done
echo "== native passed ($(ls "$native_dir"/*.so | wc -l) libraries, stored, 16 KB aligned)"

echo "== manifest: no storage permission in the merged release manifest"
mapfile -t manifests < <(find androidApp/build/intermediates -name AndroidManifest.xml -path '*release*' \
    \( -path '*merged_manifest*' -o -path '*packaged_manifests*' \) 2>/dev/null)
if [ ${#manifests[@]} -eq 0 ]; then
    echo "!! merged release manifest not found under androidApp/build/intermediates"
    exit 1
fi
hits=$(storage_hits "${manifests[@]}")
if [ -n "$hits" ]; then
    echo "!! storage permission in the merged manifest (P3.4 allows none; find the library that adds it, or add"
    echo "   tools:node=\"remove\" for it in androidApp/src/main/AndroidManifest.xml):"
    echo "$hits" | sed 's/^/   /'
    exit 1
fi
echo "== manifest passed (${#manifests[@]} merged manifest(s) checked)"
