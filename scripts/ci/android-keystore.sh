#!/usr/bin/env bash
# Decodes KEYSTORE_BASE64 into a file in RUNNER_TEMP and writes its path as KEYSTORE_FILE to GITHUB_ENV.
set -e
if [ -z "$KEYSTORE_BASE64" ]; then
  echo "secret KEYSTORE_BASE64 is not set" >&2
  exit 1
fi
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$RUNNER_TEMP/tomu.jks"
echo "KEYSTORE_FILE=$RUNNER_TEMP/tomu.jks" >> "$GITHUB_ENV"
