/** The parts of a `beforeNavigate` navigation that decide whether it becomes a full page load. */
type Navigation = { willUnload: boolean; to: { url: URL } | null };

/**
 * Where to send the browser for a full page load, or null to let the client router go on.
 * Once SvelteKit has seen a newer build (`updated.current`), the next in-app navigation reloads fully, so the
 * service worker serves the new shell and the new worker takes over. Navigations that unload the page anyway
 * need nothing extra.
 */
export function fullReloadTarget(updated: boolean, { willUnload, to }: Navigation): string | null {
  return updated && !willUnload && to ? to.url.href : null;
}
