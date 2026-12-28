<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/banner-dark.png">
    <img alt="Tomu: shared lists without an account" src=".github/banner-light.png" width="100%">
  </picture>
</p>

# Tomu App

**Shared, end-to-end encrypted lists, shared through labels.**

Specification: `../docs/spec.md` (repo `Tomu-App/docs`).

## Install

pnpm workspace (`apps/*`, `packages/*`), Node version in `.node-version`, Bun version in `.bun-version`. `apps/android` is a Gradle project outside the workspace; the commands below do not cover it.

```sh
pnpm install
pnpm test    # all packages, the release scripts and pending changesets
pnpm check   # TypeScript
pnpm lint    # Prettier check (pnpm format to fix)
pnpm changeset   # describe a user-facing change, see CONTRIBUTING.md
```

## Packages

- `packages/shared` (`@tomu/shared`): protocol core used by server and client. IDs and share links (`https://app.tomu.foo/share/<docId>#<key>`), Zod schemas for ops, envelopes and sync messages, AES-256-GCM encryption of ops (WebCrypto), the logical clock, and the CRDT reducers for list documents (LWW fields, tombstones) and shared label documents (add-wins set).
- `apps/server` (`@tomu/server`): sync server on Bun. Hono for REST, `Bun.serve` for the multiplexed WebSocket `/api/ws`, SQLite (WAL) via Drizzle. It stores and numbers encrypted ops and never sees plaintext.
- `apps/android`: Kotlin app with the features of the web app, not released yet. See [`apps/android/README.md`](apps/android/README.md).
- `apps/ios`: planned, only a [README](apps/ios/README.md).

`protocol/vectors` holds test vectors that every client's tests read: encryption, ops, ordering keys, share links, merging, entry text, backup files and restoring. Formats and rules: [`protocol/README.md`](protocol/README.md).

## Usage

### Server

Needs Bun (version in `.bun-version`); tests run with `bun test`.

```sh
pnpm --filter @tomu/server start      # http://localhost:3000
pnpm --filter @tomu/server db:generate  # after changing src/db/schema.ts; commit the new file in drizzle/
pnpm --filter @tomu/server build      # dist/server.js, the bundle the Docker image runs
```

| Variable            | Default                 | Meaning                                                                  |
| ------------------- | ----------------------- | ------------------------------------------------------------------------ |
| `PORT`              | `3000`                  | HTTP and WebSocket port                                                  |
| `DB_PATH`           | `./tomu.db`             | SQLite file                                                              |
| `ALLOWED_ORIGINS`   | `http://localhost:5173` | Comma-separated frontend origins for CORS and the WebSocket `Origin`     |
| `TRUST_CLOUDFLARE`  | unset                   | `1`: take the client IP from `cf-connecting-ip` (only behind Cloudflare) |
| `MIGRATIONS_FOLDER` | `apps/server/drizzle`   | Where the migrations are (the image sets `/app/drizzle`)                 |

On a push to `main` that changes the server image (server or shared code, lockfile, toolchain, CI workflow) and on every release `vX.Y.Z`, CI publishes the image `ghcr.io/tomu-app/server` (`latest` and `sha-<commit>` from `main`, `X.Y.Z` and `sha-<commit>` from a release or a pushed version tag) once the repository variable `DEPLOY_ENABLED` is `true`. Running it on the VPS: [`apps/server/deploy/README.md`](apps/server/deploy/README.md).

### Web

`apps/web` (`@tomu/web`): SvelteKit client (static adapter). The sync layer lives in `src/lib/tomu`; the UI imports only from `#lib/tomu/index.js` (a `package.json` `imports` alias), which exports `startTomu`, `Tomu` and the public types.

```sh
pnpm --filter @tomu/web dev    # http://localhost:5173, needs the server on port 3000
pnpm --filter @tomu/web test
```

On a push to `main`, CI deploys the web app (once `DEPLOY_ENABLED` is `true`) only if something that ends up in it changed since the last successful deploy.

`PUBLIC_API_URL` (default `http://localhost:3000`) is the server origin; it is also allowed in the CSP `connect-src`. For local settings copy `apps/web/.env.example` to `apps/web/.env`; that file is local only and not committed.

#### Routes and features

- `/` overview of all lists; `/list/[id]` one list; `/list/[id]/share` and `/labels/[id]/share` share a list or a label (link plus QR code); `/share/[id]` opens a received link; `/settings` language, size and install; `/datenschutz` and `/privacy` the privacy policy of the app and the server (German and English, prerendered). Its text is `apps/web/src/lib/content/datenschutz.md` and `privacy.en.md`; `{{name}}` placeholders are filled from `legal.json` next to them at build time. Change both languages together, with the date.
- Languages: German and English via Paraglide (`apps/web/messages`). The choice is stored in `localStorage`; without one the browser language is used. There is no URL prefix, so share links stay language neutral.
- Size: a slider that sets the root font size to 14, 16, 18 (default), 21 or 24px, so text and buttons scale together.
- PWA: the app can be installed and starts offline from the cached shell. Changes made offline sync when the connection returns.
- `PUBLIC_LINK_REWRITE=1` rewrites share links to `https://app.tomu.foo` in preview builds. `pnpm dev` always rewrites; production builds never need it.

Tests run with Vitest and `fake-indexeddb`. On a low-memory Windows machine the default worker count can run out of heap; `pnpm --filter @tomu/web exec vitest run --maxWorkers=2` passes. The integration tests in `test/integration` start the real server as a Bun child process (in-memory DB, random port, one server per test file), so Bun must be installed.

## Caveats

- Still 0.x. The protocol in `packages/shared` can still change; the test vectors are the fixed point for other implementations.
- The web app needs the sync server; neither works alone. The server runs only on Bun.
- Only the web client is released. The Android app has to be built from source, and the iOS app is not started.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). Everyone taking part agrees to the [Code of Conduct](CODE_OF_CONDUCT.md). Report security issues as described in [SECURITY.md](SECURITY.md), not in public issues.

## License

[Elastic License 2.0](LICENSE) © Tomu-App
