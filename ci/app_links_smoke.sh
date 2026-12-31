#!/usr/bin/env bash
# Real Android verification, with no override of verification status or user defaults.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$RUNNER_ENVIRONMENT" == github-hosted && "$GITHUB_REPOSITORY" == gernalix/Soldi ]]
[[ "$GITHUB_REF" == refs/heads/task/soldi-app-links-stable-20261231 && "$GITHUB_EVENT_NAME" == push ]]
bash ci/pin.sh
mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${devices[0]}"
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
[[ "$(adb shell am get-current-user | tr -d '\r')" == 0 ]]
package=com.gernalix.soldi.qa
component="$package/com.gernalix.soldi.SoldiActivity"
host=soldi.danielegalati.com
url="https://$host/soldi/v1/overview"
review="$RUNNER_TEMP/soldi-review"
apk="$RUNNER_TEMP/signed-soldi-qa.apk"
expected=$(jq -er '.[0].target.sha256_cert_fingerprints[0]' "$review/app-links-certificate.json")
digest=$(sha256sum "$apk" | cut -d' ' -f1)
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell svc power stayon true
adb shell cmd connectivity airplane-mode disable
adb shell svc wifi enable
adb shell svc data enable
for attempt in {1..45}; do
  network=$(adb shell dumpsys connectivity | grep -E 'INTERNET.*VALIDATED|VALIDATED.*INTERNET' || true)
  [[ -n "$network" ]] && break
  sleep 2
done
[[ -n "$network" ]] || echo 'Network validation not advertised yet. Android verification is still required.'
[[ -z "$(adb shell pm list packages --user 0 "$package" | tr -d '\r')" ]]
adb install "$apk"
installed=$(adb shell pm path "$package" | tr -d '\r' | sed -n 's/^package:\(.*\/base.apk\)$/\1/p')
[[ -n "$installed" && "$installed" == /data/app/* ]]
[[ "$(adb shell sha256sum "$installed" | cut -d' ' -f1)" == "$digest" ]]
echo "Clean installation, identical APK SHA-256: $digest"
state="$review/app-links-state.txt"
verified=false
for attempt in {1..80}; do
  adb shell pm get-app-links "$package" | tr -d '\r' > "$state"
  if grep -Eq '^[[:space:]]*soldi[.]danielegalati[.]com:[[:space:]]+verified[[:space:]]*$' "$state"; then
    verified=true
    break
  fi
  if [[ "$attempt" == 4 || "$attempt" == 28 || "$attempt" == 56 ]]; then
    grep -F "$host:" "$state" || true
    echo "Requesting ordinary Android re-verification ($attempt)"
    adb shell pm verify-app-links --re-verify "$package"
  fi
  sleep 5
done
cat "$state"
grep -Fq "Signatures: [$expected]" "$state" || { echo 'Unexpected installed signer'; exit 1; }
[[ "$verified" == true ]] || { echo 'Android did not verify the public domain'; exit 1; }
adb shell pm get-app-links --user 0 "$package" | tr -d '\r' | tee "$review/app-links-user-state.txt"
grep -Fq 'Verification link handling allowed: true' "$review/app-links-user-state.txt"
intent=(-a android.intent.action.VIEW -c android.intent.category.BROWSABLE)
query() {
  adb shell cmd package query-activities --brief --user 0 --query-flags 65536 "${intent[@]}" -d "$1" | tr -d '\r'
}
resolve() {
  adb shell cmd package resolve-activity --brief --user 0 --query-flags 65536 "${intent[@]}" -d "$url" | tr -d '\r'
}
launch_https() {
  adb shell am start -W --user 0 "${intent[@]}" -d "$url" | tr -d '\r'
}
opened_soldi() {
  grep -Fxq 'Status: ok' <<< "$1" && grep -Fxq "Activity: $component" <<< "$1"
}
# Android 15 treats BROWSABLE-only queries differently when MATCH_DEFAULT_ONLY
# is absent. Compare both on the same install, then let an unqualified VIEW
# launch determine the outcome without selecting an activity.
plain=$(adb shell cmd package resolve-activity --brief --user 0 "${intent[@]}" -d "$url" | tr -d '\r')
resolved=$(resolve)
printf 'Resolver without flags:\n%s\nDefault-only resolver:\n%s\n' "$plain" "$resolved"
candidates=$(query "$url")
printf 'Candidates:\n%s\n' "$candidates"
candidate=false
if grep -Fq "$component" <<< "$candidates"; then candidate=true; fi
for other in "$url/extra" 'https://unrelated.invalid/soldi/v1/overview'; do
  unrelated=$(query "$other")
  if grep -Fq "$package/" <<< "$unrelated"; then echo "Out-of-scope route: $other"; exit 1; fi
done
echo 'An unrelated host and a different path did not match Soldi.'
fresh=true
launch=$(launch_https)
printf 'Fresh install HTTPS launch:\n%s\n' "$launch"
if ! opened_soldi "$launch"; then
  fresh=false
  echo 'No direct opening on fresh install. Testing ordinary first use without changing defaults.'
  adb shell input keyevent KEYCODE_HOME
  adb shell am start -W --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p "$package"
  adb shell input keyevent KEYCODE_HOME
  sleep 2
  resolve
  launch=$(launch_https)
  printf 'HTTPS after first use:\n%s\n' "$launch"
fi
opened_soldi "$launch" || { echo 'Implicit HTTPS launch did not open Soldi directly'; exit 1; }
visible=false
for attempt in {1..20}; do
  if adb exec-out uiautomator dump /dev/tty > "$RUNNER_TEMP/app-links-overview.xml" &&
     grep -Fq 'text="Overview"' "$RUNNER_TEMP/app-links-overview.xml" &&
     grep -Fq 'text="Available balance"' "$RUNNER_TEMP/app-links-overview.xml" &&
     grep -Fq "package=\"$package\"" "$RUNNER_TEMP/app-links-overview.xml"; then visible=true; break; fi
  sleep 1
done
[[ "$visible" == true ]] || { echo 'Overview did not appear after implicit launch'; exit 1; }
adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | tee "$review/app-links-foreground.txt"
grep -Fq "$component" "$review/app-links-foreground.txt" || { echo 'Soldi is not the resumed activity'; exit 1; }
adb exec-out screencap -p > "$review/app-links-overview.png"
adb shell input keyevent KEYCODE_HOME
sleep 2
second=$(launch_https)
printf 'Repeat HTTPS launch:\n%s\n' "$second"
opened_soldi "$second" || { echo 'Repeat launch failed'; exit 1; }
adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | tee "$review/app-links-repeat.txt"
grep -Fq "$component" "$review/app-links-repeat.txt" || { echo 'Soldi did not resume again'; exit 1; }
jq -n --arg app "$GITHUB_SHA" --arg common "$COMMON_SHA" --arg package "$package" \
  --arg certificate "$expected" --arg apk "$digest" --arg url "$url" --arg run "$GITHUB_RUN_ID" \
  --arg attempt "$GITHUB_RUN_ATTEMPT" --argjson fresh "$fresh" --arg resolver "$resolved" \
  --arg plain "$plain" --argjson candidate "$candidate" \
  '{app:$app,common:$common,run:$run,attempt:$attempt,package:$package,certificate:$certificate,
    apkSha256:$apk,url:$url,androidApi:35,androidVerified:true,googleLinked:true,
    resolverWithoutFlags:$plain,positiveControl:$candidate,
    freshResolver:$resolver,freshInstallDirect:$fresh,implicitLaunch:true,overviewVisible:true,
    repeatLaunch:true,negativeControls:true}' > "$review/device.json"
echo "Android verified the real domain and opened the native Overview twice (fresh-install direct: $fresh)."
[[ "$fresh" == true ]] || { echo 'Only the first-use fallback succeeded'; exit 1; }
[[ "$candidate" == true ]] || { echo 'Missing positive route control'; exit 1; }
echo 'PASS: Direct HTTPS opening on a clean installation, repeated launch and negative controls.'
