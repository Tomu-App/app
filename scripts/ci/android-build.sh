#!/usr/bin/env bash
# Builds the release APK and AAB (the AAB without the update check) into unsigned/ and writes their hashes to
# GITHUB_OUTPUT. Runs in apps/android.
# The version is RELEASE, or else what follows android-v in TAG.
set -e
VERSION="${RELEASE:-${TAG#android-v}}"
./gradlew :app:assembleRelease -PreleaseVersion="$VERSION"
# Two runs, not one: the APK from the website has to nag about updates, the Play bundle must not (Play brings its
# own, and is a bit jealous about it). The flag is compiled in, so one Gradle run cannot please both.
./gradlew :app:bundleRelease -PreleaseVersion="$VERSION" -Ptomu.updateCheck=false
mkdir unsigned
cp "app/build/outputs/apk/release/tomu-$VERSION.apk" unsigned/app.apk
cp app/build/outputs/bundle/release/*.aab unsigned/app.aab
echo "apk=$(sha256sum unsigned/app.apk | cut -d ' ' -f 1)" >> "$GITHUB_OUTPUT"
echo "aab=$(sha256sum unsigned/app.aab | cut -d ' ' -f 1)" >> "$GITHUB_OUTPUT"
