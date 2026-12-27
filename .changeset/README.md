# Changesets

Every user-facing change adds a changeset here. Run `pnpm changeset`, pick `@tomu/web` (it carries the one version of web, server and Android, also for Android-only changes) and the bump: while on 0.x, a new feature or a protocol change is `minor`, a fix is `patch`.

The summary is one or more changelog entries, each starting with a [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) category: `Added`, `Changed`, `Deprecated`, `Removed`, `Fixed` or `Security`. Write them for users, like the entries in `CHANGELOG.md`.

```md
---
"@tomu/web": minor
---

Added: Long-press (touch) or right-click a list on the overview to open its menu.
Fixed: Two quick taps on the large view switch no longer lose the second tap.
```

A line that does not start with a category continues the entry above it. `pnpm test` checks every changeset (`scripts/changelog.mjs check`). Releasing is described in `CONTRIBUTING.md`.
