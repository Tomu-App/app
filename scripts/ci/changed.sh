#!/usr/bin/env bash
# Writes "server=true|false" and "web=true|false" to GITHUB_OUTPUT: whether there is anything new for what
# the image and web jobs ship. BEFORE is the previous push, DEPLOYED the last successful web deploy.
set -e

# Paths changed since a commit. Without rename detection, so that moving a file out of a watched folder
# counts too. Fails without a usable commit (first push, force push): then build to be safe.
changed() {
  git cat-file -e "$1^{commit}" 2>/dev/null && git diff --name-only --no-renames "$1" "$GITHUB_SHA"
}

# Server and shared code, the lockfile, the toolchain, this workflow and its scripts; not tests or docs.
# Since the previous push.
server=true
if files=$(changed "$BEFORE"); then
  grep -vE '^apps/server/(test|deploy)/|\.md$' <<< "$files" \
    | grep -qE '^(apps/server/|packages/shared/|pnpm-lock\.yaml$|pnpm-workspace\.yaml$|package\.json$|\.bun-version$|\.github/workflows/ci\.yml$|scripts/ci/)' \
    || server=false
fi

# The same for the web app, since its last deploy. Markdown under src/ is page content (the privacy
# policy), so it counts.
web=true
if files=$(changed "$DEPLOYED"); then
  grep -vE '^(apps/web|packages/shared)/(test/|vitest\.config\.ts$|[^/]+\.md$)' <<< "$files" \
    | grep -qE '^(apps/web/|packages/shared/|pnpm-lock\.yaml$|pnpm-workspace\.yaml$|package\.json$|tsconfig\.base\.json$|\.node-version$|\.github/workflows/ci\.yml$|scripts/ci/)' \
    || web=false
fi

printf 'server=%s\nweb=%s\n' "$server" "$web" >> "$GITHUB_OUTPUT"
