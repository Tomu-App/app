import { CLIENT_ID_RE, emptyListState } from "@tomu/shared";
import { openDB } from "idb";
import { expect, test } from "vitest";
import { LocalStore } from "../src/lib/tomu/db.ts";
import { STATE_VERSION } from "../src/lib/tomu/migrate.ts";
import { env, freshDbName, labelDoc, listDoc } from "./helpers.ts";

test("first open creates settings with a client id that survives reopening", async () => {
  const name = freshDbName();
  const a = await LocalStore.open(name);
  const s1 = (await a.load()).settings;
  await a.close();
  const b = await LocalStore.open(name);
  const s2 = (await b.load()).settings;
  expect(s1).toEqual({
    clientId: expect.stringMatching(CLIENT_ID_RE),
    displayName: "",
    viewSize: 18,
    binDays: 0,
    clockLast: 0,
    lastBackup: 0,
    onboarded: false,
    stateVersion: STATE_VERSION,
  });
  expect(s2.clientId).toBe(s1.clientId);
});

test("close waits for a pending commit", async () => {
  const name = freshDbName();
  const a = await LocalStore.open(name);
  const write = a.commit({ settings: { viewSize: 24 } });
  await a.close();
  await expect(write).resolves.toBeUndefined();
  const b = await LocalStore.open(name);
  expect((await b.load()).settings.viewSize).toBe(24);
});

test("a record from before the sizes keeps its large or normal view", async () => {
  const s = await LocalStore.open(freshDbName());
  await s.commit({ settings: { viewSize: undefined, largeView: true } });
  expect((await s.load()).settings.viewSize).toBe(24);
  await s.commit({ settings: { viewSize: undefined, largeView: false } });
  expect((await s.load()).settings.viewSize).toBe(18);
  await s.commit({ settings: { viewSize: 14 } });
  expect((await s.load()).settings.viewSize).toBe(14);
});

test("a stored record without onboarded counts as onboarded when it has a display name", async () => {
  const s = await LocalStore.open(freshDbName());
  // Old record: the field is missing.
  await s.commit({ settings: { displayName: "Lisa", onboarded: undefined } });
  expect((await s.load()).settings.onboarded).toBe(true);
});

test("a stored record without onboarded and without a name is not onboarded", async () => {
  const s = await LocalStore.open(freshDbName());
  await s.commit({ settings: { onboarded: undefined } });
  expect((await s.load()).settings.onboarded).toBe(false);
});

test("a legacy record without a name stays not onboarded after the name is saved", async () => {
  const name = freshDbName();
  const a = await LocalStore.open(name);
  await a.commit({ settings: { onboarded: undefined } });
  expect((await a.load()).settings.onboarded).toBe(false);
  // Onboarding step 2 saves the name, then the person reloads before pressing Done.
  await a.commit({ settings: { displayName: "Lena" } });
  await a.close();
  const b = await LocalStore.open(name);
  expect((await b.load()).settings.onboarded).toBe(false);
});

test("a legacy record with a name stays onboarded after the name changes", async () => {
  const name = freshDbName();
  const a = await LocalStore.open(name);
  await a.commit({ settings: { displayName: "Lisa", onboarded: undefined } });
  expect((await a.load()).settings.onboarded).toBe(true);
  await a.commit({ settings: { displayName: "" } });
  await a.close();
  const b = await LocalStore.open(name);
  expect((await b.load()).settings.onboarded).toBe(true);
});

test("commit writes all stores in one transaction and load reads them back", async () => {
  const s = await LocalStore.open(freshDbName());
  await s.commit({
    putDocs: [listDoc("L")],
    addOutbox: [
      { doc: "L", env: env("a") },
      { doc: "L", env: env("b") },
    ],
    addTombstones: [{ id: "T", kind: "dropped" }],
    putLabels: [{ id: "P", name: "Familie" }],
    putFolders: [{ id: "F", name: "Haus" }],
    settings: { displayName: "Lisa" },
  });
  const snap = await s.load();
  expect(snap.docs.map((d) => d.id)).toEqual(["L"]);
  expect(snap.outbox.map((o) => o.env.id)).toEqual([env("a").id, env("b").id]);
  expect(snap.tombstones).toEqual(new Map([["T", "dropped"]]));
  expect(snap.labels).toEqual([{ id: "P", name: "Familie" }]);
  expect(snap.folders).toEqual([{ id: "F", name: "Haus" }]);
  expect(snap.settings.displayName).toBe("Lisa");
});

test("removeOutbox removes by doc and op id, clearOutbox by doc", async () => {
  const s = await LocalStore.open(freshDbName());
  await s.commit({
    addOutbox: [
      { doc: "A", env: env("a1") },
      { doc: "A", env: env("a2") },
      { doc: "B", env: env("b1") },
    ],
  });
  await s.commit({ removeOutbox: [{ doc: "A", id: env("a1").id }] });
  expect((await s.load()).outbox.map((o) => o.env.id)).toEqual([env("a2").id, env("b1").id]);
  // Same op id in another doc is untouched.
  await s.commit({ removeOutbox: [{ doc: "B", id: env("a2").id }] });
  expect((await s.load()).outbox).toHaveLength(2);
  await s.commit({ clearOutbox: ["A"] });
  const rest = (await s.load()).outbox;
  expect(rest.map((o) => [o.doc, o.env.id])).toEqual([["B", env("b1").id]]);
});

test("a failing commit writes nothing", async () => {
  const s = await LocalStore.open(freshDbName());
  await expect(
    s.commit({ putDocs: [listDoc("L")], putFolders: [{ id: undefined as never, name: "x" }] }),
  ).rejects.toThrow();
  expect((await s.load()).docs).toEqual([]);
  // The store stays usable after a failure.
  await s.commit({ putDocs: [listDoc("M")] });
  expect((await s.load()).docs.map((d) => d.id)).toEqual(["M"]);
});

test("commits are applied in call order", async () => {
  const s = await LocalStore.open(freshDbName());
  void s.commit({ settings: { displayName: "A" } });
  await s.commit({ settings: { displayName: "B" } });
  expect((await s.load()).settings.displayName).toBe("B");
});

test("list state with thousands of seen ids round-trips", async () => {
  const s = await LocalStore.open(freshDbName());
  const doc = listDoc("L");
  const state = emptyListState();
  for (let i = 0; i < 5000; i++) state.seen[`op-${i}`] = true;
  doc.state = state;
  await s.commit({ putDocs: [doc] });
  const back = (await s.load()).docs[0];
  expect(back).toEqual(doc);
  expect(Object.keys(back?.state?.seen ?? {})).toHaveLength(5000);
});

test("a record without stateVersion has its lists refetched once, the outbox stays", async () => {
  const name = freshDbName();
  const s = await LocalStore.open(name);
  const list = listDoc("L");
  list.lastSeq = 5;
  const label = labelDoc("B", [["L", "k"]]);
  label.lastSeq = 3;
  await s.commit({
    putDocs: [list, label],
    addOutbox: [
      { doc: "L", env: env("a") },
      { doc: "L", env: env("b") },
    ],
    settings: { stateVersion: undefined },
  });
  const snap = await s.load();
  expect(snap.docs.find((d) => d.id === "L")!.lastSeq).toBe(0);
  expect(snap.docs.find((d) => d.id === "B")!.lastSeq).toBe(3);
  expect(snap.outbox.map((o) => o.env.id)).toEqual([env("a").id, env("b").id]);
  expect(snap.settings.stateVersion).toBe(STATE_VERSION);

  // The rebuild runs once: progress made afterwards is kept.
  await s.commit({ putDocs: [{ ...list, lastSeq: 9 }] });
  await s.close();
  const again = await LocalStore.open(name);
  const second = await again.load();
  expect(second.docs.find((d) => d.id === "L")!.lastSeq).toBe(9);
  expect(second.settings.stateVersion).toBe(STATE_VERSION);
});

test("fresh settings have the bin off", async () => {
  const s = await LocalStore.open(freshDbName());
  expect((await s.load()).settings.binDays).toBe(0);
});

test("stored settings without binDays load with the bin off", async () => {
  const name = freshDbName();
  const a = await LocalStore.open(name);
  await a.close();
  const raw = await openDB(name, 1);
  const current = await raw.get("settings", "settings");
  delete current.binDays;
  await raw.put("settings", current, "settings");
  raw.close();
  const b = await LocalStore.open(name);
  expect((await b.load()).settings.binDays).toBe(0);
});

test("tombstones keep their kind; legacy tombstones count as dropped", async () => {
  const name = freshDbName();
  const a = await LocalStore.open(name);
  await a.close();
  const raw = await openDB(name, 1);
  await raw.put("tombstones", { id: "a" });
  raw.close();
  const s = await LocalStore.open(name);
  await s.commit({ addTombstones: [{ id: "b", kind: "forgotten" }] });
  expect((await s.load()).tombstones).toEqual(
    new Map([
      ["a", "dropped"],
      ["b", "forgotten"],
    ]),
  );
});

test("deleteTombstones removes a tombstone", async () => {
  const s = await LocalStore.open(freshDbName());
  await s.commit({ addTombstones: [{ id: "b", kind: "forgotten" }] });
  await s.commit({ deleteTombstones: ["b"] });
  expect((await s.load()).tombstones.has("b")).toBe(false);
});

test("binUntil round-trips and is absent on records without it", async () => {
  const s = await LocalStore.open(freshDbName());
  await s.commit({ putDocs: [{ ...listDoc("L"), binUntil: 123 }, listDoc("M")] });
  const docs = new Map((await s.load()).docs.map((d) => [d.id, d]));
  expect(docs.get("L")?.binUntil).toBe(123);
  expect("binUntil" in docs.get("M")!).toBe(false);
});
