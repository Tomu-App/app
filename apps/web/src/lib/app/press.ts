import type { Attachment } from "svelte/attachments";

/** How long a finger or pen rests on an element before its menu opens. */
export const LONG_PRESS_MS = 500;
/** How far the finger may move during the hold; more is a scroll and opens nothing. */
export const PRESS_SLOP_PX = 10;

/**
 * Opens a menu by long-press (touch and pen) or right-click (`contextmenu`). The menu opens at most once per
 * press, and the click that ends a long-press which opened it is cancelled, so a link under the finger is not
 * followed. A mouse hold opens nothing: the mouse uses the right button. No vibration.
 */
export function menuPress(open: () => void): Attachment<HTMLElement> {
  return (el) => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let startX = 0;
    let startY = 0;
    // A pointer is down on the element.
    let down = false;
    // Set once the menu opened during the current press; cleared when the press ends.
    let opened = false;
    // Set when a touch or pen press opened the menu; its click must not reach the element.
    let eatClick = false;

    const stop = (): void => {
      clearTimeout(timer);
      timer = undefined;
    };

    const onDown = (e: PointerEvent): void => {
      stop();
      down = true;
      opened = false;
      eatClick = false;
      if (e.pointerType !== "touch" && e.pointerType !== "pen") return;
      startX = e.clientX;
      startY = e.clientY;
      timer = setTimeout(() => {
        timer = undefined;
        opened = true;
        eatClick = true;
        open();
      }, LONG_PRESS_MS);
    };

    // The press is over; a later contextmenu (e.g. from the keyboard) opens the menu again.
    const onEnd = (): void => {
      stop();
      down = false;
      opened = false;
    };

    const onMove = (e: PointerEvent): void => {
      if (timer === undefined) return;
      if (Math.hypot(e.clientX - startX, e.clientY - startY) > PRESS_SLOP_PX) stop();
    };

    const onContextMenu = (e: MouseEvent): void => {
      e.preventDefault();
      if (opened) return;
      // A touch hold that the browser turned into a contextmenu before the timer: same press.
      if (timer !== undefined) eatClick = true;
      stop();
      opened = down;
      open();
    };

    const onClick = (e: MouseEvent): void => {
      if (!eatClick) return;
      eatClick = false;
      e.preventDefault();
      e.stopPropagation();
    };

    el.addEventListener("pointerdown", onDown);
    el.addEventListener("pointermove", onMove);
    el.addEventListener("pointerup", onEnd);
    el.addEventListener("pointercancel", onEnd);
    el.addEventListener("contextmenu", onContextMenu);
    el.addEventListener("click", onClick, { capture: true });
    return () => {
      stop();
      el.removeEventListener("pointerdown", onDown);
      el.removeEventListener("pointermove", onMove);
      el.removeEventListener("pointerup", onEnd);
      el.removeEventListener("pointercancel", onEnd);
      el.removeEventListener("contextmenu", onContextMenu);
      el.removeEventListener("click", onClick, { capture: true });
    };
  };
}
