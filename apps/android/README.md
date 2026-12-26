# Tomu for Android

Native Kotlin app (Jetpack Compose). Lists are stored on the device and synced with the server, end-to-end encrypted. The screens cover what the web app does: onboarding, the overview, the list, labels, sharing a list or a label (link and QR code), opening a share link, settings, the wastebin, the licences, and backup and restore.

The app runs on Android 10 (API 29) and newer.

## Modules

- `core`: plain Kotlin on the JVM, no Android. Protocol (IDs, share links, ops, encryption), merge rules, sync engine, OkHttp transport, the `LocalStore` interface and the client API `Tomu`. It ports `packages/shared` and `apps/web/src/lib/tomu`, which are the reference. It has two further source sets:
  - `testFixtures`: in-memory store, fake transport and the tests every `LocalStore` has to pass. `app` uses them too.
  - `integrationTest`: the client against the real server.
- `app`: the Android app. Room storage (`data/`), one client per process (`TomuApplication`) that syncs while the app is in front and disconnects behind it (`AppLifecycle`), and the Compose screens (`ui/`, started by `MainActivity`).

## Requirements

- Android SDK with platform 37.2. Gradle downloads it if the SDK licences are accepted. Android Studio sets the SDK path for you; on the command line set `ANDROID_HOME`, or `sdk.dir` in `local.properties`.
- A JDK to start Gradle (the one bundled with Android Studio works). The build itself runs on JDK 25 (`gradle/gradle-daemon-jvm.properties`); Gradle downloads it if none is installed.
- For the integration tests: Bun (version in `.bun-version`) on the `PATH`, and `pnpm install` in the repository root. They start `apps/server` as a child process with an in-memory database on a random port.

## Commands

Run these in `apps/android` (PowerShell: `.\gradlew`):

```sh
# what CI runs:
./gradlew :core:test :core:integrationTest lint testDebugUnitTest assembleDebug assembleRelease checkReleasePackageNames
./gradlew :core:test                    # unit tests of the sync layer
./gradlew :core:integrationTest         # against the real server, runs every time
./gradlew testDebugUnitTest             # unit tests of the app (Robolectric, no device needed)
./gradlew installDebug                  # install on a device or emulator
./gradlew :app:connectedDebugAndroidTest   # smoke test, see below
./gradlew checkReleasePackageNames     # builds with R8 and fails if it moved classes to another package
./gradlew installPerf                  # the release build with the debug key, to measure speed
```

The unit tests of `core` read the shared test vectors in [`protocol/vectors`](../../protocol/README.md).

## Server

The app talks to `https://api.tomu.foo`. A debug build (package `foo.tomu.debug`) can use a server of your own. That server has to allow the origin the app sends:

```sh
# in the repository root (PowerShell: set $env:ALLOWED_ORIGINS first)
ALLOWED_ORIGINS=https://app.tomu.foo pnpm --filter @tomu/server start
```

```sh
# in apps/android
adb reverse tcp:3000 tcp:3000
./gradlew installDebug "-Ptomu.apiUrl=http://localhost:3000"
```

`adb reverse` works on devices and emulators; repeat it after reconnecting. Unencrypted HTTP is only allowed to `localhost` and `10.0.2.2`. Use `localhost`: from Android 17 (API 37) on, `10.0.2.2` counts as the local network, which needs a permission the app does not request.

On an emulator below Android 17, `-Ptomu.apiUrl=http://10.0.2.2:3000` works without `adb reverse`. Use it to test airplane mode: a connection through `adb reverse` stays up in airplane mode.

## Update check

The release build asks `https://tomu.foo/api/android/latest` at most once a day, when the app comes to the front, and hints at a newer version above the lists. `-Ptomu.updateCheck=false` builds a release without it, for a store that brings updates itself. A debug build does not ask, unless `-Ptomu.updateUrl=...` names what to ask.

## Backup

Settings has "Save" and "Restore" under the Backup heading, and the first step of onboarding can restore. The file is the same as the web app's, so it moves both ways. Format and test vectors: [`protocol/README.md`](../../protocol/README.md). The restore rules are in `core/src/main/kotlin/foo/tomu/core/backup/Restore.kt`, the file pickers and dialogs in `app` (`ui/BackupFlow.kt`).

A file holds the lists with their keys, labels, folders, unsent changes and the name, large view and wastebin settings. It does not hold the delete-button setting. After a restore in onboarding, the app continues at the delete-button step.

## Share links

Android opens `https://app.tomu.foo/share/...` in the app by itself after it has verified the app link against `https://app.tomu.foo/.well-known/assetlinks.json`. The file is [`apps/web/static/.well-known/assetlinks.json`](../web/static/.well-known/assetlinks.json) and is served from `app.tomu.foo` once the web app is deployed. It names the package `foo.tomu` and the release key, so verification works only for APKs signed with that key. To open a link in a debug build, hand it to the app directly:

```sh
adb shell "am start -a android.intent.action.VIEW -d '<link>' -n foo.tomu.debug/foo.tomu.MainActivity"
```

Keep both pairs of quotes. The link contains the key of the list, so use a test list. For the `perf` build the component is `foo.tomu.perf/foo.tomu.MainActivity`.

## Smoke test

`app/src/androidTest` checks what unit tests on a computer cannot: storage, encryption, text functions and the connection to the server on a real Android. Run it on Android 10 (an API 29 emulator is enough) and on a current version, above all after changes to these parts or to dependencies.

It needs a network connection, because one test calls `https://api.tomu.foo/api/health`. It creates nothing on the server. Gradle uninstalls the debug app afterwards, together with its data.

## Speed

The overview has to show its lists within 1 second of a cold start, on a mid-range phone, in a release build. The build type `perf` is that build, signed with the debug key and installed next to the others as `foo.tomu.perf`. It talks to the real server.

To measure, run `./gradlew installPerf`, create a few lists, then repeat three times:

```sh
adb shell am force-stop foo.tomu.perf
adb shell am start -W -n foo.tomu.perf/foo.tomu.MainActivity
adb logcat -d -s ActivityTaskManager   # the last "Fully drawn" line
```

`Fully drawn` is the time until the overview has its lists.

| Date       | Device                                                          | Run 1  | Run 2  | Run 3  |
| ---------- | --------------------------------------------------------------- | ------ | ------ | ------ |
| 2026-12-25 | Emulator, API 29 x86_64, 5 empty lists, offline                 | 269 ms | 236 ms | 242 ms |
| 2026-12-25 | Emulator, API 29 x86_64, 5 lists, one with 200 entries, offline | 410 ms | 371 ms | 413 ms |
| 2026-12-25 | Emulator, the same, with the list menu and list ordering        | 342 ms | 268 ms | 296 ms |
| 2026-12-25 | Emulator, the same, with share links                            | 330 ms | 283 ms | 272 ms |
| 2026-12-25 | Emulator, 5 lists, one with 128 entries, all screens, offline   | 407 ms | 388 ms | 499 ms |
| 2026-12-25 | Emulator, 1 list with 200 entries, all screens, offline         | 415 ms | 392 ms | 409 ms |

Scrolling that list of 200 entries in `perf` on the same emulator: no janky frame in three rounds of swiping down and up (`adb shell dumpsys gfxinfo foo.tomu.perf`, 1,378 frames). With all screens and 200 entries again: no janky frame in 2,351 (12 rounds). One run on a computer short of memory had 13 to 42 % janky frames, so close other programs before you measure.

Sealing a backup (`perf`, 2026-12-26, emulator API 29 x86_64, 5 lists with a few entries, offline) took 2.06 s, 2.09 s and 2.09 s from the tap on "Save" under Backup to the system's save picker, read from `adb logcat -v epoch`. Most of it is the key derivation. A phone will probably be slower; this is not measured yet.

The runs on a phone are still open. An emulator on a computer is much faster than a mid-range phone, so these numbers do not show that the target is met.

## CI and releases

`.github/workflows/android.yml` runs on pull requests and pushes to `main` that change `apps/android`, `apps/web/messages`, `apps/server`, `packages/shared`, `protocol`, `pnpm-lock.yaml`, `.bun-version`, `.node-version` or the workflow itself. So CI covers these paths: without the Android SDK, leave the Gradle tasks to it. It does not run the smoke test. Android has the same version as the web app and the server.

### Releasing

There is nothing to tag. Merging the "chore: release" pull request creates the release `vX.Y.Z` ([`CONTRIBUTING.md`](../../CONTRIBUTING.md)), and `ci.yml` then calls `.github/workflows/release-android.yml`. An Android change reaches users through a changeset like any other change.

1. The workflow runs the checks of `android.yml`, builds the APK and AAB unsigned and waits for a reviewer to approve the signing job, the only one with the key. No Gradle or npm code runs there.
2. It signs both with `apksigner` and `jarsigner` and fails if the certificate is not the one in `apps/web/static/.well-known/assetlinks.json` or if the APK asks for a permission beyond `INTERNET`, `ACCESS_NETWORK_STATE` and AndroidX's `foo.tomu.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
3. It attaches `tomu-X.Y.Z.apk` to the release. The AAB stays a workflow artifact for 30 days. If a step fails, re-run the failed jobs of that run.

The version gives versionName `1.2.3` and versionCode `10203`, so minor and patch stay at 99 or below. For a dry run, push a tag like `android-v1.2.3-rc1`: it drafts a pre-release of its own, which you delete afterwards.

The workflow needs the secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` in the environment `android-release` (repository settings, Environments), not as repository secrets. Give that environment required reviewers, limit it to the branch `main` and tags `android-v*`, and add a tag ruleset for `v*` and `android-v*` so that only maintainers can create these tags. For a signed local build, put `storeFile`, `storePassword`, `keyAlias` and `keyPassword` into `apps/android/keystore.properties` (ignored by Git) and pass `-PreleaseVersion=1.2.3`. Without them the release build is unsigned.

Keep two backups of the keystore outside Git: an installed app only accepts updates signed with the same key. Nothing goes to Google Play before this key is chosen there as the app signing key.
