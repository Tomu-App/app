<script lang="ts">
  import type { Snippet } from "svelte";
  import { page } from "$app/state";
  import { setBinUndo, setInstall, setPending, setTomu } from "#lib/app/context.ts";
  import { BinUndo } from "#lib/app/bin-undo.svelte.ts";
  import { setupDnd } from "#lib/app/dnd.ts";
  import { isLegalPath } from "#lib/app/legal.ts";
  import { InstallHint } from "#lib/app/install.svelte.ts";
  import { PendingDeletes } from "#lib/app/undo.svelte.ts";
  import { getLocale } from "#lib/paraglide/runtime.js";
  import { m } from "#lib/paraglide/messages.js";
  import type { Tomu } from "#lib/tomu/index.js";
  import Dialog from "./Dialog.svelte";
  import DocumentTitle from "./DocumentTitle.svelte";
  import Onboarding from "./Onboarding.svelte";
  import Sheet from "./Sheet.svelte";
  import UnassignedNotice from "./UnassignedNotice.svelte";
  import UndoBar from "./UndoBar.svelte";

  let {
    tomu,
    children,
    reload = () => location.reload(),
  }: { tomu: Tomu; children?: Snippet; reload?: () => void } = $props();

  // The layout mounts this once, after the start succeeded (a retry only happens before that),
  // so the value never changes while mounted.
  // svelte-ignore state_referenced_locally
  setTomu(tomu);

  setupDnd();

  const pending = new PendingDeletes();
  setPending(pending);

  const binUndo = new BinUndo((id) => tomu.restoreList(id));
  setBinUndo(binUndo);
  $effect(() => () => binUndo.dismiss());

  // Created here, not on the list page: the browser fires `beforeinstallprompt` once per page load,
  // usually while the overview is showing.
  const install = new InstallHint();
  setInstall(install);
  $effect(() => () => install.destroy());

  // A share link opens the shared list straight away, so its recipient sees the list first. The share
  // page moves on to /list/<id>, which stays exempt until the person goes anywhere else (all lists, say);
  // onboarding shows there, and on the next start.
  let viaShare = false;
  const deferOnboarding = $derived.by(() => {
    const path = page.url.pathname;
    if (path.startsWith("/share/")) viaShare = true;
    else if (!path.startsWith("/list/")) viaShare = false;
    return viaShare;
  });

  // Closing the app inside the undo window deletes nothing.
  $effect(() => {
    const discard = (): void => pending.undo();
    window.addEventListener("pagehide", discard);
    return () => {
      window.removeEventListener("pagehide", discard);
      discard();
    };
  });
</script>

<!-- Paraglide does not touch <html> in the browser and app.html ships lang="de", so the shell sets both. -->
<svelte:document
  {@attach (doc) => {
    doc.documentElement.classList.toggle("large", tomu.largeView);
  }}
  {@attach (doc) => {
    doc.documentElement.lang = getLocale();
  }}
/>

{#if isLegalPath(page.url.pathname)}
  {@render children?.()}
  <UndoBar />
{:else if tomu.status === "blocked"}
  <!-- These two titles already say Tomu, so they stand alone. -->
  <DocumentTitle title={m.blocked_title()} />
  <Sheet>
    <h1 class="blocked">{m.blocked_title()}</h1>
    <p>{m.blocked_hint()}</p>
    <button type="button" class="reload" onclick={reload}>{m.blocked_reload()}</button>
  </Sheet>
{:else if !tomu.onboarded && !deferOnboarding}
  <DocumentTitle title={m.onboarding_welcome()} />
  <Onboarding {tomu} />
{:else}
  {@render children?.()}
  <UndoBar />
  <!-- Closing it in any way counts as read. -->
  <Dialog
    bind:open={
      () => tomu.unassigned.length > 0,
      (open) => {
        if (!open) tomu.dismissUnassigned();
      }
    }
    title={m.labels_heading()}
  >
    <UnassignedNotice items={tomu.unassigned} ondone={() => tomu.dismissUnassigned()} />
  </Dialog>
{/if}

<style>
  .blocked {
    font-size: 2rem;
    line-height: 1.15;
    margin: 2rem 0 1rem;
  }
  p {
    font-size: 1.25rem;
  }
  .reload {
    min-width: var(--tap);
    min-height: var(--tap);
    padding: 0 1.25rem;
    border: 3px solid var(--rule);
    border-radius: var(--radius);
    background: transparent;
    color: var(--ink);
    font: inherit;
    font-size: 1.15rem;
    font-weight: 700;
    cursor: pointer;
  }
</style>
