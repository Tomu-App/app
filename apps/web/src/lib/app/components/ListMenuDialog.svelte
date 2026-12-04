<script lang="ts">
  import { MAX_TITLE } from "@tomu/shared";
  import { getBinUndo, getPending, getTomu } from "#lib/app/context.ts";
  import { finalRemovalText } from "#lib/app/lists.ts";
  import { m } from "#lib/paraglide/messages.js";
  import ConfirmDialog from "./ConfirmDialog.svelte";
  import Dialog from "./Dialog.svelte";
  import FolderPicker from "./FolderPicker.svelte";
  import LabelPicker from "./LabelPicker.svelte";

  let {
    listId,
    open = $bindable(false),
    afterRemove,
  }: {
    listId: string;
    open?: boolean;
    /** Runs once the list was moved to the wastebin or removed for good. */
    afterRemove?: () => void;
  } = $props();

  const tomu = getTomu();
  const binUndo = getBinUndo();
  const pending = getPending();
  const info = $derived(tomu.listInfo(listId));
  const own = $derived(info?.origin === "own");

  let mode = $state<"menu" | "rename" | "labels" | "folder">("menu");
  let confirmOpen = $state(false);
  let title = $state("");
  let busy = $state(false);

  $effect(() => {
    if (!open) mode = "menu";
  });

  // The list vanished (dropped elsewhere, reconciled away): nothing is left to act on, so close the menu and any question.
  $effect(() => {
    if (!info) {
      open = false;
      confirmOpen = false;
    }
  });

  /** Opens the dialog straight on the rename form, as if "Rename" had been chosen in the menu. */
  export function startRename(): void {
    show("rename");
    open = true;
  }

  const heading = $derived(
    mode === "rename"
      ? m.rename_title()
      : mode === "labels"
        ? m.menu_labels()
        : mode === "folder"
          ? m.menu_folder()
          : m.menu_title(),
  );
  const valid = $derived(title.trim().length > 0 && !busy);

  // Own lists are deleted for everyone; lists from others only leave this device. Fixed when the question
  // opens, so the text does not change while the dialog closes over a list that is already gone.
  let confirmText = $state({ title: "", body: "", confirm: "" });
  const askText = (): typeof confirmText => finalRemovalText(info?.origin ?? "link");

  function show(next: "rename" | "labels" | "folder"): void {
    if (next === "rename") title = info?.title ?? "";
    mode = next;
  }

  async function rename(e: SubmitEvent): Promise<void> {
    e.preventDefault();
    if (!valid) return;
    busy = true;
    try {
      await tomu.renameList(listId, title);
      open = false;
    } finally {
      busy = false;
    }
  }

  // The choice is saved at once; a label that cannot take the list any more leaves the saved state unchanged.
  async function setLabels(ids: string[]): Promise<void> {
    try {
      await tomu.setListLabels(listId, ids);
    } catch {
      // the picker keeps showing the saved state
    }
  }

  // With the wastebin on, the list goes there at once and the undo bar offers it back; otherwise ask first.
  async function choose(): Promise<void> {
    open = false;
    if (tomu.binDays === 0) {
      confirmText = askText();
      confirmOpen = true;
      return;
    }
    const id = listId;
    // A waiting entry undo would hide the wastebin undo on the bar; send that delete now so this one is shown.
    await pending.flush();
    try {
      await tomu.binList(id);
    } catch (err) {
      console.warn("could not move the list to the wastebin", err);
      return;
    }
    binUndo.show(id);
    afterRemove?.();
  }

  async function remove(): Promise<void> {
    await tomu.purgeList(listId);
    afterRemove?.();
  }
</script>

<Dialog bind:open title={heading}>
  {#if mode === "menu"}
    <ul class="rows">
      <li>
        <a class="row" href={`/list/${listId}/share`} onclick={() => (open = false)}>{m.menu_share()}</a>
      </li>
      <li><button type="button" class="row" onclick={() => show("rename")}>{m.menu_rename()}</button></li>
      <li><button type="button" class="row" onclick={() => show("labels")}>{m.menu_labels()}</button></li>
      <li><button type="button" class="row" onclick={() => show("folder")}>{m.menu_folder()}</button></li>
      <li>
        <button type="button" class="row" onclick={() => void choose()}
          >{own ? m.menu_delete() : m.menu_remove()}</button
        >
      </li>
    </ul>
  {:else if mode === "rename"}
    <form onsubmit={rename}>
      <label class="field">
        <span>{m.new_list_title_field()}</span>
        <input type="text" bind:value={title} maxlength={MAX_TITLE} autocomplete="off" />
      </label>
      <div class="actions">
        <button type="button" onclick={() => (mode = "menu")}>{m.menu_back()}</button>
        <button type="submit" class="solid" disabled={!valid}>{m.new_list_save()}</button>
      </div>
    </form>
  {:else}
    {#if mode === "labels"}
      <LabelPicker
        selected={info?.labelIds ?? []}
        existingList={true}
        onChange={(ids) => void setLabels(ids)}
      />
    {:else}
      <FolderPicker
        selected={info?.folderId ?? null}
        onChange={(id) => void tomu.setListFolder(listId, id)}
      />
    {/if}
    <div class="actions">
      <button type="button" onclick={() => (mode = "menu")}>{m.menu_back()}</button>
    </div>
  {/if}
</Dialog>

<ConfirmDialog
  bind:open={confirmOpen}
  title={confirmText.title}
  body={confirmText.body}
  confirmLabel={confirmText.confirm}
  onConfirm={remove}
/>

<style>
  .rows {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .row {
    display: flex;
    align-items: center;
    box-sizing: border-box;
    width: 100%;
    min-height: 3.5rem;
    padding: 0 0.5rem;
    border: 0;
    border-bottom: 2px solid var(--perf);
    background: transparent;
    color: var(--ink);
    font: inherit;
    font-size: 1.25rem;
    font-weight: 700;
    text-align: left;
    text-decoration: none;
    cursor: pointer;
  }
  .field {
    display: flex;
    flex-direction: column;
    gap: 0.25rem;
    margin-bottom: 1rem;
    font-weight: 700;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 0.75rem;
  }
  .actions button {
    min-width: var(--tap);
    min-height: var(--tap);
    padding: 0 1.25rem;
    border: 3px solid var(--rule);
    border-radius: var(--radius);
    background: transparent;
    color: var(--ink);
    font: inherit;
    font-weight: 700;
    cursor: pointer;
  }
  .actions button.solid {
    background: var(--rule);
    color: var(--sheet);
  }
  .actions button:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }
</style>
