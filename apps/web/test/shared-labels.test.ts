// @vitest-environment jsdom
import { buildLink, DOC_KEY_RE, newDocId, newDocKey, parseLink } from "@tomu/shared";
import { expect, onTestFinished, test, vi } from "vitest";
import { LocalStore } from "../src/lib/tomu/db.ts";
import { newDocRecord } from "../src/lib/tomu/docs.ts";
import { isSharedLabel, labelKey } from "../src/lib/tomu/shared-labels.ts";
import { STATE_FLUSH_MS } from "../src/lib/tomu/sync.ts";
import { startTomu } from "../src/lib/tomu/tomu.svelte.ts";
import type { DocRecord, LocalLabel, Snapshot } from "../src/lib/tomu/types.ts";
import {
  encrypted,
  fakeFetch,
  fakeSocket,
  id22,
  labelDoc,
  listDoc,
  offlineOpts,
  op,
  outboxOf,
  TEST_KEY,
} from "./helpers.ts";

async function stored(dbName: string): Promise<Snapshot> {
  const store = await LocalStore.open(dbName);
  try {
    return await store.load();
  } finally {
    await store.close();
  }
}

async function seed(dbName: string, docs: DocRecord[], labels: LocalLabel[]): Promise<void> {
  const store = await LocalStore.open(dbName);
  await store.commit({ putDocs: docs, putLabels: labels });
  await store.close();
}

/** An initialised list, under the private labels `labels`. */
function titled(id: string, title: string, labels: string[]): DocRecord {
  const rec = listDoc(id);
  if (rec.kind !== "list") throw new Error("not a list");
  rec.state.initialized = true;
  rec.state.title = title;
  rec.labels = labels;
  return rec;
}

const keyOfLabel = async (dbName: string, id: string): Promise<string | undefined> =>
  (await stored(dbName)).labels.find((l) => l.id === id)?.key;

test("a new label has a key, renaming keeps it and sharing uses it", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const id = await t.createLabel("Familie");
  const key = await keyOfLabel(opts.dbName!, id);
  expect(DOC_KEY_RE.test(key ?? "")).toBe(true);
  await t.renameLabel(id, "Verwandte");
  // Not toBe: a failure would print the key.
  expect((await keyOfLabel(opts.dbName!, id)) === key).toBe(true);
  expect(parseLink(await t.shareLabel(id))!.key === key).toBe(true);
  expect(t.unassigned).toEqual([]);
  await t.stop();
});

test("a label from before labels had keys keeps none when renamed, and can be shared", async () => {
  const opts = offlineOpts();
  const id = newDocId();
  await seed(opts.dbName!, [], [{ id, name: "Alt" }]);
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  await t.renameLabel(id, "Neu");
  expect((await stored(opts.dbName!)).labels).toEqual([{ id, name: "Neu" }]);
  expect(DOC_KEY_RE.test(parseLink(await t.shareLabel(id))!.key)).toBe(true);
  await t.stop();
});

test("labelKey: the label's own key, else the key of an interrupted share, else a new one", () => {
  const id = newDocId();
  const key = newDocKey();
  const own = newDocRecord(id, newDocKey(), "own", "label");
  expect(labelKey({ id, name: "A", key }, own) === key).toBe(true);
  expect(labelKey({ id, name: "A" }, own) === own.key).toBe(true);
  const fresh = labelKey({ id, name: "A" }, undefined);
  expect(DOC_KEY_RE.test(fresh)).toBe(true);
  expect(fresh === own.key).toBe(false);
  // Shared records are not an interrupted share: their key is not the private label's to take.
  expect(labelKey({ id, name: "A" }, labelDoc(id, [], "own", own.key)) === own.key).toBe(false);
  expect(labelKey({ id, name: "A" }, newDocRecord(id, own.key, "link", null)) === own.key).toBe(false);
});

test("isSharedLabel: an initialised label doc, or a record that is not own", () => {
  const id = newDocId();
  const key = newDocKey();
  expect(isSharedLabel(undefined)).toBe(false);
  expect(isSharedLabel(newDocRecord(id, key, "own", "label"))).toBe(false);
  expect(isSharedLabel(newDocRecord(id, key, "own", null))).toBe(false);
  expect(isSharedLabel(labelDoc(id, [], "own", key))).toBe(true);
  expect(isSharedLabel(newDocRecord(id, key, "link", null))).toBe(true);
  expect(isSharedLabel(newDocRecord(id, key, "label", "label"))).toBe(true);
});

test("opening the link of a private label removes it and writes no ops; nothing is reported yet", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createLabel("Familie");
  const other = await t.createLabel("Arbeit");
  const a = await t.createList("Wochenende", [id, other]);
  const b = await t.createList("Geburtstag", [id]);
  await t.createList("Privat");
  const before = await outboxOf(opts.dbName!, {});

  await t.openLink(buildLink(id, newDocKey()));
  expect(t.labels.map((l) => l.id)).toEqual([other]);
  expect(t.listInfo(a)!.labelIds).toEqual([other]);
  expect(t.listInfo(b)!.labelIds).toEqual([]);
  // Who is in the label is unknown until it arrives.
  expect(t.unassigned).toEqual([]);
  await t.stop();

  expect(await outboxOf(opts.dbName!, {})).toEqual(before);
  const snap = await stored(opts.dbName!);
  expect(snap.labels.map((l) => l.id)).toEqual([other]);
  expect(snap.docs.filter((d) => d.labels.includes(id))).toEqual([]);
});

test("the label's ops arrive after its link was opened: only lists outside it are reported, once caught up", async () => {
  const sock = fakeSocket();
  // offlineOpts has `online: null`: without this the "online" event below is shouting into the void, and
  // the test only passes when the reconnect backoff (1 s, +-20 %) happens to beat waitFor's 1 s timeout.
  const opts = offlineOpts({ connect: sock.connect, fetch: fakeFetch().fetch, online: window });
  const id = newDocId();
  const key = newDocKey();
  const inside = id22("inside");
  const outside = id22("outside");
  await seed(
    opts.dbName!,
    [titled(inside, "Drin", [id]), titled(outside, "Draussen", [id])],
    [{ id, name: "Familie", key }],
  );
  const t = await startTomu(opts);
  sock.last().open();
  await t.openLink(buildLink(id, key));
  expect(t.labels).toEqual([]);
  expect(t.listInfo(inside)!.labelIds).toEqual([]);
  expect(t.unassigned).toEqual([]);
  await vi.waitFor(() =>
    expect(sock.last().sent).toContainEqual({ type: "subscribe", docs: [{ doc: id, since: 0 }] }),
  );
  const ops = await encrypted(id, key, [
    [id22("init"), op({ t: "init", kind: "label" })],
    [id22("meta"), op({ t: "meta", name: "Sippe", owner: "Max" }, 2)],
    [id22("link"), op({ t: "link", list: inside, key: TEST_KEY }, 3)],
  ]);

  // The first page holds the init, not yet the links.
  sock.last().receive({ type: "ops", doc: id, ops: ops.slice(0, 2), head: 3 });
  await vi.waitFor(() => expect(t.labels.map((l) => l.name)).toEqual(["Sippe"]));
  expect(t.unassigned).toEqual([]);
  // Losing the connection in the middle is not catching up.
  const sockets = sock.sockets.length;
  sock.last().close();
  await t.createFolder("Neu");
  expect(t.unassigned).toEqual([]);

  window.dispatchEvent(new Event("online"));
  await vi.waitFor(() => expect(sock.sockets.length).toBeGreaterThan(sockets));
  sock.last().open();
  sock.last().receive({ type: "ops", doc: id, ops: ops.slice(2), head: 3 });
  await vi.waitFor(() => expect(t.unassigned).toEqual([{ list: "Draussen", label: "Familie" }]));
  expect(t.listInfo(inside)!.labelIds).toEqual([id]);
  // Reported once: later changes of the label add nothing.
  await t.createList("Spaeter", [id]);
  expect(t.unassigned).toEqual([{ list: "Draussen", label: "Familie" }]);
  t.dismissUnassigned();
  expect(t.unassigned).toEqual([]);
  await t.stop();
});

test("at start an initialised label doc removes the private label; lists in the label are not reported", async () => {
  const opts = offlineOpts();
  const id = newDocId();
  const inside = id22("inside");
  const outside = id22("outside");
  await seed(
    opts.dbName!,
    [
      labelDoc(id, [[inside, newDocKey()]], "own"),
      titled(inside, "Drin", [id]),
      titled(outside, "Draussen", [id]),
    ],
    [{ id, name: "Familie", key: newDocKey() }],
  );
  const t = await startTomu(opts);
  expect(t.labels.map((l) => [l.id, l.shared])).toEqual([[id, true]]);
  expect(t.listInfo(inside)!.labelIds).toEqual([id]);
  expect(t.listInfo(outside)!.labelIds).toEqual([]);
  expect(t.unassigned).toEqual([{ list: "Draussen", label: "Familie" }]);
  await t.stop();
  const snap = await stored(opts.dbName!);
  expect(snap.labels).toEqual([]);
  expect(snap.docs.flatMap((d) => d.labels)).toEqual([]);
  expect(snap.outbox).toEqual([]);
});

test("ops of another device that shared the label remove the private label", async () => {
  const sock = fakeSocket();
  const opts = offlineOpts({ connect: sock.connect });
  const id = newDocId();
  const key = newDocKey();
  const list = id22("list");
  // An interrupted share: the record is here and on the server, without content.
  const rec = newDocRecord(id, key, "own", "label");
  rec.created = true;
  await seed(opts.dbName!, [rec, titled(list, "Liste", [id])], [{ id, name: "Familie", key }]);
  const t = await startTomu(opts);
  expect(t.labels).toEqual([{ id, name: "Familie", shared: false, owner: null }]);
  sock.last().open();
  const ops = await encrypted(id, key, [
    [id22("init"), op({ t: "init", kind: "label" })],
    [id22("meta"), op({ t: "meta", name: "Sippe", owner: "Max" }, 2)],
  ]);
  sock.last().receive({ type: "ops", doc: id, ops, head: 2 });
  await vi.waitFor(() => expect(t.unassigned).toEqual([{ list: "Liste", label: "Familie" }]));
  expect(t.labels).toEqual([{ id, name: "Sippe", shared: true, owner: null }]);
  expect(t.listInfo(list)!.labelIds).toEqual([]);
  await t.stop();
  expect((await stored(opts.dbName!)).labels).toEqual([]);
  expect((await stored(opts.dbName!)).outbox).toEqual([]);
});

test("an own record without content keeps the private label, and nothing is linked into it", async () => {
  const opts = offlineOpts();
  const id = newDocId();
  const key = newDocKey();
  const list = id22("list");
  await seed(
    opts.dbName!,
    [newDocRecord(id, key, "own", "label"), titled(list, "Liste", [])],
    [{ id, name: "Familie", key }],
  );
  const t = await startTomu(opts);
  expect(t.labels).toEqual([{ id, name: "Familie", shared: false, owner: null }]);
  await t.setListLabels(list, [id]);
  expect(t.listInfo(list)!.labelIds).toEqual([id]);
  const other = await t.createList("Neu", [id]);
  expect(t.listInfo(other)!.labelIds).toEqual([id]);
  expect((await outboxOf(opts.dbName!, {})).filter((e) => e.doc === id)).toEqual([]);
  expect(t.unassigned).toEqual([]);
  await t.stop();
});

test("a failing settle keeps the label gone, without a retry loop, and settles at the next start", async () => {
  const opts = offlineOpts();
  const id = newDocId();
  const list = id22("list");
  await seed(opts.dbName!, [titled(list, "Liste", [id])], [{ id, name: "Familie", key: newDocKey() }]);
  const real = LocalStore.prototype.commit;
  let tries = 0;
  const spy = vi.spyOn(LocalStore.prototype, "commit").mockImplementation(function (
    this: LocalStore,
    change,
  ) {
    if (!change.deleteLabels) return real.call(this, change);
    tries++;
    return Promise.reject(new Error("commit failed"));
  });
  onTestFinished(() => spy.mockRestore());
  const t = await startTomu(opts);
  await t.openLink(buildLink(id, newDocKey()));
  // Long enough for a loop to show.
  await new Promise((r) => setTimeout(r, 50));
  expect(tries).toBe(1);
  expect(t.labels).toEqual([]);
  expect(t.listInfo(list)!.labelIds).toEqual([]);
  expect(t.unassigned).toEqual([]);
  await t.stop();
  spy.mockRestore();

  const again = await startTomu(opts);
  expect(again.labels).toEqual([]);
  expect(again.unassigned).toEqual([]);
  await again.stop();
  expect((await stored(opts.dbName!)).labels).toEqual([]);
});

test("shareLabel writes nothing into a doc that came from a link", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const id = await t.createLabel("Familie");
  const key = newDocKey();
  // Shared while the link's record is still being stored.
  const opened = t.openLink(buildLink(id, key));
  const link = await t.shareLabel(id);
  await opened;
  expect(parseLink(link)!.key === key).toBe(true);
  expect(await outboxOf(opts.dbName!, {})).toEqual([]);
  expect(t.labels).toEqual([]);
  await t.stop();
});

/** The commit that removes a private label (the one of a share) hangs until `fail()`; all others run. */
function holdShare() {
  const real = LocalStore.prototype.commit;
  let reject: ((err: Error) => void) | null = null;
  const spy = vi.spyOn(LocalStore.prototype, "commit").mockImplementation(function (
    this: LocalStore,
    change,
  ) {
    if (!change.deleteLabels || reject) return real.call(this, change);
    return new Promise<void>((_, r) => (reject = r));
  });
  onTestFinished(() => spy.mockRestore());
  return { held: () => reject !== null, fail: () => reject!(new Error("commit failed")) };
}

/** A client with the private label "Familie" over one list, ready to share it, on an open fake socket. */
async function sharing() {
  const sock = fakeSocket();
  const opts = offlineOpts({ connect: sock.connect, fetch: fakeFetch().fetch });
  const id = newDocId();
  const key = newDocKey();
  const list = id22("list");
  await seed(opts.dbName!, [titled(list, "Liste", [id])], [{ id, name: "Familie", key }]);
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  sock.last().open();
  return { t, opts, sock, id, key, list };
}

test("a failing share keeps the label shared when another device shared it meanwhile", async () => {
  const { t, opts, sock, id, key, list } = await sharing();
  const commit = holdShare();
  const failing = expect(t.shareLabel(id)).rejects.toThrow("commit failed");
  await vi.waitFor(() => expect(commit.held()).toBe(true));
  // The other device's ops are older than ours, so ours win over its name while they last.
  const ops = await encrypted(id, key, [
    [id22("init"), op({ t: "init", kind: "label" })],
    [id22("meta"), op({ t: "meta", name: "Sippe", owner: "Max" })],
  ]);
  sock.last().receive({ type: "ops", doc: id, ops, head: 2 });
  // Long enough for the state timer to write the doc with lastSeq past those ops.
  await new Promise((r) => setTimeout(r, STATE_FLUSH_MS + 50));
  const sent = sock.last().sent.length;
  commit.fail();
  await failing;

  expect(t.labels.map((l) => [l.id, l.shared])).toEqual([[id, true]]);
  expect(t.listInfo(list)!.labelIds).toEqual([]);
  // Its name lost against ours, which are gone: everything is fetched again.
  await vi.waitFor(() =>
    expect(sock.last().sent.slice(sent)).toContainEqual({
      type: "subscribe",
      docs: [{ doc: id, since: 0 }],
    }),
  );
  sock.last().receive({ type: "ops", doc: id, ops, head: 2 });
  await vi.waitFor(() => expect(t.labels).toEqual([{ id, name: "Sippe", shared: true, owner: null }]));
  // Only now is it known who is in the label.
  expect(t.unassigned).toEqual([{ list: "Liste", label: "Familie" }]);
  await t.stop();

  const again = await startTomu(opts);
  expect(again.labels).toEqual([{ id, name: "Sippe", shared: true, owner: null }]);
  await again.stop();
  expect((await stored(opts.dbName!)).labels).toEqual([]);
});

test("an own op written during a failing share does not count as another device's", async () => {
  const { t, id } = await sharing();
  const commit = holdShare();
  const failing = expect(t.shareLabel(id)).rejects.toThrow("commit failed");
  await vi.waitFor(() => expect(commit.held()).toBe(true));
  await t.renameLabel(id, "Neu");
  commit.fail();
  await failing;
  expect(t.labels).toEqual([{ id, name: "Familie", shared: false, owner: null }]);
  expect(t.unassigned).toEqual([]);
  await t.stop();
});
