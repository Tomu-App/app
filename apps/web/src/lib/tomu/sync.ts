import {
  Clock,
  decryptOp,
  encryptOp,
  importDocKey,
  MAX_SUBSCRIBE,
  type Envelope,
  type Op,
  type ServerMessage,
} from "@tomu/shared";
import { Connection, type Connect } from "./connection.ts";
import type { LocalStore } from "./db.ts";
import { applyToDoc, isDropped, newDocRecord, takeBackLabelOps } from "./docs.ts";
import { Pacer, SEND_BURST, SEND_RATE } from "./pacer.ts";
import { reconcile } from "./reconcile.ts";
import type { DeviceState, RestorePlan } from "./restore.ts";
import type { Change, DocRecord, Snapshot, SyncStatus, TombstoneKind } from "./types.ts";

/** Delay before changed state + lastSeq pairs are written to IndexedDB (one commit for all waiting docs). */
export const STATE_FLUSH_MS = 250;
/** Pause after a `rate_limited` error before unacked ops are sent again. */
export const RATE_LIMIT_WAIT_MS = 1_000;
/** Wait before an own doc whose `POST` failed is created again. */
export const CREATE_RETRY_MS = 60_000;
/** Wait before a foreign doc the server did not know is subscribed again. */
export const MISSING_RETRY_MS = 60_000;

export type EngineOptions = {
  store: LocalStore;
  snapshot: Snapshot;
  apiUrl: string;
  connect: Connect;
  fetch: typeof fetch;
  now?: () => number;
  backoff?: { baseMs: number; maxMs: number };
  onChange(ids: ReadonlySet<string>): void;
  onStatus(s: SyncStatus): void;
};

type Sequenced = Envelope & { seq: number };

/** The part of the device state that the engine does not hold. */
export type LocalState = Pick<DeviceState, "labels" | "folders"> & {
  settings: Omit<DeviceState["settings"], "clockLast">;
};

/**
 * In-memory mirror of an outbox row (FIFO order). `stored` is false until the row is committed to IndexedDB.
 * `link` is the list that a `link` op names.
 */
type Pending = { doc: string; env: Envelope; stored: boolean; link?: string };

const LIST_KEYS = [
  "putDocs",
  "deleteDocs",
  "addOutbox",
  "removeOutbox",
  "clearOutbox",
  "addTombstones",
  "deleteTombstones",
  "putLabels",
  "deleteLabels",
  "putFolders",
  "deleteFolders",
] as const;

/** Combines two changes into one commit: lists are concatenated, settings merged. */
function mergeChange(a: Change, b?: Change): Change {
  if (!b) return a;
  const out: Change = { ...a, ...b };
  for (const k of LIST_KEYS) {
    const x = a[k];
    const y = b[k];
    if (x && y) (out as Record<string, unknown[]>)[k] = [...x, ...y];
  }
  if (a.settings || b.settings) out.settings = { ...a.settings, ...b.settings };
  return out;
}

/** The fields of a record that only this device knows and `updateDocs` changes. */
type LocalFields = Pick<DocRecord, "origin" | "labels" | "folder" | "rank" | "binUntil">;

const localFields = ({ origin, labels, folder, rank, binUntil }: DocRecord): LocalFields => ({
  origin,
  labels,
  folder,
  rank,
  binUntil,
});

/** Takes back what changed `rec` from `before` to `after`. What was changed since then stays. */
function takeBack(rec: DocRecord, before: LocalFields, after: LocalFields): void {
  if (rec.origin === after.origin) rec.origin = before.origin;
  if (rec.folder === after.folder) rec.folder = before.folder;
  if (rec.rank === after.rank) rec.rank = before.rank;
  if (rec.binUntil === after.binUntil) {
    if (before.binUntil === undefined) delete rec.binUntil;
    else rec.binUntil = before.binUntil;
  }
  if (rec.labels === after.labels) {
    rec.labels = before.labels;
    return;
  }
  // Changed since: only what this change added goes, and what it removed comes back.
  const labels = rec.labels.filter((l) => before.labels.includes(l) || !after.labels.includes(l));
  before.labels.forEach((l, i) => {
    if (!after.labels.includes(l) && !labels.includes(l)) labels.splice(i, 0, l);
  });
  rec.labels = labels;
}

const chunks = <T>(items: T[]): T[][] => {
  const out: T[][] = [];
  for (let i = 0; i < items.length; i += MAX_SUBSCRIBE) out.push(items.slice(i, i + MAX_SUBSCRIBE));
  return out;
};

/**
 * Sync engine. Structure (for the send path to extend):
 * - Incoming server messages are processed strictly one after another (`inbox`), because decrypting is async
 *   and ops must be applied in arrival order.
 * - `handle()` dispatches by message type.
 * - Send side: the outbox (also kept in memory) is sent in FIFO order, paced, only while the socket is open and the
 *   open handler has subscribed (`ready`). `gen` counts connections: it changes synchronously when a socket drops, so
 *   a queued open handler of a dead socket is skipped.
 * - Doc records are mutated in place. State and lastSeq of a record always change in one synchronous block,
 *   so a snapshot taken at any later point is a consistent pair. They are written by `flush()`.
 * - Deletions and tombstones are committed immediately (`removeDoc`).
 */
export class SyncEngine {
  readonly docs = new Map<string, DocRecord>();
  readonly tombstones = new Map<string, TombstoneKind>();
  readonly clock: Clock;

  private readonly opts: EngineOptions;
  private readonly conn: Connection;
  private readonly keys = new Map<string, Promise<CryptoKey | null>>();
  /** Docs whose first catch-up on the current socket is not finished. Cleared on every (re)connect. */
  private readonly catchingUp = new Set<string>();
  /** Docs subscribed and not yet read to the head. Unlike `catchingUp` it is kept when the socket drops. */
  private readonly behind = new Set<string>();
  /** Docs with a changed state + lastSeq pair that is not written yet. */
  private readonly pending = new Set<string>();
  private flushTimer: ReturnType<typeof setTimeout> | null = null;
  private inbox: Promise<void> = Promise.resolve();
  private reconcileDue = false;
  /** Set by a restore: reconcile removes nothing until it has run on an open socket, with the labels caught up. */
  private removalsHeld = false;
  private started = false;
  /** Set by `stop()` once running local ops are done: the database closes next, so nothing may write any more. */
  private stopped = false;
  /** Local ops that are being encrypted or stored. `stop()` waits for them. */
  private readonly localRuns = new Set<Promise<void>>();
  /** The running restore, which never rejects. `stop()` waits for it too. */
  private restoring: Promise<unknown> = Promise.resolve();

  private outbox: Pending[];
  /** Op ids sent on the current connection (not yet acked). Reset on every close and open. */
  private readonly sent = new Set<string>();
  private readonly pacer: Pacer;
  /** Connection generation: bumped synchronously when a socket drops or the engine stops. */
  private gen = 0;
  /** The open handler of the current connection has run (subscribed); false while offline. */
  private ready = false;
  /** Sending is paused after `rate_limited`. */
  private paused = false;
  private creating = false;
  private lastStatus: SyncStatus | null = null;
  private pumpTimer: ReturnType<typeof setTimeout> | null = null;
  private rateTimer: ReturnType<typeof setTimeout> | null = null;
  private createTimer: ReturnType<typeof setTimeout> | null = null;
  private missingTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(opts: EngineOptions) {
    this.opts = opts;
    const s = opts.snapshot;
    for (const d of s.docs) this.docs.set(d.id, d);
    for (const [id, kind] of s.tombstones) this.tombstones.set(id, kind);
    this.clock = new Clock(s.settings.clientId, opts.now, s.settings.clockLast);
    this.outbox = s.outbox.map((e) => ({ doc: e.doc, env: e.env, stored: true }));
    this.pacer = new Pacer(SEND_RATE, SEND_BURST, () => (opts.now ?? Date.now)());
    this.conn = new Connection(
      {
        url: `${opts.apiUrl.replace(/^http/, "ws").replace(/\/+$/, "")}/api/ws`,
        connect: opts.connect,
        backoff: opts.backoff,
      },
      {
        open: () => {
          const gen = this.gen;
          this.run(() => {
            // The socket may have dropped while this handler waited in the queue.
            if (gen === this.gen) this.onOpen();
          });
        },
        message: (msg) => this.enqueue(msg),
        close: () => this.onClose(),
      },
    );
  }

  async start(): Promise<void> {
    if (this.started) return;
    this.started = true;
    this.emitStatus();
    await this.applyStoredOutbox();
    if (!this.started) return;
    this.scheduleMissing();
    this.conn.start();
  }

  /** Ops still in the outbox may be newer than the stored state snapshot: apply them (idempotent via `seen`). */
  private async applyStoredOutbox(): Promise<void> {
    const changed = new Set<string>();
    for (const e of [...this.outbox]) {
      const rec = this.docs.get(e.doc);
      if (!rec) continue;
      const key = await this.keyFor(rec);
      const plain = key ? await decryptOp(e.doc, key, e.env) : null;
      if (!plain) {
        console.warn(`undecryptable outbox entry skipped (doc ${e.doc})`);
        continue;
      }
      if (this.docs.get(e.doc) !== rec) continue;
      if (plain.op.t === "link") e.link = plain.op.list;
      applyToDoc(rec, plain.opId, plain.op);
      this.clock.observe(plain.op.ts);
      changed.add(e.doc);
    }
    for (const id of [...changed]) {
      const rec = this.docs.get(id);
      if (!rec) continue;
      // A local drop that was not finished before the app died: finish it, the drop op itself is still sent.
      if (isDropped(rec)) await this.dispose(rec, "dropped", changed, true);
      else this.markDirty(id);
    }
    if (changed.size > 0) this.opts.onChange(changed);
  }

  /** Stops the socket, lets running local ops finish and writes pending state. */
  async stop(): Promise<void> {
    this.started = false;
    this.disconnect();
    await this.restoring;
    while (this.localRuns.size > 0) await Promise.allSettled(this.localRuns);
    this.stopped = true;
    await this.flush();
    this.emitStatus();
  }

  /** Writes all pending state + lastSeq pairs (and the clock) now, after queued messages are processed. */
  async flush(): Promise<void> {
    await this.inbox;
    if (this.flushTimer) clearTimeout(this.flushTimer);
    this.flushTimer = null;
    if (this.pending.size === 0) return;
    const ids = [...this.pending];
    this.pending.clear();
    // Clone now so the written pair is exactly what exists at this moment.
    const putDocs = ids.flatMap((id) => {
      const rec = this.docs.get(id);
      return rec ? [structuredClone(rec)] : [];
    });
    try {
      await this.opts.store.commit({ putDocs, settings: { clockLast: this.clock.last } });
    } catch {
      console.warn("state flush failed");
      for (const id of ids) this.pending.add(id);
      this.scheduleFlush();
    }
  }

  /** Drops the socket and every timer that would talk to the server. `conn.start()` takes it up again. */
  private disconnect(): void {
    this.gen++;
    this.ready = false;
    this.resetSending();
    for (const t of [this.createTimer, this.missingTimer]) if (t) clearTimeout(t);
    this.createTimer = this.missingTimer = null;
    this.conn.stop();
    // Cleared in queue order: messages already queued must still see the catch-up state they arrived under.
    this.run(() => this.catchingUp.clear());
  }

  /** What a backup holds and a restore is planned against: the live records, to be read and not kept. */
  deviceState(local: LocalState): DeviceState {
    return {
      docs: [...this.docs.values()],
      outbox: this.outbox.map(({ doc, env }) => ({ doc, env })),
      tombstones: [...this.tombstones].map(([id, kind]) => ({ id, kind })),
      labels: local.labels,
      folders: local.folders,
      settings: { ...local.settings, clockLast: this.clock.last },
    };
  }

  /**
   * Applies a restore while nothing else changes: disconnects, waits for running ops and writes pending state, then
   * commits the change of `plan` in one go and takes it over in memory. When the commit fails, nothing changed.
   * The caller keeps new local changes away until this resolves. `applied` runs in the same synchronous block as the
   * memory update, so that nobody sees the docs without the labels, folders and settings.
   */
  async restore(
    plan: (device: DeviceState) => RestorePlan,
    host: { local(): LocalState; applied(change: RestorePlan["change"]): void },
  ): Promise<RestorePlan> {
    if (!this.started) throw new Error("sync engine is stopped");
    const run = this.runRestore(plan, host);
    this.restoring = run.catch(() => undefined);
    return run;
  }

  private async runRestore(
    plan: Parameters<SyncEngine["restore"]>[0],
    host: Parameters<SyncEngine["restore"]>[1],
  ): Promise<RestorePlan> {
    // Before anything queued runs: a restored label may be behind the file's, or half caught up.
    this.removalsHeld = true;
    this.disconnect();
    this.emitStatus();
    let result: RestorePlan;
    try {
      while (this.localRuns.size > 0) await Promise.allSettled(this.localRuns);
      await this.flush();
      result = plan(this.deviceState(host.local()));
      await this.opts.store.commit(result.change);
      this.adopt(result);
      host.applied(result.change);
    } finally {
      // `started` is false when `stop()` came meanwhile: the socket stays closed then.
      if (this.started) {
        this.conn.start();
        this.scheduleMissing();
      }
    }
    // The restored labels may name lists without a record: those are added now. Removing waits for the server.
    this.reconcileDue = true;
    this.run(async () => {
      const changed = new Set<string>();
      await this.maybeReconcile(changed);
      if (changed.size > 0) this.opts.onChange(changed);
    });
    await this.inbox;
    return result;
  }

  /** Brings memory up to the committed change of a restore. */
  private adopt({ change, stamps }: RestorePlan): void {
    // Whole records: the key may be another one than before.
    for (const rec of change.putDocs ?? []) {
      this.docs.set(rec.id, rec);
      this.keys.delete(rec.id);
    }
    for (const t of change.addTombstones ?? []) this.tombstones.set(t.id, t.kind);
    for (const id of change.deleteTombstones ?? []) this.tombstones.delete(id);
    for (const { doc, env, link } of change.addOutbox ?? [])
      this.outbox.push({ doc, env, link, stored: true });
    for (const ts of stamps) this.clock.observe(ts);
    // A `POST` still in flight may write its old record over the restored one: write them once more.
    for (const rec of change.putDocs ?? []) this.markDirty(rec.id);
  }

  docStatus(id: string): "loading" | "missing" | "list" | "label" | "gone" | "removed" {
    const tomb = this.tombstones.get(id);
    if (tomb) return tomb === "forgotten" ? "removed" : "gone";
    const rec = this.docs.get(id);
    if (!rec || rec.missing) return "missing";
    if (rec.kind === "list") return "list";
    if (rec.kind === "label") return "label";
    return "loading";
  }

  /** False while a catch-up of the doc is under way or was cut off. */
  isCaughtUp(id: string): boolean {
    return !this.behind.has(id);
  }

  // ---- local changes ----

  /** Stores a new or opened doc. Own docs are created on the server first (POST), others are subscribed. */
  async addDoc(rec: DocRecord, extra?: Change): Promise<void> {
    const before = this.docs.get(rec.id);
    this.docs.set(rec.id, rec);
    try {
      await this.opts.store.commit(mergeChange({ putDocs: [structuredClone(rec)] }, extra));
    } catch (err) {
      // Not stored: memory must not keep a record the database does not have.
      if (this.docs.get(rec.id) === rec) {
        if (before) this.docs.set(rec.id, before);
        else this.docs.delete(rec.id);
      }
      throw err;
    }
    this.opts.onChange(new Set([rec.id]));
    this.run(() => {
      if (!this.ready || this.docs.get(rec.id) !== rec) return;
      if (rec.created) {
        this.subscribeDocs([rec]);
        this.pump();
      } else {
        void this.createDocs();
      }
    });
    this.emitStatus();
  }

  /**
   * Applies local ops at once, stores them in the outbox (together with `extra`, in one commit) and sends them.
   * Encrypting comes first (async, may throw for an invalid or too large op): nothing changes then.
   * When the commit fails, the ops stay and are sent all the same: an unsaved op is better than a lost one. With
   * `takeBack` (label docs, no `unlink`) they are removed again, for a caller that undoes its whole change.
   */
  async localOps(docId: string, ops: Op[], extra?: Change, opts?: { takeBack?: boolean }): Promise<void> {
    if (this.stopped) throw new Error("sync engine is stopped");
    const run = this.runLocalOps(docId, ops, extra, opts?.takeBack);
    this.localRuns.add(run);
    try {
      await run;
    } finally {
      this.localRuns.delete(run);
    }
  }

  private async runLocalOps(docId: string, ops: Op[], extra?: Change, takeBack?: boolean): Promise<void> {
    const rec = this.docs.get(docId);
    if (!rec) throw new Error(`unknown document ${docId}`);
    if (rec.full) throw new Error(`document ${docId} is full`);
    const key = await this.keyFor(rec);
    if (!key) throw new Error(`document ${docId} has no usable key`);
    const envs: Envelope[] = [];
    for (const o of ops) envs.push(await encryptOp(docId, key, o));
    if (this.docs.get(docId) !== rec) return;
    // From here on synchronous, so no other change can interleave.
    const before = takeBack && rec.kind === "label" ? structuredClone(rec.state) : null;
    const rows: Pending[] = [];
    envs.forEach((env, i) => {
      const o = ops[i]!;
      applyToDoc(rec, env.id, o);
      this.clock.observe(o.ts);
      rows.push({ doc: docId, env, stored: false, link: o.t === "link" ? o.list : undefined });
    });
    this.outbox.push(...rows);
    this.markDirty(docId);
    this.emitStatus();
    try {
      await this.opts.store.commit(
        mergeChange({ addOutbox: rows.map((r) => ({ doc: r.doc, env: r.env })) }, extra),
      );
    } catch (err) {
      if (before && rec.kind === "label") {
        // Not sent yet: `stored` is still false.
        this.outbox = this.outbox.filter((e) => !rows.includes(e));
        const own = new Set(this.outbox.filter((e) => e.doc === docId).map((e) => e.env.id));
        if (takeBackLabelOps(rec.state, before, new Set(rows.map((r) => r.env.id)), own)) this.refetch(rec);
        // The state may have been written meanwhile, with these ops.
        this.markDirty(docId);
        this.emitStatus();
      }
      throw err;
    } finally {
      // Sending an unsaved op beats losing it; it is only held back until the commit has settled.
      for (const r of rows) r.stored = true;
    }
    this.opts.onChange(new Set([docId]));
    this.pump();
    if (rec.kind === "label") {
      // A local link or unlink changes which lists exist: check again, through the queue so the catch-up gate applies.
      this.reconcileDue = true;
      this.run(async () => {
        const changed = new Set<string>();
        await this.maybeReconcile(changed);
        if (changed.size > 0) this.opts.onChange(changed);
      });
    }
  }

  /** Fetches every op of the doc again. Queued, so that a message being processed cannot move lastSeq up after it. */
  private refetch(rec: DocRecord): void {
    this.run(() => {
      if (this.docs.get(rec.id) !== rec) return;
      rec.lastSeq = 0;
      this.markDirty(rec.id);
      if (this.ready) this.subscribeDocs([rec]);
    });
  }

  /**
   * Deletes the record and unsubscribes. The outbox entries stay, so that a `drop` still goes out
   * (entries of docs without a record are sent as well).
   */
  async removeDoc(id: string, opts: { tombstone: TombstoneKind | null }): Promise<void> {
    const rec = this.docs.get(id);
    const changed = new Set<string>();
    if (rec) {
      await this.dispose(rec, opts.tombstone, changed, true);
    } else if (opts.tombstone) {
      this.tombstones.set(id, opts.tombstone);
      await this.opts.store.commit({ addTombstones: [{ id, kind: opts.tombstone }] });
    }
    this.opts.onChange(new Set([id]));
    this.emitStatus();
  }

  /** A rank above every record, so a list that just arrived sits at the top of the overview (0 without records). */
  topRank(): number {
    let min = 0;
    let any = false;
    for (const r of this.docs.values()) {
      if (!any || r.rank < min) min = r.rank;
      any = true;
    }
    return any ? min - 1 : 0;
  }

  /**
   * Updates local fields (origin, labels, folder, rank, binUntil) of docs; server-driven state stays as it is.
   * When the commit fails, the fields are what they were before.
   */
  async updateDocs(recs: DocRecord[], extra?: Change): Promise<void> {
    const live: DocRecord[] = [];
    const changes: { rec: DocRecord; before: LocalFields; after: LocalFields }[] = [];
    for (const r of recs) {
      const rec = this.docs.get(r.id);
      if (!rec) continue;
      const before = localFields(rec);
      rec.origin = r.origin;
      rec.labels = [...r.labels];
      rec.folder = r.folder;
      rec.rank = r.rank;
      if (r.binUntil === undefined) delete rec.binUntil;
      else rec.binUntil = r.binUntil;
      live.push(rec);
      changes.push({ rec, before, after: localFields(rec) });
    }
    const ids = new Set(live.map((r) => r.id));
    try {
      await this.opts.store.commit(mergeChange({ putDocs: live.map((r) => structuredClone(r)) }, extra));
    } catch (err) {
      for (const { rec, before, after } of changes) {
        takeBack(rec, before, after);
        // The whole record may have been written meanwhile, with the values that failed.
        this.markDirty(rec.id);
      }
      if (live.length > 0) this.opts.onChange(ids);
      throw err;
    }
    if (live.length > 0) this.opts.onChange(ids);
  }

  /** Commits local-only data (folders, labels, settings) that does not touch docs or the outbox. */
  async commitLocal(change: Change): Promise<void> {
    await this.opts.store.commit(change);
  }

  /** Skips a pending reconnect wait, or checks that an open socket still works. See `Connection.nudge`. */
  nudge(): void {
    this.conn.nudge();
  }

  // ---- connection ----

  private onOpen(): void {
    this.resetSending();
    this.catchingUp.clear();
    this.ready = true;
    this.subscribeDocs([...this.docs.values()].filter((r) => r.created && !r.missing));
    this.scheduleMissing();
    void this.createDocs();
    this.pump();
  }

  /** Runs synchronously when a socket that was open drops, so status and sending state never lag behind the queue. */
  private onClose(): void {
    this.gen++;
    this.ready = false;
    this.resetSending();
    this.emitStatus();
    this.run(() => this.catchingUp.clear());
  }

  /** Subscribes docs from their lastSeq and marks them as catching up. */
  private subscribeDocs(recs: DocRecord[]): void {
    for (const r of recs) {
      this.catchingUp.add(r.id);
      this.behind.add(r.id);
    }
    for (const part of chunks(recs)) {
      this.conn.send({ type: "subscribe", docs: part.map((r) => ({ doc: r.id, since: r.lastSeq })) });
    }
  }

  // ---- receiving ----

  private enqueue(msg: ServerMessage): void {
    this.run(() => this.handle(msg));
  }

  /** Open, close, stop and messages share one serial queue, so `catchingUp` changes in arrival order. */
  private run(fn: () => void | Promise<void>): void {
    this.inbox = this.inbox
      .then(fn)
      .catch(() => console.warn("failed to process message"))
      .then(() => this.emitStatus())
      .catch(() => console.warn("status callback failed"));
  }

  private async handle(msg: ServerMessage): Promise<void> {
    switch (msg.type) {
      case "ops":
        await this.receive(msg.doc, msg.ops, msg.head);
        break;
      case "op":
        await this.receive(msg.doc, [{ ...msg.op, seq: msg.seq }], null);
        break;
      case "ack":
        await this.onAck(msg.doc, msg.id, msg.seq);
        break;
      case "error":
        await this.onError(msg.doc, msg.code);
        break;
      default:
        break;
    }
  }

  /**
   * An ack moves lastSeq only for a doc that is not catching up. Once caught up, the server has sent all older
   * foreign ops before the ack on this socket. During catch-up the page still to come contains our own op anyway,
   * and jumping ahead would skip foreign ops with a smaller seq for good.
   */
  private async onAck(doc: string, id: string, seq: number): Promise<void> {
    const rec = this.docs.get(doc);
    if (rec && !this.catchingUp.has(doc) && seq > rec.lastSeq) {
      rec.lastSeq = seq;
      this.markDirty(doc);
    }
    const i = this.outbox.findIndex((e) => e.doc === doc && e.env.id === id);
    if (i < 0) return;
    this.outbox.splice(i, 1);
    this.sent.delete(id);
    await this.opts.store.commit({ removeOutbox: [{ doc, id }] });
  }

  private async onError(
    doc: string | undefined,
    code: "too_large" | "rate_limited" | "not_found" | "invalid",
  ): Promise<void> {
    console.warn(`server error ${code}${doc ? ` (doc ${doc})` : ""}`);
    if (code === "rate_limited") {
      this.paused = true;
      if (this.pumpTimer) clearTimeout(this.pumpTimer);
      this.pumpTimer = null;
      if (!this.rateTimer) {
        this.rateTimer = setTimeout(() => {
          this.rateTimer = null;
          this.paused = false;
          this.sent.clear(); // unacked ops may have been dropped by the server: send them all again
          this.pump();
        }, RATE_LIMIT_WAIT_MS);
      }
      return;
    }
    if (!doc) return;
    const rec = this.docs.get(doc);
    const changed = new Set<string>();
    if (code === "too_large") {
      // Only a full doc can cause this: its pending ops can never be accepted.
      this.dropOutbox(doc);
      if (rec) rec.full = true;
      await this.opts.store.commit({ putDocs: rec ? [structuredClone(rec)] : [], clearOutbox: [doc] });
      if (rec) changed.add(doc);
    } else if (code === "not_found") {
      // The answer to the subscribe is this error, so the doc is done catching up (it must not block the label gate).
      this.catchingUp.delete(doc);
      this.behind.delete(doc);
      if (!rec) {
        this.dropOutbox(doc);
        await this.opts.store.commit({ clearOutbox: [doc] });
      } else if (rec.origin === "own") {
        // The server does not have our doc (e.g. creation was rate limited earlier): create it again and resend.
        rec.created = false;
        rec.lastSeq = 0;
        for (const e of this.outbox) if (e.doc === doc) this.sent.delete(e.env.id);
        this.markDirty(doc);
        void this.createDocs();
      } else {
        rec.missing = true;
        this.markDirty(doc);
        this.scheduleMissing();
      }
      changed.add(doc);
      await this.maybeReconcile(changed);
    }
    if (changed.size > 0) this.opts.onChange(changed);
  }

  /** Forgets the outbox entries of a doc in memory (the caller clears them in the store). */
  private dropOutbox(doc: string): void {
    for (const e of this.outbox) if (e.doc === doc) this.sent.delete(e.env.id);
    this.outbox = this.outbox.filter((e) => e.doc !== doc);
  }

  private async receive(docId: string, ops: Sequenced[], head: number | null): Promise<void> {
    const rec = this.docs.get(docId);
    if (!rec) return;
    if (rec.missing) {
      // The server knows the doc now.
      rec.missing = false;
      this.markDirty(docId);
    }
    const key = await this.keyFor(rec);
    const changed = new Set<string>();
    for (const e of ops) {
      const plain = key ? await decryptOp(docId, key, { id: e.id, n: e.n, c: e.c }) : null;
      // The doc may have been removed while decrypting.
      if (this.docs.get(docId) !== rec) return;
      if (plain) {
        applyToDoc(rec, plain.opId, plain.op);
        this.clock.observe(plain.op.ts);
        changed.add(docId);
      } else {
        console.warn(`undecryptable op skipped (doc ${docId}, seq ${e.seq})`);
      }
      // Skipped ops advance lastSeq too, so they are not fetched again forever.
      if (e.seq > rec.lastSeq) rec.lastSeq = e.seq;
      this.markDirty(docId);
    }
    const label = rec.kind === "label";
    if (head !== null) {
      const last = ops.at(-1);
      if (!last || last.seq >= head) {
        if (this.catchingUp.delete(docId) && label) this.reconcileDue = true;
        // Also without new ops: whoever waits for this label to be complete has to hear of it.
        if (this.behind.delete(docId) && label) changed.add(docId);
      }
    }
    if (label && changed.size > 0) this.reconcileDue = true;
    if (isDropped(rec)) await this.dispose(rec, "dropped", changed, false);
    await this.maybeReconcile(changed);
    if (changed.size > 0) this.opts.onChange(changed);
  }

  private async maybeReconcile(changed: Set<string>): Promise<void> {
    if (!this.reconcileDue) return;
    for (const id of this.catchingUp) if (this.docs.get(id)?.kind === "label") return;
    // Offline after a restore the labels pass the gate above without having caught up.
    if (this.ready) this.removalsHeld = false;
    // Still due while removals are held, so a later run does them.
    this.reconcileDue = this.removalsHeld;
    const { add, remove } = reconcile(this.docs.values(), this.tombstones);
    const putDocs: DocRecord[] = [];
    for (const a of add) {
      const rec = newDocRecord(a.id, a.key, "label", null, this.topRank());
      this.docs.set(a.id, rec);
      this.catchingUp.add(a.id);
      this.behind.add(a.id);
      putDocs.push(structuredClone(rec));
      changed.add(a.id);
    }
    if (putDocs.length > 0) {
      await this.opts.store.commit({ putDocs });
      for (const part of chunks(add)) {
        this.conn.send({ type: "subscribe", docs: part.map((a) => ({ doc: a.id, since: 0 })) });
      }
    }
    for (const id of this.removalsHeld ? [] : remove) {
      const rec = this.docs.get(id);
      // The list disappears locally (spec), but unsent edits stay in the outbox: pump sends entries of docs
      // without a record, so e.g. an offline edit still reaches the other members. Acks remove them.
      // A binned list that leaves its last label is forgotten (tombstone kind "forgotten"): it leaves the bin too.
      if (rec) await this.dispose(rec, rec.binUntil !== undefined ? "forgotten" : null, changed, true);
    }
  }

  /**
   * Deletes the record and its local data at once and stops its subscription; `drop` also leaves a tombstone.
   * `keepOutbox` leaves the doc's outbox entries so that they (e.g. a `drop`) are still sent.
   */
  private async dispose(
    rec: DocRecord,
    tombstone: TombstoneKind | null,
    changed: Set<string>,
    keepOutbox: boolean,
  ): Promise<void> {
    const id = rec.id;
    this.docs.delete(id);
    this.keys.delete(id);
    this.pending.delete(id);
    this.catchingUp.delete(id);
    this.behind.delete(id);
    if (tombstone) this.tombstones.set(id, tombstone);
    changed.add(id);
    const change: Change = { deleteDocs: [id] };
    // An own doc the server never had: nothing to tell it, so its queued ops go too.
    if (!keepOutbox || !rec.created) {
      change.clearOutbox = [id];
      this.dropOutbox(id);
    }
    // A link that waited for this list to be created can go now.
    if (!rec.created) this.pump();
    if (tombstone) change.addTombstones = [{ id, kind: tombstone }];
    this.conn.send({ type: "unsubscribe", docs: [id] });
    await this.opts.store.commit(change);
  }

  private keyFor(rec: DocRecord): Promise<CryptoKey | null> {
    let k = this.keys.get(rec.id);
    if (!k) {
      k = importDocKey(rec.key).catch(() => null);
      this.keys.set(rec.id, k);
    }
    return k;
  }

  // ---- sending ----

  private resetSending(): void {
    this.sent.clear();
    this.paused = false;
    for (const t of [this.pumpTimer, this.rateTimer]) if (t) clearTimeout(t);
    this.pumpTimer = this.rateTimer = null;
  }

  /** Sends outbox entries in FIFO order until the pacer runs dry; then waits for the next token. */
  private pump(): void {
    if (!this.ready || this.paused || !this.conn.isOpen) return;
    if (this.pumpTimer) clearTimeout(this.pumpTimer);
    this.pumpTimer = null;
    for (const e of this.outbox) {
      if (!e.stored || this.sent.has(e.env.id)) continue;
      const rec = this.docs.get(e.doc);
      if (rec && (!rec.created || rec.full)) continue;
      // Others would subscribe a list the server does not have yet, and try again only much later. The link may be
      // overtaken by later ops of its label: they merge in any order.
      if (e.link !== undefined && this.docs.get(e.link)?.created === false) continue;
      if (!this.pacer.take()) {
        this.pumpTimer = setTimeout(() => {
          this.pumpTimer = null;
          this.pump();
        }, this.pacer.waitMs());
        return;
      }
      if (!this.conn.send({ type: "op", doc: e.doc, op: e.env })) return;
      this.sent.add(e.env.id);
    }
  }

  /** Creates own docs on the server one after another; ops of a doc wait until it exists. */
  private async createDocs(): Promise<void> {
    if (this.creating) return;
    this.creating = true;
    // Refused by the server in this run: passed over, so that the docs after them are still created.
    const refused = new Set<string>();
    let failed = false;
    try {
      while (this.ready && this.started) {
        const rec = [...this.docs.values()].find(
          (r) => r.origin === "own" && !r.created && !refused.has(r.id),
        );
        if (!rec) break;
        const attempt = this.gen;
        let status: number | null = null;
        try {
          const post = this.opts.fetch; // called unbound: a fetch with a foreign `this` throws in browsers
          const url = `${this.opts.apiUrl.replace(/\/+$/, "")}/api/docs/${rec.id}`;
          status = (await post(url, { method: "POST" })).status;
        } catch {
          // network error: handled like any other failure below
        }
        if (!this.started) return;
        if (status !== 201 && status !== 409) {
          console.warn(`doc creation failed (doc ${rec.id}, ${status ?? "network"})`);
          // The request belongs to a connection that is gone: its failure says nothing about this one, and the
          // open handler of this one found us busy.
          if (attempt !== this.gen) continue;
          failed = true;
          // No answer, or the rate limit of this address: the next doc would fare no better.
          if (status === null || status === 429) break;
          refused.add(rec.id);
          continue;
        }
        if (this.docs.get(rec.id) !== rec) continue;
        rec.created = true;
        try {
          await this.opts.store.commit({ putDocs: [structuredClone(rec)] });
        } catch {
          console.warn(`could not save created doc ${rec.id}`);
          this.markDirty(rec.id);
        }
        // In the queue, so catchingUp and the socket state are seen in arrival order.
        this.run(() => {
          if (!this.ready || this.docs.get(rec.id) !== rec) return;
          this.subscribeDocs([{ ...rec, lastSeq: 0 }]);
          this.pump();
        });
      }
    } finally {
      this.creating = false;
    }
    // Only now: a timer that fires while the run is still busy does nothing. None after stop().
    if (failed && this.started) this.scheduleCreateRetry();
  }

  private scheduleCreateRetry(): void {
    if (this.createTimer) return;
    this.createTimer = setTimeout(() => {
      this.createTimer = null;
      void this.createDocs();
    }, CREATE_RETRY_MS);
  }

  /** Foreign docs the server did not know are subscribed again later (the creator may have been offline). */
  private scheduleMissing(): void {
    if (this.missingTimer || !this.started) return;
    if (![...this.docs.values()].some((r) => r.missing)) return;
    this.missingTimer = setTimeout(() => {
      this.missingTimer = null;
      const gen = this.gen;
      this.run(() => {
        if (gen !== this.gen || !this.ready) {
          this.scheduleMissing();
          return;
        }
        // `missing` stays set until the server answers with ops; not_found sets the next retry.
        this.subscribeDocs([...this.docs.values()].filter((r) => r.missing));
      });
    }, MISSING_RETRY_MS);
  }

  // ---- status ----

  private emitStatus(): void {
    let s: SyncStatus = "offline";
    if (this.started && this.ready && this.conn.isOpen) {
      const creating = [...this.docs.values()].some((r) => r.origin === "own" && !r.created);
      s = this.catchingUp.size > 0 || this.outbox.length > 0 || creating ? "syncing" : "synced";
    }
    if (s === this.lastStatus) return;
    this.lastStatus = s;
    // Called from public methods and socket handlers too: a throwing callback must not break them.
    try {
      this.opts.onStatus(s);
    } catch {
      console.warn("status callback failed");
    }
  }

  // ---- persistence ----

  /** Has `flush()` write the record again. */
  markDirty(id: string): void {
    this.pending.add(id);
    this.scheduleFlush();
  }

  private scheduleFlush(): void {
    if (this.flushTimer || this.stopped) return;
    this.flushTimer = setTimeout(() => {
      this.flushTimer = null;
      void this.flush();
    }, STATE_FLUSH_MS);
  }
}
