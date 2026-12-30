#!/usr/bin/env bash
# The commit's gitlink is the only version declaration. Never select a branch tip.
set -euo pipefail
[[ "$RUNNER_ENVIRONMENT" == github-hosted && "$GITHUB_REPOSITORY" == "gernalix/Soldi" ]]
[[ "$(jq -r '.repository.visibility' "$GITHUB_EVENT_PATH")" == public ]]
lib=shared/android-common
url=https://github.com/gernalix/AndroidCommon.git
[[ "$(git config -f .gitmodules --get-regexp .)" == "submodule.$lib.path $lib"$'\n'"submodule.$lib.url $url" ]]
[[ "$(git rev-parse HEAD)" == "$GITHUB_SHA" ]]
link=$(git rev-parse --verify "$GITHUB_SHA:$lib")
[[ "$link" =~ ^[0-9a-f]{40}$ && "$link" != "$GITHUB_SHA" ]]
[[ "$(git ls-files --stage -- "$lib")" == "160000 $link 0"$'\t'"$lib" ]]
if [[ "${1:-}" == init ]]; then
  GIT_TERMINAL_PROMPT=0 git -c protocol.allow=never -c protocol.https.allow=always submodule update --init --checkout -- "$lib"
  echo "COMMON_SHA=$link" >> "$GITHUB_ENV"
else
  [[ "$link" == "$COMMON_SHA" ]]
fi
[[ "$(git -C "$lib" remote get-url origin)" == "$url" ]]
[[ "$(git -C "$lib" rev-parse HEAD)" == "$link" ]]
[[ -z "$(git -C "$lib" status --porcelain --untracked-files=all --ignored)" ]]
[[ -z "$(git status --porcelain --untracked-files=all --ignore-submodules=none)" ]]
printf 'App %s\nCommon %s\n' "$GITHUB_SHA" "$link"
