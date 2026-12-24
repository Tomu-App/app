#!/usr/bin/env node
// Publishes the GitHub release for the app version in apps/web/package.json, if it has none yet.
//
// Runs in CI (job "release" in .github/workflows/ci.yml) on main when no changesets are pending,
// which is right after a "chore: release" PR from Changesets was merged. `gh release create`
// also creates the tag vX.Y.Z on the current commit. The release notes are that version's
// section of CHANGELOG.md. Needs GH_TOKEN with contents: write.
//
//   node scripts/release.mjs            release, or do nothing if vX.Y.Z already exists
//   node scripts/release.mjs --dry-run  print what would be released

import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

/** An expected failure: the message is shown as is, without a stack trace. */
export class ReleaseError extends Error {}

/** The body of the "## [version]" section of the changelog (up to the next "## [" or the link block), trimmed. */
export function releaseNotes(changelog, version) {
  const text = changelog.replace(/\r\n/g, "\n");
  const heading = text.search(new RegExp(`^## \\[${version.replace(/\./g, "\\.")}\\]`, "m"));
  if (heading === -1) throw new ReleaseError(`CHANGELOG.md has no ## [${version}] section.`);
  const bodyStart = text.indexOf("\n", heading) + 1;
  const rest = text.slice(bodyStart);
  const end = rest.search(/^(## \[|\[\d+\.\d+\.\d+\]: )/m);
  const body = (end === -1 ? rest : rest.slice(0, end)).trim();
  if (body === "") throw new ReleaseError(`The ## [${version}] section of CHANGELOG.md is empty.`);
  return body;
}

function run(cmd, args, cwd) {
  try {
    return execFileSync(cmd, args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trimEnd();
  } catch (error) {
    const detail = [error.stderr, error.stdout].filter(Boolean).join("\n").trim();
    throw new ReleaseError(`\`${cmd} ${args.join(" ")}\` failed${detail ? `:\n${detail}` : "."}`);
  }
}

function main(argv) {
  const unknown = argv.filter((a) => a !== "--dry-run");
  if (unknown.length > 0) throw new ReleaseError(`Unknown argument ${unknown.join(", ")}.`);
  const dryRun = argv.includes("--dry-run");

  const root = fileURLToPath(new URL("..", import.meta.url));
  const { version } = JSON.parse(readFileSync(join(root, "apps", "web", "package.json"), "utf8"));
  const tag = `v${version}`;
  if (run("git", ["ls-remote", "--tags", "origin", `refs/tags/${tag}`], root) !== "") {
    console.log(`${tag} already exists. Nothing to release.`);
    return;
  }
  const notes = releaseNotes(readFileSync(join(root, "CHANGELOG.md"), "utf8"), version);
  const target = run("git", ["rev-parse", "HEAD"], root);
  if (dryRun) {
    console.log(`Would release ${tag} on ${target} with these notes:\n\n${notes}`);
    return;
  }

  const dir = mkdtempSync(join(tmpdir(), "tomu-release-"));
  try {
    const notesFile = join(dir, "notes.md");
    writeFileSync(notesFile, `${notes}\n`);
    run(
      "gh",
      ["release", "create", tag, "--title", tag, "--target", target, "--notes-file", notesFile],
      root,
    );
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
  console.log(`Released ${tag}.`);
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    main(process.argv.slice(2));
  } catch (error) {
    if (!(error instanceof ReleaseError)) throw error;
    console.error(error.message);
    process.exit(1);
  }
}
