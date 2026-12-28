import { readFileSync } from "node:fs";
import { afterEach, describe, expect, test, vi } from "vitest";
import {
  BackupError,
  backupPayloadSchema,
  backupViewSize,
  MAX_BACKUP_BYTES,
  openBackup,
  sealBackup,
  type BackupPayload,
} from "../src/backup.ts";

// Shared with the other clients, see protocol/README.md.
type Vector = { name: string; password: string; file: string } & (
  { payload: BackupPayload; error?: never } | { error: BackupError["reason"]; payload?: never }
);
const vectors: Vector[] = JSON.parse(
  readFileSync(new URL("../../../protocol/vectors/backup.json", import.meta.url), "utf8"),
);

const full = () => structuredClone(vectors[0]!.payload!);
const password = "correct horse";
const reason = (r: BackupError["reason"]) => expect.objectContaining({ name: "BackupError", reason: r });
const header = async () => JSON.parse(await sealBackup(full(), password));

afterEach(() => void vi.restoreAllMocks());

test("the vectors cover every reader outcome", () => {
  const outcomes = new Set(vectors.map((v) => v.error ?? "payload"));
  expect([...outcomes].sort()).toEqual([
    "damaged",
    "newer_version",
    "not_backup",
    "payload",
    "wrong_password",
  ]);
});

test.each(vectors)("vector: $name", async ({ password, file, payload, error }) => {
  if (error) await expect(openBackup(file, password)).rejects.toEqual(reason(error));
  else expect(await openBackup(file, password)).toEqual(payload);
});

test("round trip, with a fresh salt and nonce each time", async () => {
  const [a, b] = [await sealBackup(full(), password), await sealBackup(full(), password)];
  expect(await openBackup(a, password)).toEqual(full());
  expect(JSON.parse(a)).toMatchObject({
    format: "tomu-backup",
    version: 1,
    kdf: { name: "PBKDF2-HMAC-SHA256", iterations: 600_000 },
  });
  expect(JSON.parse(a).kdf.salt).not.toBe(JSON.parse(b).kdf.salt);
  expect(JSON.parse(a).nonce).not.toBe(JSON.parse(b).nonce);
});

test.each([
  ["an empty string", ""],
  ["an empty object", "{}"],
  ["other JSON", "[1]"],
  ["JSON null", "null"],
  ["another format", '{"format":"zip","version":1}'],
])("%s is not a backup", async (_, text) => {
  await expect(openBackup(text, password)).rejects.toEqual(reason("not_backup"));
});

test.each([599_999, 5_000_001, 600_000.5, "600000"])(
  "iteration count %s is rejected before any key derivation",
  async (iterations) => {
    const file = await header();
    file.kdf.iterations = iterations;
    const derive = vi.spyOn(crypto.subtle, "deriveBits");
    await expect(openBackup(JSON.stringify(file), password)).rejects.toEqual(reason("damaged"));
    expect(derive).not.toHaveBeenCalled();
  },
);

test("a newer version is rejected before any key derivation", async () => {
  const file = await header();
  file.version = 2;
  const derive = vi.spyOn(crypto.subtle, "deriveBits");
  await expect(openBackup(JSON.stringify(file), password)).rejects.toEqual(reason("newer_version"));
  expect(derive).not.toHaveBeenCalled();
});

test("a changed header field or an empty password is a wrong password", async () => {
  const file = await header();
  await expect(openBackup(JSON.stringify(file), "")).rejects.toEqual(reason("wrong_password"));
  const flip = (s: string) => (s.startsWith("A") ? "B" : "A") + s.slice(1);
  for (const changed of [
    { ...file, nonce: flip(file.nonce) },
    { ...file, kdf: { ...file.kdf, salt: flip(file.kdf.salt) } },
    { ...file, kdf: { ...file.kdf, iterations: 600_001 } },
  ])
    await expect(openBackup(JSON.stringify(changed), password)).rejects.toEqual(reason("wrong_password"));
});

test("a file over the limit is refused unread", async () => {
  const parse = vi.spyOn(JSON, "parse");
  // The limit counts UTF-8 bytes: "ä" is one UTF-16 unit and two bytes.
  for (const text of [" ".repeat(MAX_BACKUP_BYTES + 1), "ä".repeat(MAX_BACKUP_BYTES / 2 + 1)])
    await expect(openBackup(text, password)).rejects.toEqual(reason("too_large"));
  expect(parse).not.toHaveBeenCalled();
});

describe("writing", () => {
  test("a payload over the limit is not saved, and costs no key derivation", async () => {
    const payload = full();
    payload.settings.displayName = "x".repeat(MAX_BACKUP_BYTES);
    const derive = vi.spyOn(crypto.subtle, "deriveBits");
    await expect(sealBackup(payload, password)).rejects.toEqual(reason("too_large"));
    expect(derive).not.toHaveBeenCalled();
  });

  test("a payload the reader would reject is not saved", async () => {
    const payload = full();
    payload.docs.push(payload.docs[0]!);
    await expect(sealBackup(payload, password)).rejects.toEqual(reason("damaged"));
  });

  test("unknown fields, such as applied op ids, are not written", async () => {
    const payload = full();
    const list = payload.docs.find((d) => d.kind === "list")!;
    Object.assign(list, { lastSeq: 7, binUntil: 1 });
    Object.assign(list.state!, { seen: { x: true } });
    expect(await openBackup(await sealBackup(payload, password), password)).toEqual(full());
  });
});

describe("payload schema", () => {
  const list = (p: BackupPayload) => p.docs.find((d) => d.kind === "list")!;
  const label = (p: BackupPayload) => p.docs.find((d) => d.kind === "label")!;
  const item = (p: BackupPayload) => Object.values(list(p).state!.items)[0]!;

  // JSON.parse makes "__proto__" an own key, as in a crafted file; an object literal would not.
  const withProto = <T extends object>(record: T, value: unknown): T =>
    JSON.parse(`{"__proto__":${JSON.stringify(value)},${JSON.stringify(record).slice(1)}`);

  test.each<[string, (p: BackupPayload) => void]>([
    ["a duplicate outbox op", (p) => p.outbox.push(p.outbox[0]!)],
    ["a duplicate tombstone", (p) => p.tombstones.push(p.tombstones[0]!)],
    ["a duplicate label", (p) => p.labels.push(p.labels[0]!)],
    ["a duplicate folder", (p) => p.folders.push(p.folders[0]!)],
    ["a missing state field", (p) => delete (item(p) as Partial<{ pos: unknown }>).pos],
    ["a stamp without op id", (p) => delete item(p).textStamp!.id],
    ["a label key that is too short", (p) => (p.labels[0]!.key = "abc")],
    ["an empty folder id", (p) => (p.folders[0]!.id = "")],
    ["a bad doc id", (p) => (list(p).id = "abc")],
    ["an unknown kind", (p) => Object.assign(list(p), { kind: "note" })],
    ["kind null with a state", (p) => Object.assign(list(p), { kind: null })],
    ["an unknown tombstone kind", (p) => Object.assign(p.tombstones[0]!, { kind: "lost" })],
    ["an unknown wastebin setting", (p) => Object.assign(p.settings, { binDays: 8 })],
    ["an unknown view size", (p) => Object.assign(p.settings, { viewSize: 15 })],
    [
      "a link with the op id __proto__",
      (p) => {
        const state = label(p).state as { links: object };
        state.links = withProto(state.links, Object.values(state.links)[0]);
      },
    ],
  ])("rejects %s", (_, break_) => {
    const payload = full();
    break_(payload);
    expect(backupPayloadSchema.safeParse(payload).success).toBe(false);
  });

  test("a file without a view size stands for normal or the largest", () => {
    const settings = { displayName: "", binDays: 0 } as const;
    expect(backupViewSize({ ...settings, largeView: false })).toBe(18);
    expect(backupViewSize({ ...settings, largeView: true })).toBe(24);
    expect(backupViewSize({ ...settings, largeView: false, viewSize: 14 })).toBe(14);
  });

  test("drops private label and folder ids that point nowhere", () => {
    const payload = full();
    list(payload).folder = "gone";
    list(payload).labels.push("AAAAAAAAAAAAAAAAAAAAAA");
    const read = backupPayloadSchema.parse(payload);
    expect(list(read).folder).toBeNull();
    expect(list(read).labels).toEqual(list(full()).labels);
  });
});
