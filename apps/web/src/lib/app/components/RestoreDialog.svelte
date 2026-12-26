<script lang="ts">
  import { BackupError, MAX_BACKUP_BYTES, openBackup } from "@tomu/shared";
  import { onDestroy, untrack } from "svelte";
  import { getTomu } from "#lib/app/context.ts";
  import { m } from "#lib/paraglide/messages.js";
  import type { Tomu } from "#lib/tomu/index.js";
  import Dialog from "./Dialog.svelte";
  import UnassignedNotice from "./UnassignedNotice.svelte";

  let {
    open = $bindable(false),
    onrestored,
  }: {
    open?: boolean;
    /** Runs when the dialog closes after a restore, so the result has been on screen first. */
    onrestored?: () => void;
  } = $props();

  const tomu = getTomu();

  let file = $state.raw<File | null>(null);
  let password = $state("");
  let busy = $state(false);
  let error = $state<BackupError["reason"] | "failed" | null>(null);
  let result = $state.raw<Awaited<ReturnType<Tomu["restoreBackup"]>> | null>(null);

  const messages = {
    not_backup: () => m.backup_not_backup(),
    // Only saving has lists that are too large; a file that big is simply not one of ours.
    too_large: () => m.backup_not_backup(),
    newer_version: () => m.backup_newer(),
    wrong_password: () => m.backup_wrong_password(),
    damaged: () => m.backup_damaged(),
    failed: () => m.save_failed(),
  };

  // The screen may go away (settings left, onboarding closed) before the lost labels were read: the app's notice
  // shows them then.
  let gone = false;
  onDestroy(() => {
    gone = true;
    // A closed result counts as read, even if the effect below has not cleared it yet.
    if (open && result) tomu.reportUnassigned(result.unassigned);
  });

  async function restore(e: SubmitEvent): Promise<void> {
    e.preventDefault();
    if (!file || busy) return;
    busy = true;
    error = null;
    try {
      // Before reading: a picked video must not be loaded into memory.
      if (file.size > MAX_BACKUP_BYTES) throw new BackupError("too_large");
      const restored = await tomu.restoreBackup(await openBackup(await file.text(), password));
      if (gone) tomu.reportUnassigned(restored.unassigned);
      else result = restored;
    } catch (err) {
      error = err instanceof BackupError ? err.reason : "failed";
    } finally {
      // Closed while it ran (X or Escape): the result or the failure still has to be seen.
      open = true;
      busy = false;
    }
  }

  // A closed dialog forgets the password and the file.
  $effect(() => {
    if (open || busy) return;
    untrack(() => {
      password = "";
      file = null;
      error = null;
      if (!result) return;
      result = null;
      onrestored?.();
    });
  });
</script>

<Dialog bind:open title={m.backup_restore()}>
  {#if result}
    <p class="added" role="status">{m.backup_restored({ count: result.added })}</p>
    <UnassignedNotice items={result.unassigned} ondone={() => (open = false)} />
  {:else}
    <form onsubmit={restore}>
      <input
        type="file"
        aria-label={m.backup_restore()}
        disabled={busy}
        onchange={(e) => {
          file = e.currentTarget.files?.[0] ?? null;
          error = null;
        }}
      />
      <label class="field">
        <span>{m.backup_password()}</span>
        <input type="password" autocomplete="current-password" disabled={busy} bind:value={password} />
      </label>
      {#if busy}<p class="note" role="status">{m.backup_working()}</p>{/if}
      {#if error}<p class="note" role="alert">{messages[error]()}</p>{/if}
      <div class="actions">
        <button type="button" class="ghost" disabled={busy} onclick={() => (open = false)}
          >{m.confirm_cancel()}</button
        >
        <button type="submit" disabled={!file || busy}>{m.backup_restore_button()}</button>
      </div>
    </form>
  {/if}
</Dialog>

<style>
  form {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
  }
  input[type="file"] {
    min-width: 0;
    min-height: var(--tap);
    font: inherit;
  }
  .field {
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    font-weight: 700;
  }
  .added {
    margin: 0 0 1rem;
    font-size: 1.5rem;
    font-weight: 700;
  }
  .note {
    margin: 0;
    font-weight: 700;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 0.75rem;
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
  button.ghost {
    background: transparent;
    color: var(--ink);
  }
  button:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }
</style>
