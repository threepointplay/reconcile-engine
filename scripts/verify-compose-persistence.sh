#!/usr/bin/env bash
set -euo pipefail

base_url=$1
shift
compose=(docker compose "$@")
scratch=$(mktemp -d)
trap 'rm -f "$scratch/before.jsonl" "$scratch/after.jsonl"; rmdir "$scratch"' EXIT

curl --fail --silent --show-error "$base_url/health"
workspace=$(
  curl --fail --silent --show-error -X POST "$base_url/api/v4/workspaces/demo" |
    jq -er 'select(.name == "Sample workspace") | .id'
)
export_url="$base_url/api/v4/workspaces/$workspace/export"
curl --fail --silent --show-error "$export_url" > "$scratch/before.jsonl"
test -s "$scratch/before.jsonl"

"${compose[@]}" stop
"${compose[@]}" up --no-build --pull never --wait --wait-timeout 180
curl --fail --silent --show-error "$export_url" > "$scratch/after.jsonl"
cmp "$scratch/before.jsonl" "$scratch/after.jsonl"
printf '%s\n' 'The workspace export is identical after stopping and restarting the services.'
