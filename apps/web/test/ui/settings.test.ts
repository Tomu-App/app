// @vitest-environment jsdom
import { newDocKey } from "@tomu/shared";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/svelte";
import { afterEach, expect, test, vi } from "vitest";
import { m } from "#lib/paraglide/messages.js";
import { setLocale } from "#lib/paraglide/runtime.js";
import { LocalStore } from "../../src/lib/tomu/db.ts";
import { applyToDoc } from "../../src/lib/tomu/docs.ts";
import { startTomu, type Tomu } from "#lib/tomu/index.js";
import Page from "../../src/routes/settings/+page.svelte";
import { id22, labelDoc, listDoc, offlineOpts, offlineTomu, op } from "../helpers.ts";
import { renderWithTomu } from "./render.ts";
import { slide } from "./slide.ts";

const started: Tomu[] = [];
const start = async (): Promise<Tomu> => {
  const t = await offlineTomu();
  started.push(t);
  return t;
};

afterEach(async () => {
  cleanup();
  setLocale("de", { reload: false });
  await Promise.all(started.splice(0).map((t) => t.stop()));
});

// Scoped to its form: the backup section's save button has the same word.
const nameSave = () =>
  within(screen.getByLabelText(m.settings_name_field()).closest("form")!).getByRole("button", {
    name: m.item_save(),
  });

test("display name saves trimmed and rejects empty", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  const field = screen.getByLabelText(m.settings_name_field()) as HTMLInputElement;
  await fireEvent.input(field, { target: { value: "   " } });
  await fireEvent.click(nameSave());
  expect(screen.getByText(m.settings_name_empty())).toBeTruthy();
  expect(t.displayName).toBe("");
  await fireEvent.input(field, { target: { value: "  Lena  " } });
  await fireEvent.click(nameSave());
  await waitFor(() => expect(t.displayName).toBe("Lena"));
  expect(screen.getByText(m.settings_name_saved())).toBeTruthy();
});

test("the size slider follows the finger and applies on release", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  const slider = screen.getByRole<HTMLInputElement>("slider", { name: m.settings_size_label() });
  expect(slider.value).toBe("2");
  expect(slider.getAttribute("aria-valuetext")).toBe(m.settings_size_normal());
  await fireEvent.input(slider, { target: { value: "0" } });
  expect(slider.getAttribute("aria-valuetext")).toBe(m.settings_size_smallest());
  expect(t.viewSize).toBe(18);
  await fireEvent.change(slider);
  await waitFor(() => expect(t.viewSize).toBe(14));
  await slide(slider, 4);
  await waitFor(() => expect(t.viewSize).toBe(24));
  expect(slider.value).toBe("4");
});

test("a failed size change shows an error and goes back, a later success clears it", async () => {
  const t = await start();
  vi.spyOn(t, "setViewSize").mockRejectedValueOnce(new Error("write failed"));
  renderWithTomu(Page, {}, t);
  const slider = screen.getByRole<HTMLInputElement>("slider", { name: m.settings_size_label() });
  await slide(slider, 0);
  expect(await screen.findByText(m.save_failed())).toBeTruthy();
  await waitFor(() => expect(slider.value).toBe("2"));
  await slide(slider, 0);
  await waitFor(() => expect(t.viewSize).toBe(14));
  await waitFor(() => expect(screen.queryByText(m.save_failed())).toBeNull());
});

test("a failed name save shows an error and no saved note", async () => {
  const t = await start();
  vi.spyOn(t, "setDisplayName").mockRejectedValueOnce(new Error("write failed"));
  renderWithTomu(Page, {}, t);
  await fireEvent.input(screen.getByLabelText(m.settings_name_field()), { target: { value: "Lena" } });
  await fireEvent.click(nameSave());
  expect(await screen.findByText(m.save_failed())).toBeTruthy();
  expect(screen.queryByText(m.settings_name_saved())).toBeNull();
  await fireEvent.click(nameSave());
  await waitFor(() => expect(t.displayName).toBe("Lena"));
  await waitFor(() => expect(screen.queryByText(m.save_failed())).toBeNull());
  expect(screen.getByText(m.settings_name_saved())).toBeTruthy();
});

test("own labels can be renamed, foreign labels cannot, and neither is shared here", async () => {
  const opts = offlineOpts();
  const A = id22("labelA");
  const L = id22("listL");
  const KL = newDocKey();
  const list = listDoc(L, "label", KL);
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(list, id22("i2"), op({ t: "title", text: "Von Lisa" }, 2));
  const label = labelDoc(A, [[L, KL]], "link", newDocKey());
  applyToDoc(label, id22("m1"), op({ t: "meta", name: "Familie", owner: "Lisa" }, 9));
  const store = await LocalStore.open(opts.dbName!);
  await store.commit({ putDocs: [label, list] });
  await store.close();
  const t = await startTomu(opts);
  started.push(t);
  const own = await t.createLabel("Arbeit");
  renderWithTomu(Page, {}, t);

  // Foreign: no rename, no delete.
  expect(screen.getByText(/Lisa \/ Familie/)).toBeTruthy();
  expect(
    screen.queryByRole("button", { name: m.settings_rename_item({ name: "Lisa / Familie" }) }),
  ).toBeNull();
  expect(
    screen.queryByRole("button", { name: m.settings_delete_item({ name: "Lisa / Familie" }) }),
  ).toBeNull();
  // Sharing lives on the labels page, not in settings.
  expect(screen.queryByRole("link", { name: m.settings_share_item({ name: "Lisa / Familie" }) })).toBeNull();

  // Own private: rename and delete.
  expect(screen.queryByRole("link", { name: m.settings_share_item({ name: "Arbeit" }) })).toBeNull();
  await fireEvent.click(screen.getByRole("button", { name: m.settings_rename_item({ name: "Arbeit" }) }));
  const dialog = screen.getByRole("dialog");
  const input = within(dialog).getByLabelText(m.settings_rename_name_field()) as HTMLInputElement;
  await fireEvent.input(input, { target: { value: "Büro" } });
  await fireEvent.click(within(dialog).getByRole("button", { name: m.item_save() }));
  await waitFor(() => expect(t.labels.find((l) => l.id === own)?.name).toBe("Büro"));
  await fireEvent.click(screen.getByRole("button", { name: m.settings_delete_item({ name: "Büro" }) }));
  await fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: m.item_delete() }));
  await waitFor(() => expect(t.labels.some((l) => l.id === own)).toBe(false));
});

test("deleting a folder moves its lists out", async () => {
  const t = await start();
  const folder = await t.createFolder("Haus");
  const id = await t.createList("Einkauf", [], folder);
  renderWithTomu(Page, {}, t);
  await fireEvent.click(screen.getByRole("button", { name: m.settings_delete_item({ name: "Haus" }) }));
  await fireEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: m.item_delete() }));
  await waitFor(() => expect(t.folders).toHaveLength(0));
  await waitFor(() => expect(t.lists.find((l) => l.id === id)?.folderId).toBeNull());
});

test("language switch changes texts", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  expect(screen.getByRole("heading", { name: "Einstellungen" })).toBeTruthy();
  await fireEvent.click(screen.getByRole("radio", { name: "English" }));
  await waitFor(() => expect(screen.getByRole("heading", { name: "Settings" })).toBeTruthy());
  expect(document.documentElement.lang).toBe("en");
});

test("about links to the legal pages", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  expect(screen.getByRole("link", { name: m.settings_imprint() }).getAttribute("href")).toBe(
    "https://tomu.foo/impressum",
  );
  expect(screen.getByRole("link", { name: m.settings_privacy() }).getAttribute("href")).toBe("/datenschutz");
  await fireEvent.click(screen.getByRole("radio", { name: "English" }));
  await waitFor(() =>
    expect(screen.getByRole("link", { name: "Legal notice" }).getAttribute("href")).toBe(
      "https://tomu.foo/en/legal-notice",
    ),
  );
  expect(screen.getByRole("link", { name: "Privacy" }).getAttribute("href")).toBe("/privacy");
});

test("the wastebin choice saves and the bin link shows only while it holds lists", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  const seven = screen.getByRole("radio", { name: m.settings_bin_7() }) as HTMLInputElement;
  expect((screen.getByRole("radio", { name: m.settings_bin_off() }) as HTMLInputElement).checked).toBe(true);
  expect(seven.type).toBe("radio");
  expect(seven.name).toBe("bin"); // one native group: the arrow keys move between the choices
  await fireEvent.click(seven);
  await waitFor(() => expect(t.binDays).toBe(7));
  await waitFor(() => expect(seven.checked).toBe(true));
  expect(document.querySelector('a[href="/bin"]')).toBeNull();

  const id = await t.createList("Einkauf");
  await t.binList(id);
  const link = await screen.findByRole("link", { name: m.settings_bin_open({ count: 1 }) });
  expect(link.getAttribute("href")).toBe("/bin");

  await fireEvent.click(screen.getByRole("radio", { name: m.settings_bin_off() }));
  await waitFor(() => expect(t.binDays).toBe(0));
  expect(screen.getByRole("link", { name: m.settings_bin_open({ count: 1 }) })).toBeTruthy();
});

test("a failed wastebin save shows an error", async () => {
  const t = await start();
  vi.spyOn(t, "setBinDays").mockRejectedValueOnce(new Error("write failed"));
  renderWithTomu(Page, {}, t);
  await fireEvent.click(screen.getByRole("radio", { name: m.settings_bin_30() }));
  expect(await screen.findByText(m.save_failed())).toBeTruthy();
  // The unsaved click is not left on the screen.
  expect((screen.getByRole("radio", { name: m.settings_bin_off() }) as HTMLInputElement).checked).toBe(true);
  expect((screen.getByRole("radio", { name: m.settings_bin_30() }) as HTMLInputElement).checked).toBe(false);
  await fireEvent.click(screen.getByRole("radio", { name: m.settings_bin_30() }));
  await waitFor(() => expect(t.binDays).toBe(30));
  await waitFor(() => expect(screen.queryByText(m.save_failed())).toBeNull());
});
