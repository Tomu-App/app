// Runs protocol/vectors/backup-restore.json, shared with the Kotlin client; see protocol/README.md.
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import {
  backupPayloadSchema,
  decryptOp,
  importDocKey,
  viewSizeOf,
  type BackupPayload,
  type Op,
} from "@tomu/shared";
import { expect, test } from "vitest";
import { planRestore, type DeviceState, type RestorePlan } from "../src/lib/tomu/restore.ts";
import type { DocRecord } from "../src/lib/tomu/types.ts";

type Vector = {
  name: string;
  now: number;
  device: any;
  backup: BackupPayload;
  expected: any;
};

// Vitest runs in apps/web.
const vectors: Vector[] = JSON.parse(
  readFileSync(resolve(process.cwd(), "../../protocol/vectors/backup-restore.json"), "utf8"),
);

/** A record of the vector file as the device stores it: `seen` exists, `removed` is a set, absent stays absent. */
function record({ binUntil, state, ...doc }: any): DocRecord {
  return {
    ...doc,
    ...(binUntil === null ? {} : { binUntil }),
    state: state && {
      ...state,
      ...(state.removed ? { removed: Object.fromEntries(state.removed.map((r: string) => [r, true])) } : {}),
      seen: {},
    },
  };
}

/** Vectors from before the sizes name the normal and the largest one with `largeView`. */
const settingsOf = ({ largeView, ...settings }: any) => ({ viewSize: viewSizeOf(largeView), ...settings });

const deviceOf = ({ device }: Vector): DeviceState => ({
  ...structuredClone(device),
  docs: device.docs.map(record),
  settings: settingsOf(device.settings),
  labels: device.labels.map(({ key, ...label }: any) => (key === null ? label : { ...label, key })),
});

/** The backup's ops by id, decrypted with the key of the record of that doc, in the file or on the device. */
async function opened(device: DeviceState, backup: BackupPayload): Promise<Map<string, Op>> {
  const ops = new Map<string, Op>();
  for (const { doc, env } of backup.outbox) {
    for (const { key } of [...backup.docs, ...device.docs].filter((d) => d.id === doc)) {
      const plain = await decryptOp(doc, await importDocKey(key), env);
      if (plain) ops.set(plain.opId, plain.op);
    }
  }
  return ops;
}

/** What the store does with the plan's change. */
function apply(device: DeviceState, plan: RestorePlan): DeviceState {
  const {
    putDocs,
    addOutbox,
    addTombstones,
    deleteTombstones,
    putLabels,
    deleteLabels,
    putFolders,
    settings,
  } = plan.change;
  const upsert = <T extends { id: string }>(all: T[], put: T[] = []) => [
    ...new Map([...all, ...put].map((e) => [e.id, e])).values(),
  ];
  return {
    docs: upsert(device.docs, putDocs),
    outbox: [...device.outbox, ...(addOutbox ?? []).map(({ doc, env }) => ({ doc, env }))],
    tombstones: upsert(
      device.tombstones.filter((t) => !deleteTombstones?.includes(t.id)),
      addTombstones,
    ),
    labels: upsert(
      device.labels.filter((l) => !deleteLabels?.includes(l.id)),
      putLabels,
    ),
    folders: upsert(device.folders, putFolders),
    settings: { ...device.settings, ...settings } as DeviceState["settings"],
  };
}

const byId = (a: { id: string }, b: { id: string }) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
const byText = (a: unknown, b: unknown) => (JSON.stringify(a) < JSON.stringify(b) ? -1 : 1);

/** Brings a state into the form the vectors are compared in: sets sorted, every field spelled, no `seen`. */
function comparable(s: any) {
  return {
    docs: s.docs
      .map(({ state, binUntil, labels, ...doc }: any) => {
        const { seen: _seen, removed, ...rest } = state ?? {};
        return {
          ...doc,
          labels: [...labels].sort(),
          binUntil: binUntil ?? null,
          state: state && {
            ...rest,
            ...(removed
              ? { removed: (Array.isArray(removed) ? [...removed] : Object.keys(removed)).sort() }
              : {}),
          },
        };
      })
      .sort(byId),
    outbox: s.outbox,
    tombstones: [...s.tombstones].sort(byId),
    labels: s.labels.map((l: any) => ({ ...l, key: l.key ?? null })).sort(byId),
    folders: [...s.folders].sort(byId),
  };
}

async function restore(device: DeviceState, v: Vector) {
  const ops = await opened(device, v.backup);
  const before = structuredClone({ device, backup: v.backup });
  const plan = planRestore(device, v.backup, ops, v.now);
  // Pure: nothing of the input is changed, the caller commits the change or nothing.
  expect({ device, backup: v.backup }).toStrictEqual(before);
  return { plan, state: apply(device, plan) };
}

function check({ plan, state }: Awaited<ReturnType<typeof restore>>, expected: any) {
  const { settings, unassigned, added, clockLast, ...rest } = expected;
  const { clockLast: clock, ...kept } = state.settings;
  expect(comparable(state)).toStrictEqual(comparable(rest));
  expect(kept).toStrictEqual(settingsOf(settings));
  expect([...plan.unassigned].sort(byText)).toStrictEqual([...unassigned].sort(byText));
  expect(plan.added).toBe(added);
  expect(clock).toBe(clockLast);
}

// `test.each` over an empty array runs nothing, so an emptied file would otherwise pass.
test("the restore vectors are not empty", () => expect(vectors.length).toBeGreaterThan(0));

test.each(vectors)("$name", async (v) => {
  expect(backupPayloadSchema.parse(v.backup)).toStrictEqual(v.backup);
  const first = await restore(deviceOf(v), v);
  check(first, v.expected);
  // The same file again: nothing is left to do.
  const second = await restore(first.state, v);
  expect(second.plan.change).toStrictEqual({});
  expect(second.plan.added).toBe(0);
});

test("a restored link op carries its list, so the engine can hold it back until the list exists", async () => {
  const v = vectors.find((c) => c.name.startsWith("rule 8"))!;
  const { plan } = await restore(deviceOf(v), v);
  const ops = await opened(deviceOf(v), v.backup);
  const rows = plan.change.addOutbox!;
  const linked = rows.filter((r) => ops.get(r.env.id)?.t === "link");
  expect(linked).toHaveLength(1);
  for (const row of rows) {
    const op = ops.get(row.env.id);
    expect(row.link).toBe(op?.t === "link" ? op.list : undefined);
  }
});

test("the plan lists every stamp it saw for the engine's clock", async () => {
  const v = vectors.find((c) => c.name === "rule 12: the clock moves past applied ops")!;
  const { plan } = await restore(deviceOf(v), v);
  // The applied del (7000) is in the op only, the title stamp (10) in the state only.
  expect(plan.stamps).toContain(7000);
  expect(plan.stamps).toContain(10);
});
