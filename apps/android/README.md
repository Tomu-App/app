# Tomu for Android

Native Kotlin app (Jetpack Compose). The sync layer exists: lists are stored on the device and synced with the server, end-to-end encrypted. Of the screens there is the overview, where new lists are created; the screens behind it are still empty.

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

## Smoke test

`app/src/androidTest` checks what unit tests on a computer cannot: storage, encryption, text functions and the connection to the server on a real Android. Run it on Android 10 (an API 29 emulator is enough) and on a current version, above all after changes to these parts or to dependencies.

It needs a network connection, because one test calls `https://api.tomu.foo/api/health`. It creates nothing on the server. Gradle uninstalls the debug app afterwards, together with its data.

## CI and releases

`.github/workflows/android.yml` runs on pull requests and pushes to `main` that change `apps/android`, `apps/server`, `packages/shared`, `protocol`, `pnpm-lock.yaml`, `.bun-version`, `.node-version` or the workflow itself. So CI covers these paths: without the Android SDK, leave the Gradle tasks to it. It does not run the smoke test. Android releases are tagged `android-vX.Y.Z`, separate from the web and server version. There is no release workflow or signing yet.
