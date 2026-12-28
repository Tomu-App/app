// @vitest-environment jsdom
import { buildLink, newDocId, newDocKey, openBackup, parseLink, type BackupPayload } from "@tomu/shared";
import { expect, onTestFinished, test, vi } from "vitest";
import { LocalStore } from "../src/lib/tomu/db.ts";
import { applyToDoc, newDocRecord } from "../src/lib/tomu/docs.ts";
import { STATE_FLUSH_MS } from "../src/lib/tomu/sync.ts";
import { startTomu, type Tomu, type TomuOptions } from "../src/lib/tomu/tomu.svelte.ts";
import type { DocRecord } from "../src/lib/tomu/types.ts";
import {
  addAll,
  encrypted,
  fakeClock,
  fakeSocket,
  id22,
  labelDoc,
  listDoc,
  offlineOpts,
  op,
  outboxOf,
} from "./helpers.ts";

const PASSWORD = "correct horse";

const start = async (opts: TomuOptions = offlineOpts()): Promise<Tomu> => {
  const t = await startTomu(opts);
  onTestFinished(() => t.stop());
  return t;
};

const keyOf = (t: Tomu, listId: string): string => parseLink(t.shareList(listId))!.key;
const backupOf = async (t: Tomu): Promise<BackupPayload> =>
  openBackup(await t.exportBackup(PASSWORD), PASSWORD);
const texts = (t: Tomu, listId: string): string[] => t.list(listId)!.items.map((i) => i.text);

const dump = async (dbName: string) => {
  const store = await LocalStore.open(dbName);
  try {
    return await store.load();
  } finally {
    await store.close();
  }
};

const seed = async (dbName: string, ...docs: DocRecord[]) => {
  const store = await LocalStore.open(dbName);
  await store.commit({ putDocs: docs });
  await store.close();
};

/** A device with a private label, a folder and a list with two entries in both. */
const filled = async (opts: TomuOptions = offlineOpts()) => {
  const t = await start(opts);
  await t.setDisplayName("Ada");
  await t.setViewSize(14);
  await t.setBinDays(30);
  const label = await t.createLabel("Familie");
  const folder = await t.createFolder("Küche");
  const list = await t.createList("Einkauf", [label], folder);
  await addAll(t, list, "Milch", "Brot");
  return { t, opts, label, folder, list };
};

test("export then restore into an empty client shows the same lists, labels, folders and unsent ops", async () => {
  const from = await filled();
  const other = await from.t.createList("Zweite");
  const payload = await backupOf(from.t);

  const opts = offlineOpts();
  const t = await start(opts);
  expect(await t.restoreBackup(payload)).toEqual({ added: 2, unassigned: [] });

  expect(t.lists).toEqual(from.t.lists);
  expect(t.lists.map((l) => l.id)).toEqual([other, from.list]);
  expect(t.labels).toEqual(from.t.labels);
  expect(t.folders).toEqual(from.t.folders);
  expect(t.list(from.list)).toEqual(from.t.list(from.list));
  expect(await outboxOf(opts.dbName!, {})).toEqual(await outboxOf(from.opts.dbName!, {}));
  expect(t.status).toBe("offline");

  // Stored, not only in memory.
  await t.stop();
  const again = await start(opts);
  expect(again.lists).toEqual(from.t.lists);
  expect(again.labels).toEqual(from.t.labels);
  expect(again.folders).toEqual(from.t.folders);
});

test("an item stored without pos is exported with pos and posStamp null", async () => {
  const opts = offlineOpts();
  const list = listDoc(newDocId());
  const item = crypto.randomUUID();
  if (list.kind !== "list") throw new Error();
  const stamp = { ts: 1, c: id22("c"), id: id22("o") };
  // Stored before reordering existed: the two fields are missing altogether.
  const legacy = { text: "Alt", textStamp: stamp, checked: false, checkedStamp: null, created: stamp };
  list.state.initialized = true;
  list.state.items[item] = { ...legacy, deleted: false } as (typeof list.state.items)[string];
  await seed(opts.dbName!, list);

  const payload = await backupOf(await start(opts));
  const doc = payload.docs[0]!;
  expect(doc.kind === "list" && doc.state.items[item]).toMatchObject({ pos: null, posStamp: null });
});

test("a binned list is exported without its deadline", async () => {
  const { t, list } = await filled();
  await t.binList(list);
  const payload = await backupOf(t);
  expect(payload.docs.map((d) => d.id)).toEqual([list]);
  expect(payload.docs[0]).not.toHaveProperty("binUntil");
  expect(payload.docs[0]).not.toHaveProperty("lastSeq");
});

test("export refuses a short password and changes nothing", async () => {
  const opts = offlineOpts();
  await seed(opts.dbName!);
  const store = await LocalStore.open(opts.dbName);
  await store.commit({ putLabels: [{ id: newDocId(), name: "Alt" }] });
  await store.close();
  const t = await start(opts);
  // Eight code points typed decomposed are still four after NFC.
  for (const short of ["", "1234567", "ü".normalize("NFD").repeat(4)])
    await expect(t.exportBackup(short)).rejects.toBeInstanceOf(RangeError);
  expect((await dump(opts.dbName!)).labels[0]!.key).toBeUndefined();
});

test("export gives keyless private labels a key and stores it, the one of an interrupted share first", async () => {
  const opts = offlineOpts();
  const plain = { id: newDocId(), name: "Alt" };
  const half = { id: newDocId(), name: "Halb geteilt" };
  const rec = newDocRecord(half.id, newDocKey(), "own", "label");
  await seed(opts.dbName!, rec);
  const store = await LocalStore.open(opts.dbName);
  await store.commit({ putLabels: [plain, half] });
  await store.close();

  const t = await start(opts);
  const payload = await backupOf(t);
  const keys = new Map(payload.labels.map((l) => [l.id, l.key]));
  expect(keys.get(half.id)).toBe(rec.key);
  expect(keys.get(plain.id)).toMatch(/^.{43}$/);
  expect(new Map((await dump(opts.dbName!)).labels.map((l) => [l.id, l.key]))).toEqual(keys);
  // The same key at the next backup.
  expect((await backupOf(t)).labels).toEqual(payload.labels);
});

test("the last backup date is stored only when the caller says it was saved", async () => {
  const opts = offlineOpts({ now: fakeClock(1_000).now });
  const t = await start(opts);
  expect(t.lastBackup).toBe(0);
  await t.exportBackup(PASSWORD);
  expect(t.lastBackup).toBe(0);
  await t.markBackupSaved();
  expect(t.lastBackup).toBe(1_000);
  await t.stop();
  expect((await start(opts)).lastBackup).toBe(1_000);
});

test("a failing commit leaves memory and database unchanged, and syncing goes on", async () => {
  const payload = await backupOf((await filled()).t);
  const sock = fakeSocket();
  const opts = offlineOpts({ connect: sock.connect });
  const t = await start(opts);
  await t.createFolder("Büro");
  await t.createList("Meine");
  // The restore writes pending state first; let the timer do it before looking.
  await new Promise((r) => setTimeout(r, STATE_FLUSH_MS + 50));
  const before = await dump(opts.dbName!);
  const shown = [t.lists, t.labels, t.folders, t.displayName, t.viewSize, t.binDays];

  const real = LocalStore.prototype.commit;
  const spy = vi.spyOn(LocalStore.prototype, "commit").mockImplementation(function (
    this: LocalStore,
    change,
  ) {
    // Only the restore adds folders here; the database rejects all of it.
    return change.putFolders ? Promise.reject(new Error("commit failed")) : real.call(this, change);
  });
  onTestFinished(() => spy.mockRestore());

  const sockets = sock.sockets.length;
  await expect(t.restoreBackup(payload)).rejects.toThrow("commit failed");
  expect([t.lists, t.labels, t.folders, t.displayName, t.viewSize, t.binDays]).toEqual(shown);
  const after = await dump(opts.dbName!);
  expect({ ...after, settings: { ...after.settings, clockLast: 0 } }).toEqual({
    ...before,
    settings: { ...before.settings, clockLast: 0 },
  });
  expect(sock.sockets.length).toBe(sockets + 1);
  // Not stuck: the next change runs.
  await t.createList("Danach");
  expect(t.lists).toHaveLength(2);
});

test("a change, purge or link made during a restore runs after it and survives", async () => {
  const payload = await backupOf((await filled()).t);
  const opts = offlineOpts();
  const t = await start(opts);
  const mine = await t.createList("Meine");
  const gone = await t.createList("Weg");
  const link = buildLink(newDocId(), newDocKey());

  const done: string[] = [];
  const note = <T>(what: string, p: Promise<T>) => p.then(() => void done.push(what));
  await Promise.all([
    note("restore", t.restoreBackup(payload)),
    note("add", t.addItem(mine, "Neu")),
    note("purge", t.purgeList(gone)),
    note("link", t.openLink(link)),
    note("label", t.createLabel("Später")),
  ]);
  expect(done[0]).toBe("restore");

  await t.stop();
  const again = await start(opts);
  expect(texts(again, mine)).toEqual(["Neu"]);
  expect(again.docStatus(gone)).toBe("gone");
  expect(again.docStatus(parseLink(link)!.docId)).toBe("loading");
  expect(again.lists.map((l) => l.title).sort()).toEqual(["Einkauf", "Meine"]);
  expect(again.labels.map((l) => l.name).sort()).toEqual(["Familie", "Später"]);
});

test("a restore waits for running changes", async () => {
  const payload = await backupOf((await filled()).t);
  const t = await start();
  const change = t.createList("Gerade getippt");
  await Promise.all([change, t.restoreBackup(payload)]);
  expect(t.lists.map((l) => l.title)).toEqual(["Einkauf", "Gerade getippt"]);
});

test("a purge that falls due during a restore does not delete a list the restore takes out of the bin", async () => {
  const clock = fakeClock(1_000_000);
  const { t, list } = await filled(offlineOpts({ now: clock.now }));
  const payload = await backupOf(t);
  await t.binList(list);
  clock.advance(31 * 86_400_000);
  await Promise.all([t.restoreBackup(payload), t.purgeDue()]);
  expect(t.lists.map((l) => l.id)).toEqual([list]);
});

test("a message applied before the flush is not overwritten", async () => {
  const id = newDocId();
  const key = newDocKey();
  const item = crypto.randomUUID();
  const from = await start();
  await from.openLink(buildLink(id, key));
  const payload = await backupOf(from);

  const sock = fakeSocket();
  const opts = offlineOpts({ connect: sock.connect });
  const t = await start(opts);
  await t.openLink(buildLink(id, key));
  sock.last().open();
  const ops = await encrypted(id, key, [
    [id22("init"), op({ t: "init", kind: "list" })],
    [id22("add"), op({ t: "add", item, text: "Vom Server" }, 2)],
  ]);
  sock.last().receive({ type: "ops", doc: id, ops, head: 2 });
  await t.restoreBackup(payload);

  expect(texts(t, id)).toEqual(["Vom Server"]);
  await t.stop();
  const doc = (await dump(opts.dbName!)).docs.find((d) => d.id === id)!;
  expect(doc.lastSeq).toBe(2);
  expect(doc.kind === "list" && doc.state.items[item]!.text).toBe("Vom Server");
});

test("restored ops are sent once online, a link only after its list exists", async () => {
  const from = await filled();
  await from.t.shareLabel(from.label);
  const payload = await backupOf(from.t);
  const link = (await outboxOf(from.opts.dbName!, {})).find((e) => e.op.t === "link")!.opId;

  const sock = fakeSocket();
  let answer!: () => void;
  const listCreated = new Promise<void>((r) => (answer = r));
  // Only the list's `POST` hangs; the label doc is created at once.
  const fetch = (async (url: string) => {
    if (url.endsWith(from.list)) await listCreated;
    return new Response(null, { status: 201 });
  }) as typeof globalThis.fetch;
  const t = await start(offlineOpts({ connect: sock.connect, fetch }));
  // Docs are created one after another, by rank then random id: put the label first, or the hanging list blocks it.
  payload.docs.find((d) => d.id === from.label)!.rank = -1;
  await t.restoreBackup(payload);
  const sent = () => sock.last().sent.flatMap((m) => (m.type === "op" ? [m.op.id] : []));
  sock.last().open();
  expect(sent()).toEqual([]);
  // The label's own ops go out, the one that names the list does not.
  const labelOps = payload.outbox.filter((e) => e.doc === from.label && e.env.id !== link);
  await vi.waitFor(() => expect(sent()).toEqual(labelOps.map((e) => e.env.id)));
  answer();
  const ids = payload.outbox.map((e) => e.env.id).sort();
  await vi.waitFor(() => expect(sent().sort()).toEqual(ids));
});

test("a restore does not remove a list because this device's label is behind the file's", async () => {
  const label = newDocId();
  const list = newDocId();
  const key = newDocKey();
  const listed = listDoc(list, "label", key);
  applyToDoc(listed, id22("init"), op({ t: "init", kind: "list" }));
  const theirs = offlineOpts();
  await seed(theirs.dbName!, labelDoc(label, [[list, key]]), listed);
  const payload = await backupOf(await start(theirs));

  const sock = fakeSocket();
  const opts = offlineOpts({ connect: sock.connect });
  await seed(opts.dbName!, labelDoc(label, []));
  const t = await start(opts);
  await t.restoreBackup(payload);
  expect(t.docStatus(list)).toBe("list");
  // A local label change checks the labels again, still without the server.
  await t.setDisplayName("Ada");
  await t.renameLabel(label, "Neu");
  await t.stop();
  expect((await dump(opts.dbName!)).docs.map((d) => d.id)).toContain(list);

  // Once the label has caught up and still does not name it, the list goes.
  const online = fakeSocket();
  const again = await start({ ...opts, connect: online.connect });
  online.last().open();
  await again.restoreBackup(payload);
  online.last().open();
  await vi.waitFor(() => expect(online.last().sent.some((m) => m.type === "subscribe")).toBe(true));
  expect(again.docStatus(list)).toBe("list");
  online.last().receive({ type: "ops", doc: label, ops: [], head: 0 });
  await vi.waitFor(() => expect(again.docStatus(list)).toBe("missing"));
});

test("a restore that was connected connects again", async () => {
  const sock = fakeSocket();
  const t = await start(offlineOpts({ connect: sock.connect }));
  await t.openLink(buildLink(newDocId(), newDocKey()));
  sock.last().open();
  await t.restoreBackup(await backupOf((await filled()).t));
  expect(sock.sockets).toHaveLength(2);
  expect(sock.sockets[0]!.closed).toBe(true);
  sock.last().open();
  await vi.waitFor(() => expect(sock.last().sent.some((m) => m.type === "subscribe")).toBe(true));
});

test("stopping during a restore keeps it and does not connect again", async () => {
  const payload = await backupOf((await filled()).t);
  const sock = fakeSocket();
  const opts = offlineOpts({ connect: sock.connect });
  const t = await start(opts);
  const real = LocalStore.prototype.commit;
  let release: (() => void) | undefined;
  const spy = vi.spyOn(LocalStore.prototype, "commit").mockImplementation(async function (
    this: LocalStore,
    change,
  ) {
    if (change.putFolders) await new Promise<void>((r) => (release = r));
    return real.call(this, change);
  });
  onTestFinished(() => spy.mockRestore());

  const restoring = t.restoreBackup(payload);
  await vi.waitFor(() => expect(release).toBeDefined());
  const stopping = t.stop();
  release!();
  await Promise.all([restoring, stopping]);
  expect(sock.sockets).toHaveLength(1);
  expect((await dump(opts.dbName!)).docs).toHaveLength(1);
});

test("a backup also carries the size as the old switch, for older apps", async () => {
  const { t } = await filled();
  expect((await backupOf(t)).settings).toMatchObject({ viewSize: 14, largeView: false });
  await t.setViewSize(21);
  expect((await backupOf(t)).settings).toMatchObject({ viewSize: 21, largeView: true });
});

test("a restore during onboarding takes the settings, later only an empty name", async () => {
  const payload = await backupOf((await filled()).t);

  const fresh = await start();
  await fresh.restoreBackup(payload);
  expect([fresh.displayName, fresh.viewSize, fresh.binDays]).toEqual(["Ada", 14, 30]);

  const used = await start();
  await used.completeOnboarding();
  await used.restoreBackup(payload);
  expect([used.displayName, used.viewSize, used.binDays]).toEqual(["Ada", 18, 0]);

  const named = await start();
  await named.completeOnboarding();
  await named.setDisplayName("Bo");
  await named.restoreBackup(payload);
  expect(named.displayName).toBe("Bo");
});
