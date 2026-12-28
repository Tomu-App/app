// What restoring a backup changes on this device. Pure: the caller commits `change` in one go. The Kotlin client has a
// port; both run protocol/vectors/backup-restore.json. The rule numbers are those of protocol/README.md.
import {
  backupViewSize,
  Clock,
  labelMembers,
  type BackupDoc,
  type BackupPayload,
  type Envelope,
  type Op,
  type Stamp,
} from "@tomu/shared";
import { applyToDoc } from "./docs.ts";
import { interruptedShareKey, isSharedLabel } from "./shared-labels.ts";
import type { Change, DocRecord, Folder, LocalLabel, Origin, Settings, Tombstone } from "./types.ts";

export type DeviceState = {
  docs: DocRecord[];
  /** Unsent ops, in send order. */
  outbox: { doc: string; env: Envelope }[];
  tombstones: Tombstone[];
  labels: LocalLabel[];
  folders: Folder[];
  settings: Pick<Settings, "displayName" | "viewSize" | "binDays" | "onboarded" | "clockLast">;
};

/** An outbox row of a restore. `link` is the list a `link` op names: it waits until that list is created. */
export type RestoredOp = { doc: string; env: Envelope; link?: string };

export type RestorePlan = {
  change: Change & { addOutbox?: RestoredOp[] };
  /** Lists that are new on this device. */
  added: number;
  /** Lists (title) that lose a private label (name) because the label is shared. */
  unassigned: { list: string; label: string }[];
  /** Every `ts` of the file's states and of the applied ops, for the engine's running clock. */
  stamps: number[];
};

const STRENGTH: Record<Origin, number> = { label: 0, link: 1, own: 2 };

const byRankThenId = (a: BackupDoc, b: BackupDoc) => a.rank - b.rank || (a.id < b.id ? -1 : 1);

/** Kind and state of a doc of the file, as a record holds them. */
function contentOf(doc: BackupDoc) {
  if (doc.kind === null) return { kind: null, state: null };
  if (doc.kind === "list") return { kind: doc.kind, state: { ...structuredClone(doc.state), seen: {} } };
  const removed: Record<string, true> = Object.fromEntries(doc.state.removed.map((id) => [id, true]));
  return { kind: doc.kind, state: { ...structuredClone(doc.state), removed, seen: {} } };
}

function recordOf(doc: BackupDoc, rank: number): DocRecord {
  const { id, key, origin, created, labels, folder } = doc;
  const local = { missing: false, full: false, lastSeq: 0 };
  return { id, key, origin, created, labels: [...labels], folder, rank, ...local, ...contentOf(doc) };
}

const isDroppedList = (doc: BackupDoc) => doc.kind === "list" && doc.state.dropped;

/** No content: still loading, or a label whose share was interrupted. */
const isHollow = (doc: BackupDoc) => doc.kind === null || (doc.kind === "label" && !doc.state.initialized);

/** Rules 5 and 6: a record this device already has takes from the file only what it lacks. */
function fillGaps(rec: DocRecord, doc: BackupDoc): void {
  // Still loading: nothing here to keep.
  if (rec.kind === null) Object.assign(rec, contentOf(doc), { key: doc.key, lastSeq: 0, missing: false });
  // An own record without content says nothing. Raising a link record to own on its word would erase the only proof
  // that the label is shared, and the next restore would bring the private one back.
  const silent = doc.origin === "own" && isHollow(doc);
  if (!silent && STRENGTH[doc.origin] > STRENGTH[rec.origin]) rec.origin = doc.origin;
  rec.labels = [...new Set([...rec.labels, ...doc.labels])];
  rec.folder ??= doc.folder;
  delete rec.binUntil;
}

function stampsOf(doc: BackupDoc): number[] {
  let stamps: (Stamp | null)[] = [];
  if (doc.kind === "list") {
    const items = Object.values(doc.state.items);
    stamps = items.flatMap((i) => [i.textStamp, i.checkedStamp, i.created, i.posStamp]);
    stamps.push(doc.state.titleStamp);
  } else if (doc.kind === "label") {
    stamps = Object.values(doc.state.links).map((l) => l.stamp);
    stamps.push(doc.state.nameStamp, doc.state.ownerStamp);
  }
  return stamps.flatMap((s) => (s ? [s.ts] : []));
}

const membersOf = (rec: DocRecord | undefined): string[] =>
  rec?.kind === "label" ? [...labelMembers(rec.state).keys()] : [];

/**
 * Plans the restore of `payload`. `opened` holds the ops of `payload.outbox` that decrypt with a known key, by op id.
 * Neither input is changed.
 */
export function planRestore(
  device: DeviceState,
  payload: BackupPayload,
  opened: Map<string, Op>,
  now: number,
): RestorePlan {
  const before = new Map(device.docs.map((d) => [d.id, d]));
  const tombstones = new Map(device.tombstones.map((t) => [t.id, t.kind]));
  // Rule 1.
  const deletedHere = (id: string) => tombstones.get(id) === "dropped";

  // Rule 2: a deletion the file's device had not sent out yet. A file never deletes, so none of it happens.
  // A list still marked as dropped is one whose device died before it wrote the tombstone.
  const fileDropped = new Set([
    ...payload.tombstones.filter((t) => t.kind === "dropped").map((t) => t.id),
    ...payload.docs.filter(isDroppedList).map((d) => d.id),
  ]);
  const unsent = new Set<string>();
  for (const { doc, env } of payload.outbox) {
    if (fileDropped.has(doc)) unsent.add(doc);
    const op = opened.get(env.id);
    if (op?.t === "unlink" && fileDropped.has(op.list)) unsent.add(op.list);
  }
  const unremoved = new Map<string, Set<string>>();
  for (const { doc, env } of payload.outbox) {
    const op = opened.get(env.id);
    if (op?.t !== "unlink" || !unsent.has(op.list)) continue;
    unremoved.set(doc, new Set([...(unremoved.get(doc) ?? []), ...op.seen]));
  }
  const fileDocs = payload.docs.map((d): BackupDoc => {
    const links = unremoved.get(d.id);
    if (d.kind !== "label" || !links) return d;
    return { ...d, state: { ...d.state, removed: d.state.removed.filter((id) => !links.has(id)) } };
  });

  // Rules 3 to 6.
  const docs = new Map(device.docs.map((d) => [d.id, structuredClone(d)]));
  const fresh: BackupDoc[] = [];
  for (const doc of fileDocs) {
    if (deletedHere(doc.id) || isDroppedList(doc)) continue;
    const rec = docs.get(doc.id);
    if (rec) fillGaps(rec, doc);
    else fresh.push(doc);
  }
  // New docs that are or may become lists go above everything here (smaller rank is higher up).
  const ranked = fresh.filter((d) => d.kind !== "label").length;
  const top = device.docs.reduce((min, d) => Math.min(min, d.rank), device.docs[0]?.rank ?? ranked);
  let rank = top - ranked;
  for (const doc of fresh.toSorted(byRankThenId)) {
    docs.set(doc.id, recordOf(doc, doc.kind === "label" ? 0 : rank++));
  }
  const lifted = fresh.map((d) => d.id).filter((id) => tombstones.has(id));

  // Rule 7.
  const addTombstones = payload.tombstones.filter(
    (t) => !docs.has(t.id) && !tombstones.has(t.id) && !unsent.has(t.id),
  );

  // Rule 8.
  const stamps = payload.docs.flatMap(stampsOf);
  const queued = new Set(device.outbox.map((e) => `${e.doc}:${e.env.id}`));
  const somewhere = new Set([...device.docs, ...payload.docs].map((d) => d.id));
  const addOutbox: RestoredOp[] = [];
  for (const { doc, env } of payload.outbox) {
    const op = opened.get(env.id);
    const deletion = op?.t === "drop" || (op?.t === "unlink" && unsent.has(op.list)) || unsent.has(doc);
    if (deletion || deletedHere(doc) || queued.has(`${doc}:${env.id}`)) continue;
    // There is a key for this doc and it does not open the entry: it is damaged, or not of this doc.
    if (!op && somewhere.has(doc)) continue;
    const rec = docs.get(doc);
    if (rec && op) {
      applyToDoc(rec, env.id, op);
      stamps.push(op.ts);
    }
    addOutbox.push({ doc, env, ...(op?.t === "link" ? { link: op.list } : {}) });
  }

  // Rule 9.
  const labels = new Map(device.labels.map((l) => [l.id, l]));
  for (const theirs of payload.labels) {
    const mine = labels.get(theirs.id);
    if (!mine) labels.set(theirs.id, { ...theirs });
    else if (!mine.key)
      labels.set(theirs.id, { ...mine, key: interruptedShareKey(before.get(theirs.id)) ?? theirs.key });
  }
  const folders = new Set(device.folders.map((f) => f.id));
  const putFolders = payload.folders.filter((f) => !folders.has(f.id));

  // Rule 10.
  const filed = new Map(fileDocs.map((d) => [d.id, d]));
  // `docs` stands for this device's side too: its record only loses a `link` origin to a file doc that is shared.
  const shared = [...labels.values()].filter((l) => [filed.get(l.id), docs.get(l.id)].some(isSharedLabel));
  const unassigned: RestorePlan["unassigned"] = [];
  for (const label of shared) {
    const theirs = filed.get(label.id);
    const members = new Set([...membersOf(docs.get(label.id)), ...membersOf(theirs && recordOf(theirs, 0))]);
    for (const rec of docs.values()) {
      if (!rec.labels.includes(label.id)) continue;
      rec.labels = rec.labels.filter((l) => l !== label.id);
      if (rec.kind === "list" && !members.has(rec.id))
        unassigned.push({ list: rec.state.title, label: label.name });
    }
    labels.delete(label.id);
  }
  const deleteLabels = device.labels.filter((l) => !labels.has(l.id)).map((l) => l.id);
  const putLabels = [...labels.values()].filter((l) => !device.labels.includes(l));

  // Rule 11.
  const settings: Partial<Settings> = {};
  const { displayName, binDays } = payload.settings;
  const viewSize = backupViewSize(payload.settings);
  const onboarding = !device.settings.onboarded;
  // An empty name in the file never takes one away.
  if (displayName && displayName !== device.settings.displayName) {
    if (onboarding || !device.settings.displayName) settings.displayName = displayName;
  }
  if (onboarding && viewSize !== device.settings.viewSize) settings.viewSize = viewSize;
  if (onboarding && binDays !== device.settings.binDays) settings.binDays = binDays;

  // Rule 12.
  const clock = new Clock("", () => now, device.settings.clockLast);
  for (const ts of stamps) clock.observe(ts);
  if (clock.last > device.settings.clockLast) settings.clockLast = clock.last;

  const putDocs = [...docs.values()].filter((d) => JSON.stringify(d) !== JSON.stringify(before.get(d.id)));
  const change: RestorePlan["change"] = Object.fromEntries(
    Object.entries({
      putDocs,
      addOutbox,
      addTombstones,
      deleteTombstones: lifted,
      putLabels,
      deleteLabels,
      putFolders,
    }).filter(([, list]) => list.length > 0),
  );
  if (Object.keys(settings).length > 0) change.settings = settings;
  const added = fresh.filter((d) => docs.get(d.id)?.kind === "list").length;
  return { change, added, unassigned, stamps };
}
