#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the SDK containing platform 37.2 and build-tools 37.0.0}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
GRADLE_BIN="${GRADLE_BIN:-gradle}"
version=$(sed -nE 's/^[[:space:]]*versionName = "([0-9]+\.[0-9]+(\.[0-9]+)?)".*/\1/p' телефон/build.gradle.kts)
[[ "$version" =~ ^[0-9]+\.[0-9]+(\.[0-9]+)?$ ]]
[[ -f "$ANDROID_HOME/platforms/android-37.2/android.jar" ]]
[[ -x "$ANDROID_HOME/build-tools/37.0.0/aapt2" ]]
"$JAVA_HOME/bin/java" -version
"$GRADLE_BIN" --version | grep -Fx 'Gradle 9.9.4'
flags=(--console=plain --max-workers="${MAX_WORKERS:-2}")
[[ "${OFFLINE:-0}" != 1 ]] || flags+=(--offline)
"$GRADLE_BIN" -p телефон "${flags[@]}" -Pabi=arm64-v8a assembleRelease lintRelease
mapfile -d '' found < <(find телефон/build/outputs/apk/release -maxdepth 1 -type f -name '*-release-unsigned.apk' -print0)
[[ ${#found[@]} -eq 1 ]] || { echo "Expected one unsigned release APK" >&2; exit 1; }
mkdir -p dist
install -m 0644 "${found[0]}" "dist/Artifacts-$version-arm64-unsigned.apk"
printf 'Unsigned build: %s\n' "dist/Artifacts-$version-arm64-unsigned.apk"
