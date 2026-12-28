import { fireEvent } from "@testing-library/svelte";

/** Drags a slider to `value` and lets go. */
export async function slide(slider: HTMLElement, value: number): Promise<void> {
  await fireEvent.input(slider, { target: { value: String(value) } });
  await fireEvent.change(slider);
}
