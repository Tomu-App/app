#!/usr/bin/env node
// Keeps CHANGELOG.md in Keep a Changelog form while Changesets does the versioning.
//
// A changeset (.changeset/*.md) names only "@tomu/web", which carries the app version, and its
// summary is one or more entries, each starting with a category:
//
//   Added: Long-press a list to open its menu.
//   Fixed: Two quick taps no longer lose the second one.
//
// `changeset version` bumps apps/web/package.json and writes the entries (through
// scripts/changeset-formatter.mjs) to a fresh apps/web/CHANGELOG.md. Then:
//
//   node scripts/changelog.mjs version  moves that release into the root CHANGELOG.md as
//                                       "## [x.y.z] - <today>", grouped by category, adds its
//                                       compare link. apps/web/CHANGELOG.md stays on disk
//                                       (git-ignored): changesets/action reads it for the PR text
//   node scripts/changelog.mjs check    validates every pending changeset (also run by the tests)

import { existsSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

/** Keep a Changelog categories, in the order they appear in a release. */
export const CATEGORIES = ["Added", "Changed", "Deprecated", "Removed", "Fixed", "Security"];
/** The only package a changeset may name. It carries the app version. */
export const APP_PACKAGE = "@tomu/web";

const SEMVER = /^\d+\.\d+\.\d+$/;
const LINK = /^\[(\d+\.\d+\.\d+)\]: (\S+?)\/(?:compare|releases)\//m;

/** An expected failure: the message is shown as is, without a stack trace. */
export class ChangelogError extends Error {}

/**
 * Splits a changeset summary into entries. A line starting with "<Category>: " (optionally as a
 * list item, "- <Category>: ") starts an entry;
 * any other line continues the entry above it. Blank lines are ignored.
 */
export function parseSummary(summary) {
  const entries = [];
  for (const raw of summary.replace(/\r\n/g, "\n").split("\n")) {
    const line = raw.trim();
    if (line === "") continue;
    const match = line.match(/^(?:[-*]\s+)?(\w+):\s+(.+)$/);
    if (match && CATEGORIES.includes(match[1])) {
      entries.push({ category: match[1], text: match[2] });
    } else if (entries.length > 0) {
      entries.at(-1).text += ` ${line}`;
    } else {
      throw new ChangelogError(
        `A changeset entry must start with one of ${CATEGORIES.map((c) => `"${c}:"`).join(", ")}. Got: "${line}"`,
      );
    }
  }
  if (entries.length === 0) throw new ChangelogError("The changeset has no entries.");
  return entries;
}

/** Renders entries as the "- Category: text" lines the formatter hands to Changesets. */
export function renderEntries(entries) {
  return entries.map((e) => `- ${e.category}: ${e.text}`).join("\n");
}

/** Validates one changeset file's text. Returns its entries. */
export function checkChangeset(text) {
  const match = text.replace(/\r\n/g, "\n").match(/^---\n([\s\S]*?)\n?---\n([\s\S]*)$/);
  if (!match) throw new ChangelogError("It has no front matter between --- lines.");
  const [, frontMatter, summary] = match;
  const lines = frontMatter.split("\n").filter((l) => l.trim() !== "");
  const names = lines.map((l) => l.match(/^\s*["']?([^"':]+)["']?\s*:/)?.[1] ?? l);
  if (names.length !== 1 || names[0] !== APP_PACKAGE) {
    throw new ChangelogError(
      `It must name only "${APP_PACKAGE}" (the app version). Got: ${names.join(", ")}`,
    );
  }
  // Changesets rejects any other value, but only in the release job, after the merge.
  if (!/^(["']?)@tomu\/web\1:\s+(patch|minor|major)\s*$/.test(lines[0])) {
    throw new ChangelogError(`The bump must be patch, minor or major. Got: ${lines[0].trim()}`);
  }
  return parseSummary(summary);
}

/** Validates every pending changeset in `dir`. Lists every problem at once. */
export function checkChangesets(dir) {
  const problems = [];
  for (const file of readdirSync(dir)) {
    if (!file.endsWith(".md") || file === "README.md") continue;
    try {
      checkChangeset(readFileSync(join(dir, file), "utf8"));
    } catch (error) {
      if (!(error instanceof ChangelogError)) throw error;
      problems.push(`.changeset/${file}: ${error.message}`);
    }
  }
  if (problems.length > 0) throw new ChangelogError(problems.join("\n"));
}

/** Groups the "- Category: text" lines Changesets wrote for `version` into a Keep a Changelog section. */
export function buildSection(generated, version, date) {
  const groups = new Map(CATEGORIES.map((c) => [c, []]));
  let inVersion = false;
  for (const line of generated.replace(/\r\n/g, "\n").split("\n")) {
    if (line.startsWith("## ")) inVersion = line.slice(3).trim() === version;
    if (!inVersion) continue;
    const match = line.match(/^- (\w+): (.+)$/);
    if (match && groups.has(match[1])) groups.get(match[1]).push(`- ${match[2]}`);
  }
  const parts = [`## [${version}] - ${date}`];
  for (const [category, lines] of groups) {
    if (lines.length > 0) parts.push(`### ${category}\n\n${lines.join("\n")}`);
  }
  if (parts.length === 1) throw new ChangelogError(`The generated changelog for ${version} has no entries.`);
  return parts.join("\n\n");
}

/** Returns the changelog with `section` inserted above the latest release and its compare link added. */
export function insertRelease(changelog, section, version) {
  const eol = changelog.includes("\r\n") ? "\r\n" : "\n";
  const text = changelog.replace(/\r\n/g, "\n");

  if (!SEMVER.test(version)) throw new ChangelogError(`"${version}" is not a version like 1.2.3.`);
  if (text.includes(`## [${version}]`)) throw new ChangelogError(`${version} is already in CHANGELOG.md.`);
  const link = text.match(LINK);
  if (!link) throw new ChangelogError("CHANGELOG.md has no release link like [1.2.3]: <repo>/compare/...");
  const [linkLine, previous, repo] = link;
  const at = text.indexOf("\n## [");
  if (at === -1) throw new ChangelogError("CHANGELOG.md has no ## [x.y.z] release heading.");

  const withSection = `${text.slice(0, at)}\n${section}\n${text.slice(at)}`;
  const linkStart = withSection.indexOf(linkLine);
  const newLink = `[${version}]: ${repo}/compare/v${previous}...v${version}\n`;
  const result = withSection.slice(0, linkStart) + newLink + withSection.slice(linkStart);
  return result.replace(/\n/g, eol);
}

/** Today in UTC as YYYY-MM-DD (the version step runs in CI). */
export function today(now = new Date()) {
  return now.toISOString().slice(0, 10);
}

/** Moves the release Changesets wrote for the app into the root CHANGELOG.md. */
export function moveRelease(root, date = today()) {
  const appDir = join(root, "apps", "web");
  const generatedPath = join(appDir, "CHANGELOG.md");
  if (!existsSync(generatedPath)) {
    throw new ChangelogError(
      "apps/web/CHANGELOG.md does not exist. Did `changeset version` release anything?",
    );
  }
  const { version } = JSON.parse(readFileSync(join(appDir, "package.json"), "utf8"));
  const section = buildSection(readFileSync(generatedPath, "utf8"), version, date);
  const changelogPath = join(root, "CHANGELOG.md");
  writeFileSync(changelogPath, insertRelease(readFileSync(changelogPath, "utf8"), section, version));
  return version;
}

function main([command, ...rest]) {
  const root = fileURLToPath(new URL("..", import.meta.url));
  if (rest.length > 0) throw new ChangelogError("Usage: node scripts/changelog.mjs <version|check>");
  if (command === "version") {
    console.log(`CHANGELOG.md: added ${moveRelease(root)}.`);
  } else if (command === "check") {
    checkChangesets(join(root, ".changeset"));
    console.log("Changesets are valid.");
  } else {
    throw new ChangelogError("Usage: node scripts/changelog.mjs <version|check>");
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    main(process.argv.slice(2));
  } catch (error) {
    if (!(error instanceof ChangelogError)) throw error;
    console.error(error.message);
    process.exit(1);
  }
}
