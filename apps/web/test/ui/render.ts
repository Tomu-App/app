import { render, type RenderResult } from "@testing-library/svelte";
import type { Component, ComponentProps } from "svelte";
import { BIN_UNDO_KEY, INSTALL_KEY, PENDING_KEY, TOMU_KEY } from "#lib/app/context.ts";
import { BinUndo } from "#lib/app/bin-undo.svelte.ts";
import { InstallHint } from "#lib/app/install.svelte.ts";
import { PendingDeletes } from "#lib/app/undo.svelte.ts";
import type { Tomu } from "#lib/tomu/index.js";

/**
 * Renders a component with `tomu`, `pending` and `binUndo` provided through the app context, as the shell does.
 * Without a `pending`, `install` or `binUndo`, fresh ones are used.
 */
export const renderWithTomu = <C extends Component<any>>(
  component: C,
  props: ComponentProps<C>,
  tomu: Tomu,
  pending: PendingDeletes = new PendingDeletes(),
  install: InstallHint = new InstallHint(),
  binUndo: BinUndo = new BinUndo(async () => {}),
): RenderResult<C> =>
  render(component as never, {
    props,
    context: new Map<symbol, unknown>([
      [TOMU_KEY, tomu],
      [PENDING_KEY, pending],
      [INSTALL_KEY, install],
      [BIN_UNDO_KEY, binUndo],
    ]),
  }) as RenderResult<C>;
