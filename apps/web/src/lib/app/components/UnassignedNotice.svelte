<script lang="ts">
  import { m } from "#lib/paraglide/messages.js";

  /** The lists that lost a private label, and the button that closes the dialog around them. */
  let {
    items,
    ondone,
  }: {
    items: { list: string; label: string }[];
    ondone: () => void;
  } = $props();
</script>

{#if items.length > 0}
  <p>{m.backup_unassigned()}</p>
  <ul>
    <!-- Keyed by place: two lists may share a title. -->
    {#each items as item, place (place)}
      <li>{m.backup_unassigned_item(item)}</li>
    {/each}
  </ul>
{/if}
<div class="actions">
  <button type="button" onclick={ondone}>{m.backup_close()}</button>
</div>

<style>
  p {
    margin: 0 0 0.75rem;
    font-size: 1.15rem;
  }
  ul {
    margin: 0 0 1.25rem;
    padding-left: 1.25rem;
    font-weight: 700;
    overflow-wrap: anywhere;
  }
  .actions {
    display: flex;
    justify-content: flex-end;
  }
  button {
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
</style>
