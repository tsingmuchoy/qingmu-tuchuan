#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
sdk="${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
out="${OUTPUT_DIR:-$root/build-manual/rebuild}"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
test_dir="$(mktemp -d)"
trap 'rm -rf "$test_dir"' EXIT
cp="$out/classes.jar:$sdk/platforms/android-36/android.jar"
javac -cp "$cp" -d "$test_dir" "$root/tools/tests/RebuildTest.java"
java -cp "$test_dir:$cp" com.qingmu.tuchuan.RebuildTest
