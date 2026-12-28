// The backup file: an encrypted JSON envelope, documented in protocol/README.md.
import { z } from "zod";
import { fromBase64Url, randomBytes, toBase64Url } from "./encoding.ts";
import { DOC_ID_RE, DOC_KEY_RE, OP_ID_RE } from "./ids.ts";
import type { LabelState } from "./label-state.ts";
import type { ListState } from "./list-state.ts";
import { envelopeSchema, type Envelope } from "./schemas/envelope.ts";

/** UTF-16 units after NFC. Callers check it when saving; reading accepts any password. */
export const MIN_PASSWORD = 8;
export const MAX_BACKUP_BYTES = 64 * 1024 * 1024;

const FORMAT = "tomu-backup";
const VERSION = 1;
const KDF = "PBKDF2-HMAC-SHA256";
const ITERATIONS = 600_000;
const MAX_ITERATIONS = 5_000_000;
const SALT_BYTES = 16;
const NONCE_BYTES = 12;

/** A list's merged state without the applied op ids. */
export type BackupListState = Omit<ListState, "seen">;
/** A label's merged state without the applied op ids, `removed` as an array. */
export type BackupLabelState = Omit<LabelState, "seen" | "removed"> & { removed: string[] };

export type BackupDoc = {
  id: string;
  key: string;
  origin: "own" | "link" | "label";
  /** Known to exist on the server. */
  created: boolean;
  /** Private label ids. */
  labels: string[];
  folder: string | null;
  rank: number;
} & (
  | { kind: null; state: null }
  | { kind: "list"; state: BackupListState }
  | { kind: "label"; state: BackupLabelState }
);

export type BackupPayload = {
  docs: BackupDoc[];
  /** Unsent ops, in send order. */
  outbox: { doc: string; env: Envelope }[];
  tombstones: { id: string; kind: "dropped" | "forgotten" }[];
  /** Private labels. */
  labels: { id: string; name: string; key: string }[];
  folders: { id: string; name: string }[];
  settings: {
    displayName: string;
    /** What a reader from before `viewSize` takes: everything above the normal size. */
    largeView: boolean;
    /** Missing in files from before it existed, see `backupViewSize`. */
    viewSize?: ViewSize;
    binDays: 0 | 7 | 30;
  };
};

/** The steps of the size setting: pixels of the root font at the browser's own text size. */
export const VIEW_SIZES = [14, 16, 18, 21, 24] as const;
export type ViewSize = (typeof VIEW_SIZES)[number];
export const NORMAL_VIEW: ViewSize = 18;

/** The size the old switch between normal and large stands for. */
export const viewSizeOf = (largeView: boolean): ViewSize => (largeView ? 24 : NORMAL_VIEW);
export const backupViewSize = ({ viewSize, largeView }: BackupPayload["settings"]): ViewSize =>
  viewSize ?? viewSizeOf(largeView);

export class BackupError extends Error {
  readonly reason: "not_backup" | "newer_version" | "wrong_password" | "damaged" | "too_large";
  constructor(reason: BackupError["reason"]) {
    super(`backup: ${reason}`);
    this.reason = reason;
    this.name = "BackupError";
  }
}

const docId = z.string().regex(DOC_ID_RE);
const docKey = z.string().regex(DOC_KEY_RE);
const opId = z.string().regex(OP_ID_RE);
const stamp = z.object({ ts: z.int().nonnegative(), c: z.string(), id: z.string() });

// Zod's record (4.6) skips a "__proto__" key without a word, which would read a damaged file as fine. So the key
// is turned away before zod gets to be polite about it.
const record = <K extends z.core.$ZodRecordKey, V extends z.ZodType>(key: K, value: V) =>
  z
    .unknown()
    .refine((v) => typeof v !== "object" || v === null || !Object.hasOwn(v, "__proto__"))
    .pipe(z.record(key, value));

const listState = z.object({
  initialized: z.boolean(),
  title: z.string(),
  titleStamp: stamp.nullable(),
  dropped: z.boolean(),
  items: record(
    z.uuid(),
    z.object({
      text: z.string(),
      textStamp: stamp.nullable(),
      checked: z.boolean(),
      checkedStamp: stamp.nullable(),
      created: stamp.nullable(),
      pos: z.string().nullable(),
      posStamp: stamp.nullable(),
      deleted: z.boolean(),
    }),
  ),
});

const labelState = z.object({
  initialized: z.boolean(),
  name: z.string(),
  nameStamp: stamp.nullable(),
  owner: z.string(),
  ownerStamp: stamp.nullable(),
  links: record(opId, z.object({ list: docId, key: docKey, stamp })),
  removed: z.array(opId),
});

const docBase = {
  id: docId,
  key: docKey,
  origin: z.enum(["own", "link", "label"]),
  created: z.boolean(),
  labels: z.array(docId),
  folder: z.string().min(1).nullable(),
  rank: z.int(),
};
const doc = z.discriminatedUnion("kind", [
  z.object({ ...docBase, kind: z.null(), state: z.null() }),
  z.object({ ...docBase, kind: z.literal("list"), state: listState }),
  z.object({ ...docBase, kind: z.literal("label"), state: labelState }),
]);

const unique = <T extends z.ZodType>(entry: T, idOf: (e: z.output<T>) => string) =>
  z.array(entry).refine((all) => new Set(all.map(idOf)).size === all.length, { error: "duplicate id" });

/** The decrypted content. Unknown fields are stripped, ids of private labels and folders that are gone too. */
export const backupPayloadSchema: z.ZodType<BackupPayload> = z
  .object({
    docs: unique(doc, (d) => d.id),
    outbox: unique(z.object({ doc: docId, env: envelopeSchema }), (e) => `${e.doc}:${e.env.id}`),
    tombstones: unique(z.object({ id: docId, kind: z.enum(["dropped", "forgotten"]) }), (t) => t.id),
    labels: unique(z.object({ id: docId, name: z.string(), key: docKey }), (l) => l.id),
    folders: unique(z.object({ id: z.string().min(1), name: z.string() }), (f) => f.id),
    settings: z.object({
      displayName: z.string(),
      largeView: z.boolean(),
      viewSize: z.literal(VIEW_SIZES).optional(),
      binDays: z.literal([0, 7, 30]),
    }),
  })
  .transform((payload) => {
    const labels = new Set(payload.labels.map((l) => l.id));
    const folders = new Set(payload.folders.map((f) => f.id));
    return {
      ...payload,
      docs: payload.docs.map((d) => ({
        ...d,
        labels: d.labels.filter((l) => labels.has(l)),
        folder: d.folder !== null && folders.has(d.folder) ? d.folder : null,
      })),
    };
  });

const bytes = (length: number) => z.string().refine((s) => fromBase64Url(s)?.length === length);
const headerSchema = z.object({
  kdf: z.object({
    name: z.literal(KDF),
    iterations: z.int().min(ITERATIONS).max(MAX_ITERATIONS),
    salt: bytes(SALT_BYTES),
  }),
  nonce: bytes(NONCE_BYTES),
  content: z.string(),
});

const utf8 = new TextEncoder();
const fromUtf8 = new TextDecoder("utf-8", { fatal: true });

// Binds the header to the ciphertext. Built from the fields, so formatting of the file does not matter.
const aad = (iterations: number, salt: string, nonce: string) =>
  utf8.encode(`${FORMAT}:${VERSION}:${KDF}:${iterations}:${salt}:${nonce}`);

async function deriveKey(
  password: string,
  salt: Uint8Array<ArrayBuffer>,
  iterations: number,
): Promise<CryptoKey> {
  // NFC, because the same umlaut typed on two keyboards need not be the same code points. Never trimmed.
  const material = await crypto.subtle.importKey(
    "raw",
    utf8.encode(password.normalize("NFC")),
    "PBKDF2",
    false,
    ["deriveBits"],
  );
  const bits = await crypto.subtle.deriveBits(
    { name: "PBKDF2", hash: "SHA-256", salt, iterations },
    material,
    256,
  );
  return crypto.subtle.importKey("raw", bits, "AES-GCM", false, ["encrypt", "decrypt"]);
}

/**
 * Builds the text of a backup file. Throws `damaged` for a payload the reader would reject and `too_large` for one
 * over the limit. `opts` exists for tests; production code omits it.
 */
export async function sealBackup(
  payload: BackupPayload,
  password: string,
  opts: { salt?: Uint8Array<ArrayBuffer>; nonce?: Uint8Array<ArrayBuffer> } = {},
): Promise<string> {
  const parsed = backupPayloadSchema.safeParse(payload);
  if (!parsed.success) throw new BackupError("damaged");
  const plain = utf8.encode(JSON.stringify(parsed.data));
  const salt = opts.salt ?? randomBytes(SALT_BYTES);
  const nonce = opts.nonce ?? randomBytes(NONCE_BYTES);
  const header = {
    format: FORMAT,
    version: VERSION,
    kdf: { name: KDF, iterations: ITERATIONS, salt: toBase64Url(salt) },
    nonce: toBase64Url(nonce),
  };
  // The file is ASCII, so its size is known before the slow part: the empty envelope plus the content, which is
  // the plaintext and the 16 byte tag in base64url.
  const size = JSON.stringify({ ...header, content: "" }).length + Math.ceil(((plain.length + 16) * 4) / 3);
  if (size > MAX_BACKUP_BYTES) throw new BackupError("too_large");
  const key = await deriveKey(password, salt, ITERATIONS);
  const content = await crypto.subtle.encrypt(
    {
      name: "AES-GCM",
      iv: nonce,
      additionalData: aad(ITERATIONS, header.kdf.salt, header.nonce),
      tagLength: 128,
    },
    key,
    plain,
  );
  return JSON.stringify({ ...header, content: toBase64Url(new Uint8Array(content)) });
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

/** Reads the text of a backup file. Throws a `BackupError` for anything that cannot be restored. */
export async function openBackup(text: string, password: string): Promise<BackupPayload> {
  // Every UTF-16 unit is at least one byte, so the first test spares encoding a huge string.
  if (text.length > MAX_BACKUP_BYTES || utf8.encode(text).length > MAX_BACKUP_BYTES)
    throw new BackupError("too_large");
  const file = parseJson(text) as { format?: unknown; version?: unknown } | null | undefined;
  if (file?.format !== FORMAT) throw new BackupError("not_backup");
  if (typeof file.version === "number" && Number.isInteger(file.version) && file.version > VERSION)
    throw new BackupError("newer_version");
  const header = headerSchema.safeParse(file);
  if (file.version !== VERSION || !header.success) throw new BackupError("damaged");
  const { kdf, nonce, content } = header.data;
  const cipher = fromBase64Url(content);
  if (!cipher) throw new BackupError("damaged");
  if (!password) throw new BackupError("wrong_password");

  const key = await deriveKey(password, fromBase64Url(kdf.salt)!, kdf.iterations);
  let plain: ArrayBuffer;
  try {
    plain = await crypto.subtle.decrypt(
      {
        name: "AES-GCM",
        iv: fromBase64Url(nonce)!,
        additionalData: aad(kdf.iterations, kdf.salt, nonce),
        tagLength: 128,
      },
      key,
      cipher,
    );
  } catch {
    throw new BackupError("wrong_password");
  }

  let json: unknown;
  try {
    json = JSON.parse(fromUtf8.decode(plain));
  } catch {
    throw new BackupError("damaged");
  }
  const payload = backupPayloadSchema.safeParse(json);
  if (!payload.success) throw new BackupError("damaged");
  return payload.data;
}
