/**
 * The undo bar entry after a list went to the wastebin. One list at a time; showing another
 * replaces it. Unlike `PendingDeletes`, the list is already binned, so undo restores it.
 */
export class BinUndo {
  readonly #restore: (listId: string) => Promise<void>;
  readonly #delayMs: number;
  #listId = $state.raw<string | null>(null);
  #timer: ReturnType<typeof setTimeout> | undefined;

  constructor(restore: (listId: string) => Promise<void>, delayMs = 6000) {
    this.#restore = restore;
    this.#delayMs = delayMs;
  }

  /** The list that can be taken out of the wastebin again, for the undo bar. */
  get current(): { listId: string } | null {
    const listId = this.#listId;
    return listId === null ? null : { listId };
  }

  /** Offers the undo for `listId`, replacing any shown one and restarting the timer. */
  show(listId: string): void {
    clearTimeout(this.#timer);
    this.#listId = listId;
    this.#timer = setTimeout(() => this.dismiss(), this.#delayMs);
  }

  /** Restores the shown list. A failure is swallowed: the list may already be purged. */
  async undo(): Promise<void> {
    const listId = this.#listId;
    if (listId === null) return;
    this.dismiss();
    try {
      await this.#restore(listId);
    } catch {
      // Gone for good; nothing to show.
    }
  }

  /** Hides the bar entry without restoring. */
  dismiss(): void {
    clearTimeout(this.#timer);
    this.#timer = undefined;
    this.#listId = null;
  }
}
