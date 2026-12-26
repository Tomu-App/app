import {
  buildLink,
  labelMembers,
  liveLinkIds,
  listView,
  MAX_ITEM_TEXT,
  MAX_LABEL_NAME,
  MAX_OWNER,
  MAX_POS,
  MAX_TITLE,
  itemOrder,
  keyBetween,
  newDocId,
  newDocKey,
  opSchema,
  parseLink,
  spreadKeys,
  type Op,
  type ListState,
  type ListView,
} from "@tomu/shared";
import type { Connect } from "./connection.ts";
import { LocalStore } from "./db.ts";
import { newDocRecord } from "./docs.ts";
import { cleanMultiline } from "./items.ts";
import { isSharedLabel, labelKey } from "./shared-labels.ts";
import { SyncEngine } from "./sync.ts";
import type {
  BinDays,
  Change,
  DocRecord,
  Folder,
  LocalLabel,
  Origin,
  Snapshot,
  SyncStatus,
} from "./types.ts";

const LOCK_NAME = "tomu";
const DAY_MS = 86_400_000;
const PURGE_EVERY_MS = 3_600_000;

/** owner is null for private labels and for labels this device shares. */
export type LabelInfo = { id: string; name: string; shared: boolean; owner: string | null };
export type ListInfo = {
  id: string;
  title: string;
  labelIds: string[];
  folderId: string | null;
  origin: Origin;
  /** When the wastebin purges the list (ms); null: not in the bin. */
  binUntil: number | null;
};

export type TomuOptions = {
  apiUrl: string;
  dbName?: string;
  connect?: Connect;
  fetch?: typeof fetch;
  now?: () => number;
  backoff?: { baseMs: number; maxMs: number };
  /** null: no lock. undefined: `navigator.locks` when available. */
  locks?: LockManager | null;
  /** `online` events nudge the connection. undefined: `window`. null: none. */
  online?: EventTarget | null;
  /** Receives `visibilitychange` (nudges when the page is visible); `focus` goes to `online`. undefined: `document`. null: none. */
  visibility?: EventTarget | null;
};

export class DisplayNameRequiredError extends Error {
  constructor() {
    super("a display name is required to share");
    this.name = "DisplayNameRequiredError";
  }
}

/** Trims and checks the length (1..max); RangeError otherwise. */
function bounded(input: string, max: number, what: string): string {
  const s = input.trim();
  if (s.length < 1 || s.length > max) throw new RangeError(`${what} must have 1 to ${max} characters`);
  return s;
}

/** One list entry as typed or edited, cleaned with `cleanMultiline`; line breaks stay. */
function entryText(input: string): string {
  const s = cleanMultiline(input);
  if (s.length < 1 || s.length > MAX_ITEM_TEXT)
    throw new RangeError(`entry must have 1 to ${MAX_ITEM_TEXT} characters`);
  return s;
}

/** Throws RangeError if any op would be refused by the shared schema, before anything is stored. */
function checkOps(ops: Op[]): void {
  for (const o of ops) if (!opSchema.safeParse(o).success) throw new RangeError("invalid input");
}

/**
 * The key for an entry appended to the list, or null when it must go without `pos`: some visible entry has none,
 * or the key would outgrow `MAX_POS`. Entries without `pos` sort last, so it still lands at the bottom.
 */
function nextKey(state: ListState): string | null {
  let last: string | null = null;
  for (const id of itemOrder(state)) {
    const pos = state.items[id]!.pos;
    if (pos == null) return null;
    if (last === null || pos > last) last = pos;
  }
  const key = keyBetween(last, null);
  return key.length > MAX_POS ? null : key;
}

type Parts = { store: LocalStore; snapshot: Snapshot; opts: TomuOptions; release: () => Promise<void> };

/**
 * Public API of the web client. All state is exposed through getters over private `$state.raw` fields; after each
 * change the affected values are rebuilt as new objects, so effects that read them rerun.
 */
export class Tomu {
  #status = $state.raw<SyncStatus>("offline");
  #displayName = $state.raw("");
  #largeView = $state.raw(false);
  #binDays = $state.raw<BinDays>(0);
  #onboarded = $state.raw(false);
  #lists = $state.raw<ListInfo[]>([]);
  #bin = $state.raw<ListInfo[]>([]);
  #labels = $state.raw<LabelInfo[]>([]);
  #folders = $state.raw<Folder[]>([]);
  #unassigned = $state.raw<{ list: string; label: string }[]>([]);
  #views = $state.raw<Map<string, ListView>>(new Map());
  /** Bumped on every rebuild, so `docStatus` reads are tracked. */
  #rev = $state.raw(0);

  #parts: Parts | null;
  #engine: SyncEngine | null = null;
  #privLabels: LocalLabel[] = [];
  #stopped = false;
  /** The running share of each label. */
  readonly #sharing = new Map<string, Promise<string>>();
  #purging: Promise<void> | null = null;
  #purgeTimer: ReturnType<typeof setInterval> | null = null;
  #onlineTarget: EventTarget | null = null;
  #visibilityTarget: EventTarget | null = null;
  readonly #onOnline = (): void => this.#engine?.nudge();
  readonly #onVisibility = (): void => {
    if (globalThis.document?.visibilityState === "visible") this.#engine?.nudge();
  };

  /** Use `startTomu`. A null `parts` is the blocked instance (another tab holds the lock). */
  constructor(parts: Parts | null) {
    this.#parts = parts;
    if (!parts) {
      this.#status = "blocked";
      return;
    }
    const { snapshot, opts, store } = parts;
    this.#displayName = snapshot.settings.displayName;
    this.#largeView = snapshot.settings.largeView;
    this.#binDays = snapshot.settings.binDays;
    this.#onboarded = snapshot.settings.onboarded;
    this.#privLabels = [...snapshot.labels];
    this.#folders = [...snapshot.folders];
    this.#engine = new SyncEngine({
      store,
      snapshot,
      apiUrl: opts.apiUrl,
      connect: opts.connect ?? ((url) => new WebSocket(url)),
      fetch: opts.fetch ?? ((...a: Parameters<typeof fetch>) => globalThis.fetch(...a)),
      now: opts.now,
      backoff: opts.backoff,
      onChange: (ids) => this.#rebuild(ids),
      onStatus: (s) => {
        this.#status = s;
      },
    });
  }

  /** @internal Called once by `startTomu`. */
  async _start(): Promise<void> {
    if (!this.#engine || !this.#parts) return;
    this.#rebuild(null);
    const online =
      this.#parts.opts.online === undefined ? (globalThis.window ?? null) : this.#parts.opts.online;
    if (online) {
      this.#onlineTarget = online;
      online.addEventListener("online", this.#onOnline);
      online.addEventListener("focus", this.#onOnline);
    }
    const visibility =
      this.#parts.opts.visibility === undefined ? (globalThis.document ?? null) : this.#parts.opts.visibility;
    if (visibility) {
      this.#visibilityTarget = visibility;
      visibility.addEventListener("visibilitychange", this.#onVisibility);
    }
    await this.#engine.start();
    this.#purgeTimer = setInterval(() => void this.purgeDue().catch(() => {}), PURGE_EVERY_MS);
    await this.purgeDue().catch(() => {});
  }

  /** @internal Removes the browser event listeners (stop and failed start). */
  _detach(): void {
    if (this.#purgeTimer !== null) clearInterval(this.#purgeTimer);
    this.#purgeTimer = null;
    this.#onlineTarget?.removeEventListener("online", this.#onOnline);
    this.#onlineTarget?.removeEventListener("focus", this.#onOnline);
    this.#visibilityTarget?.removeEventListener("visibilitychange", this.#onVisibility);
  }

  // ---- reactive state ----

  get status(): SyncStatus {
    return this.#status;
  }
  get displayName(): string {
    return this.#displayName;
  }
  get largeView(): boolean {
    return this.#largeView;
  }
  get onboarded(): boolean {
    return this.#onboarded;
  }
  get binDays(): BinDays {
    return this.#binDays;
  }
  /** Lists that are not in the wastebin, in overview order. */
  get lists(): ListInfo[] {
    return this.#lists;
  }
  /** Lists in the wastebin, the one purged first at the top. */
  get bin(): ListInfo[] {
    return this.#bin;
  }
  get labels(): LabelInfo[] {
    return this.#labels;
  }
  get folders(): Folder[] {
    return this.#folders;
  }
  /** Lists (title) that lost a private label (name) because the label is shared; until dismissed. */
  get unassigned(): { list: string; label: string }[] {
    return this.#unassigned;
  }

  dismissUnassigned(): void {
    this.#unassigned = [];
  }

  list(id: string): ListView | null {
    return this.#views.get(id) ?? null;
  }

  /** Any visible list, binned or not. */
  listInfo(id: string): ListInfo | null {
    return this.#lists.find((l) => l.id === id) ?? this.#bin.find((l) => l.id === id) ?? null;
  }

  /** "gone": deleted for everyone. "removed": this device forgot a list from others. */
  docStatus(id: string): "loading" | "missing" | "list" | "label" | "gone" | "removed" {
    void this.#rev;
    return this.#engine ? this.#engine.docStatus(id) : "missing";
  }

  // ---- lists and items ----

  async createList(title: string, labelIds: string[] = [], folderId: string | null = null): Promise<string> {
    const eng = this.#eng();
    const text = bounded(title, MAX_TITLE, "title");
    const privIds = new Set(this.#privLabels.map((l) => l.id));
    const priv: string[] = [];
    const shared: DocRecord[] = [];
    for (const lid of new Set(labelIds)) {
      const rec = eng.docs.get(lid);
      if (privIds.has(lid)) priv.push(lid);
      else if (rec?.kind === "label") shared.push(rec);
      else throw new Error(`unknown label ${lid}`);
    }
    if (folderId !== null && !this.#folders.some((f) => f.id === folderId))
      throw new Error(`unknown folder ${folderId}`);
    const id = newDocId();
    const key = newDocKey();
    const ops = [this.#op({ t: "init", kind: "list" }), this.#op({ t: "title", text })];
    const links = shared.map(() => this.#op({ t: "link", list: id, key }));
    checkOps([...ops, ...links]);
    const rec = newDocRecord(id, key, "own", "list", eng.topRank());
    rec.labels = priv;
    rec.folder = folderId;
    await eng.addDoc(rec);
    await eng.localOps(id, ops);
    for (const [i, label] of shared.entries()) await eng.localOps(label.id, [links[i]!]);
    return id;
  }

  async renameList(id: string, title: string): Promise<void> {
    const text = bounded(title, MAX_TITLE, "title");
    this.#list(id);
    await this.#ops(id, [this.#op({ t: "title", text })]);
  }

  async deleteList(id: string): Promise<void> {
    const eng = this.#eng();
    const list = this.#list(id);
    const unlinks: { label: string; op: Op }[] = [];
    for (const rec of eng.docs.values()) {
      // A full label accepts no more ops: the list stays linked there.
      if (rec.kind !== "label" || rec.full || !labelMembers(rec.state).has(id)) continue;
      unlinks.push({
        label: rec.id,
        op: this.#op({ t: "unlink", list: id, seen: liveLinkIds(rec.state, id) }),
      });
    }
    // A full list accepts no more ops (not even a drop): it is only unlinked and removed locally.
    const drop = list.full ? null : this.#op({ t: "drop" });
    checkOps([...(drop ? [drop] : []), ...unlinks.map((u) => u.op)]);
    // Drop first: the last unlink can make a label-only list vanish locally (reconcile), which must not precede the drop.
    if (drop) await eng.localOps(id, [drop]);
    try {
      for (const u of unlinks) await eng.localOps(u.label, [u.op]);
    } finally {
      // The drop is out: a failed unlink must not leave a dropped record behind.
      await eng.removeDoc(id, { tombstone: "dropped" });
    }
  }

  /** Moves the list into the wastebin; it is purged at `now + binDays`. The deadline is fixed from here on. */
  async binList(id: string): Promise<void> {
    const eng = this.#eng();
    const list = this.#list(id);
    if (this.#binDays === 0) throw new Error("the wastebin is off");
    if (list.binUntil !== undefined) return;
    await eng.updateDocs([{ ...list, binUntil: this.#now() + this.#binDays * DAY_MS }]);
  }

  /** Takes the list out of the wastebin; rank, folder and labels stay as they were. */
  async restoreList(id: string): Promise<void> {
    const eng = this.#eng();
    const { binUntil, ...rest } = this.#list(id);
    if (binUntil === undefined) return;
    await eng.updateDocs([rest as DocRecord]);
  }

  /** Removes a list from others on this device only: nothing is sent, queued ops stay. */
  async forgetList(id: string): Promise<void> {
    const eng = this.#eng();
    const list = this.#list(id);
    if (list.origin === "own") throw new Error("own lists are deleted, not removed");
    await eng.removeDoc(id, { tombstone: "forgotten" });
  }

  /** Final removal: own lists are deleted for everyone, lists from others are forgotten. Binned or not. */
  async purgeList(id: string): Promise<void> {
    if (this.#list(id).origin === "own") await this.deleteList(id);
    else await this.forgetList(id);
  }

  /**
   * Purges every list in the wastebin whose time has come, one by one. A failing purge is logged and the rest
   * still run. Overlapping calls share one run.
   */
  purgeDue(): Promise<void> {
    this.#purging ??= this.#purgeDue().finally(() => {
      this.#purging = null;
    });
    return this.#purging;
  }

  async #purgeDue(): Promise<void> {
    this.#eng();
    const now = this.#now();
    const due = this.#bin.filter((l) => l.binUntil! <= now).map((l) => l.id);
    for (const id of due) {
      try {
        // Asked again for each: the list may have been restored (or purged) while the run was busy with others.
        const until = this.#eng().docs.get(id)?.binUntil;
        if (until === undefined || until > now) continue;
        await this.purgeList(id);
      } catch (err) {
        console.warn(`purging list ${id} failed`, err);
      }
    }
  }

  /**
   * Adds one entry at the bottom of the list. The text is never split: line breaks stay, commas are text.
   * Returns the new entry's id, or null when nothing is left after cleaning. RangeError when it is too long.
   */
  async addItem(listId: string, input: string): Promise<string | null> {
    const rec = this.#list(listId);
    if (cleanMultiline(input) === "") return null;
    const text = entryText(input);
    const item = crypto.randomUUID();
    const pos = nextKey(rec.state);
    await this.#ops(listId, [this.#op({ t: "add", item, text, ...(pos ? { pos } : {}) })]);
    return item;
  }

  /**
   * Moves an entry between `prevId` and `nextId`, its neighbours in its zone (open or ticked) after the drop;
   * null is the edge of the zone. Sends nothing when the entry already sits there.
   */
  async moveItem(
    listId: string,
    itemId: string,
    prevId: string | null,
    nextId: string | null,
  ): Promise<void> {
    const rec = this.#list(listId);
    const state = rec.state;
    const items = listView(rec.state).items;
    const item = items.find((i) => i.id === itemId);
    if (!item) throw new Error(`unknown entry ${itemId}`);
    if (prevId === itemId || nextId === itemId) throw new Error("an entry cannot be its own neighbour");
    for (const id of [prevId, nextId]) {
      if (id !== null && !items.some((i) => i.id === id)) throw new Error(`unknown entry ${id}`);
    }
    const zone = items.filter((i) => i.checked === item.checked).map((i) => i.id);
    const at = zone.indexOf(itemId);
    if (zone[at - 1] === (prevId ?? undefined) && zone[at + 1] === (nextId ?? undefined)) return;
    if (prevId === null && nextId === null) throw new Error("a move needs a neighbour");

    const order = itemOrder(state);
    const posOf = (id: string): string | null => state.items[id]!.pos ?? null;
    if (order.every((id) => posOf(id) !== null)) {
      const prev = prevId === null ? null : posOf(prevId);
      const next = nextId === null ? null : posOf(nextId);
      if (prev === null || next === null || prev < next) {
        const pos = keyBetween(prev, next);
        if (pos.length <= MAX_POS) {
          await this.#ops(listId, [this.#op({ t: "move", item: itemId, pos })]);
          return;
        }
      }
    }
    // Entries without a key, equal or crowded keys: spread fresh keys over the whole order.
    const rest = order.filter((id) => id !== itemId);
    rest.splice(prevId === null ? rest.indexOf(nextId!) : rest.indexOf(prevId) + 1, 0, itemId);
    const keys = spreadKeys(rest.length);
    const moves = rest.flatMap((id, i) =>
      posOf(id) === keys[i] ? [] : [this.#op({ t: "move", item: id, pos: keys[i]! })],
    );
    if (moves.length === 0) return;
    await this.#ops(listId, moves);
  }

  async editItem(listId: string, itemId: string, text: string): Promise<void> {
    const clean = entryText(text);
    this.#list(listId);
    await this.#ops(listId, [this.#op({ t: "text", item: itemId, text: clean })]);
  }

  async setChecked(listId: string, itemId: string, checked: boolean): Promise<void> {
    this.#list(listId);
    await this.#ops(listId, [this.#op({ t: "check", item: itemId, value: checked })]);
  }

  async deleteItem(listId: string, itemId: string): Promise<void> {
    this.#list(listId);
    await this.#ops(listId, [this.#op({ t: "del", item: itemId })]);
  }

  async clearChecked(listId: string): Promise<void> {
    const rec = this.#list(listId);
    const done = listView(rec.state).items.filter((i) => i.checked);
    if (done.length === 0) return;
    await this.#ops(
      listId,
      done.map((i) => this.#op({ t: "del", item: i.id })),
    );
  }

  // ---- labels ----

  async createLabel(name: string): Promise<string> {
    const eng = this.#eng();
    const label = { id: newDocId(), name: bounded(name, MAX_LABEL_NAME, "label name"), key: newDocKey() };
    await eng.commitLocal({ putLabels: [label] });
    this.#privLabels = [...this.#privLabels, label];
    this.#rebuild(null);
    return label.id;
  }

  async renameLabel(id: string, name: string): Promise<void> {
    const eng = this.#eng();
    const text = bounded(name, MAX_LABEL_NAME, "label name");
    const priv = this.#privLabels.find((l) => l.id === id);
    if (priv) {
      const next = { ...priv, name: text };
      await eng.commitLocal({ putLabels: [next] });
      this.#privLabels = this.#privLabels.map((l) => (l.id === id ? next : l));
      this.#rebuild(null);
      return;
    }
    const rec = eng.docs.get(id);
    if (rec?.kind !== "label") throw new Error(`unknown label ${id}`);
    const owner = rec.state.owner || this.#displayName;
    if (!owner) throw new DisplayNameRequiredError();
    await this.#ops(id, [this.#op({ t: "meta", name: text, owner })]);
  }

  /** Private labels only: a shared label has no delete. */
  async deleteLabel(id: string): Promise<void> {
    const eng = this.#eng();
    const at = this.#privLabels.findIndex((l) => l.id === id);
    const label = this.#privLabels[at];
    if (!label) throw new Error("only private labels can be deleted");
    const affected = [...eng.docs.values()].filter((r) => r.kind === "list" && r.labels.includes(id));
    this.#privLabels = this.#privLabels.toSpliced(at, 1);
    try {
      await eng.updateDocs(
        affected.map((r) => ({ ...r, labels: r.labels.filter((l) => l !== id) })),
        { deleteLabels: [id] },
      );
    } catch (err) {
      // Only this change is taken back: other labels may have been created meanwhile.
      this.#privLabels = this.#privLabels.toSpliced(at, 0, label);
      this.#rebuild(null);
      throw err;
    }
    this.#rebuild(null);
  }

  async setListLabels(listId: string, labelIds: string[]): Promise<void> {
    const eng = this.#eng();
    const list = this.#list(listId);
    const desired = [...new Set(labelIds)];
    const privIds = new Set(this.#privLabels.map((l) => l.id));
    for (const id of desired) {
      if (!privIds.has(id) && eng.docs.get(id)?.kind !== "label") throw new Error(`unknown label ${id}`);
    }
    const want = new Set(desired);
    const labelOps: { label: string; op: Op }[] = [];
    for (const rec of eng.docs.values()) {
      // A label that is still private here has a doc only from an interrupted share: nothing is linked into it.
      if (rec.kind !== "label" || privIds.has(rec.id)) continue;
      const member = labelMembers(rec.state).has(listId);
      if (rec.full && want.has(rec.id) !== member) throw new Error(`label ${rec.id} is full`);
      if (want.has(rec.id) && !member)
        labelOps.push({ label: rec.id, op: this.#op({ t: "link", list: listId, key: list.key }) });
      else if (!want.has(rec.id) && member) {
        labelOps.push({
          label: rec.id,
          op: this.#op({ t: "unlink", list: listId, seen: liveLinkIds(rec.state, listId) }),
        });
      }
    }
    checkOps(labelOps.map((o) => o.op));
    // Links first: an unlink that leaves a label-only list in no label makes reconcile remove it (losing its folder
    // and private labels), even when a link to another label follows.
    labelOps.sort((a, b) => Number(a.op.t === "unlink") - Number(b.op.t === "unlink"));
    const priv = desired.filter((id) => privIds.has(id));
    if (priv.length !== list.labels.length || priv.some((id, i) => list.labels[i] !== id)) {
      await eng.updateDocs([{ ...list, labels: priv }]);
    }
    for (const o of labelOps) await eng.localOps(o.label, [o.op]);
  }

  // ---- sharing ----

  /** Turns a private label into a label document with the same id (once) and returns its link. */
  async shareLabel(labelId: string): Promise<string> {
    this.#eng();
    // One share at a time: a second one would write another `init`, and taking it back after a failed commit would
    // also undo what the first one set.
    let run = this.#sharing.get(labelId);
    if (!run) {
      run = this.#share(labelId).finally(() => this.#sharing.delete(labelId));
      this.#sharing.set(labelId, run);
    }
    return run;
  }

  async #share(labelId: string): Promise<string> {
    const eng = this.#eng();
    const existing = eng.docs.get(labelId);
    const priv = this.#privLabels.find((l) => l.id === labelId);
    // Done already, here or on another device, or the private label is gone. Otherwise (first call, or a share that
    // was interrupted after the doc was stored) the ops are written now.
    if (existing && (isSharedLabel(existing) || (!priv && existing.kind === "label")))
      return buildLink(labelId, existing.key);
    if (!priv) throw new Error(`unknown label ${labelId}`);
    if (!this.#displayName) throw new DisplayNameRequiredError();
    const rec = existing ?? newDocRecord(labelId, labelKey(priv, existing), "own", "label");
    if (!existing) await eng.addDoc(rec);
    // Read only now: the label may have been renamed, and others created, while the doc was stored.
    const at = this.#privLabels.findIndex((l) => l.id === labelId);
    const current = this.#privLabels[at] ?? priv;
    const members = [...eng.docs.values()].filter((r) => r.kind === "list" && r.labels.includes(labelId));
    const ops = [
      this.#op({ t: "init", kind: "label" }),
      this.#op({ t: "meta", name: current.name, owner: this.#displayName }),
      ...members.map((m) => this.#op({ t: "link", list: m.id, key: m.key })),
    ];
    checkOps(ops);
    const memberAt = members.map((m) => m.labels.indexOf(labelId));
    this.#privLabels = this.#privLabels.filter((l) => l.id !== labelId);
    for (const m of members) m.labels = m.labels.filter((l) => l !== labelId);
    try {
      // One commit: the label's ops, the removed private label and the lists without it.
      // Taken back if it fails: ops that go out later would share the label that is private again.
      await eng.localOps(
        labelId,
        ops,
        { deleteLabels: [labelId], putDocs: members.map((m) => structuredClone(m)) },
        { takeBack: true },
      );
    } catch (err) {
      // Only this change is taken back: other labels may have been created meanwhile.
      if (at >= 0) this.#privLabels = this.#privLabels.toSpliced(at, 0, current);
      members.forEach((m, i) => {
        if (memberAt[i]! >= 0 && !m.labels.includes(labelId))
          m.labels = m.labels.toSpliced(memberAt[i]!, 0, labelId);
        eng.markDirty(m.id);
      });
      this.#rebuild(null);
      throw err;
    }
    return buildLink(labelId, rec.key);
  }

  shareList(listId: string): string {
    return buildLink(listId, this.#list(listId).key);
  }

  /**
   * null: not a Tomu link, or a list this device deleted for everyone (tombstone "dropped").
   * A list this device only removed from others (tombstone "forgotten") comes back as a link list,
   * and a binned list comes out of the wastebin.
   */
  async openLink(url: string): Promise<{ id: string } | null> {
    const eng = this.#eng();
    const parsed = parseLink(url);
    if (!parsed) return null;
    const { docId, key } = parsed;
    const tomb = eng.tombstones.get(docId);
    if (tomb === "dropped") return null;
    const known = eng.docs.get(docId);
    if (tomb === "forgotten") {
      // Tombstone and record change in one commit. The in-memory tombstone goes first; it returns if the commit fails.
      eng.tombstones.delete(docId);
      try {
        await eng.addDoc(newDocRecord(docId, key, "link", null, eng.topRank()), {
          deleteTombstones: [docId],
        });
      } catch (err) {
        eng.tombstones.set(docId, tomb);
        throw err;
      }
    } else if (!known) {
      await eng.addDoc(newDocRecord(docId, key, "link", null, eng.topRank()));
    } else if (known.origin === "label" || known.binUntil !== undefined) {
      const origin = known.origin === "label" ? "link" : known.origin;
      await eng.updateDocs([{ ...known, origin, binUntil: undefined }]);
    }
    return { id: docId };
  }

  // ---- folders and settings ----

  async createFolder(name: string): Promise<string> {
    const eng = this.#eng();
    const folder = { id: crypto.randomUUID(), name: bounded(name, MAX_LABEL_NAME, "folder name") };
    await eng.commitLocal({ putFolders: [folder] });
    this.#folders = [...this.#folders, folder];
    this.#rebuild(null);
    return folder.id;
  }

  async renameFolder(id: string, name: string): Promise<void> {
    const eng = this.#eng();
    const text = bounded(name, MAX_LABEL_NAME, "folder name");
    if (!this.#folders.some((f) => f.id === id)) throw new Error(`unknown folder ${id}`);
    const next = { id, name: text };
    await eng.commitLocal({ putFolders: [next] });
    this.#folders = this.#folders.map((f) => (f.id === id ? next : f));
    this.#rebuild(null);
  }

  /** Lists in the folder move out of it. */
  async deleteFolder(id: string): Promise<void> {
    const eng = this.#eng();
    const at = this.#folders.findIndex((f) => f.id === id);
    const folder = this.#folders[at];
    if (!folder) throw new Error(`unknown folder ${id}`);
    const affected = [...eng.docs.values()].filter((r) => r.kind === "list" && r.folder === id);
    this.#folders = this.#folders.toSpliced(at, 1);
    try {
      await eng.updateDocs(
        affected.map((r) => ({ ...r, folder: null })),
        { deleteFolders: [id] },
      );
    } catch (err) {
      // Only this change is taken back: other folders may have been created meanwhile.
      this.#folders = this.#folders.toSpliced(at, 0, folder);
      this.#rebuild(null);
      throw err;
    }
    this.#rebuild(null);
  }

  /**
   * Saves a new overview order. `ids` is the new order of some lists (one group in the overview): they trade
   * the rank values they hold, so lists outside `ids` keep their place. Equal ranks (records numbered by
   * `rankLists` next to ranked ones) cannot express an order, so then the group is renumbered `min..min+n-1`.
   * Nothing changes when an id is unknown.
   */
  async reorderLists(ids: string[]): Promise<void> {
    const eng = this.#eng();
    const recs = ids.map((id) => this.#list(id));
    if (new Set(ids).size !== ids.length) throw new Error("duplicate list in the new order");
    let ranks = recs.map((r) => r.rank).toSorted((a, b) => a - b);
    if (new Set(ranks).size !== ranks.length) ranks = ranks.map((_, i) => ranks[0]! + i);
    if (recs.every((r, i) => r.rank === ranks[i])) return;
    await eng.updateDocs(recs.map((r, i) => ({ ...r, rank: ranks[i]! })));
  }

  async setListFolder(listId: string, folderId: string | null): Promise<void> {
    const eng = this.#eng();
    const list = this.#list(listId);
    if (folderId !== null && !this.#folders.some((f) => f.id === folderId))
      throw new Error(`unknown folder ${folderId}`);
    await eng.updateDocs([{ ...list, folder: folderId }]);
  }

  async setDisplayName(name: string): Promise<void> {
    const eng = this.#eng();
    const displayName = bounded(name, MAX_OWNER, "display name");
    await eng.commitLocal({ settings: { displayName } });
    this.#displayName = displayName;
  }

  async setLargeView(on: boolean): Promise<void> {
    const eng = this.#eng();
    const before = this.#largeView;
    // Flip at once so a quick second tap reads the new value; commits stay in call order.
    this.#largeView = on;
    try {
      await eng.commitLocal({ settings: { largeView: on } });
    } catch (err) {
      if (this.#largeView === on) this.#largeView = before;
      throw err;
    }
  }

  async setBinDays(days: BinDays): Promise<void> {
    if (days !== 0 && days !== 7 && days !== 30) throw new RangeError("binDays must be 0, 7 or 30");
    const eng = this.#eng();
    const before = this.#binDays;
    // Flip at once, like `setLargeView`.
    this.#binDays = days;
    try {
      await eng.commitLocal({ settings: { binDays: days } });
    } catch (err) {
      if (this.#binDays === days) this.#binDays = before;
      throw err;
    }
  }

  async completeOnboarding(): Promise<void> {
    await this.#eng().commitLocal({ settings: { onboarded: true } });
    this.#onboarded = true;
  }

  /** Stops syncing, writes pending state, closes the database and gives up the lock. */
  async stop(): Promise<void> {
    if (this.#stopped) return;
    this.#stopped = true;
    this._detach();
    const parts = this.#parts;
    if (!parts) return;
    try {
      await this.#engine?.stop();
      await parts.store.close();
    } finally {
      await parts.release();
    }
  }

  // ---- internals ----

  #eng(): SyncEngine {
    if (!this.#engine || this.#stopped)
      throw new Error(this.#parts ? "Tomu is stopped" : "Tomu is blocked by another tab");
    return this.#engine;
  }

  #now(): number {
    return (this.#parts?.opts.now ?? Date.now)();
  }

  #list(id: string): DocRecord & { kind: "list" } {
    const rec = this.#eng().docs.get(id);
    if (rec?.kind !== "list") throw new Error(`unknown list ${id}`);
    return rec;
  }

  /** Op with the next logical timestamp; `rest` is checked against the shared schema before use. */
  #op(rest: Record<string, unknown> & { t: string }): Op {
    const eng = this.#eng();
    const { ts, c } = eng.clock.next();
    return { v: 1, c, ts, ...rest } as Op;
  }

  async #ops(docId: string, ops: Op[], extra?: Change): Promise<void> {
    checkOps(ops);
    await this.#eng().localOps(docId, ops, extra);
  }

  /**
   * Removes the private labels that turned out to be shared, from the device and from their lists, and remembers
   * which lists lose one without being in the shared label. Writes no ops: a list that was only privately under the
   * label must not reach everyone who has the link.
   */
  #settle(): void {
    const eng = this.#engine!;
    const gone = this.#privLabels.filter((l) => isSharedLabel(eng.docs.get(l.id)));
    if (gone.length === 0) return;
    const ids = new Set(gone.map((l) => l.id));
    const affected = [...eng.docs.values()].filter((r) => r.labels.some((l) => ids.has(l)));
    const lost = gone.flatMap((label) => {
      const doc = eng.docs.get(label.id);
      const members = doc?.kind === "label" ? labelMembers(doc.state) : null;
      return affected.flatMap((r) =>
        r.kind === "list" && r.labels.includes(label.id) && !members?.has(r.id)
          ? [{ list: r.state.title, label: label.name }]
          : [],
      );
    });
    this.#privLabels = this.#privLabels.filter((l) => !ids.has(l.id));
    this.#unassigned = [...this.#unassigned, ...lost];
    // A failed commit is not taken back here: the label stays shared whatever the disk says, and bringing it back
    // would settle it again at once, forever. What is still stored is settled at the next start.
    void eng
      .updateDocs(
        affected.map((r) => ({ ...r, labels: r.labels.filter((l) => !ids.has(l)) })),
        { deleteLabels: [...ids] },
      )
      .catch(() => console.warn("could not save the removal of a shared label"));
  }

  /** Rebuilds lists, labels and the views of `changed` lists as new objects (null: all views). */
  #rebuild(changed: ReadonlySet<string> | null): void {
    const eng = this.#engine;
    if (!eng) return;
    // Here, because every change of a label doc ends up here, and the start too: no label is ever shown twice.
    this.#settle();
    const privIds = new Set(this.#privLabels.map((l) => l.id));
    const labelsOfList = new Map<string, string[]>();
    const shared: LabelInfo[] = [];
    for (const rec of eng.docs.values()) {
      if (rec.kind !== "label" || !rec.state.initialized) continue;
      shared.push({
        id: rec.id,
        name: rec.state.name,
        shared: true,
        owner: rec.origin === "own" ? null : rec.state.owner,
      });
      for (const list of labelMembers(rec.state).keys()) {
        const ids = labelsOfList.get(list);
        if (ids) ids.push(rec.id);
        else labelsOfList.set(list, [rec.id]);
      }
    }
    const ranked: { rank: number; info: ListInfo }[] = [];
    const binned: ListInfo[] = [];
    const views = new Map(this.#views);
    const visible = new Set<string>();
    for (const rec of eng.docs.values()) {
      if (rec.kind !== "list" || !rec.state.initialized || rec.state.dropped) continue;
      visible.add(rec.id);
      const info: ListInfo = {
        id: rec.id,
        title: rec.state.title,
        labelIds: [...rec.labels.filter((l) => privIds.has(l)), ...(labelsOfList.get(rec.id) ?? [])],
        folderId: rec.folder,
        origin: rec.origin,
        binUntil: rec.binUntil ?? null,
      };
      if (info.binUntil === null) ranked.push({ rank: rec.rank, info });
      else binned.push(info);
      if (changed === null || changed.has(rec.id) || !views.has(rec.id))
        views.set(rec.id, listView(rec.state));
    }
    for (const id of [...views.keys()]) if (!visible.has(id)) views.delete(id);
    this.#lists = ranked.toSorted((a, b) => a.rank - b.rank).map((r) => r.info);
    this.#bin = binned.toSorted((a, b) => a.binUntil! - b.binUntil!);
    this.#labels = [
      ...this.#privLabels.map((l) => ({ id: l.id, name: l.name, shared: false, owner: null })),
      ...shared,
    ];
    this.#views = views;
    this.#rev++;
  }
}

/** Resolves the lock manager: null means no lock, undefined means `navigator.locks` when there is one. */
function lockManager(opts: TomuOptions): LockManager | null {
  if (opts.locks !== undefined) return opts.locks;
  return typeof navigator !== "undefined" && navigator.locks ? navigator.locks : null;
}

/**
 * Takes the lock `tomu` if available. Resolves with a release function (resolves once the lock is free again),
 * or null when another instance holds the lock.
 */
function acquire(locks: LockManager | null): Promise<(() => Promise<void>) | null> {
  if (locks === null) return Promise.resolve(async () => {});
  return new Promise((resolve, reject) => {
    const done: Promise<unknown> = locks.request(LOCK_NAME, { ifAvailable: true }, (lock) => {
      if (!lock) {
        resolve(null);
        return;
      }
      return new Promise<void>((free) => {
        resolve(() => {
          free();
          return done.then(
            () => undefined,
            () => undefined,
          );
        });
      });
    });
    done.catch(reject);
  });
}

/** Opens the local database, takes the tab lock and starts syncing. A second tab gets status "blocked". */
export async function startTomu(opts: TomuOptions): Promise<Tomu> {
  const release = await acquire(lockManager(opts));
  if (!release) return new Tomu(null);
  let store: LocalStore | null = null;
  let tomu: Tomu | null = null;
  try {
    store = await LocalStore.open(opts.dbName);
    tomu = new Tomu({ store, snapshot: await store.load(), opts, release });
    await tomu._start();
    return tomu;
  } catch (err) {
    tomu?._detach();
    await store?.close();
    await release();
    throw err;
  }
}
