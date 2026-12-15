#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
sdk="${ANDROID_SDK_ROOT:?Android SDK is required}"
code="${1:-19}"; version="${2:-0.7.3}"
bt="$sdk/build-tools/37.0.0"
aj="$sdk/platforms/android-36/android.jar"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/classes" "$tmp/dex"
keytool -genkeypair -alias test -keyalg RSA -dname CN=ThemeSmoke -validity 3 -keystore "$tmp/test.p12" -storepass android -keypass android >/dev/null 2>&1
export OUTPUT_DIR="$tmp" RELEASE_KEYSTORE="$tmp/test.p12"
printf 'android\n' | bash "$root/build-manual/build-release.sh" "$code" "$version"
cat > "$tmp/manifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.qingmu.tuchuan.test">
    <application android:label="Theme smoke test"/>
    <instrumentation android:name=".ThemeSmoke" android:targetPackage="com.qingmu.tuchuan"/>
</manifest>
XML
javac --release 8 -g:none -encoding UTF-8 -cp "$aj" -d "$tmp/classes" "$root/tools/tests/android/ThemeSmoke.java"
(cd "$tmp/classes" && jar cf "$tmp/classes-test.jar" .)
"$bt/d8" --lib "$aj" --min-api 26 --output "$tmp/dex" "$tmp/classes-test.jar"
"$bt/aapt2" link -o "$tmp/test.apk" -I "$aj" --manifest "$tmp/manifest.xml" --min-sdk-version 26 --target-sdk-version 34
(cd "$tmp" && zip -q -j -9 test.apk dex/classes.dex)
"$bt/zipalign" -f 4 "$tmp/test.apk" "$tmp/test-aligned.apk"
"$bt/apksigner" sign --ks "$tmp/test.p12" --ks-pass pass:android --out "$tmp/test-signed.apk" "$tmp/test-aligned.apk"
adb install "$tmp/qingmu-tuchuan-v$version.apk"
adb install "$tmp/test-signed.apk"
adb shell am instrument -w -r com.qingmu.tuchuan.test/.ThemeSmoke | tee "$tmp/test-output.txt"
grep -F 'PASS: theme selection, glass API path' "$tmp/test-output.txt"
grep -F 'INSTRUMENTATION_CODE: -1' "$tmp/test-output.txt"
