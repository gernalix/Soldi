#!/usr/bin/env bash
set -euo pipefail
bash ci/pin.sh
dir=$(mktemp -d "$RUNNER_TEMP/sources.XXXXXX")
for n in first second; do
  python3 -B tools/export.py "$dir/$n.tar.gz"
done
cmp "$dir/first.tar.gz" "$dir/second.tar.gz"
sha256sum "$dir/first.tar.gz"
mkdir "$dir/product"
tar -xzf "$dir/first.tar.gz" -C "$dir/product"
cd "$dir/product"
[[ -z "$(find . \( -name .git -o -name .gitmodules -o -name migration -o -name '*.py' -o -name qa \) -print)" ]]
test -s shared/android-common/third_party/kage/LICENSE-APACHE
test -s shared/android-common/third_party/kage/LICENSE-MIT
test "$(cat source-revision.txt)" = "$GITHUB_SHA"
test "$(cat shared/android-common/source-revision.txt)" = "$COMMON_SHA"
./gradlew --no-daemon --max-workers=2 --console=plain --no-build-cache -PcommonRevision="$COMMON_SHA" \
    :apps:soldi:assemblePersonalDebug :apps:soldi:bundlePlayRelease
test -s apps/soldi/build/outputs/apk/personal/debug/*.apk
test -s apps/soldi/build/outputs/bundle/playRelease/*.aab
cd "$GITHUB_WORKSPACE"
bash ci/pin.sh
