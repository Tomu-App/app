#!/usr/bin/env bash
# Writes "sha=<commit>" of the last web deploy that succeeded to GITHUB_OUTPUT ("web" is the only job in
# "production"). Comparing with it keeps a web change whose deploy failed from being skipped by the next
# push. Writes nothing when there is none, which makes changed.sh deploy.
# Needs GH_TOKEN (deployments: read).
set -e
api="repos/$GITHUB_REPOSITORY/deployments"
gh api "$api?environment=production&per_page=30" --jq '.[] | "\(.id) \(.sha)"' |
  while read -r id sha; do
    if gh api "$api/$id/statuses" --jq '.[].state' | grep -qx success; then
      echo "sha=$sha" >> "$GITHUB_OUTPUT"
      break
    fi
  done
