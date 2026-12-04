<script lang="ts">
  import { getBinUndo, getPending } from "#lib/app/context.ts";
  import { m } from "#lib/paraglide/messages.js";

  const pending = getPending();
  const current = $derived(pending.current);
  const binUndo = getBinUndo();
  const binned = $derived(binUndo.current);
</script>

<div class="bar" role="status">
  {#if current}
    <span class="text">{m.undo_text({ count: current.count })}</span>
    <button type="button" onclick={() => pending.undo()}>{m.undo_button()}</button>
  {:else if binned}
    <span class="text">{m.bin_undo_text()}</span>
    <button type="button" onclick={() => binUndo.undo()}>{m.undo_button()}</button>
  {/if}
</div>

<style>
  /* Empty: out of sight but still in the accessibility tree, so the next message is announced. */
  .bar:empty {
    position: absolute;
    width: 1px;
    height: 1px;
    padding: 0;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
  .bar {
    /* Sticky at the end of the page: it stays in view and never covers the last rows. */
    position: sticky;
    bottom: 0;
    z-index: 20;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    justify-content: space-between;
    gap: 0.5rem 1rem;
    padding: 0.5rem max(1rem, calc((100% - 40rem) / 2 + 1.25rem + 3px))
      calc(0.5rem + env(safe-area-inset-bottom));
    background: var(--ink);
    color: var(--sheet);
    font-size: 1.15rem;
    font-weight: 700;
  }
  button {
    min-width: var(--tap);
    min-height: var(--tap);
    padding: 0 1.25rem;
    border: 3px solid var(--sheet);
    border-radius: var(--radius);
    background: transparent;
    color: inherit;
    font: inherit;
    cursor: pointer;
  }
  button:focus-visible {
    outline: 3px solid var(--sheet);
    outline-offset: 2px;
  }
</style>
