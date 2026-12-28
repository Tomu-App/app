// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/svelte";
import { flushSync } from "svelte";
import { afterEach, expect, test, vi } from "vitest";
import StatusBadge from "#lib/app/components/StatusBadge.svelte";
import Shell from "#lib/app/components/Shell.svelte";
import { viewTransition } from "#lib/app/motion.ts";
import { m } from "#lib/paraglide/messages.js";
import type { Tomu } from "#lib/tomu/index.js";
import { page } from "../app-state.svelte.ts";
import { fakeLocks, offlineTomu } from "../helpers.ts";
import ShellFixture from "./ShellFixture.svelte";
import { slide } from "./slide.ts";

const started: Tomu[] = [];
const start = async (locks: LockManager | null = null): Promise<Tomu> => {
  const t = await offlineTomu({ locks });
  started.push(t);
  return t;
};

afterEach(async () => {
  vi.unstubAllGlobals();
  Reflect.deleteProperty(document, "startViewTransition");
  cleanup();
  document.documentElement.className = "";
  page.url = new URL("http://localhost/");
  await Promise.all(started.splice(0).map((t) => t.stop()));
});

test("status badge says offline and synchronisiert", () => {
  render(StatusBadge, { props: { status: "offline" } });
  expect(screen.getByText("offline")).toBeTruthy();
  cleanup();
  render(StatusBadge, { props: { status: "synced" } });
  expect(screen.getByText("synchronisiert")).toBeTruthy();
  cleanup();
  render(StatusBadge, { props: { status: "syncing" } });
  expect(screen.getByText("synchronisiert")).toBeTruthy();
});

test("blocked instance shows the other-tab notice instead of the app", async () => {
  const locks = fakeLocks();
  await start(locks);
  const blocked = await start(locks);
  expect(blocked.status).toBe("blocked");
  const { container } = render(ShellFixture, { props: { tomu: blocked } });
  expect(screen.getByText(m.blocked_title())).toBeTruthy();
  expect(m.blocked_title()).toBe("Tomu ist schon in einem anderen Tab geöffnet");
  expect(container.querySelector("[data-board]")).toBeNull();
  expect(screen.queryByText("app content")).toBeNull();
});

test("blocked notice asks to close the other window and offers a reload button", async () => {
  const locks = fakeLocks();
  await start(locks);
  const blocked = await start(locks);
  const reload = vi.fn();
  render(ShellFixture, { props: { tomu: blocked, reload } });
  expect(screen.getByText(m.blocked_hint())).toBeTruthy();
  expect(m.blocked_hint()).toBe("Schließe das andere Tomu-Fenster und lade diese Seite dann neu.");
  await fireEvent.click(screen.getByRole("button", { name: m.blocked_reload() }));
  expect(reload).toHaveBeenCalledOnce();
});

test("running instance shows the app with its board", async () => {
  const t = await start(fakeLocks());
  await t.completeOnboarding();
  const { container } = render(ShellFixture, { props: { tomu: t } });
  expect(container.querySelector("[data-board]")).not.toBeNull();
  expect(screen.getByText("app content")).toBeTruthy();
  expect(screen.queryByText(m.blocked_title())).toBeNull();
});

test("the size is set on html", async () => {
  const t = await start();
  render(Shell, { props: { tomu: t } });
  expect(document.documentElement.dataset.size).toBe("18");
  await t.setViewSize(14);
  flushSync();
  expect(document.documentElement.dataset.size).toBe("14");
  await t.setViewSize(24);
  flushSync();
  expect(document.documentElement.dataset.size).toBe("24");
});

test("a fresh instance shows onboarding instead of the app", async () => {
  const t = await start();
  render(ShellFixture, { props: { tomu: t } });
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
  expect(screen.queryByText("app content")).toBeNull();
});

test("a share route shows the page and onboarding comes on the next path", async () => {
  const t = await start();
  page.url = new URL("http://localhost/share/x");
  render(ShellFixture, { props: { tomu: t } });
  expect(screen.getByText("app content")).toBeTruthy();
  expect(screen.queryByText(m.onboarding_welcome())).toBeNull();
  page.url = new URL("http://localhost/");
  flushSync();
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
  expect(screen.queryByText("app content")).toBeNull();
});

test("a share link shows the shared list first and onboarding comes on all lists", async () => {
  const t = await start();
  page.url = new URL("http://localhost/share/x");
  render(ShellFixture, { props: { tomu: t } });
  page.url = new URL("http://localhost/list/abc");
  flushSync();
  expect(screen.getByText("app content")).toBeTruthy();
  expect(screen.queryByText(m.onboarding_welcome())).toBeNull();
  page.url = new URL("http://localhost/");
  flushSync();
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
  page.url = new URL("http://localhost/list/abc");
  flushSync();
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
});

test("a list opened without a share link shows onboarding", async () => {
  const t = await start();
  page.url = new URL("http://localhost/list/abc");
  render(ShellFixture, { props: { tomu: t } });
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
  expect(screen.queryByText("app content")).toBeNull();
});

test.each(["/datenschutz", "/privacy"])("%s shows without onboarding and in a blocked tab", async (path) => {
  page.url = new URL(path, "http://localhost");
  const locks = fakeLocks();
  const fresh = await start(locks);
  render(ShellFixture, { props: { tomu: fresh } });
  expect(screen.getByText("app content")).toBeTruthy();
  cleanup();
  const blocked = await start(locks);
  expect(blocked.status).toBe("blocked");
  render(ShellFixture, { props: { tomu: blocked } });
  expect(screen.getByText("app content")).toBeTruthy();
});

test("finishing onboarding shows the app", async () => {
  const t = await start();
  render(ShellFixture, { props: { tomu: t } });
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
  await t.completeOnboarding();
  flushSync();
  expect(screen.getByText("app content")).toBeTruthy();
  expect(screen.queryByText(m.onboarding_welcome())).toBeNull();
});

test("the size from onboarding applies before done", async () => {
  const t = await start();
  render(ShellFixture, { props: { tomu: t } });
  await t.setViewSize(24);
  flushSync();
  expect(document.documentElement.dataset.size).toBe("24");
  expect(screen.getByText(m.onboarding_welcome())).toBeTruthy();
});

test("the size slider in onboarding sets the size on html", async () => {
  const t = await start();
  render(ShellFixture, { props: { tomu: t } });
  await fireEvent.click(screen.getByRole("button", { name: m.onboarding_next() }));
  await fireEvent.input(screen.getByLabelText(m.settings_name_field()), { target: { value: "Lena" } });
  await fireEvent.click(screen.getByRole("button", { name: m.onboarding_next() }));
  await screen.findByRole("heading", { name: m.settings_size_heading() });
  await slide(screen.getByRole("slider", { name: m.settings_size_label() }), 4);
  await waitFor(() => expect(document.documentElement.dataset.size).toBe("24"));
});

test("blocked wins over onboarding", async () => {
  const locks = fakeLocks();
  await start(locks);
  const blocked = await start(locks);
  expect(blocked.onboarded).toBe(false);
  render(ShellFixture, { props: { tomu: blocked } });
  expect(screen.getByText(m.blocked_title())).toBeTruthy();
  expect(screen.queryByText(m.onboarding_welcome())).toBeNull();
});

const navigation = (complete: Promise<void> = Promise.resolve()) =>
  ({ complete }) as unknown as Parameters<typeof viewTransition>[0];

test("a page change starts one view transition that waits for the navigation", async () => {
  let update: (() => Promise<void>) | undefined;
  const start = vi.fn((cb: () => Promise<void>) => {
    update = cb;
    return {};
  });
  Object.defineProperty(document, "startViewTransition", { value: start, configurable: true });
  let finish!: () => void;
  const complete = new Promise<void>((resolve) => (finish = resolve));
  const done = viewTransition(navigation(complete));
  expect(start).toHaveBeenCalledOnce();
  // SvelteKit may go on once the browser has captured the old page.
  const waiting = update!();
  await done;
  let settled = false;
  void waiting.then(() => (settled = true));
  await Promise.resolve();
  expect(settled).toBe(false);
  finish();
  await waiting;
  expect(settled).toBe(true);
});

test("a page change switches at once without view transition support", () => {
  expect(viewTransition(navigation())).toBeUndefined();
});

test("a page change switches at once with reduced motion", () => {
  const start = vi.fn();
  Object.defineProperty(document, "startViewTransition", { value: start, configurable: true });
  vi.stubGlobal("matchMedia", (query: string) => ({ matches: query.includes("reduce") }));
  expect(viewTransition(navigation())).toBeUndefined();
  expect(start).not.toHaveBeenCalled();
});
