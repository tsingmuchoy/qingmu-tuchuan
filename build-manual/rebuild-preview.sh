#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sdk="${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to an Android SDK with platform 36 and build-tools 37.0.0}"
bt="$sdk/build-tools/37.0.0"
aj="$sdk/platforms/android-36/android.jar"
src="$root/app/src/main"
out="${OUTPUT_DIR:-$root/build-manual/rebuild}"
mkdir -p "$out"; out="$(cd "$out" && pwd)"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
mkdir -p "$out"; work="$(mktemp -d "$out/.build-XXXXXX")"; trap 'rm -rf "$work"' EXIT
mkdir -p "$work/gen" "$work/classes" "$work/dex"
cp -R "$src/res" "$work/res"
sed -i 's@>清木图传</string>@>清木图传·重做预览</string>@' "$work/res/values/strings.xml"
sed 's/com.qingmu.tuchuan.fileprovider/com.qingmu.tuchuan.rebuild.fileprovider/' "$src/AndroidManifest.xml" > "$work/AndroidManifest.xml"
"$bt/aapt2" compile --dir "$work/res" -o "$work/resources.zip"
"$bt/aapt2" link -o "$work/app.apk" -I "$aj" --manifest "$work/AndroidManifest.xml" --rename-manifest-package com.qingmu.tuchuan.rebuild --java "$work/gen" --min-sdk-version 26 --target-sdk-version 34 --version-code 16 --version-name 0.7.0-rebuild1 "$work/resources.zip"
find "$src/java" "$work/gen" -name '*.java' -print0 | xargs -0 javac --release 8 -g:none -encoding UTF-8 -cp "$aj" -d "$work/classes"
(cd "$work/classes" && jar cf "$work/classes.jar" .)
"$bt/d8" --lib "$aj" --min-api 26 --output "$work/dex" "$work/classes.jar"
(cd "$work" && zip -q -j -9 app.apk dex/classes.dex)
(cd "$src" && zip -q -0 -r "$work/app.apk" assets)
"$bt/zipalign" -f 4 "$work/app.apk" "$out/qingmu-tuchuan-0.7.0-rebuild1-unsigned.apk"
cp "$work/classes.jar" "$out/classes.jar"
if [ -n "${PREVIEW_KEYSTORE:-}" ]; then
  "$bt/apksigner" sign --ks "$PREVIEW_KEYSTORE" --out "$out/qingmu-tuchuan-0.7.0-rebuild1.apk" "$out/qingmu-tuchuan-0.7.0-rebuild1-unsigned.apk"
  "$bt/apksigner" verify "$out/qingmu-tuchuan-0.7.0-rebuild1.apk"
fi
