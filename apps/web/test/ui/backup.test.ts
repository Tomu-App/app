// @vitest-environment jsdom
import { BackupError, MAX_BACKUP_BYTES, newDocKey, openBackup, sealBackup } from "@tomu/shared";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/svelte";
import { afterEach, expect, test, vi } from "vitest";
import Onboarding from "#lib/app/components/Onboarding.svelte";
import { m } from "#lib/paraglide/messages.js";
import { setLocale } from "#lib/paraglide/runtime.js";
import { startTomu, type Tomu } from "#lib/tomu/index.js";
import { LocalStore } from "../../src/lib/tomu/db.ts";
import { applyToDoc } from "../../src/lib/tomu/docs.ts";
import Page from "../../src/routes/settings/+page.svelte";
import { id22, labelDoc, listDoc, offlineOpts, offlineTomu, op } from "../helpers.ts";
import { renderWithTomu } from "./render.ts";
import ShellFixture from "./ShellFixture.svelte";

vi.mock("$app/state", () => ({ page: { url: new URL("http://localhost/") } }));

const PASSWORD = "geheim-123";
const started: Tomu[] = [];
const start = async (): Promise<Tomu> => {
  const t = await offlineTomu();
  started.push(t);
  return t;
};

afterEach(async () => {
  cleanup();
  vi.restoreAllMocks();
  setLocale("de", { reload: false });
  await Promise.all(started.splice(0).map((t) => t.stop()));
});

const type = (label: string, value: string, root: HTMLElement = document.body) =>
  fireEvent.input(within(root).getByLabelText(label), { target: { value } });
const press = (name: string, root: HTMLElement = document.body) =>
  fireEvent.click(within(root).getByRole("button", { name }));

/** Catches the download instead of letting jsdom navigate. */
const catchDownload = () => {
  const saved: { name: string; blob: Blob }[] = [];
  let blob: Blob;
  URL.createObjectURL = vi.fn((b: Blob) => ((blob = b), "blob:backup"));
  URL.revokeObjectURL = vi.fn();
  vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (this: HTMLAnchorElement) {
    if (this.download) saved.push({ name: this.download, blob });
  });
  return saved;
};

const fill = async (password: string, repeat: string) => {
  await type(m.backup_password(), password);
  await type(m.backup_password_repeat(), repeat);
  await press(m.backup_save(), section());
};

// Scoped: the display name has a save button with the same word.
const section = () => screen.getByRole("heading", { name: m.backup_heading() }).closest("section")!;

test("short and differing passwords block saving", async () => {
  const t = await start();
  const saved = catchDownload();
  const seal = vi.spyOn(t, "exportBackup");
  renderWithTomu(Page, {}, t);
  expect(screen.getByText(m.backup_hint())).toBeTruthy();
  await fill("kurz", "kurz");
  expect(screen.getByText(m.backup_password_short())).toBeTruthy();
  await fill(PASSWORD, PASSWORD + " ");
  expect(screen.getByText(m.backup_password_differs())).toBeTruthy();
  expect(seal).not.toHaveBeenCalled();
  expect(saved).toHaveLength(0);
});

test("the more button explains backups in a dialog", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  expect(screen.queryByText(m.backup_about_forgot())).toBeNull();
  await press(`${m.backup_more()}: ${m.backup_about_title()}`, section());
  const dialog = await screen.findByRole("dialog", { name: m.backup_about_title() });
  expect(within(dialog).getByText(m.backup_about_forgot_text())).toBeTruthy();
  await press(m.backup_close(), dialog);
  await waitFor(() => expect(screen.queryByText(m.backup_about_forgot())).toBeNull());
});

test("saving downloads the dated file and shows the date", async () => {
  const t = await start();
  await t.createList("Einkauf");
  const saved = catchDownload();
  const seal = vi.spyOn(t, "exportBackup");
  renderWithTomu(Page, {}, t);
  await type(m.backup_password(), PASSWORD);
  await type(m.backup_password_repeat(), PASSWORD);
  const button = within(section()).getByRole("button", { name: m.backup_save() }) as HTMLButtonElement;
  void fireEvent.click(button);
  await waitFor(() => expect(button.disabled).toBe(true));
  expect(screen.getByText(m.backup_working())).toBeTruthy();
  void fireEvent.click(button);
  await waitFor(() => expect(saved).toHaveLength(1));
  expect(seal).toHaveBeenCalledOnce();

  const d = new Date();
  const two = (n: number) => String(n).padStart(2, "0");
  expect(saved[0]!.name).toBe(
    `tomu-backup-${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}.tomu`,
  );
  const payload = await openBackup(await saved[0]!.blob.text(), PASSWORD);
  expect(payload.docs).toHaveLength(1);

  await waitFor(() => expect(t.lastBackup).toBeGreaterThan(0));
  const date = new Date(t.lastBackup).toLocaleDateString("de");
  expect(await screen.findByText(m.backup_last({ date }))).toBeTruthy();
  expect((screen.getByLabelText(m.backup_password()) as HTMLInputElement).value).toBe("");
});

test("a backup that is too large says so and keeps the date", async () => {
  const t = await start();
  const saved = catchDownload();
  vi.spyOn(t, "exportBackup").mockRejectedValueOnce(new BackupError("too_large"));
  renderWithTomu(Page, {}, t);
  await fill(PASSWORD, PASSWORD);
  expect(await screen.findByText(m.backup_too_large())).toBeTruthy();
  expect(saved).toHaveLength(0);
  expect(t.lastBackup).toBe(0);
});

/** A backup of a second device holding one list. */
const backupFile = async (): Promise<File> => {
  const source = await start();
  await source.createList("Einkauf");
  return new File([await source.exportBackup(PASSWORD)], "x.tomu");
};

/** Opens the restore dialog, picks `file` and submits `password`. */
const restore = async (file: File, password: string): Promise<HTMLElement> => {
  // Settings has the short button, onboarding the long one.
  await press(
    screen.queryByRole("button", { name: m.backup_restore() })
      ? m.backup_restore()
      : m.backup_restore_button(),
  );
  const dialog = screen.getByRole("dialog");
  await fireEvent.change(dialog.querySelector('input[type="file"]')!, { target: { files: [file] } });
  await type(m.backup_password(), password, dialog);
  await press(m.backup_restore_button(), dialog);
  return dialog;
};

test("a wrong password keeps the dialog open with the message", async () => {
  const file = await backupFile();
  const t = await start();
  renderWithTomu(Page, {}, t);
  const dialog = await restore(file, "falsch-123");
  expect(await within(dialog).findByText(m.backup_wrong_password())).toBeTruthy();
  expect(dialog.hasAttribute("open")).toBe(true);
  expect(t.lists).toHaveLength(0);
});

test.each([
  ["other file", "hallo", () => m.backup_not_backup()],
  ["newer version", '{"format":"tomu-backup","version":2}', () => m.backup_newer()],
  ["damaged file", '{"format":"tomu-backup","version":1}', () => m.backup_damaged()],
])("%s shows its message", async (_, text, message) => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  const dialog = await restore(new File([text], "x.tomu"), PASSWORD);
  expect(await within(dialog).findByText(message())).toBeTruthy();
});

test("a file over 64 MiB is refused unread", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  const file = new File(["x"], "video.mp4");
  Object.defineProperty(file, "size", { value: MAX_BACKUP_BYTES + 1 });
  const read = vi.fn();
  file.text = read;
  const dialog = await restore(file, PASSWORD);
  expect(await within(dialog).findByText(m.backup_not_backup())).toBeTruthy();
  expect(read).not.toHaveBeenCalled();
});

test("the result counts the lists and names the lost labels", async () => {
  const file = await backupFile();
  const t = await start();
  vi.spyOn(t, "restoreBackup").mockResolvedValueOnce({
    added: 2,
    unassigned: [{ list: "Einkauf", label: "Familie" }],
  });
  renderWithTomu(Page, {}, t);
  const dialog = await restore(file, PASSWORD);
  expect(await within(dialog).findByText(m.backup_restored({ count: 2 }))).toBeTruthy();
  expect(within(dialog).getByText(m.backup_unassigned())).toBeTruthy();
  expect(
    within(dialog).getByText(m.backup_unassigned_item({ list: "Einkauf", label: "Familie" })),
  ).toBeTruthy();
  await press(m.backup_close(), dialog);
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
});

test("a dialog closed while restoring comes back with the result", async () => {
  const file = await backupFile();
  const t = await start();
  renderWithTomu(Page, {}, t);
  const dialog = await restore(file, PASSWORD);
  await press(m.dialog_close(), dialog);
  expect(dialog.hasAttribute("open")).toBe(false);
  expect(await screen.findByText(m.backup_restored({ count: 1 }))).toBeTruthy();
  expect(dialog.hasAttribute("open")).toBe(true);
});

test("lost labels outside a restore show a notice until dismissed", async () => {
  const opts = offlineOpts();
  const A = id22("labelA");
  const label = labelDoc(A, [], "link", newDocKey());
  applyToDoc(label, id22("m1"), op({ t: "meta", name: "Familie", owner: "Lisa" }, 9));
  const list = listDoc(id22("listL"), "own", newDocKey());
  applyToDoc(list, id22("i1"), op({ t: "init", kind: "list" }, 1));
  applyToDoc(list, id22("i2"), op({ t: "title", text: "Einkauf" }, 2));
  const store = await LocalStore.open(opts.dbName!);
  // A private label whose id turned out to be a shared one: the start takes it off the list.
  await store.commit({
    putDocs: [{ ...list, labels: [A] }, label],
    putLabels: [{ id: A, name: "Familie" }],
    settings: { onboarded: true },
  });
  await store.close();
  const t = await startTomu(opts);
  started.push(t);
  renderWithTomu(ShellFixture, { tomu: t }, t);
  const item = m.backup_unassigned_item({ list: "Einkauf", label: "Familie" });
  const dialog = await screen.findByRole("dialog");
  expect(within(dialog).getByText(item)).toBeTruthy();
  await press(m.backup_close(), dialog);
  await waitFor(() => expect(screen.queryByText(item)).toBeNull());
  expect(t.unassigned).toHaveLength(0);
});

test("onboarding step 1 offers restore and finishes onboarding after it", async () => {
  const file = await backupFile();
  const t = await start();
  renderWithTomu(Onboarding, { tomu: t }, t);
  const dialog = await restore(file, PASSWORD);
  expect(await within(dialog).findByText(m.backup_restored({ count: 1 }))).toBeTruthy();
  // Not before the result was read: finishing takes the whole onboarding off the screen.
  expect(t.onboarded).toBe(false);
  await press(m.backup_close(), dialog);
  await waitFor(() => expect(t.onboarded).toBe(true));
  expect(t.lists).toHaveLength(1);
});

test("closing the restore dialog without a restore keeps onboarding open", async () => {
  const t = await start();
  renderWithTomu(Onboarding, { tomu: t }, t);
  await press(m.backup_restore());
  await press(m.dialog_close(), screen.getByRole("dialog"));
  expect(t.onboarded).toBe(false);
});

test("a second tap while restoring starts nothing", async () => {
  const file = await backupFile();
  const t = await start();
  const run = vi.spyOn(t, "restoreBackup");
  renderWithTomu(Page, {}, t);
  const dialog = await restore(file, PASSWORD);
  const button = within(dialog).getByRole("button", { name: m.backup_restore_button() }) as HTMLButtonElement;
  await waitFor(() => expect(button.disabled).toBe(true));
  expect(within(dialog).getByText(m.backup_working())).toBeTruthy();
  await fireEvent.submit(dialog.querySelector("form")!);
  await within(dialog).findByText(m.backup_restored({ count: 1 }));
  expect(run).toHaveBeenCalledOnce();
});

test("cancel is disabled while restoring", async () => {
  const file = await backupFile();
  const t = await start();
  renderWithTomu(Page, {}, t);
  const dialog = await restore(file, PASSWORD);
  const cancel = within(dialog).getByRole("button", { name: m.confirm_cancel() }) as HTMLButtonElement;
  await waitFor(() => expect(cancel.disabled).toBe(true));
  await within(dialog).findByText(m.backup_restored({ count: 1 }));
});

test("a restore that fails after the dialog was closed comes back with the message", async () => {
  const file = await backupFile();
  const t = await start();
  renderWithTomu(Page, {}, t);
  const dialog = await restore(file, "falsch-123");
  await press(m.dialog_close(), dialog);
  expect(dialog.hasAttribute("open")).toBe(false);
  expect(await screen.findByText(m.backup_wrong_password())).toBeTruthy();
  expect(dialog.hasAttribute("open")).toBe(true);
});

const LOST = [{ list: "Einkauf", label: "Familie" }];

/** A restore that ends when the test says so. */
const heldRestore = (t: Tomu) => {
  let finish!: () => void;
  const run = vi
    .spyOn(t, "restoreBackup")
    .mockReturnValueOnce(new Promise((resolve) => (finish = () => resolve({ added: 1, unassigned: LOST }))));
  return { run, finish: () => finish() };
};

test("leaving while a restore runs hands the lost labels to the app", async () => {
  const file = await backupFile();
  const t = await start();
  const { run, finish } = heldRestore(t);
  const { unmount } = renderWithTomu(Page, {}, t);
  await restore(file, PASSWORD);
  await waitFor(() => expect(run).toHaveBeenCalled());
  unmount();
  expect(t.unassigned).toHaveLength(0);
  finish();
  await waitFor(() => expect(t.unassigned).toEqual(LOST));
});

test("leaving with the result on screen hands the lost labels to the app", async () => {
  const file = await backupFile();
  const t = await start();
  const { finish } = heldRestore(t);
  const { unmount } = renderWithTomu(Page, {}, t);
  const dialog = await restore(file, PASSWORD);
  finish();
  await within(dialog).findByText(m.backup_restored({ count: 1 }));
  unmount();
  expect(t.unassigned).toEqual(LOST);
});

test.each([
  ["close button", () => m.backup_close()],
  ["dismiss", () => m.dialog_close()],
])("a result closed with the %s does not show again", async (_, name) => {
  const file = await backupFile();
  const t = await start();
  const { finish } = heldRestore(t);
  const { unmount } = renderWithTomu(Page, {}, t);
  const dialog = await restore(file, PASSWORD);
  finish();
  await within(dialog).findByText(m.backup_restored({ count: 1 }));
  await press(name(), dialog);
  unmount();
  expect(t.unassigned).toHaveLength(0);
});

test("the section's short save and restore buttons share a row", async () => {
  const t = await start();
  renderWithTomu(Page, {}, t);
  const save = within(section()).getByRole("button", { name: m.backup_save() });
  const restoreButton = within(section()).getByRole("button", { name: m.backup_restore_button() });
  expect(restoreButton.parentElement).toBe(save.parentElement);
  await fireEvent.click(restoreButton);
  // The dialog's title keeps the full text.
  expect(screen.getByRole("dialog", { name: m.backup_restore() })).toBeTruthy();
});
