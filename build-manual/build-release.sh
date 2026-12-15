#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sdk="${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to an Android SDK with platform 36 and build-tools 37.0.0}"
bt="$sdk/build-tools/37.0.0"
aj="$sdk/platforms/android-36/android.jar"
src="$root/app/src/main"
out="${OUTPUT_DIR:-$root/build-manual/rebuild/release}"
mkdir -p "$out"; out="$(cd "$out" && pwd)"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
mkdir -p "$out"; work="$(mktemp -d "$out/.build-XXXXXX")"; trap 'rm -rf "$work"' EXIT
mkdir -p "$work/gen" "$work/classes" "$work/dex"
code="${1:?Version code}"
name="${2:?Version name}"
[[ "$code" =~ ^[1-9][0-9]*$ && "$name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid release version" >&2; exit 2; }
apk="$out/qingmu-tuchuan-v$name"

"$bt/aapt2" compile --dir "$src/res" -o "$work/resources.zip"
"$bt/aapt2" link -o "$work/app.apk" -I "$aj" --manifest "$src/AndroidManifest.xml" --java "$work/gen" --min-sdk-version 26 --target-sdk-version 34 --version-code "$code" --version-name "$name" "$work/resources.zip"
find "$src/java" "$work/gen" -name '*.java' -print0 | xargs -0 javac --release 8 -g:none -encoding UTF-8 -cp "$aj" -d "$work/classes"
(cd "$work/classes" && jar cf "$work/classes.jar" .)
"$bt/d8" --lib "$aj" --min-api 26 --output "$work/dex" "$work/classes.jar"
(cd "$work" && zip -q -j -9 app.apk dex/classes.dex)
(cd "$src" && zip -q -0 -r "$work/app.apk" assets)
"$bt/zipalign" -f 4 "$work/app.apk" "$apk-unsigned.apk"
cp "$work/classes.jar" "$out/classes.jar"
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
  "$bt/apksigner" sign --ks "$RELEASE_KEYSTORE" --out "$apk.apk" "$apk-unsigned.apk"
  "$bt/apksigner" verify "$apk.apk"
fi
