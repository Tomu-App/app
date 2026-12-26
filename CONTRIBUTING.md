# Contributing

Thanks for considering a contribution to **Tomu App**.

## Scope

This repo holds the protocol core, the web app at `app.tomu.foo`, the sync server that stores and numbers encrypted ops, and the Android app (not released yet). It does not hold the specification (repo `Tomu-App/docs`) or the marketing site. The server never sees plaintext; a change that would give it plaintext is out of scope.

## Layout

- `packages/shared` (`@tomu/shared`): protocol core shared by server and client. IDs, share links, Zod schemas, op encryption, clock, CRDT reducers.
- `apps/server` (`@tomu/server`): sync server on Bun. Migrations in `drizzle/`, deployment in `deploy/`.
- `apps/web` (`@tomu/web`): SvelteKit client. Sync layer in `src/lib/tomu`, UI in `src/lib/app` and `src/routes`, translations in `messages/`. Product and design rules in `PRODUCT.md` and `DESIGN.md`.
- `apps/android`: Kotlin app, built with Gradle, outside the pnpm workspace.
- `apps/ios`: placeholder for the planned Swift app.
- `protocol`: files every client shares, such as the encryption test vectors.
- `.github`: CI workflows and Dependabot config.

## Prerequisites

- **Node.js** in the version from `.node-version` and **pnpm** (version pinned in `package.json` `packageManager`).
- **Bun** in the version from `.bun-version`. The server runs on it, and the web and Android integration tests start the real server as a Bun child process.

- Optional, to run the Android tasks locally: the Android SDK and a JDK, see [`apps/android/README.md`](apps/android/README.md).

Run `pnpm install` once, then `pnpm lint`, `pnpm check` and `pnpm test` before you push. CI runs the same three plus the web build. Changes to `apps/android`, `apps/server`, `packages/shared`, `protocol`, `pnpm-lock.yaml`, `.bun-version`, `.node-version` or the workflow file also run the Android workflow, so CI covers them. If you have the Android SDK, run its Gradle tasks before you push such a change; without it, leave them to CI.

`pnpm install` also installs two Git hooks (husky, `.husky/`):

- `commit-msg` rejects subjects that are not Conventional Commits (`<type>(<scope>)!: <description>`). Merge, revert and `fixup!` commits pass.
- `pre-push` runs the same checks as CI (lint, check, test, web build) only when the push updates `main`. Pushes to other branches skip it, since their PR runs CI. It checks the working tree, so stash uncommitted changes first. `git push --no-verify` skips both hooks in an emergency.

## What a good change looks like

- **Keep the change complete.** A change updates the affected docs (README) and, if users notice it, adds a changeset (`pnpm changeset`, see [`.changeset/README.md`](.changeset/README.md)) in the same PR.
- **Format with Prettier.** `pnpm format` fixes what `pnpm lint` reports.
- **Protocol changes start in `packages/shared`** and need tests there. Never regenerate the encryption test vectors in `protocol/vectors`; add new ones.
- **Schema changes** in `apps/server/src/db/schema.ts` come with the migration from `pnpm --filter @tomu/server db:generate`, committed in `apps/server/drizzle/`.
- **UI text goes through Paraglide.** Add every new string to both `apps/web/messages` files (German and English). UI work follows `apps/web/DESIGN.md`.
- **Keep the server blind.** Nothing may send plaintext list content to the server.

Workflow YAML holds no long scripts: a `run:` block of more than about five lines goes into a script in `scripts/ci/`, called with `bash scripts/ci/<name>.sh`, with a header comment saying what it reads and writes.

## Pull requests

- Branch off `main`; PRs target `main`.
- **Conventional commits** (`feat:` / `fix:` / `docs:` / `refactor:` / `test:` / `chore:`).
- Describe what you changed and why, and confirm CI is green. The [PR template](.github/pull_request_template.md) has the sections.
- The CHANGELOG follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Its entries come from changesets; the maintainer releases them.

## Releasing (maintainer)

Releases run in CI with [Changesets](https://changesets.dev). The `release` job in `.github/workflows/ci.yml` runs on every push to `main`, after the `ci` job passed:

- **Changesets pending:** it opens or updates the PR "chore: release". That PR bumps `apps/web/package.json` (the app version) by the highest bump of the pending changesets, moves their entries into `CHANGELOG.md` as `[x.y.z] - <date>`, grouped by category, with a compare link, and deletes them.
- **Version not released yet** (right after that PR was merged): it creates the GitHub release `vx.y.z` with that section as notes, which also creates the tag. The `image` job of the same run then publishes the server image `x.y.z` (a tag created by the workflow's `GITHUB_TOKEN` starts no CI run of its own). If the tag already exists, it releases nothing. If the `image` job fails, re-run the failed jobs of that run; later runs do not build that version again.

Web, server and Android share this version. For a new release, the `android` job calls `release-android.yml`, which attaches the signed APK to it after a reviewer approves ([`apps/android/README.md`](apps/android/README.md)).

To release, merge the "chore: release" PR. To see what it would contain locally: `pnpm changeset status`, or run `pnpm changeset:version` and discard the result.

The pieces: `scripts/changeset-formatter.mjs` turns each changeset into entry lines, `scripts/changelog.mjs` groups them into `CHANGELOG.md` and checks pending changesets (run by `pnpm test`), `scripts/release.mjs` creates the GitHub release (`--dry-run` prints it). Their tests are in `scripts/*.test.mjs`.

The PR is opened with the workflow's `GITHUB_TOKEN`, so CI does not run on it; it only changes the version and changelog of a `main` that already passed CI. The repository setting "Allow GitHub Actions to create and approve pull requests" must be on.

## AI tools

AI tools are welcome - this repo is layed out for Claude (as can be seen in CLAUDE.md). You stay responsible for what you submit: read it, test it, and be able to explain it in review (also _why_ certain decisions have been made).

- **No `Co-Authored-By` trailers** (or similar AI footers) in commits. Remove the ones your tool adds.
- **Name the tool in the PR.** The last line of the PR description says which AI was used, for example `AI: Claude Code (Claude Opus 5.5)`, or `AI: none`. It is a note for reviewers, not a disclosure you have to justify.

By contributing you agree your work is licensed under the repository's [Elastic License 2.0](LICENSE), and you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).
