#!/usr/bin/env bash
set -euo pipefail
bash ci/pin.sh
python3 -B -c 'from ci.check_packages import sources; sources()'
./gradlew --no-daemon --continue --max-workers=2 --console=plain -PcommonRevision="$COMMON_SHA" \
  :apps:soldi:assemblePersonalDebug :apps:soldi:bundlePlayRelease :apps:soldi:assemblePersonalDebugAndroidTest \
  :apps:soldi:test :apps:soldi:testPersonalDebugUnitTest :apps:soldi:testPlayDebugUnitTest \
  :apps:soldi:lintPersonalDebug :apps:soldi:lintPlayRelease || {
    find apps/soldi/build -name 'lint-results-*.txt' -exec grep 'Error:' {} \; || true
    exit 1
  }
python3 -B ci/check_packages.py
bash ci/pin.sh
