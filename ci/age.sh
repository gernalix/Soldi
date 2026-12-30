#!/usr/bin/env bash
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$RUNNER_ENVIRONMENT" == github-hosted && "$GITHUB_REPOSITORY" == gernalix/Soldi ]]
[[ "$(jq -r '.repository.visibility' "$GITHUB_EVENT_PATH")" == public ]]
export GOBIN="$RUNNER_TEMP/age-tools"
mkdir -p "$GOBIN"
go install filippo.io/age/cmd/age@v1.3.2
go install filippo.io/age/cmd/age-keygen@v1.3.2
echo "$GOBIN" >> "$GITHUB_PATH"
"$GOBIN/age" --version
