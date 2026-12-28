// @vitest-environment jsdom
import {
  buildLink,
  encryptOp,
  importDocKey,
  MAX_ITEM_TEXT,
  MAX_POS,
  MAX_TITLE,
  newDocId,
  newDocKey,
  parseLink,
  spreadKeys,
} from "@tomu/shared";
import { flushSync } from "svelte";
import { expect, onTestFinished, test, vi } from "vitest";
import { LocalStore } from "../src/lib/tomu/db.ts";
import { applyToDoc, newDocRecord } from "../src/lib/tomu/docs.ts";
import { STATE_FLUSH_MS } from "../src/lib/tomu/sync.ts";
import { DisplayNameRequiredError, startTomu, type Tomu } from "../src/lib/tomu/tomu.svelte.ts";
import {
  addAll,
  fakeClock,
  fakeLocks,
  fakeSocket,
  id22,
  labelDoc,
  listDoc,
  offlineOpts,
  op,
  outboxOf,
} from "./helpers.ts";

const keyOf = (t: Tomu, listId: string): string => parseLink(t.shareList(listId))!.key;
const types = (entries: { op: { t: string } }[]): string[] => entries.map((e) => e.op.t);

test("create a list, add items, check, edit, delete, clear checked", async () => {
  const t = await startTomu(offlineOpts());
  const id = await t.createList("Einkauf");
  const [milch, brot] = await addAll(t, id, "Milch", "Brot", "Eier");
  await t.setChecked(id, milch!, true);
  await t.editItem(id, brot!, "Vollkornbrot");
  expect(t.list(id)).toEqual({
    title: "Einkauf",
    dropped: false,
    items: [
      { id: brot, text: "Vollkornbrot", checked: false },
      { id: expect.any(String), text: "Eier", checked: false },
      { id: milch, text: "Milch", checked: true },
    ],
  });
  await t.clearChecked(id);
  expect(t.list(id)!.items.map((i) => i.text)).toEqual(["Vollkornbrot", "Eier"]);
  await t.deleteItem(id, brot!);
  expect(t.list(id)!.items.map((i) => i.text)).toEqual(["Eier"]);
  expect(t.lists).toEqual([
    { id, title: "Einkauf", labelIds: [], folderId: null, origin: "own", binUntil: null },
  ]);
  await t.renameList(id, "Wocheneinkauf");
  expect(t.lists[0]!.title).toBe("Wocheneinkauf");
  expect(t.docStatus(id)).toBe("list");
  expect(t.docStatus(newDocId())).toBe("missing");
  await t.stop();
});

test("editing keeps line breaks", async () => {
  const t = await startTomu(offlineOpts());
  const id = await t.createList("Einkauf");
  const milch = await t.addItem(id, "Milch");
  await t.editItem(id, milch!, "Milch\nHafer");
  expect(t.list(id)!.items.map((i) => i.text)).toEqual(["Milch\nHafer"]);
  await expect(t.editItem(id, milch!, "\n \n")).rejects.toBeInstanceOf(RangeError);
  await t.stop();
});

test("addItem makes one entry per call: line breaks stay, commas are text, the text is cleaned", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createList("Einkauf");
  const a = await t.addItem(id, "  Milch, Brot \r\n\r\n\r\n\tEier  \n");
  expect(t.list(id)!.items).toEqual([{ id: a, text: "Milch, Brot\n\nEier", checked: false }]);
  expect((await outboxOf(opts.dbName!, {})).filter((e) => e.op.t === "add")).toHaveLength(1);
  // Nothing left after cleaning: nothing is added.
  expect(await t.addItem(id, " \n\u0007 \r\n ")).toBeNull();
  expect(t.list(id)!.items).toHaveLength(1);
  // Exactly the limit is fine; line breaks count.
  const max = `${"x".repeat(MAX_ITEM_TEXT - 2)}\ny`;
  expect(await t.addItem(id, max)).not.toBeNull();
  expect(t.list(id)!.items.at(-1)!.text).toBe(max);
  await t.stop();
});

test("invalid input throws before any op is stored", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createList("A");
  const before = await outboxOf(opts.dbName!, {});
  await expect(t.createList("")).rejects.toBeInstanceOf(RangeError);
  await expect(t.createList("   ")).rejects.toBeInstanceOf(RangeError);
  await expect(t.createList("x".repeat(MAX_TITLE + 1))).rejects.toBeInstanceOf(RangeError);
  await expect(t.renameList(id, "")).rejects.toBeInstanceOf(RangeError);
  await expect(t.addItem(id, `ok${"y".repeat(MAX_ITEM_TEXT)}`)).rejects.toBeInstanceOf(RangeError);
  await expect(t.editItem(id, crypto.randomUUID(), "")).rejects.toBeInstanceOf(RangeError);
  await expect(t.createLabel("")).rejects.toBeInstanceOf(RangeError);
  await expect(t.createLabel("l".repeat(101))).rejects.toBeInstanceOf(RangeError);
  await expect(t.setDisplayName("  ")).rejects.toBeInstanceOf(RangeError);
  await expect(t.setDisplayName("n".repeat(51))).rejects.toBeInstanceOf(RangeError);
  await expect(t.createFolder("")).rejects.toBeInstanceOf(RangeError);
  expect(t.lists.length).toBe(1);
  expect(t.labels).toEqual([]);
  expect(t.displayName).toBe("");
  expect(await t.addItem(id, " \n\u0007 ")).toBeNull();
  expect(await outboxOf(opts.dbName!, {})).toEqual(before);
  await t.stop();
});

test("private labels are local only", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const label = await t.createLabel("Familie");
  const id = await t.createList("A", [label]);
  expect(t.labels).toEqual([{ id: label, name: "Familie", shared: false, owner: null }]);
  expect(t.lists[0]!.labelIds).toEqual([label]);
  const out = await outboxOf(opts.dbName!, {});
  expect(out.every((e) => e.doc === id)).toBe(true);
  expect(types(out)).toEqual(["init", "title"]);
  await t.renameLabel(label, "Verwandte");
  expect(t.labels[0]!.name).toBe("Verwandte");
  await t.deleteLabel(label);
  expect(t.labels).toEqual([]);
  expect(t.lists[0]!.labelIds).toEqual([]);
  expect((await outboxOf(opts.dbName!, {})).length).toBe(2);
  await t.stop();
});

/** The next commit that has `key` hangs until `fail()` rejects it; all others run. */
function holdCommit(key: "deleteLabels" | "deleteFolders") {
  const real = LocalStore.prototype.commit;
  let reject: ((err: Error) => void) | null = null;
  const spy = vi.spyOn(LocalStore.prototype, "commit").mockImplementation(function (
    this: LocalStore,
    change,
  ) {
    if (!change[key] || reject) return real.call(this, change);
    return new Promise<void>((_, r) => (reject = r));
  });
  onTestFinished(() => spy.mockRestore());
  return { held: () => reject !== null, fail: () => reject!(new Error("commit failed")) };
}

const names = (all: { name: string }[]): string[] => all.map((x) => x.name);

/** Long enough for the state timer to write what is in memory. */
const flushed = () => new Promise((r) => setTimeout(r, STATE_FLUSH_MS + 50));

test.each(["deleteLabel", "deleteFolder"] as const)(
  "a failing %s leaves the lists where they were, also after a restart",
  async (change) => {
    const opts = offlineOpts();
    const t = await startTomu(opts);
    const label = await t.createLabel("Familie");
    const folder = await t.createFolder("Küche");
    const id = await t.createList("Liste", [label], folder);
    const commit = holdCommit(change === "deleteLabel" ? "deleteLabels" : "deleteFolders");
    const failing = expect(t[change](change === "deleteLabel" ? label : folder)).rejects.toThrow(
      "commit failed",
    );
    // A change of the list meanwhile makes the engine write the whole record, as it is in memory then.
    await t.addItem(id, "Milch");
    await flushed();
    commit.fail();
    await failing;
    const where = { labelIds: [label], folderId: folder };
    expect(t.listInfo(id)).toMatchObject(where);
    await t.stop();
    const again = await startTomu(opts);
    expect(again.listInfo(id)).toMatchObject(where);
    await again.stop();
  },
);

test("a failing deleteFolder does not undo a move made during its commit", async () => {
  const t = await startTomu(offlineOpts());
  const a = await t.createFolder("A");
  const b = await t.createFolder("B");
  const id = await t.createList("Liste", [], a);
  const commit = holdCommit("deleteFolders");
  const failing = expect(t.deleteFolder(a)).rejects.toThrow("commit failed");
  await t.setListFolder(id, b);
  commit.fail();
  await failing;
  expect(t.listInfo(id)!.folderId).toBe(b);
  await t.stop();
});

test("a failing deleteLabel does not undo a label given during its commit", async () => {
  const t = await startTomu(offlineOpts());
  const a = await t.createLabel("A");
  const b = await t.createLabel("B");
  const id = await t.createList("Liste", [a]);
  const commit = holdCommit("deleteLabels");
  const failing = expect(t.deleteLabel(a)).rejects.toThrow("commit failed");
  await t.setListLabels(id, [b]);
  commit.fail();
  await failing;
  expect(t.listInfo(id)!.labelIds).toEqual([a, b]);
  await t.stop();
});

test.each(["deleteLabel", "shareLabel"] as const)(
  "a failing %s keeps a label that was created during its commit",
  async (change) => {
    const t = await startTomu(offlineOpts());
    await t.setDisplayName("Lisa");
    const a = await t.createLabel("A");
    await t.createLabel("B");
    const id = await t.createList("Liste", [a]);
    const commit = holdCommit("deleteLabels");
    const failing = expect(t[change](a)).rejects.toThrow("commit failed");
    await vi.waitFor(() => expect(commit.held()).toBe(true));
    await t.createLabel("C");
    commit.fail();
    await failing;
    expect(names(t.labels)).toEqual(["A", "B", "C"]);
    expect(t.labels.some((l) => l.shared)).toBe(false);
    if (change === "shareLabel") expect(t.listInfo(id)!.labelIds).toContain(a);
    await t.stop();
  },
);

test("shareLabel keeps a label that was created while the label doc was stored", async () => {
  const t = await startTomu(offlineOpts());
  await t.setDisplayName("Lisa");
  const a = await t.createLabel("A");
  const created = t.createLabel("B");
  await Promise.all([created, t.shareLabel(a)]);
  expect(names(t.labels.filter((l) => !l.shared))).toEqual(["B"]);
  await t.stop();
});

test("shareLabel shares the name the label has once the label doc is stored", async () => {
  const t = await startTomu(offlineOpts());
  await t.setDisplayName("Lisa");
  const a = await t.createLabel("A");
  const renamed = t.renameLabel(a, "Neu");
  await Promise.all([renamed, t.shareLabel(a)]);
  expect(t.labels).toEqual([{ id: a, name: "Neu", shared: true, owner: null }]);
  await t.stop();
});

test("a failing shareLabel brings back the label with the name it has now", async () => {
  const t = await startTomu(offlineOpts());
  await t.setDisplayName("Lisa");
  const a = await t.createLabel("A");
  const commit = holdCommit("deleteLabels");
  const renamed = t.renameLabel(a, "Neu");
  const failing = expect(t.shareLabel(a)).rejects.toThrow("commit failed");
  await renamed;
  await vi.waitFor(() => expect(commit.held()).toBe(true));
  commit.fail();
  await failing;
  expect(t.labels).toEqual([{ id: a, name: "Neu", shared: false, owner: null }]);
  await t.stop();
});

test("two shareLabel calls at once share the label once", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const a = await t.createLabel("A");
  const real = LocalStore.prototype.commit;
  let shares = 0;
  // A second commit of the label's ops would fail and take them back, with the `init` of the first.
  const spy = vi.spyOn(LocalStore.prototype, "commit").mockImplementation(function (
    this: LocalStore,
    change,
  ) {
    if (change.deleteLabels && ++shares > 1) return Promise.reject(new Error("commit failed"));
    return real.call(this, change);
  });
  onTestFinished(() => spy.mockRestore());
  const [first, second] = await Promise.all([t.shareLabel(a), t.shareLabel(a)]);
  // Not toBe: a failure would print the link with its key.
  expect(first === second).toBe(true);
  expect(t.labels).toEqual([{ id: a, name: "A", shared: true, owner: null }]);
  expect(types(await outboxOf(opts.dbName!, {}))).toEqual(["init", "meta"]);
  await t.stop();
});

test("calls that waited for a failed share both fail, and the label can be shared again", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const a = await t.createLabel("A");
  const commit = holdCommit("deleteLabels");
  const calls = Promise.allSettled([t.shareLabel(a), t.shareLabel(a)]);
  await vi.waitFor(() => expect(commit.held()).toBe(true));
  commit.fail();
  expect((await calls).map((r) => r.status)).toEqual(["rejected", "rejected"]);
  expect(t.labels).toEqual([{ id: a, name: "A", shared: false, owner: null }]);
  expect(parseLink(await t.shareLabel(a))!.docId === a).toBe(true);
  expect(types(await outboxOf(opts.dbName!, {}))).toEqual(["init", "meta"]);
  await t.stop();
});

test("a failing deleteFolder keeps a folder that was created during its commit", async () => {
  const t = await startTomu(offlineOpts());
  const a = await t.createFolder("A");
  await t.createFolder("B");
  const commit = holdCommit("deleteFolders");
  const failing = expect(t.deleteFolder(a)).rejects.toThrow("commit failed");
  await t.createFolder("C");
  commit.fail();
  await failing;
  expect(names(t.folders)).toEqual(["A", "B", "C"]);
  await t.stop();
});

test("a failed shareLabel leaves only the private label, and it can be shared again", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const a = await t.createLabel("A");
  const id = await t.createList("Liste", [a]);
  const commit = holdCommit("deleteLabels");
  const failing = expect(t.shareLabel(a)).rejects.toThrow("commit failed");
  await vi.waitFor(() => expect(commit.held()).toBe(true));
  // The state timer writes the label doc with the ops applied.
  await flushed();
  commit.fail();
  await failing;
  const only = [{ id: a, name: "A", shared: false, owner: null }];
  expect(t.labels).toEqual(only);
  await t.stop();

  const again = await startTomu(opts);
  const labelOps = async () => (await outboxOf(opts.dbName!, {})).filter((e) => e.doc === a);
  expect(again.labels).toEqual(only);
  expect(again.listInfo(id)!.labelIds).toEqual([a]);
  expect(await labelOps()).toEqual([]);
  expect(parseLink(await again.shareLabel(a))!.docId).toBe(a);
  expect(again.labels).toEqual([{ id: a, name: "A", shared: true, owner: null }]);
  expect(types(await labelOps())).toEqual(["init", "meta", "link"]);
  await again.stop();
});

test("shareLabel needs a display name", async () => {
  const t = await startTomu(offlineOpts());
  const label = await t.createLabel("Familie");
  await expect(t.shareLabel(label)).rejects.toBeInstanceOf(DisplayNameRequiredError);
  expect(t.labels).toEqual([{ id: label, name: "Familie", shared: false, owner: null }]);
  await t.stop();
});

test("sharing a private label turns it into a label doc with the same id", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const label = await t.createLabel("Familie");
  const a = await t.createList("A", [label]);
  const b = await t.createList("B", [label]);
  const link = await t.shareLabel(label);
  const parsed = parseLink(link)!;
  expect(parsed.docId).toBe(label);
  expect(t.labels).toEqual([{ id: label, name: "Familie", shared: true, owner: null }]);
  expect(t.lists.map((l) => l.labelIds)).toEqual([[label], [label]]);
  const out = (await outboxOf(opts.dbName!, {})).filter((e) => e.doc === label);
  expect(types(out)).toEqual(["init", "meta", "link", "link"]);
  expect(out[1]!.op).toMatchObject({ t: "meta", name: "Familie", owner: "Lisa" });
  expect(out.slice(2).map((e) => e.op)).toEqual([
    expect.objectContaining({ t: "link", list: a, key: keyOf(t, a) }),
    expect.objectContaining({ t: "link", list: b, key: keyOf(t, b) }),
  ]);
  const count = (await outboxOf(opts.dbName!, {})).length;
  expect(await t.shareLabel(label)).toBe(link);
  expect((await outboxOf(opts.dbName!, {})).length).toBe(count);
  // renaming a shared label keeps the owner
  await t.renameLabel(label, "Clan");
  expect(t.labels[0]!.name).toBe("Clan");
  const last = (await outboxOf(opts.dbName!, {})).at(-1)!;
  expect(last.op).toMatchObject({ t: "meta", name: "Clan", owner: "Lisa" });
  await expect(t.deleteLabel(label)).rejects.toThrow();
  await t.stop();
});

test("setListLabels links and unlinks shared labels", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const label = await t.createLabel("Familie");
  await t.shareLabel(label);
  const privateLabel = await t.createLabel("Privat");
  const id = await t.createList("A");
  await t.setListLabels(id, [label, privateLabel]);
  expect(t.lists[0]!.labelIds.toSorted()).toEqual([label, privateLabel].toSorted());
  let out = (await outboxOf(opts.dbName!, {})).filter((e) => e.doc === label);
  expect(types(out)).toEqual(["init", "meta", "link"]);
  expect(out[2]!.op).toMatchObject({ t: "link", list: id, key: keyOf(t, id) });
  const linkOpId = out[2]!.opId;

  await t.setListLabels(id, [label, privateLabel]); // unchanged: no new ops
  expect((await outboxOf(opts.dbName!, {})).filter((e) => e.doc === label).length).toBe(3);

  await t.setListLabels(id, [privateLabel]);
  expect(t.lists[0]!.labelIds).toEqual([privateLabel]);
  out = (await outboxOf(opts.dbName!, {})).filter((e) => e.doc === label);
  expect(types(out)).toEqual(["init", "meta", "link", "unlink"]);
  expect(out[3]!.op).toMatchObject({ t: "unlink", list: id, seen: [linkOpId] });

  await expect(t.setListLabels(id, [newDocId()])).rejects.toThrow();
  await t.stop();
});

test("deleteList drops the list, unlinks it from shared labels and tombstones it", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const label = await t.createLabel("Familie");
  const id = await t.createList("A", [label]);
  const other = await t.createList("B");
  const listLink = t.shareList(id);
  const listKey = keyOf(t, id);
  const labelLink = await t.shareLabel(label);
  const labelKey = parseLink(labelLink)!.key;
  await t.deleteList(id);
  const out = await outboxOf(opts.dbName!, { [id]: listKey, [label]: labelKey });
  const listOps = out.filter((e) => e.doc === id);
  // The list never reached the server (offline), so nothing about it is sent; the label still hears about it.
  expect(listOps).toEqual([]);
  const labelOps = out.filter((e) => e.doc === label);
  expect(types(labelOps)).toEqual(["init", "meta", "link", "unlink"]);
  const link = labelOps.find((e) => e.op.t === "link")!;
  expect(labelOps[3]!.op).toMatchObject({ t: "unlink", list: id, seen: [link.opId] });
  expect(t.lists.map((l) => l.id)).toEqual([other]);
  expect(t.list(id)).toBeNull();
  expect(t.docStatus(id)).toBe("gone");
  expect(await t.openLink(listLink)).toBeNull();
  expect(t.docStatus(id)).toBe("gone");
  await t.stop();
});

test("openLink: invalid links give null, known lists from a label become origin link", async () => {
  const opts = offlineOpts();
  // A list that came in through a label (origin "label"), seeded before start.
  const known = id22("known");
  const knownKey = newDocKey();
  const rec = listDoc(known, "label", knownKey);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: "Von Lisa" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();

  const t = await startTomu(opts);
  expect(t.lists).toEqual([
    { id: known, title: "Von Lisa", labelIds: [], folderId: null, origin: "label", binUntil: null },
  ]);
  expect(await t.openLink("hello")).toBeNull();
  expect(await t.openLink("https://example.com/abc#def")).toBeNull();
  expect(await t.openLink(`https://app.tomu.foo/share/${known}#short`)).toBeNull();

  expect(await t.openLink(` ${buildLink(known, knownKey)} `)).toEqual({ id: known });
  expect(t.lists[0]!.origin).toBe("link");

  const fresh = newDocId();
  const freshLink = buildLink(fresh, newDocKey());
  expect(await t.openLink(freshLink)).toEqual({ id: fresh });
  expect(t.docStatus(fresh)).toBe("loading");
  expect(await t.openLink(freshLink)).toEqual({ id: fresh });

  const own = await t.createList("Meine");
  expect(await t.openLink(t.shareList(own))).toEqual({ id: own });
  expect(t.lists.find((l) => l.id === own)!.origin).toBe("own");
  await t.stop();
});

test("folders: create, assign, rename, delete moves lists out", async () => {
  const t = await startTomu(offlineOpts());
  const f = await t.createFolder("Küche");
  const a = await t.createList("A", [], f);
  const b = await t.createList("B");
  expect(t.folders).toEqual([{ id: f, name: "Küche" }]);
  expect(t.lists.map((l) => l.folderId)).toEqual([null, f]);
  await t.setListFolder(b, f);
  expect(t.lists.map((l) => l.folderId)).toEqual([f, f]);
  await t.renameFolder(f, "Keller");
  expect(t.folders).toEqual([{ id: f, name: "Keller" }]);
  await t.setListFolder(b, null);
  expect(t.lists.find((l) => l.id === b)!.folderId).toBeNull();
  await expect(t.setListFolder(a, "nope")).rejects.toThrow();
  await t.deleteFolder(f);
  expect(t.folders).toEqual([]);
  expect(t.lists.map((l) => l.folderId)).toEqual([null, null]);
  await t.stop();
});

test("settings and data survive a restart", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  await t.setViewSize(14);
  expect(t.displayName).toBe("Lisa");
  expect(t.viewSize).toBe(14);
  expect(t.onboarded).toBe(false);
  await t.completeOnboarding();
  const label = await t.createLabel("Familie");
  const f = await t.createFolder("Küche");
  const id = await t.createList("Einkauf", [label], f);
  await addAll(t, id, "Milch", "Brot");
  const lists = t.lists;
  const view = t.list(id);
  await t.stop();

  const again = await startTomu(opts);
  expect(again.displayName).toBe("Lisa");
  expect(again.viewSize).toBe(14);
  expect(again.onboarded).toBe(true);
  expect(again.lists).toEqual(lists);
  expect(again.list(id)).toEqual(view);
  expect(again.labels).toEqual([{ id: label, name: "Familie", shared: false, owner: null }]);
  expect(again.folders).toEqual([{ id: f, name: "Küche" }]);
  await again.stop();
});

test("two quick size changes both count and persist", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  void t.setViewSize(16);
  expect(t.viewSize).toBe(16);
  const second = t.setViewSize(14);
  expect(t.viewSize).toBe(14);
  await second;
  expect(t.viewSize).toBe(14);
  await t.stop();
  const again = await startTomu(opts);
  expect(again.viewSize).toBe(14);
  await again.stop();
});

test("an unknown size is refused", async () => {
  const t = await startTomu(offlineOpts());
  await expect(t.setViewSize(15 as never)).rejects.toThrow(RangeError);
  expect(t.viewSize).toBe(18);
  await t.stop();
});

test("second instance is blocked by the lock", async () => {
  const locks = fakeLocks();
  const opts = offlineOpts({ locks });
  const a = await startTomu(opts);
  const b = await startTomu(opts);
  expect(a.status).toBe("offline");
  expect(b.status).toBe("blocked");
  expect(b.lists).toEqual([]);
  expect(b.labels).toEqual([]);
  await expect(b.createList("x")).rejects.toThrow();
  await a.createList("Liste");
  await a.stop();
  expect(b.status).toBe("blocked");
  const c = await startTomu(opts);
  expect(c.status).toBe("offline");
  expect(c.lists.map((l) => l.title)).toEqual(["Liste"]);
  await c.stop();
  await b.stop();
});

test("views are replaced, not mutated, so effects rerun", async () => {
  const t = await startTomu(offlineOpts());
  const id = await t.createList("A");
  const seen: number[] = [];
  const stop = $effect.root(() => {
    $effect(() => {
      seen.push(t.list(id)?.items.length ?? -1);
    });
  });
  flushSync();
  await t.addItem(id, "Milch");
  flushSync();
  expect(seen).toEqual([0, 1]);
  stop();
  await t.stop();
});

test("online events nudge the connection", async () => {
  const online = new EventTarget();
  const sock = fakeSocket();
  const t = await startTomu(
    offlineOpts({ online, connect: sock.connect, backoff: { baseMs: 60_000, maxMs: 60_000 } }),
  );
  expect(sock.sockets.length).toBe(1);
  sock.sockets[0]!.drop(); // reconnect is now waiting for 60 s
  online.dispatchEvent(new Event("online"));
  expect(sock.sockets.length).toBe(2);
  await t.stop();
  online.dispatchEvent(new Event("online"));
  expect(sock.sockets.length).toBe(2);
});

test("focus and visible visibilitychange nudge the connection; hidden does not; stop detaches", async () => {
  const online = new EventTarget();
  const visibility = new EventTarget();
  const sock = fakeSocket();
  const t = await startTomu(
    offlineOpts({ online, visibility, connect: sock.connect, backoff: { baseMs: 60_000, maxMs: 60_000 } }),
  );
  sock.sockets[0]!.drop(); // reconnect waits for 60 s
  online.dispatchEvent(new Event("focus"));
  expect(sock.sockets.length).toBe(2);
  sock.sockets[1]!.drop();
  const state = vi.spyOn(document, "visibilityState", "get");
  state.mockReturnValue("hidden");
  visibility.dispatchEvent(new Event("visibilitychange"));
  expect(sock.sockets.length).toBe(2);
  state.mockReturnValue("visible");
  visibility.dispatchEvent(new Event("visibilitychange"));
  expect(sock.sockets.length).toBe(3);
  sock.sockets[2]!.drop();
  await t.stop();
  online.dispatchEvent(new Event("focus"));
  visibility.dispatchEvent(new Event("visibilitychange"));
  expect(sock.sockets.length).toBe(3);
  state.mockRestore();
});

test("shareLabel resumes a share that was interrupted after the label doc was stored", async () => {
  const opts = offlineOpts();
  const labelId = newDocId();
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({
    putDocs: [newDocRecord(labelId, newDocKey(), "own", "label")],
    putLabels: [{ id: labelId, name: "Familie" }],
  });
  await store.close();
  const t = await startTomu(opts);
  await t.setDisplayName("Lisa");
  const link = await t.shareLabel(labelId);
  expect(parseLink(link)!.docId).toBe(labelId);
  expect(types(await outboxOf(opts.dbName!, {}))).toEqual(["init", "meta"]);
  expect(t.labels).toEqual([{ id: labelId, name: "Familie", shared: true, owner: null }]);
  const count = (await outboxOf(opts.dbName!, {})).length;
  expect(await t.shareLabel(labelId)).toBe(link);
  expect((await outboxOf(opts.dbName!, {})).length).toBe(count);
  await t.stop();
});

test("deleteList of a list the server never had clears its outbox and still tombstones it", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createList("A");
  await t.deleteList(id);
  expect(await outboxOf(opts.dbName!, {})).toEqual([]);
  expect(t.docStatus(id)).toBe("gone");
  expect(t.status).toBe("offline");
  await t.stop();
});

test("deleteList of a created list keeps the drop in the outbox after the record is gone", async () => {
  const opts = offlineOpts();
  const id = id22("created");
  const key = newDocKey();
  const rec = listDoc(id, "own", key);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: "A" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();
  const t = await startTomu(opts);
  await t.deleteList(id);
  expect(t.lists).toEqual([]);
  expect(t.docStatus(id)).toBe("gone");
  expect(types(await outboxOf(opts.dbName!, { [id]: key }))).toEqual(["drop"]);
  const check = await LocalStore.open(opts.dbName!);
  const snap = await check.load();
  await check.close();
  expect(snap.docs.find((d) => d.id === id)).toBeUndefined();
  expect(snap.tombstones.has(id)).toBe(true);
  await t.stop();
});

test("setListLabels removing the only shared label of a label-only list makes the list disappear", async () => {
  const opts = offlineOpts();
  const A = id22("labelA");
  const L = id22("listL");
  const KL = newDocKey();
  const list = listDoc(L, "label", KL);
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [labelDoc(A, [[L, KL]], "link", newDocKey()), list] });
  await store.close();
  const t = await startTomu(opts);
  expect(t.lists.map((l) => l.id)).toEqual([L]);
  await t.setListLabels(L, []);
  await vi.waitFor(() => expect(t.lists).toEqual([]));
  expect(t.docStatus(L)).not.toBe("list");
  await t.stop();
});

test("deleteList works for a full list: no drop op, removed with a tombstone", async () => {
  const opts = offlineOpts();
  const id = id22("fulllist");
  const key = newDocKey();
  const rec = listDoc(id, "own", key);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  rec.full = true;
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();
  const t = await startTomu(opts);
  await t.deleteList(id);
  expect(t.lists).toEqual([]);
  expect(t.docStatus(id)).toBe("gone");
  expect(await outboxOf(opts.dbName!, { [id]: key })).toEqual([]);
  const check = await LocalStore.open(opts.dbName!);
  const snap = await check.load();
  await check.close();
  expect(snap.tombstones.has(id)).toBe(true);
  await t.stop();
});

test("setListLabels moving a label-only list from shared label A to B keeps it (links go out before unlinks)", async () => {
  const opts = offlineOpts();
  const A = id22("labelA");
  const B = id22("labelB");
  const L = id22("listL");
  const KL = newDocKey();
  const KA = newDocKey();
  const KB = newDocKey();
  const list = listDoc(L, "label", KL);
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  const labelB = labelDoc(B, [], "link", KB);
  applyToDoc(labelB, id22("metaB"), op({ t: "meta", name: "B", owner: "Max" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [labelDoc(A, [[L, KL]], "link", KA), labelB, list] });
  await store.close();
  const t = await startTomu(opts);
  const folder = await t.createFolder("Haus");
  await t.setListFolder(L, folder);
  const priv = await t.createLabel("Privat");
  await t.setListLabels(L, [A, priv]);

  await t.setListLabels(L, [B, priv]);
  await new Promise((r) => setTimeout(r, 50)); // let the queued reconcile run
  expect(t.docStatus(L)).toBe("list");
  expect(t.lists).toHaveLength(1);
  expect(t.lists[0]).toMatchObject({ id: L, folderId: folder });
  expect(t.lists[0]!.labelIds.toSorted()).toEqual([B, priv].toSorted());
  const out = await outboxOf(opts.dbName!, { [A]: KA, [B]: KB });
  expect(out.map((e) => [e.doc, e.op.t])).toEqual([
    [B, "link"],
    [A, "unlink"],
  ]);
  await t.stop();
});

test("deleteList skips full labels: no unlink is queued there, the list is still removed", async () => {
  const opts = offlineOpts();
  const A = id22("fulllabel");
  const L = id22("listL");
  const KL = newDocKey();
  const KA = newDocKey();
  const list = listDoc(L, "own", KL);
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  const label = labelDoc(A, [[L, KL]], "link", KA);
  label.full = true;
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [label, list] });
  await store.close();
  const t = await startTomu(opts);
  await t.deleteList(L);
  expect(t.docStatus(L)).toBe("gone");
  const out = await outboxOf(opts.dbName!, { [A]: KA, [L]: KL });
  expect(out.map((e) => [e.doc, e.op.t])).toEqual([[L, "drop"]]);
  await t.stop();
});

test("setListLabels refuses to link or unlink at a full label before changing anything", async () => {
  const opts = offlineOpts();
  const A = id22("fulllabel");
  const L = id22("listL");
  const KL = newDocKey();
  const list = listDoc(L, "own", KL);
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  const label = labelDoc(A, [[L, KL]], "link", newDocKey());
  applyToDoc(label, id22("metaA"), op({ t: "meta", name: "A", owner: "Max" }, 2));
  label.full = true;
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [label, list] });
  await store.close();
  const t = await startTomu(opts);
  const priv = await t.createLabel("Privat");
  await expect(t.setListLabels(L, [priv])).rejects.toThrow(/full/);
  expect(t.lists[0]!.labelIds).toEqual([A]);
  await t.stop();
});

test("after the state rebuild an offline start still shows the lists and their entries", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createList("Einkauf");
  await addAll(t, id, "Milch", "Brot");
  await t.stop();

  const store = await LocalStore.open(opts.dbName);
  await store.commit({ settings: { stateVersion: 0 } });
  await store.close();

  const again = await startTomu(opts);
  expect(
    again
      .list(id)!
      .items.map((i) => i.text)
      .sort(),
  ).toEqual(["Brot", "Milch"]);
  expect(again.lists.map((l) => l.title)).toEqual(["Einkauf"]);
  await again.stop();
});

// ---- entry order ----

/** Stores a list whose entries come from `add` ops with the given `pos` (undefined: an entry from before ordering). */
async function seedOrdered(
  opts: ReturnType<typeof offlineOpts>,
  entries: { id: string; text: string; pos?: string }[],
): Promise<{ id: string; key: string }> {
  const id = id22("ordered");
  const key = newDocKey();
  const rec = listDoc(id, "own", key);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: "Alt" }, 2));
  entries.forEach((e, n) =>
    applyToDoc(
      rec,
      id22(`a${n}`),
      op({ t: "add", item: e.id, text: e.text, ...(e.pos === undefined ? {} : { pos: e.pos }) }, 3 + n),
    ),
  );
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();
  return { id, key };
}

const texts = (t: Tomu, id: string): string[] => t.list(id)!.items.map((i) => i.text);

test("moveItem on a new list sends one move", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createList("Einkauf");
  const [a, b, c] = await addAll(t, id, "a", "b", "c");
  expect(texts(t, id)).toEqual(["a", "b", "c"]);
  const adds = (await outboxOf(opts.dbName!, {})).filter((e) => e.op.t === "add");
  expect(adds.every((e) => e.op.t === "add" && e.op.pos !== undefined)).toBe(true);
  const before = (await outboxOf(opts.dbName!, {})).length;
  await t.moveItem(id, c!, null, a!);
  expect(texts(t, id)).toEqual(["c", "a", "b"]);
  const out = await outboxOf(opts.dbName!, {});
  expect(out.length).toBe(before + 1);
  expect(out.at(-1)!.op).toMatchObject({ t: "move", item: c });
  await t.moveItem(id, a!, b!, null);
  expect(texts(t, id)).toEqual(["c", "b", "a"]);
  await t.stop();
});

test("entries without pos: a new entry goes last, the first move gives every entry a pos", async () => {
  const opts = offlineOpts();
  const [x, y, z] = [crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID()];
  const { id } = await seedOrdered(opts, [
    { id: x, text: "x" },
    { id: y, text: "y" },
    { id: z, text: "z" },
  ]);
  const t = await startTomu(opts);
  expect(texts(t, id)).toEqual(["x", "y", "z"]);
  const neu = await t.addItem(id, "neu");
  expect(texts(t, id)).toEqual(["x", "y", "z", "neu"]);
  const adds = (await outboxOf(opts.dbName!, {})).filter((e) => e.op.t === "add");
  expect(adds).toHaveLength(1);
  expect(adds[0]!.op).not.toHaveProperty("pos");

  await t.moveItem(id, neu!, null, x!);
  expect(texts(t, id)).toEqual(["neu", "x", "y", "z"]);
  const moves = (await outboxOf(opts.dbName!, {})).filter((e) => e.op.t === "move");
  expect(moves.map((e) => (e.op.t === "move" ? e.op.item : "")).sort()).toEqual([neu, x, y, z].sort());
  await t.stop();
});

test("moving within the ticked zone uses the global order", async () => {
  const t = await startTomu(offlineOpts());
  const id = await t.createList("Einkauf");
  const [a, b, c] = await addAll(t, id, "a", "b", "c");
  await t.setChecked(id, a!, true);
  await t.setChecked(id, b!, true);
  expect(t.list(id)!.items.map((i) => [i.text, i.checked])).toEqual([
    ["c", false],
    ["a", true],
    ["b", true],
  ]);
  await t.moveItem(id, b!, null, a!);
  expect(texts(t, id)).toEqual(["c", "b", "a"]);
  await t.setChecked(id, b!, false);
  expect(texts(t, id)).toEqual(["b", "c", "a"]);
  expect(c).toBeDefined();
  await t.stop();
});

test("equal keys from concurrent moves: a drag between them gives distinct ordered keys", async () => {
  const opts = offlineOpts();
  const [p, q, x] = [crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID()];
  const { id } = await seedOrdered(opts, [
    { id: p, text: "p", pos: "V" },
    { id: q, text: "q", pos: "V" },
    { id: x, text: "x", pos: "m" },
  ]);
  const t = await startTomu(opts);
  const [first, second] = t.list(id)!.items.map((i) => i.id);
  expect(t.list(id)!.items.map((i) => i.id)).toEqual([first, second, x]);
  await t.moveItem(id, x, first!, second!);
  expect(t.list(id)!.items.map((i) => i.id)).toEqual([first, x, second]);
  const pos: Record<string, string> = { [p]: "V", [q]: "V", [x]: "m" };
  for (const e of await outboxOf(opts.dbName!, {})) if (e.op.t === "move") pos[e.op.item] = e.op.pos;
  const ordered = [first!, x, second!].map((i) => pos[i]!);
  expect(new Set(ordered).size).toBe(3);
  expect(ordered).toEqual([...ordered].sort());
  await t.stop();
});

test("no key fits between long neighbours: reassign keeps every key within the limit", async () => {
  const opts = offlineOpts();
  const [p, q, x] = [crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID()];
  const longPos = `1${"0".repeat(62)}1`;
  const { id } = await seedOrdered(opts, [
    { id: p, text: "p", pos: "1" },
    { id: q, text: "q", pos: longPos },
    { id: x, text: "x", pos: "m" },
  ]);
  const t = await startTomu(opts);
  expect(texts(t, id)).toEqual(["p", "q", "x"]);
  await t.moveItem(id, x, p, q);
  expect(texts(t, id)).toEqual(["p", "x", "q"]);
  const moves = (await outboxOf(opts.dbName!, {})).filter((e) => e.op.t === "move");
  expect(moves.length).toBeGreaterThan(1);
  for (const e of moves) {
    if (e.op.t === "move") expect(e.op.pos.length).toBeLessThanOrEqual(MAX_POS);
  }
  await t.stop();
});

test("moveItem rejects unknown input and ignores a move to the current place", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const id = await t.createList("Einkauf");
  const [a, b, c] = await addAll(t, id, "a", "b", "c");
  const count = (await outboxOf(opts.dbName!, {})).length;
  await expect(t.moveItem(id, crypto.randomUUID(), null, a!)).rejects.toThrow();
  await expect(t.moveItem(newDocId(), a!, null, b!)).rejects.toThrow();
  await expect(t.moveItem(id, a!, crypto.randomUUID(), b!)).rejects.toThrow();
  await expect(t.moveItem(id, a!, a!, b!)).rejects.toThrow();
  await expect(t.moveItem(id, a!, null, a!)).rejects.toThrow();
  await t.deleteItem(id, c!);
  await expect(t.moveItem(id, c!, null, a!)).rejects.toThrow();
  const afterDel = (await outboxOf(opts.dbName!, {})).length;
  expect(afterDel).toBe(count + 1);
  await t.moveItem(id, b!, a!, null);
  await t.moveItem(id, a!, null, b!);
  expect((await outboxOf(opts.dbName!, {})).length).toBe(afterDel);
  expect(texts(t, id)).toEqual(["a", "b"]);
  await t.stop();
});

// ---- overview order ----

const titlesOf = (t: Tomu): string[] => t.lists.map((l) => l.title);

/** Stored `rank` per doc id (reads the database next to the running Tomu). */
async function storedRanks(opts: ReturnType<typeof offlineOpts>): Promise<Record<string, number>> {
  const store = await LocalStore.open(opts.dbName!);
  const docs = (await store.load()).docs;
  await store.close();
  return Object.fromEntries(docs.map((d) => [d.id, d.rank]));
}

test("new lists go first, reorderLists renumbers a group, and the next list goes above it", async () => {
  const t = await startTomu(offlineOpts());
  const a = await t.createList("A");
  const b = await t.createList("B");
  expect(titlesOf(t)).toEqual(["B", "A"]);
  await t.reorderLists([a, b]);
  expect(titlesOf(t)).toEqual(["A", "B"]);
  await t.createList("C");
  expect(titlesOf(t)).toEqual(["C", "A", "B"]);
  await t.stop();
});

test("reorderLists reuses the rank values of its group and leaves other lists alone", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const f = await t.createFolder("Küche");
  const a = await t.createList("A", [], f);
  const x = await t.createList("X");
  const b = await t.createList("B", [], f);
  const before = await storedRanks(opts);
  await t.reorderLists([a, b]);
  const after = await storedRanks(opts);
  expect(after[a]).toBe(before[b]);
  expect(after[b]).toBe(before[a]);
  expect(after[x]).toBe(before[x]);
  await t.stop();
});

test("the order survives a restart", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const a = await t.createList("A");
  const b = await t.createList("B");
  await t.reorderLists([a, b]);
  await t.stop();
  const again = await startTomu(opts);
  expect(titlesOf(again)).toEqual(["A", "B"]);
  await again.stop();
});

test("openLink gives a new list the top rank; a list that is already known keeps its place", async () => {
  const opts = offlineOpts();
  const t = await startTomu(opts);
  const a = await t.createList("A");
  const b = await t.createList("B");
  const id = newDocId();
  await t.openLink(buildLink(id, newDocKey()));
  const ranks = await storedRanks(opts);
  expect(ranks[id]).toBeLessThan(Math.min(ranks[a]!, ranks[b]!));
  expect(await t.openLink(t.shareList(a))).toEqual({ id: a });
  expect(await storedRanks(opts)).toEqual(ranks);
  await t.stop();
});

test("setListFolder keeps the order", async () => {
  const t = await startTomu(offlineOpts());
  const f = await t.createFolder("Küche");
  const a = await t.createList("A");
  await t.createList("B");
  await t.setListFolder(a, f);
  await t.setListFolder(a, null);
  expect(titlesOf(t)).toEqual(["B", "A"]);
  await t.stop();
});

test("reorderLists rejects an unknown id and changes nothing", async () => {
  const t = await startTomu(offlineOpts());
  const a = await t.createList("A");
  const b = await t.createList("B");
  await expect(t.reorderLists([a, "unknown"])).rejects.toThrow();
  await expect(t.reorderLists(["unknown"])).rejects.toThrow();
  expect(titlesOf(t)).toEqual(["B", "A"]);
  await t.reorderLists([b, a]);
  expect(titlesOf(t)).toEqual(["B", "A"]);
  await t.stop();
});

test("reorderLists renumbers a group whose ranks are equal, so the drag is not lost", async () => {
  const opts = offlineOpts();
  const [a, b, c] = [id22("tieA"), id22("tieB"), id22("tieC")];
  const store = await LocalStore.open(opts.dbName!);
  const docs = [a, b, c].map((id, n) => {
    const rec = { ...listDoc(id), rank: 7 };
    applyToDoc(rec, id22(`ti${n}`), op({ t: "init", kind: "list" }, 1));
    applyToDoc(rec, id22(`tt${n}`), op({ t: "title", text: `L${n}` }, 2));
    return rec;
  });
  await store.commit({ putDocs: docs });
  await store.close();
  const t = await startTomu(opts);
  const shown = t.lists.map((l) => l.id);
  const wanted = shown.toReversed();
  await t.reorderLists(wanted);
  expect(t.lists.map((l) => l.id)).toEqual(wanted);
  const ranks = await storedRanks(opts);
  expect(wanted.map((id) => ranks[id])).toEqual([7, 8, 9]);
  await t.stop();
});

test("moveItem commits nothing when the fresh keys equal the stored ones", async () => {
  const opts = offlineOpts();
  const [a, b, c, d] = [crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID()];
  const keys = spreadKeys(4);
  const { id } = await seedOrdered(
    opts,
    [a, b, c, d].map((item, i) => ({ id: item, text: item, pos: keys[i]! })),
  );
  const t = await startTomu(opts);
  const commit = vi.spyOn(LocalStore.prototype, "commit");
  // Neighbours out of order (a stale drop): the entry lands where it already is, with the keys it already has.
  await t.moveItem(id, c, b, a);
  expect(commit).not.toHaveBeenCalled();
  expect(t.list(id)!.items.map((i) => i.id)).toEqual([a, b, c, d]);
  commit.mockRestore();
  await t.stop();
});

const DAY = 86_400_000;

test("binList moves a list from lists to bin with a fixed purge time; restoreList brings it back in place", async () => {
  const clock = fakeClock(1000);
  const t = await startTomu(offlineOpts({ now: clock.now }));
  await t.setBinDays(7);
  const a = await t.createList("A");
  const b = await t.createList("B");
  const c = await t.createList("C");
  const order = t.lists.map((l) => l.id);
  expect(order).toHaveLength(3);
  const middle = order[1]!;
  expect([a, b, c]).toContain(middle);
  await t.binList(middle);
  expect(t.lists.map((l) => l.id)).toEqual([order[0], order[2]]);
  expect(t.bin).toHaveLength(1);
  expect(t.bin[0]!.id).toBe(middle);
  expect(t.bin[0]!.binUntil).toBe(1000 + 7 * DAY);
  expect(t.list(middle)).not.toBeNull();
  expect(t.listInfo(middle)!.binUntil).toBe(1000 + 7 * DAY);
  expect(t.listInfo(order[0]!)!.binUntil).toBeNull();
  expect(t.listInfo(newDocId())).toBeNull();
  // Binning again does not move the deadline.
  clock.advance(5000);
  await t.binList(middle);
  expect(t.bin[0]!.binUntil).toBe(1000 + 7 * DAY);
  await t.restoreList(middle);
  expect(t.lists.map((l) => l.id)).toEqual(order);
  expect(t.bin).toEqual([]);
  expect(t.listInfo(middle)!.binUntil).toBeNull();
  // Restoring a list that is not binned does nothing.
  await t.restoreList(middle);
  expect(t.lists.map((l) => l.id)).toEqual(order);
  await t.stop();
});

test("bin lists the soonest deadline first", async () => {
  const clock = fakeClock(0);
  const t = await startTomu(offlineOpts({ now: clock.now }));
  await t.setBinDays(30);
  const a = await t.createList("A");
  const b = await t.createList("B");
  await t.binList(a);
  clock.advance(1000);
  await t.setBinDays(7);
  await t.binList(b);
  // b: 1000 + 7 days is sooner than a: 0 + 30 days.
  expect(t.bin.map((l) => l.id)).toEqual([b, a]);
  await t.stop();
});

test("changing binDays does not move an existing deadline", async () => {
  const t = await startTomu(offlineOpts({ now: () => 5000 }));
  await t.setBinDays(30);
  const id = await t.createList("A");
  await t.binList(id);
  expect(t.bin[0]!.binUntil).toBe(5000 + 30 * DAY);
  await t.setBinDays(7);
  expect(t.bin[0]!.binUntil).toBe(5000 + 30 * DAY);
  await t.setBinDays(0);
  expect(t.binDays).toBe(0);
  expect(t.bin.map((l) => l.id)).toEqual([id]);
  expect(t.bin[0]!.binUntil).toBe(5000 + 30 * DAY);
  await t.stop();
});

test("setBinDays rejects values other than 0, 7 and 30", async () => {
  const t = await startTomu(offlineOpts());
  await expect(t.setBinDays(5 as 7)).rejects.toBeInstanceOf(RangeError);
  expect(t.binDays).toBe(0);
  await t.stop();
});

test("binList refuses while the bin is off", async () => {
  const t = await startTomu(offlineOpts());
  const id = await t.createList("A");
  await expect(t.binList(id)).rejects.toThrow("the wastebin is off");
  expect(t.lists.map((l) => l.id)).toEqual([id]);
  expect(t.bin).toEqual([]);
  await t.stop();
});

test("bin state and binDays survive a restart", async () => {
  const opts = offlineOpts({ now: () => 1000 });
  const t = await startTomu(opts);
  await t.setBinDays(7);
  const id = await t.createList("A");
  await t.binList(id);
  await t.stop();
  const again = await startTomu(opts);
  expect(again.binDays).toBe(7);
  expect(again.lists).toEqual([]);
  expect(again.bin.map((l) => l.id)).toEqual([id]);
  expect(again.bin[0]!.binUntil).toBe(1000 + 7 * DAY);
  await again.stop();
});

/** Seeds a list from others with one queued op in the outbox. */
async function seedLinkList(opts: ReturnType<typeof offlineOpts>, id: string, key: string): Promise<void> {
  const rec = listDoc(id, "link", key);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: "Fremd" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({
    putDocs: [rec],
    addOutbox: [
      { doc: id, env: await encryptOp(id, await importDocKey(key), op({ t: "title", text: "Fremd" }, 3)) },
    ],
  });
  await store.close();
}

test("forgetList removes a list from others locally, sends nothing new and keeps queued ops", async () => {
  const opts = offlineOpts();
  const L = id22("listL");
  const key = newDocKey();
  await seedLinkList(opts, L, key);
  const t = await startTomu(opts);
  const before = await outboxOf(opts.dbName!, { [L]: key });
  expect(before).toHaveLength(1);
  await t.forgetList(L);
  expect(t.lists).toEqual([]);
  expect(t.list(L)).toBeNull();
  expect(t.docStatus(L)).toBe("removed");
  expect(await outboxOf(opts.dbName!, { [L]: key })).toEqual(before);
  await t.stop();
});

test("forgetList refuses own lists", async () => {
  const t = await startTomu(offlineOpts());
  const id = await t.createList("A");
  await expect(t.forgetList(id)).rejects.toThrow("own lists are deleted, not removed");
  expect(t.lists.map((l) => l.id)).toEqual([id]);
  await t.stop();
});

test("purgeList deletes own lists for everyone and forgets lists from others", async () => {
  const opts = offlineOpts();
  const own = id22("created");
  const ownKey = newDocKey();
  const L = id22("listL");
  const linkKey = newDocKey();
  const rec = listDoc(own, "own", ownKey);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: "A" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();
  await seedLinkList(opts, L, linkKey);
  const t = await startTomu(opts);
  await t.setBinDays(7);
  await t.binList(own);
  const before = await outboxOf(opts.dbName!, { [L]: linkKey });
  await t.purgeList(own);
  expect(t.bin).toEqual([]);
  expect(t.docStatus(own)).toBe("gone");
  const out = await outboxOf(opts.dbName!, { [own]: ownKey });
  expect(types(out.filter((e) => e.doc === own))).toEqual(["drop"]);
  expect(out.filter((e) => e.doc === L)).toHaveLength(1);
  // A binned list from others: forgotten, nothing new queued.
  await t.binList(L);
  expect(t.bin.map((l) => l.id)).toEqual([L]);
  await t.purgeList(L);
  expect(t.bin).toEqual([]);
  expect(t.docStatus(L)).toBe("removed");
  expect((await outboxOf(opts.dbName!, { [own]: ownKey, [L]: linkKey })).filter((e) => e.doc === L)).toEqual(
    before,
  );
  await t.stop();
});

// ---- purge and links that bring lists back ----

/** Stores an initialised list with a bin time. `key` defaults to a valid one. */
async function seedBinned(
  opts: ReturnType<typeof offlineOpts>,
  id: string,
  origin: "own" | "link" | "label",
  binUntil: number,
  { key = newDocKey(), dropped = false }: { key?: string; dropped?: boolean } = {},
): Promise<string> {
  const rec = listDoc(id, origin, key);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: id.slice(0, 4) }, 2));
  if (dropped) applyToDoc(rec, id22("i3"), op({ t: "drop" }, 3));
  rec.binUntil = binUntil;
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();
  return key;
}

test("a list whose bin time has passed is purged on start", async () => {
  const opts = offlineOpts({ now: () => 10 });
  const own = id22("ownbin");
  const link = id22("linkbin");
  await seedBinned(opts, own, "own", 5);
  await seedBinned(opts, link, "link", 5);
  const t = await startTomu(opts);
  expect(t.lists).toEqual([]);
  expect(t.bin).toEqual([]);
  expect(t.docStatus(own)).toBe("gone");
  expect(t.docStatus(link)).toBe("removed");
  await t.stop();
});

test("purgeDue leaves lists whose time has not come", async () => {
  const clock = fakeClock(10);
  const opts = offlineOpts({ now: clock.now });
  const link = id22("linkbin");
  await seedBinned(opts, link, "link", 20);
  const t = await startTomu(opts);
  expect(t.bin.map((l) => l.id)).toEqual([link]);
  await t.purgeDue();
  expect(t.bin.map((l) => l.id)).toEqual([link]);
  clock.advance(10);
  await t.purgeDue();
  expect(t.bin).toEqual([]);
  expect(t.docStatus(link)).toBe("removed");
  await t.stop();
});

test("a list restored while a purge run is on its way is kept", async () => {
  const clock = fakeClock(10);
  const opts = offlineOpts({ now: clock.now });
  const first = id22("firstbin");
  const own = id22("ownbin");
  await seedBinned(opts, first, "link", 20);
  await seedBinned(opts, own, "own", 21);
  const t = await startTomu(opts);
  clock.advance(20);
  const run = t.purgeDue();
  await t.restoreList(own);
  await run;
  expect(t.docStatus(first)).toBe("removed");
  expect(t.lists.map((l) => l.id)).toEqual([own]);
  expect(await outboxOf(opts.dbName!, {})).toEqual([]);
  await t.stop();
});

test("one failing purge does not stop the others or the start", async () => {
  const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
  const opts = offlineOpts({ now: () => 10 });
  const bad = id22("badbin");
  const link = id22("linkbin");
  await seedBinned(opts, bad, "own", 5, { key: "x" });
  await seedBinned(opts, link, "link", 5);
  const t = await startTomu(opts);
  expect(t.docStatus(link)).toBe("removed");
  expect(t.bin.map((l) => l.id)).toEqual([bad]);
  expect(warn).toHaveBeenCalled();
  warn.mockRestore();
  await t.stop();
});

test("a binned own list dropped elsewhere leaves the bin and purgeDue does not throw", async () => {
  const opts = offlineOpts({ now: () => 10 });
  await seedBinned(opts, id22("dropbin"), "own", 5, { dropped: true });
  const t = await startTomu(opts);
  expect(t.bin).toEqual([]);
  await expect(t.purgeDue()).resolves.toBeUndefined();
  await t.stop();
});

test("opening the link of a forgotten list brings it back as a link list; a deleted list stays blocked", async () => {
  const opts = offlineOpts();
  const L = id22("labell");
  const key = newDocKey();
  const rec = listDoc(L, "label", key);
  applyToDoc(rec, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(rec, id22("i2"), op({ t: "title", text: "Von Lisa" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [rec] });
  await store.close();
  const t = await startTomu(opts);
  await t.forgetList(L);
  expect(t.docStatus(L)).toBe("removed");
  expect(await t.openLink(buildLink(L, key))).toEqual({ id: L });
  expect(t.docStatus(L)).toBe("loading");
  await t.stop();
  const check = await LocalStore.open(opts.dbName!);
  const snap = await check.load();
  await check.close();
  expect(snap.tombstones.has(L)).toBe(false);
  expect(snap.docs.find((d) => d.id === L)!.origin).toBe("link");

  const again = await startTomu(opts);
  const mine = await again.createList("Weg");
  const link = again.shareList(mine);
  await again.deleteList(mine);
  expect(await again.openLink(link)).toBeNull();
  expect(again.docStatus(mine)).toBe("gone");
  await again.stop();
});

test("opening the link of a binned list restores it", async () => {
  const opts = offlineOpts();
  const L = id22("listL");
  const key = newDocKey();
  await seedLinkList(opts, L, key);
  const t = await startTomu(opts);
  await t.setBinDays(7);
  await t.binList(L);
  expect(t.bin.map((l) => l.id)).toEqual([L]);
  expect(await t.openLink(buildLink(L, key))).toEqual({ id: L });
  expect(t.bin).toEqual([]);
  expect(t.lists.map((l) => l.id)).toEqual([L]);
  await t.stop();
});
