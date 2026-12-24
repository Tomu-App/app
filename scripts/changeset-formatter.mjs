// Changesets changelog formatter (see .changeset/config.json). Each changeset becomes its
// "- Category: text" lines; scripts/changelog.mjs later groups them by category in CHANGELOG.md.
// An entry without a valid category fails `changeset version` before any file changes.

import { parseSummary, renderEntries } from "./changelog.mjs";

export async function getReleaseLine(changeset) {
  return `\n${renderEntries(parseSummary(changeset.summary))}\n`;
}

/** Only the app is versioned, so there are no dependency bumps to report. */
export async function getDependencyReleaseLine() {
  return "";
}

export default { getReleaseLine, getDependencyReleaseLine };
