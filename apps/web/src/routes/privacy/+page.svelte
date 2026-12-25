<script lang="ts">
  import LegalPage from "#lib/app/components/LegalPage.svelte";
  import { PRIVACY_PATHS } from "#lib/app/legal.ts";
  import { html, title } from "#lib/content/privacy.en.md";
</script>

<LegalPage
  lang="en"
  {title}
  {html}
  other={{ lang: "de", href: PRIVACY_PATHS.de, label: "Deutsche Fassung" }}
/>
