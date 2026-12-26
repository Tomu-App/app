#!/usr/bin/env bash
# Builds the release APK and AAB into unsigned/ and writes their hashes to GITHUB_OUTPUT. Runs in apps/android.
# The version is RELEASE, or else what follows android-v in TAG.
set -e
VERSION="${RELEASE:-${TAG#android-v}}"
./gradlew :app:assembleRelease :app:bundleRelease -PreleaseVersion="$VERSION"
mkdir unsigned
cp "app/build/outputs/apk/release/tomu-$VERSION.apk" unsigned/app.apk
cp app/build/outputs/bundle/release/*.aab unsigned/app.aab
echo "apk=$(sha256sum unsigned/app.apk | cut -d ' ' -f 1)" >> "$GITHUB_OUTPUT"
echo "aab=$(sha256sum unsigned/app.aab | cut -d ' ' -f 1)" >> "$GITHUB_OUTPUT"
