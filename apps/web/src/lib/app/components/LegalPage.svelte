<!-- A legal text in one fixed language, whatever language the app is set to. -->
<script lang="ts">
  import Board from "#lib/app/components/Board.svelte";
  import Sheet from "#lib/app/components/Sheet.svelte";
  import { pageTitle } from "#lib/app/title.ts";
  import { m } from "#lib/paraglide/messages.js";

  let {
    lang,
    title,
    html,
    other,
  }: {
    lang: "de" | "en";
    title: string;
    /** Rendered at build time from our own markdown in `src/lib/content` (see `vite/legal-markdown.ts`). */
    html: string;
    /** The same text in the other language. */
    other: { lang: "de" | "en"; href: string; label: string };
  } = $props();
</script>

<svelte:head><title>{pageTitle(title)}</title></svelte:head>

<Board>
  {#snippet start()}
    <a class="back" href="/" {lang}>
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
      {m.back_to_lists({}, { locale: lang })}
    </a>
  {/snippet}
</Board>

<Sheet>
  <article class="selectable" {lang}>
    <h1>{title}</h1>
    <p><a href={other.href} hreflang={other.lang} lang={other.lang}>{other.label}</a></p>
    {@html html}
  </article>
</Sheet>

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
  article {
    overflow-wrap: break-word;
  }
  h1 {
    margin: 0.5rem 0 1rem;
    font-size: 2rem;
    line-height: 1.1;
    hyphens: auto;
  }
  /* The text is rendered markdown. */
  article :global(h2) {
    margin: 2rem 0 0.75rem;
    padding-top: 1.25rem;
    border-top: 3px solid var(--rule);
    font-size: 1.35rem;
    line-height: 1.2;
    hyphens: auto;
  }
  article :global(p),
  article :global(ul) {
    margin: 0 0 0.75rem;
  }
  article :global(ul) {
    padding-left: 1.25rem;
  }
  article :global(li) {
    margin-bottom: 0.5rem;
  }
  article :global(a) {
    color: var(--ink);
    font-weight: 700;
  }
</style>
