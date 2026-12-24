import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { ReleaseError, releaseNotes } from "./release.mjs";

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
