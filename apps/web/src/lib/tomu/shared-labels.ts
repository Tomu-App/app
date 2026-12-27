// A label is private on a device or shared through a label document with the same id; shared always wins.
import { newDocKey } from "@tomu/shared";
import type { DocRecord, LocalLabel, Origin } from "./types.ts";

/** What the test below reads; records of this device and docs of a backup file both fit. */
type LabelDoc = { origin: Origin; kind: DocRecord["kind"]; state: { initialized: boolean } | null };

/**
 * Whether `doc`, the document with a private label's id, says that the label is shared: an initialised label
 * document, or a record that is not own (it came from a link). An own record without content is an interrupted
 * share and changes nothing.
 */
export function isSharedLabel(doc: LabelDoc | undefined): boolean {
  if (!doc) return false;
  return doc.origin !== "own" || (doc.kind === "label" && doc.state?.initialized === true);
}

/**
 * The key of an interrupted share (`rec` is the record with a private label's id), which a keyless label must take:
 * the server may know that record already.
 */
export function interruptedShareKey(rec: DocRecord | undefined): string | undefined {
  return rec?.kind === "label" && !isSharedLabel(rec) ? rec.key : undefined;
}

/** The key a private label has, or gets when it has none: that of an interrupted share, else a new one. */
export function labelKey(label: LocalLabel, rec: DocRecord | undefined): string {
  return label.key || (interruptedShareKey(rec) ?? newDocKey());
}
