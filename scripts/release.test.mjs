import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { ReleaseError, releasedHere, releaseNotes } from "./release.mjs";

const LOG = `# Changelog

Intro.

## [0.3.0] - 2026-12-09

### Added

- New thing.

## [0.2.0] - 2026-11-15

### Fixed

- Old fix.

[0.3.0]: https://github.com/Tomu-App/app/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/Tomu-App/app/compare/v0.1.0...v0.2.0
`;

describe("releaseNotes", () => {
  test("returns the section body up to the next release", () => {
    assert.equal(releaseNotes(LOG, "0.3.0"), "### Added\n\n- New thing.");
  });

  test("stops at the link block for the oldest release", () => {
    assert.equal(releaseNotes(LOG, "0.2.0"), "### Fixed\n\n- Old fix.");
  });

  test("handles CRLF", () => {
    assert.equal(releaseNotes(LOG.replace(/\n/g, "\r\n"), "0.3.0"), "### Added\n\n- New thing.");
  });

  test("does not match a version that only shares a prefix", () => {
    assert.throws(() => releaseNotes(LOG, "0.3"), ReleaseError);
    assert.throws(() => releaseNotes(LOG, "0.4.0"), /no ## \[0\.4\.0\] section/);
  });
});

describe("releasedHere", () => {
  const commit = "79f030a16cf9dcb8aa29d574d19de254b02f7dbb";

  test("accepts a tag on this commit", () => {
    assert.equal(releasedHere(`${commit}\trefs/tags/v0.4.0`, commit), true);
  });

  test("refuses a tag on another commit, an annotated tag and no tag", () => {
    assert.equal(releasedHere("0de692f8bf55794dda0f26886886500f2493ad92\trefs/tags/v0.4.0", commit), false);
    assert.equal(releasedHere("", commit), false);
  });
});
