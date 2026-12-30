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
adb shell am force-stop "$package"
resolved=$(adb shell cmd package resolve-activity --brief -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "$url" | tr -d '\r')
printf 'Implicit resolver: %s\n' "$resolved"
grep -Fq "$package/com.gernalix.soldi.SoldiActivity" <<< "$resolved"
launch=$(adb shell am start -W -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "$url" | tr -d '\r')
printf '%s\n' "$launch"
grep -Fq 'Status: ok' <<< "$launch"
grep -Fq "$package/com.gernalix.soldi.SoldiActivity" <<< "$launch"
visible=false
for attempt in {1..20}; do
  if adb exec-out uiautomator dump /dev/tty > "$RUNNER_TEMP/app-links-overview.xml" && grep -Fq 'text="Overview"' "$RUNNER_TEMP/app-links-overview.xml" && grep -Fq "package=\"$package\"" "$RUNNER_TEMP/app-links-overview.xml"; then visible=true; break; fi
  sleep 1
done
[[ "$visible" == true ]] || { echo 'Overview did not appear after implicit launch'; exit 1; }
adb exec-out screencap -p > "$review/app-links-overview.png"
python3 -B -c 'import json,os; from pathlib import Path; p=Path(os.environ["RUNNER_TEMP"])/"soldi-review"; association=json.loads((p/"app-links-certificate.json").read_text()); (p/"device.json").write_text(json.dumps({"app":os.environ["GITHUB_SHA"],"package":association[0]["target"]["package_name"],"certificate":association[0]["target"]["sha256_cert_fingerprints"][0],"host":"soldi.danielegalati.com","androidApi":35,"androidVerified":True,"implicitResolver":True,"overviewVisible":True},indent=2)+"\n")'
echo 'PASS: Android verified the real domain and an unqualified HTTPS intent opened the native Overview.'
