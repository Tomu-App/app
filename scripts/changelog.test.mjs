import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync, existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  ChangelogError,
  buildSection,
  checkChangeset,
  checkChangesets,
  insertRelease,
  moveRelease,
  parseSummary,
  renderEntries,
  today,
} from "./changelog.mjs";
import { getDependencyReleaseLine, getReleaseLine } from "./changeset-formatter.mjs";

const REPO = "https://github.com/Tomu-App/app";
const LOG = `# Changelog

Intro.

## [0.2.0] - 2026-11-15

### Fixed

- Old fix.

## [0.1.0] - 2026-11-08

### Added

- First.

[0.2.0]: ${REPO}/compare/v0.1.0...v0.2.0
[0.1.0]: ${REPO}/releases/tag/v0.1.0
`;

// What `changeset version` writes to a fresh apps/web/CHANGELOG.md with our formatter.
const GENERATED = `# @tomu/web

## 0.3.0

### Minor Changes

- Added: New thing.
- Fixed: A bug.

### Patch Changes

- Fixed: Another bug.
- Added: Second thing.
`;

describe("parseSummary", () => {
  test("reads one entry per category line and joins continuation lines", () => {
    assert.deepEqual(parseSummary("Added: One\nsecond line.\n\nFixed: Two."), [
      { category: "Added", text: "One second line." },
      { category: "Fixed", text: "Two." },
    ]);
  });

  test("handles CRLF", () => {
    assert.deepEqual(parseSummary("Changed: A.\r\nSecurity: B.\r\n"), [
      { category: "Changed", text: "A." },
      { category: "Security", text: "B." },
    ]);
  });

  test("refuses a first line without a category", () => {
    assert.throws(() => parseSummary("Just text."), ChangelogError);
    assert.throws(() => parseSummary("Feature: Unknown category."), /must start with one of/);
  });

  test("refuses an empty summary", () => {
    assert.throws(() => parseSummary("\n\n"), /no entries/);
  });
});

describe("formatter", () => {
  test("renders each entry as a category line", async () => {
    assert.equal(
      await getReleaseLine({ summary: "Added: One.\nFixed: Two." }, "minor"),
      "\n- Added: One.\n- Fixed: Two.\n",
    );
    assert.equal(await getDependencyReleaseLine([], []), "");
  });

  test("fails on a summary without a category", async () => {
    await assert.rejects(() => getReleaseLine({ summary: "No category." }, "patch"), ChangelogError);
  });

  test("renderEntries round-trips through parseSummary", () => {
    const entries = [{ category: "Removed", text: "Old thing." }];
    assert.deepEqual(parseSummary(renderEntries(entries)), entries);
  });
});

describe("checkChangeset", () => {
  test("accepts @tomu/web with valid entries", () => {
    assert.equal(checkChangeset('---\n"@tomu/web": minor\n---\n\nAdded: X.\n').length, 1);
    assert.equal(checkChangeset("---\r\n'@tomu/web': patch\r\n---\r\n\r\nFixed: Y.\r\n").length, 1);
  });

  test("refuses other or extra packages", () => {
    assert.throws(
      () => checkChangeset('---\n"@tomu/server": patch\n---\n\nFixed: X.\n'),
      /only "@tomu\/web"/,
    );
    assert.throws(
      () => checkChangeset('---\n"@tomu/web": patch\n"@tomu/shared": patch\n---\n\nFixed: X.\n'),
      /only "@tomu\/web"/,
    );
  });

  test("refuses an unknown or missing bump", () => {
    for (const bump of [" patc", " none", "", "patch"]) {
      assert.throws(
        () => checkChangeset(`---\n"@tomu/web":${bump}\n---\n\nFixed: X.\n`),
        /patch, minor or major/,
      );
    }
  });

  test("refuses a file without front matter", () => {
    assert.throws(() => checkChangeset("Added: X.\n"), /front matter/);
  });
});

describe("buildSection", () => {
  test("groups entries by category in Keep a Changelog order, ignoring the bump headings", () => {
    assert.equal(
      buildSection(GENERATED, "0.3.0", "2026-12-09"),
      "## [0.3.0] - 2026-12-09\n\n### Added\n\n- New thing.\n- Second thing.\n\n### Fixed\n\n- A bug.\n- Another bug.",
    );
  });

  test("takes only the entries of the given version", () => {
    const generated = `${GENERATED}\n## 0.2.0\n\n### Minor Changes\n\n- Added: Old thing.\n`;
    assert.doesNotMatch(buildSection(generated, "0.3.0", "2026-12-09"), /Old thing/);
  });

  test("refuses a release without entries", () => {
    assert.throws(() => buildSection("# @tomu/web\n\n## 0.3.0\n", "0.3.0", "2026-12-09"), /no entries/);
  });
});

describe("insertRelease", () => {
  const section = "## [0.3.0] - 2026-12-09\n\n### Added\n\n- New.";

  test("puts the section above the latest release and adds its compare link", () => {
    const out = insertRelease(LOG, section, "0.3.0");
    assert.match(out, /Intro\.\n\n## \[0\.3\.0\] - 2026-12-09\n\n### Added\n\n- New\.\n\n## \[0\.2\.0\]/);
    assert.match(
      out,
      new RegExp(`\\[0\\.3\\.0\\]: ${REPO}/compare/v0\\.2\\.0\\.\\.\\.v0\\.3\\.0\\n\\[0\\.2\\.0\\]: `),
    );
  });

  test("keeps CRLF files CRLF", () => {
    const out = insertRelease(LOG.replace(/\n/g, "\r\n"), section, "0.3.0");
    assert.ok(!/[^\r]\n/.test(out));
  });

  test("refuses a version already in the changelog", () => {
    assert.throws(() => insertRelease(LOG, section, "0.2.0"), /already in CHANGELOG/);
  });

  test("refuses a changelog without release links", () => {
    assert.throws(() => insertRelease("# Changelog\n\n## [0.1.0] - x\n", section, "0.3.0"), /release link/);
  });
});

describe("today", () => {
  test("is the UTC date", () => {
    assert.equal(today(new Date("2026-12-09T23:30:00Z")), "2026-12-09");
  });
});

describe("files", () => {
  let root;
  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), "tomu-changelog-"));
    mkdirSync(join(root, "apps", "web"), { recursive: true });
    mkdirSync(join(root, ".changeset"));
  });
  afterEach(() => rmSync(root, { recursive: true, force: true }));

  test("moveRelease moves the generated release into the root changelog", () => {
    writeFileSync(join(root, "CHANGELOG.md"), LOG);
    writeFileSync(join(root, "apps", "web", "CHANGELOG.md"), GENERATED);
    writeFileSync(join(root, "apps", "web", "package.json"), JSON.stringify({ version: "0.3.0" }));

    assert.equal(moveRelease(root, "2026-12-09"), "0.3.0");
    assert.match(readFileSync(join(root, "CHANGELOG.md"), "utf8"), /## \[0\.3\.0\] - 2026-12-09/);
    // changesets/action reads it afterwards and fails without it.
    assert.ok(existsSync(join(root, "apps", "web", "CHANGELOG.md")));
  });

  test("moveRelease refuses when nothing was generated", () => {
    writeFileSync(join(root, "apps", "web", "package.json"), JSON.stringify({ version: "0.3.0" }));
    assert.throws(() => moveRelease(root), /does not exist/);
  });

  test("checkChangesets lists every bad changeset and skips the README", () => {
    const dir = join(root, ".changeset");
    writeFileSync(join(dir, "README.md"), "Not a changeset.");
    writeFileSync(join(dir, "good.md"), '---\n"@tomu/web": patch\n---\n\nFixed: X.\n');
    writeFileSync(join(dir, "bad-a.md"), '---\n"@tomu/web": patch\n---\n\nNo category.\n');
    writeFileSync(join(dir, "bad-b.md"), '---\n"@tomu/server": patch\n---\n\nFixed: X.\n');
    assert.throws(
      () => checkChangesets(dir),
      (error) => error.message.includes("bad-a.md") && error.message.includes("bad-b.md"),
    );
  });

  test("the repository's pending changesets are valid", () => {
    checkChangesets(fileURLToPath(new URL("../.changeset", import.meta.url)));
  });
});
