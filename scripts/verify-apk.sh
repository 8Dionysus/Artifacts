#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME}"
apk=$(realpath "${1:?Usage: scripts/verify-apk.sh APK [--unsigned]}")
cd "$(dirname "$0")/.."
mode="${2:-}"
bt="$ANDROID_HOME/build-tools/37.0.0"
version=$(sed -nE 's/^[[:space:]]*versionName = "([0-9]+\.[0-9]+(\.[0-9]+)?)".*/\1/p' телефон/build.gradle.kts)
code=$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+).*/\1/p' телефон/build.gradle.kts)
expected='9007f85087be9f080488938e5ec2baa0ad31140555ff1b7dada957beb1e36e44'
badging=$("$bt/aapt2" dump badging "$apk")
grep -Fq "package: name='work.maister.artifacts' versionCode='$code' versionName='$version'" <<<"$badging"
grep -Fq "minSdkVersion:'34'" <<<"$badging"
grep -Fq "targetSdkVersion:'36'" <<<"$badging"
grep -Fxq "native-code: 'arm64-v8a'" <<<"$badging"
permissions=$("$bt/aapt2" dump permissions "$apk")
if grep -Eq "android\.permission\.(INTERNET|READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE)" <<<"$permissions"; then
  echo "Unexpected sensitive permission" >&2; exit 1
fi
grep -Fq "android.permission.MANAGE_EXTERNAL_STORAGE" <<<"$permissions" || { echo "Optional discovery permission missing" >&2; exit 1; }
if [[ "$mode" == --unsigned ]]; then
  if "$bt/apksigner" verify "$apk" >/dev/null 2>&1; then
    echo "CI APK unexpectedly signed" >&2; exit 1
  fi
else
  cert=$("$bt/apksigner" verify --verbose --print-certs "$apk")
  [[ "$(sed -nE 's/.*certificate SHA-256 digest: ([a-f0-9]+)$/\1/p' <<<"$cert")" == "$expected" ]] || { echo "Signer mismatch or multiple signers" >&2; exit 1; }
  grep -Fq 'Verified using v2 scheme (APK Signature Scheme v2): true' <<<"$cert"
fi
sha256sum "$apk"
stat -c '%s bytes' "$apk"
printf 'APK package/version/ABI/permissions/signing checks passed (%s).\n' "${mode:-signed}"
