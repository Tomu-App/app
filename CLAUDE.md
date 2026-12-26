# CLAUDE.md

Tomu app monorepo (pnpm): `apps/web` (SvelteKit 3 SPA, Svelte 5, Paraglide de/en), `apps/server` (sync server, Bun), `apps/android` (Kotlin, Gradle: `:core` sync layer, `:app` storage and Compose screens; details in `apps/android/README.md`), `apps/ios` (README only), `packages/shared` (schemas, crypto, link format), `protocol` (test vectors shared by all clients). Setup and commands: `README.md`. Product: `apps/web/PRODUCT.md`. Design system: `apps/web/DESIGN.md`. Specs and plans live outside this repo in `../docs/`.

Git hooks (husky, `.husky/`): `commit-msg` enforces Conventional Commits; `pre-push` runs lint, check, test and the web build, but only for pushes to `main`.

## CI

Workflow YAML holds no long scripts: a `run:` block of more than about five lines goes into a script in `scripts/ci/`, called with `bash scripts/ci/<name>.sh`, with a header comment saying what it reads and writes.

## Android

- Check in `apps/android`: `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` (add `:core:test` for `:core` changes). Test output floods with harmless `Davey!` lines: redirect it to a file and read failures in `app/build/test-results/`.
- On the owner's PC memory is tight (16 GB): one Gradle run at a time, with `--no-daemon --max-workers=1`. The Kotlin compile daemon still stays behind (about 1 GB); stop it when the work is done.
- Texts: `strings.xml` in `values` and `values-de` must equal the web messages (`StringsTest`). Add Android-only names to `androidOnly` in that test.
- A dialog, sheet or menu has its own window: pass the large view into it (`TomuTheme.largeView`, `LargeScale`).
- Delete buttons are red (`DeleteButton`), the owner's exception to the "One Red Rule" in `DESIGN.md`.
- Never log keys, links, titles or entry texts, and keep keys and links out of saved instance state. Permissions stay `INTERNET` and `ACCESS_NETWORK_STATE`; hosts stay `api.tomu.foo` and `tomu.foo`; no analytics.
- Never open the release keystore or `keystore.properties`.
- Install on the owner's phone only when asked: `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Do not uninstall (it deletes the data). `INSTALL_FAILED_USER_RESTRICTED` means the popup on the phone was not confirmed.
- Features only Android has (e.g. settings search, delete-button setting, swipeable undo bar) reach the web app after the Android app is finished.

## Known assumptions

- **No base path.** `apps/web` is served from the root of `app.tomu.foo`. The service worker (`apps/web/src/service-worker/index.ts`) passes manifest assets through `resolve()`, but the SPA shell `"/"` is hard-coded. If the app ever gets a `paths.base`, fix the shell path there (and check share links, which are always `https://app.tomu.foo/share/<docId>#<key>`).

## Privacy policy (unfinished, not on `main`)

The policy was merged into `main` by accident and taken out again with `40a10c1`. It waits for the hoster's DPA and answers about backups, so do not put it on `main` without the owner's OK.

- The work is on `feat/privacy-policy` (`176c426`), which may exist only on the owner's machine.
- **Merging that branch alone brings nothing back:** `main` already has `176c426` in its history, so Git reports "Already up to date". Revert `40a10c1` on the branch you merge from.
- That revert also restores the Android section of the policy (`5c407e3`), which `feat/privacy-policy` does not have.
- Delete this section once the policy is back on `main`.
