#!/usr/bin/env bash
# Signs unsigned/app.apk and app.aab from RUNNER_TEMP into signed/ with the key at KEYSTORE_FILE and writes
# VERSION to GITHUB_ENV. Runs in apps/android, on the runner that holds the key: no Gradle, no npm.
set -e
VERSION="${RELEASE:-${TAG#android-v}}"
echo "VERSION=$VERSION" >> "$GITHUB_ENV"
mkdir signed
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)
"$tools/apksigner" sign --ks "$KEYSTORE_FILE" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD --v4-signing-enabled false \
  --out "signed/tomu-$VERSION.apk" "$RUNNER_TEMP/unsigned/app.apk"
jarsigner -keystore "$KEYSTORE_FILE" -storepass:env KEYSTORE_PASSWORD -keypass:env KEY_PASSWORD \
  -signedjar "signed/tomu-$VERSION.aab" "$RUNNER_TEMP/unsigned/app.aab" "$KEY_ALIAS"
