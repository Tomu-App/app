// @vitest-environment jsdom
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { LONG_PRESS_MS, menuPress, PRESS_SLOP_PX } from "#lib/app/press.ts";

let el: HTMLDivElement;
let open: ReturnType<typeof vi.fn<() => void>>;
let cleanup: (() => void) | void;

beforeEach(() => {
  vi.useFakeTimers();
  el = document.createElement("div");
  document.body.append(el);
  open = vi.fn<() => void>();
  cleanup = menuPress(open)(el);
});

afterEach(() => {
  if (typeof cleanup === "function") cleanup();
  el.remove();
  vi.useRealTimers();
});

/** A pointer event; jsdom may lack `PointerEvent`, so a `MouseEvent` carries `pointerType` then. */
const pointer = (type: string, pointerType: string, x = 0, y = 0): Event => {
  const init = { bubbles: true, cancelable: true, clientX: x, clientY: y };
  const e =
    typeof PointerEvent === "function"
      ? new PointerEvent(type, { ...init, pointerType })
      : new MouseEvent(type, init);
  if ((e as PointerEvent).pointerType !== pointerType) {
    Object.defineProperty(e, "pointerType", { value: pointerType });
  }
  el.dispatchEvent(e);
  return e;
};

const click = (): MouseEvent => {
  const e = new MouseEvent("click", { bubbles: true, cancelable: true });
  el.dispatchEvent(e);
  return e;
};

const contextmenu = (): MouseEvent => {
  const e = new MouseEvent("contextmenu", { bubbles: true, cancelable: true });
  el.dispatchEvent(e);
  return e;
};

test("the hold time and the slop are fixed", () => {
  expect(LONG_PRESS_MS).toBe(500);
  expect(PRESS_SLOP_PX).toBe(10);
});

test("a 500 ms touch hold opens once and cancels the following click", () => {
  pointer("pointerdown", "touch");
  vi.advanceTimersByTime(499);
  expect(open).not.toHaveBeenCalled();
  vi.advanceTimersByTime(1);
  expect(open).toHaveBeenCalledOnce();
  vi.advanceTimersByTime(1000);
  pointer("pointerup", "touch");
  expect(click().defaultPrevented).toBe(true);
  expect(open).toHaveBeenCalledOnce();
  // Only the one click after the hold is cancelled.
  expect(click().defaultPrevented).toBe(false);
});

test("a pen hold opens too", () => {
  pointer("pointerdown", "pen");
  vi.advanceTimersByTime(500);
  expect(open).toHaveBeenCalledOnce();
});

test("a quick tap opens nothing and its click goes through", () => {
  pointer("pointerdown", "touch");
  vi.advanceTimersByTime(300);
  pointer("pointerup", "touch");
  vi.advanceTimersByTime(1000);
  expect(open).not.toHaveBeenCalled();
  expect(click().defaultPrevented).toBe(false);
});

test("moving 15 px before 500 ms is a scroll", () => {
  pointer("pointerdown", "touch", 100, 100);
  vi.advanceTimersByTime(200);
  pointer("pointermove", "touch", 100, 115);
  vi.advanceTimersByTime(400);
  expect(open).not.toHaveBeenCalled();
  expect(click().defaultPrevented).toBe(false);
});

test("a small wobble within the slop still opens", () => {
  pointer("pointerdown", "touch", 100, 100);
  pointer("pointermove", "touch", 106, 106);
  vi.advanceTimersByTime(500);
  expect(open).toHaveBeenCalledOnce();
});

test("pointercancel stops the hold", () => {
  pointer("pointerdown", "touch");
  vi.advanceTimersByTime(200);
  pointer("pointercancel", "touch");
  vi.advanceTimersByTime(1000);
  expect(open).not.toHaveBeenCalled();
  expect(click().defaultPrevented).toBe(false);
});

test("right-click opens and blocks the native menu", () => {
  expect(contextmenu().defaultPrevented).toBe(true);
  expect(open).toHaveBeenCalledOnce();
  // A later contextmenu without a pointer (the menu key) opens it again.
  contextmenu();
  expect(open).toHaveBeenCalledTimes(2);
});

test("contextmenu after a long-press does not open twice", () => {
  pointer("pointerdown", "touch");
  vi.advanceTimersByTime(500);
  expect(contextmenu().defaultPrevented).toBe(true);
  expect(open).toHaveBeenCalledOnce();
  // The next press opens again.
  pointer("pointerup", "touch");
  click();
  pointer("pointerdown", "mouse");
  expect(contextmenu().defaultPrevented).toBe(true);
  expect(open).toHaveBeenCalledTimes(2);
});

test("a contextmenu during a touch hold opens once and cancels the following click", () => {
  pointer("pointerdown", "touch");
  vi.advanceTimersByTime(400);
  expect(contextmenu().defaultPrevented).toBe(true);
  vi.advanceTimersByTime(1000);
  expect(open).toHaveBeenCalledOnce();
  expect(click().defaultPrevented).toBe(true);
});

test("a mouse hold opens nothing", () => {
  pointer("pointerdown", "mouse");
  vi.advanceTimersByTime(1000);
  expect(open).not.toHaveBeenCalled();
  expect(click().defaultPrevented).toBe(false);
});

test("cleanup removes the listeners and the timer", () => {
  pointer("pointerdown", "touch");
  if (typeof cleanup === "function") cleanup();
  cleanup = undefined;
  vi.advanceTimersByTime(1000);
  expect(open).not.toHaveBeenCalled();
  expect(contextmenu().defaultPrevented).toBe(false);
  expect(open).not.toHaveBeenCalled();
});
