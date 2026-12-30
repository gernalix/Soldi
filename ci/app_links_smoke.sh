#!/usr/bin/env bash
# Real verification on the single disposable hosted emulator; never forces a verified state.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$RUNNER_ENVIRONMENT" == github-hosted && "$GITHUB_REPOSITORY" == gernalix/Soldi && "$GITHUB_REF" == refs/heads/task/soldi-app-links-smoke-20261231 ]]
bash ci/pin.sh
mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="${devices[0]}"
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
package=com.gernalix.soldi.qa
host=soldi.danielegalati.com
url="https://$host/soldi/v1/overview"
review="$RUNNER_TEMP/soldi-review"
mkdir -p "$review"
adb shell cmd connectivity airplane-mode disable
adb shell svc wifi enable
adb shell svc data enable
adb install apps/soldi/build/outputs/apk/personal/debug/*.apk
adb shell pm verify-app-links --re-verify "$package"
verified=false
for attempt in {1..60}; do
  adb shell pm get-app-links "$package" | tr -d '\r' > "$review/app-links-state.txt"
  if grep -Eq "^[[:space:]]*soldi[.]danielegalati[.]com:[[:space:]]+verified[[:space:]]*$" "$review/app-links-state.txt"; then verified=true; break; fi
  sleep 5
done
cat "$review/app-links-state.txt"
[[ "$verified" == true ]] || { echo 'Android did not verify the public domain'; exit 1; }
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
# Inspect the actual per-user state and default-only resolution, but exercise
# the real launch rather than treating an advisory resolver query as final.
adb shell pm get-app-links --user 0 "$package" | tr -d '\r' | tee "$review/app-links-user-state.txt"
adb shell cmd package query-activities --brief --user 0 --query-flags 65536 -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "$url" | tr -d '\r' || true
resolved=$(adb shell cmd package resolve-activity --brief --user 0 --query-flags 65536 -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "$url" | tr -d '\r')
printf 'Default-only resolver: %s\n' "$resolved"
launch_https() {
  adb shell am start -W --user 0 -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "$url" | tr -d '\r'
}
opened_soldi() {
  grep -Fq 'Status: ok' <<< "$1" && grep -Fq "$package/com.gernalix.soldi.SoldiActivity" <<< "$1"
}
fresh=true
launch=$(launch_https)
printf 'Fresh install HTTPS launch:\n%s\n' "$launch"
if ! opened_soldi "$launch"; then
  fresh=false
  echo 'Fresh link did not open Soldi directly; testing a normal first launcher open, without altering Android link defaults.'
  adb shell input keyevent KEYCODE_HOME
  adb shell am start -W --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p "$package"
  adb shell input keyevent KEYCODE_HOME
  sleep 2
  launch=$(launch_https)
  printf 'HTTPS launch after ordinary first launcher open:\n%s\n' "$launch"
fi
opened_soldi "$launch" || { echo 'Implicit HTTPS launch did not open Soldi directly'; exit 1; }
adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | tee "$review/app-links-foreground.txt" || true
grep -Fq "$package/com.gernalix.soldi.SoldiActivity" "$review/app-links-foreground.txt" || { echo 'Soldi is not the resumed activity'; exit 1; }
export APP_LINK_FRESH="$fresh"
visible=false
for attempt in {1..20}; do
  if adb exec-out uiautomator dump /dev/tty > "$RUNNER_TEMP/app-links-overview.xml" && grep -Fq 'text="Overview"' "$RUNNER_TEMP/app-links-overview.xml" && grep -Fq "package=\"$package\"" "$RUNNER_TEMP/app-links-overview.xml"; then visible=true; break; fi
  sleep 1
done
[[ "$visible" == true ]] || { echo 'Overview did not appear after implicit launch'; exit 1; }
adb exec-out screencap -p > "$review/app-links-overview.png"
python3 -B -c 'import json,os; from pathlib import Path; p=Path(os.environ["RUNNER_TEMP"])/"soldi-review"; association=json.loads((p/"app-links-certificate.json").read_text()); (p/"device.json").write_text(json.dumps({"app":os.environ["GITHUB_SHA"],"package":association[0]["target"]["package_name"],"certificate":association[0]["target"]["sha256_cert_fingerprints"][0],"host":"soldi.danielegalati.com","androidApi":35,"androidVerified":True,"implicitLaunch":True,"freshInstallDirect":os.environ["APP_LINK_FRESH"]=="true","overviewVisible":True},indent=2)+"\n")'
echo "PASS: Android verified the real domain and an unqualified HTTPS intent opened the native Overview (fresh-install direct: $fresh)."
