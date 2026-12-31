#!/usr/bin/env bash
# Synthetic data in a single Android 15 emulator managed by GitHub Actions.
set -euo pipefail
bash ci/pin.sh
mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${devices[0]}"
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
review="$RUNNER_TEMP/soldi-review"
sample="$RUNNER_TEMP/sample"
mkdir -p "$review"
package=com.gernalix.soldi.qa
base=com.gernalix.soldi
capture_failure_evidence() {
  local name
  adb exec-out screencap -p > "$review/test-failure.png" || true
  while read -r name; do
    [[ "$name" =~ ^[0-9][0-9]-[a-z]+\.png$ ]] || continue
    adb exec-out run-as "$package" cat "cache/review/$name" > "$review/$name" || true
  done < <(adb shell run-as "$package" ls cache/review 2>/dev/null | tr -d '\r' || true)
}
trap 'if [[ $? != 0 ]]; then capture_failure_evidence; fi' EXIT
run_suite() {
  local name="$1" count="$2" result
  echo "Android 15 · $name"
  result=$(adb shell am instrument -w -e class "$base.$name" -e synthetic true \
    -e appRevision "$GITHUB_SHA" -e commonRevision "$COMMON_SHA" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r')
  printf '%s\n' "$result"
  if [[ ! "$result" =~ OK\ \(([0-9]+)\ tests?\) ]] || [[ "${BASH_REMATCH[1]}" -ne "$count" ]]; then
    echo "Missing or failed Android tests in $name" >&2
    exit 1
  fi
  if grep -Eq 'FAILURES|INSTRUMENTATION_FAILED|Process crashed|Tests run: 0|AssumptionViolated' <<<"$result"; then exit 1; fi
}
adb shell cmd uimode night no
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
# sys.boot_completed can precede user unlock and the Documents FUSE mount.
# Retry only this synthetic input transfer, before installation and without touching app data.
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell svc power stayon true
input="$sample/ready/Soldi.bundle.age"
copy=/sdcard/Documents/SoldiProof/migration.bundle.age
expected=$(sha256sum "$input" | cut -d' ' -f1)
ready=false
for attempt in {1..30}; do
  if adb shell mkdir -p /sdcard/Documents/SoldiProof && adb push "$input" "$copy" &&
     [[ "$(adb shell sha256sum "$copy" | cut -d' ' -f1)" == "$expected" ]]; then
    ready=true
    break
  fi
  echo "Waiting for writable emulator storage ($attempt)"
  sleep 2
done
[[ "$ready" == true ]] || { echo "Synthetic input transfer failed verification" >&2; exit 1; }
echo "Encrypted synthetic input verified on Android storage"
adb install apps/soldi/build/outputs/apk/personal/debug/*.apk
adb install apps/soldi/build/outputs/apk/androidTest/personal/debug/*.apk
adb shell run-as "$package" mkdir -p files
for item in hybrid.key hybrid.pub originals projection.json; do
  adb shell -T "run-as $package sh -c 'umask 077; cat > files/$item'" < "$sample/$item"
  adb shell run-as "$package" test -s "files/$item"
done
resolved=$(adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$package" | tr -d '\r')
[[ "$resolved" == *"SoldiActivity"* ]]
# Boot completion may precede the last keyguard transition on a new Android 15 image.
# Wake before the only cold start. Keep requiring the native package, tab and balance.
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell svc power stayon true
adb shell am start -W -n "$package/$base.SoldiActivity"
visible=false
for attempt in {1..15}; do
  if adb exec-out uiautomator dump /dev/tty > "$RUNNER_TEMP/launch.xml" &&
     grep -Fq 'text="Overview"' "$RUNNER_TEMP/launch.xml" &&
     grep -Fq 'text="Available balance"' "$RUNNER_TEMP/launch.xml" &&
     grep -Fq "package=\"$package\"" "$RUNNER_TEMP/launch.xml"; then
    visible=true
    break
  fi
  echo "Opening the synthetic profile ($attempt)"
  sleep 0.5
done
if [[ "$visible" != true ]]; then
  echo "Missing Overview after clean installation"
  adb exec-out screencap -p > "$review/startup-failure.png" || true
  if grep -Fq "package=\"$package\"" "$RUNNER_TEMP/launch.xml"; then echo "Package visible"; fi
  if grep -Fq 'text="Overview"' "$RUNNER_TEMP/launch.xml"; then echo "Tab visible"; fi
  if grep -Fq 'text="Available balance"' "$RUNNER_TEMP/launch.xml"; then echo "Balance visible"; fi
  if grep -Fq 'text="Could not read the active profile.' "$RUNNER_TEMP/launch.xml"; then echo "Profile unavailable"; fi
  if grep -Fq 'com.android.systemui' "$RUNNER_TEMP/launch.xml"; then echo "System UI visible"; fi
  adb logcat -d -s AndroidRuntime:E | grep -E 'Exception|at com.gernalix|Caused by' | tail -40 || true
  exit 1
fi
adb shell am force-stop "$package"
run_suite 'ReviewTest#migratedLedgerAndVerifiedAutomaticRestore' 1
run_suite 'ReviewTest#contextualHelpAndNavigationWithoutNetwork' 1
run_suite RevisionTest 1
adb shell cmd uimode night yes
adb shell wm size 640x1440
adb shell wm density 320
adb shell settings put system font_scale 1.30
adb shell cmd uimode night | grep -iq yes
adb shell settings get system font_scale | grep -Eq '^1[.]3'
run_suite 'ReviewTest#compactSystemTheme' 1
adb shell wm size reset
adb shell wm density reset
adb shell settings put system font_scale 1.00
adb shell cmd uimode night no
run_suite 'ReviewTest#bankMatchingAttachmentsInstalmentsAndStaleWriters' 1
run_suite 'ReviewTest#repeatedFieldsAreLocalAndNavigateAcrossMonths' 1
run_suite BankDeviceTest 7
for name in $(adb shell run-as "$package" ls cache/review | tr -d '\r'); do
  [[ "$name" =~ ^[0-9][0-9]-[a-z]+\.png$ ]] || continue
  adb exec-out run-as "$package" cat "cache/review/$name" > "$review/$name"
done
adb exec-out run-as "$package" cat cache/review/device.json > "$review/device.json"
jq -e --arg app "$GITHUB_SHA" --arg common "$COMMON_SHA" \
  '.app==$app and .common==$common and .profiles==2 and .originalsVerified==2 and .encrypted and .autoExport and .initialReimportBlocked
   and .pendingAfterEdit and .manualBackupVerified and .manualCopyAtMs>.automaticCopyAtMs
   and .tablesPerProfile>=18 and .projectionChecks==2 and .automaticRestoreChecks==2 and .integrityVerified' \
  "$review/device.json"
for number in {00..34}; do
  [[ "$(find "$review" -type f -name "$number-*.png" -size +4k | wc -l)" == 1 ]]
done
echo '13 instrumentation tests and 35 Android captures with synthetic profiles'
