import { newDocId, newDocKey } from "@tomu/shared";
import { afterAll, beforeAll, expect, test } from "vitest";
import type { Tomu } from "#lib/tomu/index.js";
import { LocalStore } from "../../src/lib/tomu/db.ts";
import { client, startTestServer, stopClients, TEST_ORIGIN, waitFor } from "./harness.ts";

let server: Awaited<ReturnType<typeof startTestServer>>;
let lisa: Tomu;
let mike: Tomu;
let label: string;
let wochenende: string;
let geburtstag: string;
let privat: string;

beforeAll(async () => {
  server = await startTestServer();
  lisa = await client("lisa", server);
  mike = await client("mike", server);
});
afterAll(async () => {
  await stopClients();
  await server.stop();
});

const titles = (t: Tomu): string[] => t.lists.map((l) => l.title).sort();

test("Lisa shares a label; Mike sees Lisa / Familie with all its lists", async () => {
  await lisa.setDisplayName("Lisa");
  label = await lisa.createLabel("Familie");
  wochenende = await lisa.createList("Wochenende", [label]);
  geburtstag = await lisa.createList("Geburtstag", [label]);
  privat = await lisa.createList("Privat");
  await lisa.addItem(wochenende, "Milch");
  const link = await lisa.shareLabel(label);
  // A link is sent after the docs exist on the server; a doc Mike subscribes to too early is retried only after 60 s.
  await waitFor(() => lisa.status === "synced", 3000);
  await mike.openLink(link);

  await waitFor(
    () => mike.labels.some((l) => l.id === label && l.name === "Familie" && l.shared && l.owner === "Lisa"),
    3000,
  );
  await waitFor(() => titles(mike).join() === "Geburtstag,Wochenende", 3000);
  expect(mike.labels).toContainEqual({ id: label, name: "Familie", shared: true, owner: "Lisa" });
  expect(titles(mike)).toEqual(["Geburtstag", "Wochenende"]);
  for (const l of mike.lists) {
    expect(l.labelIds).toEqual([label]);
    expect(l.origin).toBe("label");
  }
  expect(mike.lists.some((l) => l.id === privat)).toBe(false);
});

test("Mike creates a list with Lisa's label; it appears at Lisa within a second", async () => {
  await mike.createList("Grillen", [label]);
  await waitFor(() => lisa.lists.some((l) => l.title === "Grillen"), 1000);
});

test("removing the label makes the list disappear at Mike only", async () => {
  await lisa.setListLabels(wochenende, []);
  await waitFor(() => !mike.lists.some((l) => l.title === "Wochenende"), 3000);
  expect(mike.docStatus(wochenende)).not.toBe("list");
  expect(lisa.lists.some((l) => l.title === "Wochenende")).toBe(true);
});

test("deleting a list removes it everywhere", async () => {
  await mike.deleteList(geburtstag);
  await waitFor(() => !lisa.lists.some((l) => l.title === "Geburtstag"), 3000);
  await waitFor(() => lisa.docStatus(geburtstag) === "gone", 3000);
  expect(mike.lists.some((l) => l.title === "Geburtstag")).toBe(false);
});

test("removing a shared list at Mike keeps it at Lisa and the label does not bring it back", async () => {
  const ausflug = await lisa.createList("Ausflug", [label]);
  await waitFor(() => mike.lists.some((l) => l.id === ausflug), 3000);
  await mike.forgetList(ausflug);
  expect(mike.lists.some((l) => l.id === ausflug)).toBe(false);
  expect(mike.docStatus(ausflug)).toBe("removed");
  expect(lisa.lists.some((l) => l.id === ausflug)).toBe(true);
  await lisa.addItem(ausflug, "Rucksack");
  expect(lisa.list(ausflug)!.items.map((i) => i.text)).toEqual(["Rucksack"]);
  await waitFor(() => lisa.status === "synced", 3000);
  await waitFor(() => mike.status === "synced", 3000);
  expect(mike.lists.some((l) => l.id === ausflug)).toBe(false);
  expect(mike.docStatus(ausflug)).toBe("removed");
});

test("two devices holding the same label and key both share it and see each other's lists", async () => {
  // One private label on two devices, as after a restore.
  const priv = { id: newDocId(), name: "Verein", key: newDocKey() };
  const device = async (name: string): Promise<Tomu> => {
    const dbName = `${name}-${newDocId()}`;
    const store = await LocalStore.open(dbName);
    await store.commit({ putLabels: [priv] });
    await store.close();
    const t = await client(name, server, undefined, dbName);
    await t.setDisplayName(name);
    return t;
  };
  const anna = await device("Anna");
  const ben = await device("Ben");
  await anna.createList("Training", [priv.id]);
  await ben.createList("Kasse", [priv.id]);

  const first = await anna.shareLabel(priv.id);
  await waitFor(() => anna.status === "synced", 3000);
  const second = await ben.shareLabel(priv.id);
  // Not toBe: a failure would print the link with its key.
  expect(first === second).toBe(true);

  for (const t of [anna, ben]) {
    await waitFor(() => titles(t).join() === "Kasse,Training", 3000);
    expect(t.lists.map((l) => l.labelIds)).toEqual([[priv.id], [priv.id]]);
    expect(t.labels.filter((l) => l.id === priv.id)).toHaveLength(1);
    expect(t.unassigned).toEqual([]);
  }
});

test("the server stores only ciphertext", async () => {
  for (const id of [label, wochenende]) {
    const res = await fetch(`${server.url}/api/docs/${id}/ops`, { headers: { Origin: TEST_ORIGIN } });
    expect(res.status).toBe(200);
    const body = await res.text();
    expect(body.length).toBeGreaterThan(2);
    for (const secret of ["Familie", "Lisa", "Wochenende", "Milch"]) expect(body).not.toContain(secret);
  }
});
