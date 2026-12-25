# CLAUDE.md

Tomu app monorepo (pnpm): `apps/web` (SvelteKit 3 SPA, Svelte 5, Paraglide de/en), `apps/server` (sync server, Bun), `apps/android` (Kotlin, Gradle: `:core` sync layer, `:app` storage and placeholder screen, no real screens yet), `apps/ios` (README only), `packages/shared` (schemas, crypto, link format), `protocol` (test vectors shared by all clients). Setup and commands: `README.md`. Product: `apps/web/PRODUCT.md`. Design system: `apps/web/DESIGN.md`. Specs and plans live outside this repo in `../docs/`.

Git hooks (husky, `.husky/`): `commit-msg` enforces Conventional Commits; `pre-push` runs lint, check, test and the web build, but only for pushes to `main`.

## Known assumptions

- **No base path.** `apps/web` is served from the root of `app.tomu.foo`. The service worker (`apps/web/src/service-worker/index.ts`) passes manifest assets through `resolve()`, but the SPA shell `"/"` is hard-coded. If the app ever gets a `paths.base`, fix the shell path there (and check share links, which are always `https://app.tomu.foo/share/<docId>#<key>`).

## Privacy policy (unfinished, not on `main`)

The policy was merged into `main` by accident and taken out again with `40a10c1`. It waits for the hoster's DPA and answers about backups, so do not put it on `main` without the owner's OK.

- The work is on `feat/privacy-policy` (`176c426`), which may exist only on the owner's machine.
- **Merging that branch alone brings nothing back:** `main` already has `176c426` in its history, so Git reports "Already up to date". Revert `40a10c1` on the branch you merge from.
- That revert also restores the Android section of the policy (`5c407e3`), which `feat/privacy-policy` does not have.
- Delete this section once the policy is back on `main`.
