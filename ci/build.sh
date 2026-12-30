#!/usr/bin/env bash
set -euo pipefail
bash ci/pin.sh
./gradlew --no-daemon --continue --max-workers=2 --console=plain -PcommonRevision="$COMMON_SHA" \
  :apps:soldi:assemblePersonalDebug :apps:soldi:bundlePlayRelease :apps:soldi:assemblePersonalDebugAndroidTest \
  :apps:soldi:testPersonalDebugUnitTest :apps:soldi:testPlayReleaseUnitTest \
  :apps:soldi:lintPersonalDebug :apps:soldi:lintPlayRelease
python3 -B ci/check_packages.py
bash ci/pin.sh
