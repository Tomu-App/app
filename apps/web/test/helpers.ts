import {
  decryptOp,
  emptyListState,
  encryptOp,
  importDocKey,
  newDocKey,
  toBase64Url,
  type ClientMessage,
  type Envelope,
  type Op,
} from "@tomu/shared";
import type { Connect } from "../src/lib/tomu/connection.ts";
import { LocalStore } from "../src/lib/tomu/db.ts";
import { applyToDoc, newDocRecord } from "../src/lib/tomu/docs.ts";
import { SyncEngine, type EngineOptions } from "../src/lib/tomu/sync.ts";
import { startTomu, type Tomu, type TomuOptions } from "../src/lib/tomu/tomu.svelte.ts";
import type { DocRecord, Origin } from "../src/lib/tomu/types.ts";

export const TEST_KEY = newDocKey();

let dbCounter = 0;
/** Unique database name per call. */
export const freshDbName = (): string => `tomu-test-${Date.now()}-${dbCounter++}`;

/** Valid list record with an empty state. */
export const listDoc = (id: string, origin: Origin = "own", key: string = TEST_KEY): DocRecord => ({
  id,
  key,
  origin,
  created: true,
  missing: false,
  full: false,
  lastSeq: 0,
  labels: [],
  folder: null,
  rank: 0,
  kind: "list",
  state: emptyListState(),
});

/** Valid client id used by the op builders. */
export const C = "c".repeat(22);

/** Valid 22-char id (doc id, op id) derived from a short label. */
export const id22 = (seed: string): string => seed.padEnd(22, "_").slice(0, 22);

/** Valid 43-char doc key derived from a short label. */
export const key43 = (seed: string): string => seed.padEnd(43, "_").slice(0, 43);

/** Op builder: fills `v`, `c` and `ts`; the caller supplies the rest (validated by the shared schemas when applied). */
export const op = (rest: Record<string, unknown> & { t: string }, ts = 1): Op =>
  ({ v: 1, c: C, ts, ...rest }) as Op;

/** Label record built from an init op and one link op per member ([listId, listKey]). */
export const labelDoc = (
  id: string,
  members: [string, string][],
  origin: Origin = "link",
  key: string = TEST_KEY,
): DocRecord => {
  const rec = newDocRecord(id, key, origin, null);
  applyToDoc(rec, id22("init"), op({ t: "init", kind: "label" }));
  members.forEach(([list, k], i) =>
    applyToDoc(rec, id22(`link${i}`), op({ t: "link", list, key: k }, i + 2)),
  );
  return rec;
};

/** Valid envelope whose 22-char id is derived from the seed. */
export const env = (seed: string): Envelope => {
  const id = toBase64Url(new TextEncoder().encode(seed.padEnd(16, "_").slice(0, 16)));
  return { id, n: "A".repeat(16), c: "A".repeat(22) };
};

/** Minimal stand-in for the browser WebSocket: the subset Connection uses. */
export class FakeWs {
  readyState = 0;
  closed = false;
  /** When true, close() does not fire onclose (half-open socket). */
  silentClose = false;
  sent: ClientMessage[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((ev: { data: unknown }) => void) | null = null;
  onclose: (() => void) | null = null;

  send(data: string): void {
    this.sent.push(JSON.parse(data) as ClientMessage);
  }
  /** Client-initiated close. */
  close(): void {
    if (this.silentClose) {
      this.closed = true;
      return;
    }
    this.shut();
  }
  /** Test: connection established. */
  open(): void {
    this.readyState = 1;
    this.onopen?.();
  }
  /** Test: server sends a message (objects are JSON-encoded, strings go through as-is). */
  receive(msg: unknown): void {
    this.onmessage?.({ data: typeof msg === "string" ? msg : JSON.stringify(msg) });
  }
  /** Test: server closes the connection. */
  drop(): void {
    this.shut();
  }
  private shut(): void {
    this.closed = true;
    this.readyState = 3;
    this.onclose?.();
  }
}

export type FakeSocket = { connect: Connect; sockets: FakeWs[]; last(): FakeWs };

export const fakeSocket = (opts: { silentClose?: boolean } = {}): FakeSocket => {
  const sockets: FakeWs[] = [];
  return {
    sockets,
    connect: () => {
      const ws = new FakeWs();
      ws.silentClose = opts.silentClose ?? false;
      sockets.push(ws);
      return ws as unknown as WebSocket;
    },
    last: () => {
      const ws = sockets.at(-1);
      if (!ws) throw new Error("no socket yet");
      return ws;
    },
  };
};

export const fakeClock = (start: number): { now(): number; advance(ms: number): void } => {
  let t = start;
  return { now: () => t, advance: (ms) => void (t += ms) };
};

/** Encrypts ops into server-side sequenced envelopes; `ops` are [opId, op] pairs, seq counts up from firstSeq. */
export const encrypted = async (
  docId: string,
  key: string,
  ops: [opId: string, op: Op][],
  firstSeq = 1,
): Promise<{ seq: number; id: string; n: string; c: string }[]> => {
  const k = await importDocKey(key);
  const out: { seq: number; id: string; n: string; c: string }[] = [];
  for (const [i, [opId, o]] of ops.entries()) {
    const e = await encryptOp(docId, k, o, { opId });
    out.push({ seq: firstSeq + i, ...e });
  }
  return out;
};

export type FakeFetch = {
  fetch: typeof fetch;
  /** One entry per call: `METHOD url`. */
  calls: string[];
  /** Sets the answer for all following calls (default 201): an HTTP status, or "network" for a rejected fetch. */
  respond(status: number | "network"): void;
  /** The next call hangs until the returned function answers it. */
  hold(): (status: number | "network") => void;
};

export const fakeFetch = (): FakeFetch => {
  let mode: number | "network" = 201;
  let held: Promise<number | "network"> | null = null;
  const calls: string[] = [];
  const f = async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    calls.push(`${init?.method ?? "GET"} ${String(input)}`);
    const pending = held;
    held = null;
    const status = pending ? await pending : mode;
    if (status === "network") throw new TypeError("network error");
    return new Response(null, { status });
  };
  return {
    fetch: f as typeof fetch,
    calls,
    respond: (s) => void (mode = s),
    hold: () => {
      let answer!: (status: number | "network") => void;
      held = new Promise((resolve) => (answer = resolve));
      return answer;
    },
  };
};

export type StartEngineOptions = Partial<EngineOptions> & {
  docs?: DocRecord[];
  dbName?: string;
  /** Open the first socket right away (default true). */
  autoOpen?: boolean;
};

/** Fresh (or given) store, engine started on a fake socket that is opened right away. */
export const startEngine = async (
  opts: StartEngineOptions = {},
): Promise<{
  engine: SyncEngine;
  store: LocalStore;
  ws: () => FakeWs;
  sock: FakeSocket;
  changes: string[][];
}> => {
  const store = opts.store ?? (await LocalStore.open(opts.dbName ?? freshDbName()));
  if (opts.docs?.length) await store.commit({ putDocs: opts.docs });
  const sock = fakeSocket();
  const changes: string[][] = [];
  const engine = new SyncEngine({
    store,
    snapshot: opts.snapshot ?? (await store.load()),
    apiUrl: opts.apiUrl ?? "http://example.test",
    connect: opts.connect ?? sock.connect,
    fetch: opts.fetch ?? (() => Promise.reject(new Error("no network in tests"))),
    now: opts.now,
    backoff: opts.backoff,
    onChange: (ids) => {
      changes.push([...ids]);
      opts.onChange?.(ids);
    },
    onStatus: (s) => opts.onStatus?.(s),
  });
  await engine.start();
  if (opts.autoOpen ?? true) {
    sock.last().open();
    await engine.flush(); // lets the queued open handler subscribe
  }
  return { engine, store, ws: () => sock.last(), sock, changes };
};

/** Options for a Tomu that never reaches a server: its socket never opens, no lock, no online events. */
export const offlineOpts = (opts: Partial<TomuOptions> = {}): TomuOptions => ({
  apiUrl: "http://example.test",
  dbName: freshDbName(),
  connect: fakeSocket().connect,
  fetch: () => Promise.reject(new Error("no network in tests")),
  locks: null,
  online: null,
  visibility: null,
  ...opts,
});

/** Tomu on a fresh database whose socket never opens. */
export const offlineTomu = (opts: Partial<TomuOptions> = {}): Promise<Tomu> => startTomu(offlineOpts(opts));

/** `navigator.locks` stand-in: a held name makes `request(name, { ifAvailable: true }, cb)` call `cb(null)`. */
export const fakeLocks = (): LockManager => {
  const held = new Set<string>();
  const request = async (
    name: string,
    _options: unknown,
    cb: (lock: unknown) => unknown,
  ): Promise<unknown> => {
    if (held.has(name)) return cb(null);
    held.add(name);
    try {
      return await cb({ name });
    } finally {
      held.delete(name);
    }
  };
  return { request } as unknown as LockManager;
};

/** All outbox entries of a database, decrypted: [docId, opId, op] in send order. Opens its own connection. */
export const outboxOf = async (
  dbName: string,
  keys: Record<string, string>,
): Promise<{ doc: string; opId: string; op: Op }[]> => {
  const store = await LocalStore.open(dbName);
  try {
    const snap = await store.load();
    const out: { doc: string; opId: string; op: Op }[] = [];
    for (const e of snap.outbox) {
      const key = keys[e.doc] ?? snap.docs.find((d) => d.id === e.doc)?.key;
      if (!key) throw new Error(`no key for ${e.doc}`);
      const plain = await decryptOp(e.doc, await importDocKey(key), e.env);
      if (!plain) throw new Error("undecryptable outbox entry");
      out.push({ doc: e.doc, opId: plain.opId, op: plain.op });
    }
    return out;
  } finally {
    await store.close();
  }
};

/** Adds one entry per text, in order (each `addItem` makes exactly one entry), and returns their ids. */
export async function addAll(t: Tomu, listId: string, ...texts: string[]): Promise<string[]> {
  const ids: string[] = [];
  for (const text of texts) ids.push((await t.addItem(listId, text))!);
  return ids;
}
