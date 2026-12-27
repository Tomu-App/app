<script lang="ts">
  import LegalPage from "#lib/app/components/LegalPage.svelte";
  import { PRIVACY_PATHS } from "#lib/app/legal.ts";
  import { html, title } from "#lib/content/datenschutz.md";
</script>

<LegalPage
  lang="de"
  {title}
  {html}
  other={{ lang: "en", href: PRIVACY_PATHS.en, label: "English version" }}
/>
