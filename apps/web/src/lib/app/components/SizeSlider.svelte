<!-- The size of text and buttons in five steps, for settings and onboarding. -->
<script lang="ts">
  import { VIEW_SIZES, type ViewSize } from "@tomu/shared";
  import { m } from "#lib/paraglide/messages.js";

  let { size, onchoose }: { size: ViewSize; onchoose: (size: ViewSize) => Promise<void> } = $props();

  const names = [
    m.settings_size_smallest,
    m.settings_size_small,
    m.settings_size_normal,
    m.settings_size_large,
    m.settings_size_largest,
  ];

  let dragged = $state<number | null>(null);
  const step = $derived(dragged ?? VIEW_SIZES.indexOf(size));

  // Applying the size on every `input` would be the obvious way, but it resizes the slider under the finger:
  // the same spot is then another step, which resizes it back, and the two argue until somebody lets go.
  // So the handle follows the finger and the page follows on release (`change`).
  async function choose(): Promise<void> {
    const chosen = step;
    try {
      await onchoose(VIEW_SIZES[chosen]!);
    } finally {
      // After a failed save the size is the old one again. A newer drag goes on.
      if (dragged === chosen) dragged = null;
    }
  }
</script>

<div class="row">
  <span class="small" aria-hidden="true">A</span>
  <span class="slider">
    <span class="ticks" aria-hidden="true">
      {#each VIEW_SIZES as s (s)}<span></span>{/each}
    </span>
    <input
      type="range"
      min="0"
      max={VIEW_SIZES.length - 1}
      step="1"
      value={step}
      aria-label={m.settings_size_label()}
      aria-valuetext={names[step]!()}
      oninput={(e) => (dragged = e.currentTarget.valueAsNumber)}
      onchange={choose}
    />
  </span>
  <span class="large" aria-hidden="true">A</span>
</div>
<p aria-hidden="true">{names[step]!()}</p>

<style>
  .row {
    display: flex;
    align-items: center;
    gap: 0.75rem;
  }
  .small,
  .large {
    flex: none;
    font-weight: 700;
    line-height: 1;
  }
  .large {
    font-size: 2rem;
  }
  .slider {
    position: relative;
    display: flex;
    flex: 1;
    min-width: 0;
  }
  /* Each tick lies where the middle of the 2rem handle stops. */
  .ticks {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 0 calc(1rem - 1.5px);
    pointer-events: none;
  }
  .ticks span {
    width: 3px;
    height: 1.25rem;
    background: var(--rule);
  }
  input {
    position: relative;
    appearance: none;
    width: 100%;
    height: var(--tap);
    margin: 0;
    background: transparent;
    cursor: pointer;
  }
  /* One rule per engine: a browser drops a whole rule with a pseudo-element it does not know. */
  input::-webkit-slider-runnable-track {
    height: 3px;
    background: var(--rule);
  }
  input::-moz-range-track {
    height: 3px;
    background: var(--rule);
  }
  input::-webkit-slider-thumb {
    appearance: none;
    box-sizing: border-box;
    width: 2rem;
    height: 2rem;
    margin-top: calc(1.5px - 1rem);
    border: 3px solid var(--sheet);
    border-radius: 50%;
    background: var(--rule);
  }
  input::-moz-range-thumb {
    box-sizing: border-box;
    width: 2rem;
    height: 2rem;
    border: 3px solid var(--sheet);
    border-radius: 50%;
    background: var(--rule);
  }
  p {
    margin: 0.5rem 0 0;
    font-weight: 700;
    text-align: center;
  }
</style>
