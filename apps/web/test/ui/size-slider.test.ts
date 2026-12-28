// @vitest-environment jsdom
import type { ViewSize } from "@tomu/shared";
import { cleanup, fireEvent, render, screen } from "@testing-library/svelte";
import { afterEach, expect, test } from "vitest";
import SizeSlider from "#lib/app/components/SizeSlider.svelte";
import { slide } from "./slide.ts";

afterEach(cleanup);

test("a drag goes on when the save before it ends", async () => {
  const chosen: ViewSize[] = [];
  let saved = (): void => {};
  const onchoose = (size: ViewSize): Promise<void> => {
    chosen.push(size);
    return new Promise((resolve) => (saved = resolve));
  };
  const { rerender } = render(SizeSlider, { size: 18, onchoose });
  const slider = screen.getByRole<HTMLInputElement>("slider");
  await slide(slider, 4);

  await fireEvent.input(slider, { target: { value: "0" } });
  await rerender({ size: 24, onchoose });
  saved();
  await new Promise((resolve) => setTimeout(resolve));
  expect(slider.value).toBe("0");

  await fireEvent.change(slider);
  expect(chosen).toEqual([24, 14]);
});
