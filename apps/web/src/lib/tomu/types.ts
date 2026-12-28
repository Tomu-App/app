import type { Envelope, LabelState, ListState, ViewSize } from "@tomu/shared";

/** own: created here; link: opened via a single link; label: only reachable via shared labels. */
export type Origin = "own" | "link" | "label";

export type DocBase = {
  id: string;
  key: string;
  origin: Origin;
  /** Known to exist on the server; false only for own docs before POST. */
  created: boolean;
  /** Server said not_found for a foreign doc. */
  missing: boolean;
  /** Server said too_large (doc reached 50,000 ops). */
  full: boolean;
  lastSeq: number;
  /** Private label ids (lists only). */
  labels: string[];
  /** Lists only. */
  folder: string | null;
  /** Position in the overview, local only: smaller is higher up. Lists only (other records hold 0). */
  rank: number;
  /** Local only: purge time in ms since the epoch. Absent means the list is not in the bin. Lists only. */
  binUntil?: number;
};

export type DocRecord = DocBase &
  ({ kind: null; state: null } | { kind: "list"; state: ListState } | { kind: "label"; state: LabelState });

/** `n` is autoincrement and gives FIFO order. */
export type OutboxEntry = { n: number; doc: string; env: Envelope };

/**
 * Private label; id from newDocId(). `key` is the document key that sharing uses, so that one label shared from two
 * devices is one label. Never shown; missing on labels made before labels had one.
 */
export type LocalLabel = { id: string; name: string; key?: string };
export type Folder = { id: string; name: string };
/** How many days a deleted list stays in the local bin; 0 = bin off. */
export type BinDays = 0 | 7 | 30;
/** dropped: deleted for everyone; forgotten: removed on this device only (a link may bring it back). */
export type TombstoneKind = "dropped" | "forgotten";
export type Tombstone = { id: string; kind: TombstoneKind };
export type Settings = {
  clientId: string;
  displayName: string;
  viewSize: ViewSize;
  /** The switch from before `viewSize`; read only where that is missing. */
  largeView?: boolean;
  binDays: BinDays;
  clockLast: number;
  onboarded: boolean;
  /** Version of the derived list state, see `STATE_VERSION`. Missing in records from before it existed. */
  stateVersion: number;
  /** When the last backup file was saved (ms since the epoch); 0 or missing: never. */
  lastBackup?: number;
};

export type Change = {
  putDocs?: DocRecord[];
  deleteDocs?: string[];
  addOutbox?: { doc: string; env: Envelope }[];
  removeOutbox?: { doc: string; id: string }[];
  clearOutbox?: string[];
  addTombstones?: Tombstone[];
  deleteTombstones?: string[];
  putLabels?: LocalLabel[];
  deleteLabels?: string[];
  putFolders?: Folder[];
  deleteFolders?: string[];
  settings?: Partial<Settings>;
};

export type Snapshot = {
  docs: DocRecord[];
  outbox: OutboxEntry[];
  tombstones: Map<string, TombstoneKind>;
  labels: LocalLabel[];
  folders: Folder[];
  settings: Settings;
};

export type SyncStatus = "offline" | "syncing" | "synced" | "blocked";
