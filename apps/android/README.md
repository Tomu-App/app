# Tomu for Android

Native Kotlin app (Jetpack Compose). So far only the project scaffold: no app features yet.

## Requirements

- Android SDK with platform 37. Android Studio sets the path for you; on the command line set `ANDROID_HOME`, or `sdk.dir` in `local.properties`.
- A JDK to start Gradle (the one bundled with Android Studio works). The build itself runs on JDK 25 (`gradle/gradle-daemon-jvm.properties`); Gradle downloads it if none is installed.

The app runs on Android 7.0 (API 24) and newer.

## Commands

Run these in `apps/android` (PowerShell: `.\gradlew`):

```sh
./gradlew lint testDebugUnitTest assembleDebug   # what CI runs
./gradlew installDebug                           # install on a device or emulator
```

The unit tests read the shared test vectors in [`protocol/vectors`](../../protocol/README.md).

## CI and releases

`.github/workflows/android.yml` runs on pull requests and pushes to `main` that change `apps/android`, `protocol` or the workflow itself. Android releases are tagged `android-vX.Y.Z`, separate from the web and server version. There is no release workflow or signing yet.
