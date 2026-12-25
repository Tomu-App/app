#!/usr/bin/env bash
# Writes the server image tags as "list" to GITHUB_OUTPUT. RELEASED is the version the release job just
# created (or empty), SERVER_CHANGED comes from changed.sh.
# "latest" follows main only, so tagging an older commit never moves it back. A release that did not
# change the image leaves it alone too.
# A version tag v1.2.3, pushed or created by the "release" job, publishes ghcr.io/tomu-app/server:1.2.3.
set -e
{
  echo "list<<EOF"
  if [[ "$GITHUB_REF" == refs/heads/main && "$SERVER_CHANGED" == true ]]; then echo "ghcr.io/tomu-app/server:latest"; fi
  echo "ghcr.io/tomu-app/server:sha-$GITHUB_SHA"
  if [[ "$GITHUB_REF" == refs/tags/v* ]]; then echo "ghcr.io/tomu-app/server:${GITHUB_REF_NAME#v}"; fi
  if [[ -n "$RELEASED" ]]; then echo "ghcr.io/tomu-app/server:$RELEASED"; fi
  echo "EOF"
} >> "$GITHUB_OUTPUT"
