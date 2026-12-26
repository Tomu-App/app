<script lang="ts">
  import { BackupError, MIN_PASSWORD } from "@tomu/shared";
  import { getTomu } from "#lib/app/context.ts";
  import { m } from "#lib/paraglide/messages.js";
  import { getLocale } from "#lib/paraglide/runtime.js";
  import RestoreDialog from "./RestoreDialog.svelte";

  let { onrestored }: { onrestored?: () => void } = $props();

  const tomu = getTomu();

  let password = $state("");
  let repeat = $state("");
  let busy = $state(false);
  let error = $state<"short" | "differs" | "too_large" | "failed" | null>(null);
  let restoreOpen = $state(false);

  const messages = {
    short: () => m.backup_password_short(),
    differs: () => m.backup_password_differs(),
    too_large: () => m.backup_too_large(),
    failed: () => m.save_failed(),
  };

  function fileName(date: Date): string {
    const two = (n: number): string => String(n).padStart(2, "0");
    return `tomu-backup-${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}.tomu`;
  }

  function download(text: string): void {
    const url = URL.createObjectURL(new Blob([text], { type: "application/octet-stream" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = fileName(new Date());
    link.click();
    // Revoking right away can pull the file from under a browser that is still fetching it (Safari is
    // a slow reader), so the URL gets a minute.
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
  }

  async function save(e: SubmitEvent): Promise<void> {
    e.preventDefault();
    if (busy) return;
    const normal = password.normalize("NFC");
    if (normal.length < MIN_PASSWORD) error = "short";
    else if (normal !== repeat.normalize("NFC")) error = "differs";
    else error = null;
    if (error) return;
    busy = true;
    try {
      download(await tomu.exportBackup(password));
      await tomu.markBackupSaved();
      password = repeat = "";
    } catch (err) {
      error = err instanceof BackupError && err.reason === "too_large" ? "too_large" : "failed";
    } finally {
      busy = false;
    }
  }
</script>

<section>
  <h2>{m.backup_heading()}</h2>
  <p class="hint">{m.backup_warning()}</p>
  <form onsubmit={save}>
    <label class="field">
      <span>{m.backup_password()}</span>
      <input type="password" autocomplete="new-password" disabled={busy} bind:value={password} />
    </label>
    <label class="field">
      <span>{m.backup_password_repeat()}</span>
      <input type="password" autocomplete="new-password" disabled={busy} bind:value={repeat} />
    </label>
    {#if error}<p class="note" role="alert">{messages[error]()}</p>{/if}
    {#if busy}<p class="note" role="status">{m.backup_working()}</p>{/if}
    <div class="actions">
      <button type="submit" disabled={busy}>{m.backup_save()}</button>
      <button type="button" class="ghost" onclick={() => (restoreOpen = true)}>
        {m.backup_restore_button()}
      </button>
    </div>
  </form>
  {#if tomu.lastBackup > 0}
    <p class="note">
      {m.backup_last({ date: new Date(tomu.lastBackup).toLocaleDateString(getLocale()) })}
    </p>
  {/if}
</section>

<RestoreDialog bind:open={restoreOpen} {onrestored} />

<style>
  section {
    padding: 1.25rem 0;
    border-top: 3px solid var(--rule);
  }
  h2 {
    margin: 0 0 0.5rem;
    font-size: 1.35rem;
    line-height: 1.2;
  }
  .hint {
    margin: 0 0 0.75rem;
    color: var(--ink-soft);
  }
  form {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 0.75rem;
  }
  .field {
    display: flex;
    flex-direction: column;
    align-self: stretch;
    gap: 0.5rem;
    font-weight: 700;
  }
  .note {
    margin: 0;
    font-weight: 700;
  }
  form + .note {
    margin-top: 0.75rem;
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
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 0.75rem;
  }
</style>
