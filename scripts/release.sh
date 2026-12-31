#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
: "${ARTIFACTS_SIGNING_KEYSTORE:?Set the existing preview keystore path (outside this checkout)}"
: "${ARTIFACTS_SIGNING_ALIAS:?Set existing key alias}"
: "${ARTIFACTS_STORE_PASS:?Provide keystore password via a private environment source}"
: "${ARTIFACTS_KEY_PASS:?Provide key password via a private environment source}"
key=$(realpath "$ARTIFACTS_SIGNING_KEYSTORE")
root=$(realpath .)
[[ -f "$key" && "$key" != "$root/"* ]] || { echo "Keep signing key outside source checkout" >&2; exit 1; }
scripts/build.sh
v=$(sed -nE 's/^[[:space:]]*versionName = "([0-9]+\.[0-9]+(\.[0-9]+)?)".*/\1/p' телефон/build.gradle.kts)
unsigned="dist/Artifacts-$v-arm64-unsigned.apk"
scripts/verify-apk.sh "$unsigned" --unsigned
out="dist/Artifacts-$v-arm64.apk"
tmp="$out.pending"
trap 'rm -f "$tmp" "$tmp.idsig"' EXIT
bt="$ANDROID_HOME/build-tools/37.0.0"
"$bt/zipalign" -c 4 "$unsigned"
"$bt/apksigner" sign --ks "$key" --ks-key-alias "$ARTIFACTS_SIGNING_ALIAS" --ks-pass env:ARTIFACTS_STORE_PASS --key-pass env:ARTIFACTS_KEY_PASS --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled false --v4-signing-enabled false --out "$tmp" "$unsigned"
scripts/verify-apk.sh "$tmp"
[[ ! -e "$out" ]] || { echo "Release output already exists; use a new version or remove own old staging output explicitly" >&2; exit 1; }
mv "$tmp" "$out"
(cd dist && sha256sum "${out##*/}" > SHA256SUMS)
printf 'Verified release assets ready: %s and dist/SHA256SUMS\n' "$out"
