#!/usr/bin/env bash
# Re-run the documented refresh fixture/UI tests in a freshly created disposable emulator.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME}"
: "${ANDROID_HOME:?Set Android build SDK}"
sdk="${QA_ANDROID_HOME:-$ANDROID_HOME}"
gradle="${GRADLE_BIN:-gradle}"
port="${ARTIFACTS_QA_EMULATOR_PORT:-5578}"
[[ "$port" =~ ^[0-9]+$ && "$port" -ge 5554 && "$port" -le 5680 && "$((port % 2))" -eq 0 ]]
serial="emulator-$port"
adb="$sdk/platform-tools/adb"
avdm="${AVDMANAGER_BIN:-$sdk/cmdline-tools/latest/bin/avdmanager}"
[[ -x "$adb" && -x "$sdk/emulator/emulator" && -x "$avdm" ]]
if "$adb" devices | grep -q "^$serial[[:space:]]"; then
  echo "Emulator port already occupied; refusing to use another target." >&2; exit 1
fi
# Never touch an existing debug source tree.
[[ ! -e телефон/src/debug ]] || { echo "Existing debug source directory; refusing to overwrite" >&2; exit 1; }
root="$PWD"
tmp=$(mktemp -d)
name="ArtifactsRefreshQA-$$"
export ANDROID_AVD_HOME="$tmp"
# Record that this process started the disposable emulator before ever issuing destructive fixture actions.
epid=""
cleanup(){
  if [[ -n "$epid" ]] && kill -0 "$epid" 2>/dev/null; then
    if "$adb" -s "$serial" emu avd name 2>/dev/null | tr -d '\r' | grep -Fxq "$name"; then
      "$adb" -s "$serial" logcat -d -b crash >"$root/qa/refresh/evidence/crash.log" 2>/dev/null || true
      "$adb" -s "$serial" emu kill 2>/dev/null || true
    fi
    kill "$epid" 2>/dev/null || true
    wait "$epid" 2>/dev/null || true
  fi
  rm -rf -- "$root/телефон/src/debug" "$tmp"
}
trap cleanup EXIT
mkdir -p qa/refresh/evidence
python qa/fixtures.py
if [[ -z "${ARTIFACTS_DISCOVERY_ONLY:-}" && -z "${ARTIFACTS_PASSPORT_ONLY:-}" ]]; then
  mkdir -p телефон/src/debug/kotlin телефон/src/debug/assets/refresh-fixtures
  cp qa/refresh/Harness.kt телефон/src/debug/kotlin/
  cp qa/refresh/AndroidManifest.xml телефон/src/debug/
  cp -a qa/fixtures/. телефон/src/debug/assets/refresh-fixtures/
fi
flags=(--console=plain --max-workers="${MAX_WORKERS:-2}")
[[ "${OFFLINE:-0}" != 1 ]] || flags+=(--offline)
"$gradle" -p телефон "${flags[@]}" -Pabi=x86_64 assembleDebug
export ANDROID_HOME="$sdk"
image="${QA_SYSTEM_IMAGE:-system-images;android-35;default;x86_64}"
# Some offline, pre-provisioned SDKs ship a working emulator without emulator/package.xml.
# Use a fresh, explicit profile only for the known Android 35 default x86_64 image; never
# mutate the shared SDK or copy any installed AVD/userdata.
if ! printf 'no\n' | "$avdm" create avd --name "$name" --package "$image" --force >qa/refresh/evidence/avdmanager.log 2>&1; then
  cat qa/refresh/evidence/avdmanager.log
  [[ "$image" == 'system-images;android-35;default;x86_64' && -f "$sdk/system-images/android-35/default/x86_64/system.img" ]] || exit 1
  grep -Fq '"emulator" package must be installed!' qa/refresh/evidence/avdmanager.log || exit 1
  rm -rf -- "$tmp/$name.avd" "$tmp/$name.ini"
  mkdir -p "$tmp/$name.avd"
  cat >"$tmp/$name.ini" <<EOF
avd.ini.encoding=UTF-8
path=$tmp/$name.avd
target=android-35
EOF
  cat >"$tmp/$name.avd/config.ini" <<EOF
AvdId = $name
abi.type = x86_64
hw.cpu.arch = x86_64
hw.cpu.ncore = 2
hw.lcd.density = 400
hw.lcd.width = 1000
hw.lcd.height = 2200
hw.ramSize = 1800
hw.keyboard = yes
hw.gpu.enabled = yes
image.sysdir.1 = system-images/android-35/default/x86_64/
disk.dataPartition.size = 6442450944
tag.id = default
target = android-35
hw.camera.back = none
hw.camera.front = none
EOF
fi
"$sdk/emulator/emulator" -avd "$name" -port "$port" -no-window -no-audio -no-metrics -no-snapshot -gpu swangle_indirect -memory 1800 -cores 2 >qa/refresh/evidence/emulator.log 2>&1 &
epid=$!
timeout 180 "$adb" -s "$serial" wait-for-device
verified=false
for _ in {1..30}; do
  if "$adb" -s "$serial" emu avd name 2>/dev/null | tr -d '\r' | grep -Fxq "$name"; then verified=true;break;fi
  kill -0 "$epid" 2>/dev/null || break
  sleep 1
done
[[ "$verified" == true ]] || { echo "Could not verify disposable emulator identity"; exit 1; }
booted=false
for _ in {1..180}; do
  if [[ "$("$adb" -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then booted=true;break;fi
  sleep 1
done
[[ "$booted" == true ]] || { echo "Emulator boot timeout"; exit 1; }
"$adb" -s "$serial" shell input keyevent 82
mapfile -d '' apks < <(find телефон/build/outputs/apk/debug -maxdepth 1 -type f -name '*.apk' -print0)
[[ ${#apks[@]} -eq 1 ]]
"$adb" -s "$serial" install "${apks[0]}"
if [[ -n "${ARTIFACTS_PASSPORT_ONLY:-}" ]]; then
  python qa/passport/smoke.py "$adb" "$serial"
elif [[ -n "${ARTIFACTS_DISCOVERY_ONLY:-}" ]]; then
  python qa/discovery/smoke.py "$adb" "$serial"
else
  if [[ -z "${ARTIFACTS_UI_ONLY:-}" ]]; then "$adb" -s "$serial" shell am start -W -n work.maister.artifacts/.RefreshHarness; fi
  python qa/refresh/test.py "$adb" "$serial"
fi
