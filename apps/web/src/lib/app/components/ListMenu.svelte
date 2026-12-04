<script lang="ts">
  import { goto } from "$app/navigation";
  import { m } from "#lib/paraglide/messages.js";
  import ListMenuDialog from "./ListMenuDialog.svelte";

  let { listId }: { listId: string } = $props();

  let open = $state(false);
  let dialog = $state<ListMenuDialog>();

  /** Opens the dialog straight on the rename form, as if "Rename" had been chosen in the menu. */
  export function startRename(): void {
    dialog?.startRename();
  }
</script>

<button type="button" class="trigger" aria-label={m.menu_open()} onclick={() => (open = true)}>
  <svg aria-hidden="true" viewBox="0 0 24 24" width="24" height="24" fill="currentColor">
    <rect x="3" y="5" width="18" height="3" />
    <rect x="3" y="10.5" width="18" height="3" />
    <rect x="3" y="16" width="18" height="3" />
  </svg>
</button>

<ListMenuDialog bind:this={dialog} bind:open {listId} afterRemove={() => void goto("/")} />

<style>
  .trigger {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: var(--tap);
    height: var(--tap);
    padding: 0;
    border: 3px solid currentColor;
    border-radius: var(--radius);
    background: transparent;
    color: inherit;
    cursor: pointer;
  }
</style>
