// @vitest-environment jsdom
import { newDocKey } from "@tomu/shared";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/svelte";
import { afterEach, expect, test, vi } from "vitest";
import { m } from "#lib/paraglide/messages.js";
import { startTomu, type Tomu } from "#lib/tomu/index.js";
import { LocalStore } from "../../src/lib/tomu/db.ts";
import { applyToDoc } from "../../src/lib/tomu/docs.ts";
import Page from "../../src/routes/bin/+page.svelte";
import { id22, listDoc, offlineOpts, op } from "../helpers.ts";
import { renderWithTomu } from "./render.ts";

const started: Tomu[] = [];

afterEach(async () => {
  cleanup();
  vi.useRealTimers();
  await Promise.all(started.splice(0).map((t) => t.stop()));
});

const start = async (opts = offlineOpts()): Promise<Tomu> => {
  const t = await startTomu(opts);
  started.push(t);
  return t;
};

test("empty wastebin says so", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  expect(screen.getByRole("heading", { name: m.bin_title() })).toBeTruthy();
  expect(screen.getByText(m.bin_empty())).toBeTruthy();
  expect(screen.getByRole("link", { name: m.settings_title() }).getAttribute("href")).toBe("/settings");
});

test("binned lists show title, origin and days left; restore puts the list back", async () => {
  const t = await start();
  await t.setBinDays(7);
  const id = await t.createList("Einkauf");
  await t.binList(id);
  renderWithTomu(Page, {}, t);
  expect(screen.getByText("Einkauf")).toBeTruthy();
  expect(screen.getByText(m.bin_own())).toBeTruthy();
  expect(screen.getByText(m.bin_days_left_other({ count: 7 }))).toBeTruthy();
  expect(screen.queryByText(m.bin_empty())).toBeNull();
  await fireEvent.click(screen.getByRole("button", { name: m.bin_restore_named({ title: "Einkauf" }) }));
  await waitFor(() => expect(screen.queryByText("Einkauf")).toBeNull());
  expect(t.lists.some((l) => l.id === id)).toBe(true);
  expect(screen.getByText(m.bin_empty())).toBeTruthy();
});

test("the last day reads as one day left", async () => {
  const t = await start();
  await t.setBinDays(7);
  const id = await t.createList("Einkauf");
  await t.binList(id);
  // The page reads the wall clock; only Date is faked, so IndexedDB and timers keep running.
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(Date.now() + 6 * 86_400_000 + 1000);
  renderWithTomu(Page, {}, t);
  expect(screen.getByText(m.bin_days_left_one())).toBeTruthy();
});

test("delete now asks, says it deletes for everyone, and deletes", async () => {
  const t = await start();
  await t.setBinDays(7);
  const id = await t.createList("Einkauf");
  await t.binList(id);
  renderWithTomu(Page, {}, t);
  await fireEvent.click(screen.getByRole("button", { name: m.bin_delete_named({ title: "Einkauf" }) }));
  const dialog = screen.getByRole("dialog");
  expect(within(dialog).getByText(m.delete_list_body())).toBeTruthy();
  expect(t.docStatus(id)).not.toBe("gone");
  await fireEvent.click(within(dialog).getByRole("button", { name: m.delete_list_confirm() }));
  await waitFor(() => expect(t.docStatus(id)).toBe("gone"));
  await waitFor(() => expect(screen.queryByText("Einkauf")).toBeNull());
});

test("remove now for a list from others uses the remove text", async () => {
  const opts = offlineOpts();
  const L = id22("listL");
  const list = listDoc(L, "link", newDocKey());
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(list, id22("i2"), op({ t: "title", text: "Von Lisa" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [list] });
  await store.close();
  const t = await start(opts);
  await t.setBinDays(30);
  await t.binList(L);
  renderWithTomu(Page, {}, t);
  expect(screen.getByText(m.bin_others())).toBeTruthy();
  expect(screen.getByText(m.bin_days_left_other({ count: 30 }))).toBeTruthy();
  await fireEvent.click(screen.getByRole("button", { name: m.bin_remove_named({ title: "Von Lisa" }) }));
  const dialog = screen.getByRole("dialog");
  expect(within(dialog).getByText(m.remove_list_body_link())).toBeTruthy();
  await fireEvent.click(within(dialog).getByRole("button", { name: m.remove_list_confirm() }));
  await waitFor(() => expect(t.docStatus(L)).toBe("removed"));
});

test("a failing restore shows the save error", async () => {
  const t = await start();
  await t.setBinDays(7);
  const id = await t.createList("Einkauf");
  await t.binList(id);
  vi.spyOn(t, "restoreList").mockRejectedValue(new Error("boom"));
  renderWithTomu(Page, {}, t);
  await fireEvent.click(screen.getByRole("button", { name: m.bin_restore_named({ title: "Einkauf" }) }));
  await waitFor(() => expect(screen.getByRole("alert").textContent).toBe(m.save_failed()));
  expect(screen.getByText("Einkauf")).toBeTruthy();
});

test("a failing delete now shows the save error and closes the question", async () => {
  const t = await start();
  await t.setBinDays(7);
  const id = await t.createList("Einkauf");
  await t.binList(id);
  vi.spyOn(t, "purgeList").mockRejectedValue(new Error("boom"));
  renderWithTomu(Page, {}, t);
  await fireEvent.click(screen.getByRole("button", { name: m.bin_delete_named({ title: "Einkauf" }) }));
  await fireEvent.click(
    within(screen.getByRole("dialog")).getByRole("button", { name: m.delete_list_confirm() }),
  );
  await waitFor(() => expect(screen.getByRole("alert").textContent).toBe(m.save_failed()));
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
});
