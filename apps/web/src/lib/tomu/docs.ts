import {
  applyLabelOp,
  applyListOp,
  emptyLabelState,
  emptyListState,
  labelOpSchema,
  listOpSchema,
  type LabelState,
  type Op,
} from "@tomu/shared";
import type { DocRecord, Origin } from "./types.ts";

/** Which kind of document an op belongs to: `init` says so itself, label-only ops imply a label. */
export function kindOf(op: Op): "list" | "label" {
  if (op.t === "init") return op.kind;
  if (op.t === "meta" || op.t === "link" || op.t === "unlink") return "label";
  return "list";
}

export function newDocRecord(
  id: string,
  key: string,
  origin: Origin,
  kind: "list" | "label" | null,
  rank = 0,
): DocRecord {
  const base = {
    id,
    key,
    origin,
    created: origin !== "own",
    missing: false,
    full: false,
    lastSeq: 0,
    labels: [],
    folder: null,
    rank,
  };
  if (kind === "list") return { ...base, kind, state: emptyListState() };
  if (kind === "label") return { ...base, kind, state: emptyLabelState() };
  return { ...base, kind: null, state: null };
}

/**
 * Applies one op to the record in place and returns it. The first op decides the kind of a record whose kind is
 * still unknown. Ops that are invalid or of the other kind are ignored.
 */
export function applyToDoc(rec: DocRecord, opId: string, op: Op): DocRecord {
  if (rec.kind === null) {
    const kind = kindOf(op);
    Object.assign(
      rec,
      kind === "list" ? { kind, state: emptyListState() } : { kind, state: emptyLabelState() },
    );
  }
  if (rec.kind === "list") {
    const parsed = listOpSchema.safeParse(op);
    if (parsed.success) applyListOp(rec.state, opId, parsed.data);
    else console.warn(`ignored op not valid for a list (doc ${rec.id})`);
  } else if (rec.kind === "label") {
    const parsed = labelOpSchema.safeParse(op);
    if (parsed.success) applyLabelOp(rec.state, opId, parsed.data);
    else console.warn(`ignored op not valid for a label (doc ${rec.id})`);
  }
  return rec;
}

/**
 * Removes the label ops `ids` from `state` again; `before` is the state without them, `own` the ids of this device's
 * other unsent ops for the doc. What other ops brought stays. Only for ops without `unlink`.
 * True when ops of another device arrived meanwhile (one key per label, so it can share the same one). What they
 * said may have lost against the ops taken back, so they no longer count as seen and have to be fetched again.
 */
export function takeBackLabelOps(
  state: LabelState,
  before: LabelState,
  ids: ReadonlySet<string>,
  own: ReadonlySet<string>,
): boolean {
  for (const id of ids) {
    delete state.seen[id];
    delete state.links[id];
  }
  const theirs = Object.keys(state.seen).filter((id) => !before.seen[id] && !own.has(id));
  // Another device writes label ops only into an initialised doc: theirs mean that the label is shared, whatever
  // became of ours.
  state.initialized = before.initialized || theirs.length > 0;
  if (ids.has(state.nameStamp?.id ?? "")) {
    state.name = before.name;
    state.nameStamp = before.nameStamp;
  }
  if (ids.has(state.ownerStamp?.id ?? "")) {
    state.owner = before.owner;
    state.ownerStamp = before.ownerStamp;
  }
  for (const id of theirs) delete state.seen[id];
  return theirs.length > 0;
}

export function isDropped(rec: DocRecord): boolean {
  return rec.kind === "list" && rec.state.dropped;
}
