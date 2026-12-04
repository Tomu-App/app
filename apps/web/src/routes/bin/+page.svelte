<script lang="ts">
  import Board from "#lib/app/components/Board.svelte";
  import ConfirmDialog from "#lib/app/components/ConfirmDialog.svelte";
  import Sheet from "#lib/app/components/Sheet.svelte";
  import StatusBadge from "#lib/app/components/StatusBadge.svelte";
  import { getTomu } from "#lib/app/context.ts";
  import { daysLeft, finalRemovalText } from "#lib/app/lists.ts";
  import { pageTitle } from "#lib/app/title.ts";
  import { m } from "#lib/paraglide/messages.js";
  import type { ListInfo } from "#lib/tomu/index.js";

  const tomu = getTomu();
  const now = Date.now();

  // The question for one binned list; its text is fixed when it opens, so it stays while the dialog closes.
  let askId = $state("");
  let askOpen = $state(false);
  let ask = $state({ title: "", body: "", confirm: "" });
  function startPurge(list: ListInfo): void {
    askId = list.id;
    ask = finalRemovalText(list.origin);
    askOpen = true;
  }
  // A failure shows one message above the list; the question closes either way.
  let failed = $state(false);
  async function confirmPurge(): Promise<void> {
    try {
      await tomu.purgeList(askId);
      failed = false;
    } catch {
      failed = true;
    }
  }
  async function restore(id: string): Promise<void> {
    try {
      await tomu.restoreList(id);
      failed = false;
    } catch {
      failed = true;
    }
  }
</script>

<svelte:head><title>{pageTitle(m.bin_title())}</title></svelte:head>

<Board>
  {#snippet start()}
    <a class="back" href="/settings">
      <svg
        aria-hidden="true"
        viewBox="0 0 24 24"
        width="24"
        height="24"
        fill="none"
        stroke="currentColor"
        stroke-width="3"
        stroke-linecap="square"
      >
        <path d="M15 4l-8 8 8 8" />
      </svg>
      {m.settings_title()}
    </a>
  {/snippet}
  {#snippet end()}
    <StatusBadge status={tomu.status} />
  {/snippet}
</Board>

<Sheet offline={tomu.status === "offline"}>
  <h1>{m.bin_title()}</h1>
  {#if failed}<p class="failed" role="alert">{m.save_failed()}</p>{/if}
  {#if tomu.bin.length === 0}
    <p class="hint">{m.bin_empty()}</p>
  {:else}
    <ul>
      {#each tomu.bin as list (list.id)}
        {@const days = daysLeft(list.binUntil ?? now, now)}
        <li>
          <div class="info">
            <span class="title">{list.title}</span>
            <span class="meta">{list.origin === "own" ? m.bin_own() : m.bin_others()}</span>
            <span class="meta">
              {days === 1 ? m.bin_days_left_one() : m.bin_days_left_other({ count: days })}
            </span>
          </div>
          <span class="actions">
            <button
              type="button"
              class="ghost"
              aria-label={m.bin_restore_named({ title: list.title })}
              onclick={() => void restore(list.id)}
            >
              {m.bin_restore()}
            </button>
            <button
              type="button"
              class="ghost"
              aria-label={list.origin === "own"
                ? m.bin_delete_named({ title: list.title })
                : m.bin_remove_named({ title: list.title })}
              onclick={() => startPurge(list)}
            >
              {list.origin === "own" ? m.bin_delete_now() : m.bin_remove_now()}
            </button>
          </span>
        </li>
      {/each}
    </ul>
  {/if}
</Sheet>

<ConfirmDialog
  bind:open={askOpen}
  title={ask.title}
  body={ask.body}
  confirmLabel={ask.confirm}
  onConfirm={confirmPurge}
/>

<style>
  .back {
    display: inline-flex;
    align-items: center;
    gap: 0.25rem;
    min-height: var(--tap);
    padding-right: 0.5rem;
    color: inherit;
    font-size: 1.15rem;
    font-weight: 700;
    text-decoration: none;
  }
  h1 {
    margin: 0.5rem 0 1rem;
    font-size: 2rem;
    line-height: 1.1;
  }
  .hint {
    margin: 0 0 0.75rem;
    color: var(--ink-soft);
  }
  .failed {
    margin: 0 0 0.75rem;
    font-weight: 700;
  }
  ul {
    margin: 0;
    padding: 0;
    list-style: none;
  }
  li {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 0.5rem 1rem;
    padding: 0.5rem 0;
    border-bottom: 1px dashed var(--perf);
  }
  .info {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }
  .title {
    font-weight: 700;
    overflow-wrap: anywhere;
  }
  .meta {
    color: var(--ink-soft);
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  button {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    min-width: var(--tap);
    min-height: var(--tap);
    padding: 0 1.25rem;
    border: 3px solid var(--rule);
    border-radius: var(--radius);
    background: var(--rule);
    color: var(--sheet);
    font: inherit;
    font-weight: 700;
    cursor: pointer;
  }
  .ghost {
    background: transparent;
    color: var(--ink);
  }
</style>
