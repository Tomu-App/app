// Runs the vectors shared with the other clients, see protocol/README.md.
import { readFileSync } from "node:fs";
import { describe, expect, test } from "vitest";
import { applyLabelOp, emptyLabelState, labelMembers, liveLinkIds } from "../src/label-state.ts";
import { buildLink, parseLink } from "../src/link.ts";
import { applyListOp, emptyListState, itemOrder, listView, type ListView } from "../src/list-state.ts";
import { keyBetween, spreadKeys } from "../src/order.ts";
import { labelOpSchema, listOpSchema, opSchema, type LabelOp, type ListOp } from "../src/schemas/ops.ts";

const load = <T>(name: string): T =>
  JSON.parse(readFileSync(new URL(`../../../protocol/vectors/${name}`, import.meta.url), "utf8"));

type OpVector = { name: string; json: string; kind: "list" | "label" | "both" | null };
type OrderVectors = {
  keyBetween: { a: string | null; b: string | null; key: string }[];
  spreadKeys: { n: number; keys: string[] }[];
};
type LinkVectors = {
  build: { docId: string; key: string; link: string }[];
  parse: { input: string; result: { docId: string; key: string } | null }[];
};
type Merge<Op> = { name: string; ops: { id: string; op: Op }[]; orders: number[][] };
type ListMerge = Merge<ListOp> & { view: ListView; itemOrder: string[] };
type LabelMerge = Merge<LabelOp> & {
  initialized: boolean;
  name_: string;
  owner: string;
  members: Record<string, string>;
  live: Record<string, string[]>;
};

const ops = load<OpVector[]>("ops.json");
const order = load<OrderVectors>("order.json");
const links = load<LinkVectors>("links.json");
const listMerges = load<ListMerge[]>("merge-list.json");
const labelMerges = load<LabelMerge[]>("merge-label.json");

// `test.each` over an empty array runs nothing, so an emptied vector array would otherwise pass.
test("no vector array is empty", () => {
  const arrays = {
    ops,
    keyBetween: order.keyBetween,
    spreadKeys: order.spreadKeys,
    build: links.build,
    parse: links.parse,
    listMerges,
    labelMerges,
  };
  for (const [name, vectors] of Object.entries(arrays)) expect(vectors.length, name).toBeGreaterThan(0);
});

test.each(ops)("op: $name", ({ json, kind }) => {
  const op: unknown = JSON.parse(json);
  const list = listOpSchema.safeParse(op).success;
  const label = labelOpSchema.safeParse(op).success;
  expect(list && label ? "both" : list ? "list" : label ? "label" : null).toBe(kind);
  expect(opSchema.safeParse(op).success).toBe(kind !== null);
});

test.each(order.keyBetween)("keyBetween #$#", ({ a, b, key }) => expect(keyBetween(a, b)).toBe(key));

test.each(order.spreadKeys)("spreadKeys($n)", ({ n, keys }) => expect(spreadKeys(n)).toEqual(keys));

test.each(links.build)("buildLink #$#", ({ docId, key, link }) => expect(buildLink(docId, key)).toBe(link));

test.each(links.parse)("parseLink #$#", ({ input, result }) => expect(parseLink(input)).toEqual(result));

/** Every order must name each op exactly once; then each order runs, and the first once more with repeats. */
function arrivals<Op>({ ops, orders }: Merge<Op>): { id: string; op: Op }[][] {
  const all = ops.map((_, i) => i);
  expect(orders.length).toBeGreaterThanOrEqual(4);
  expect(orders).toContainEqual([...all].reverse());
  for (const o of orders) expect([...o].sort((x, y) => x - y)).toEqual(all);
  const logs = orders.map((o) => o.map((i) => ops[i]!));
  return [...logs, logs[0]!.flatMap((entry) => [entry, entry])];
}

describe("list merge", () => {
  test.each(listMerges)("$name", (vector) => {
    for (const { op } of vector.ops) expect(listOpSchema.safeParse(op).success).toBe(true);
    for (const log of arrivals(vector)) {
      const state = log.reduce((s, { id, op }) => applyListOp(s, id, op), emptyListState());
      expect(listView(state)).toEqual(vector.view);
      expect(itemOrder(state)).toEqual(vector.itemOrder);
    }
  });
});

describe("label merge", () => {
  test.each(labelMerges)("$name", (vector) => {
    for (const { op } of vector.ops) expect(labelOpSchema.safeParse(op).success).toBe(true);
    const lists = vector.ops.flatMap(({ op }) => (op.t === "link" || op.t === "unlink" ? [op.list] : []));
    expect(Object.keys(vector.live).sort()).toEqual([...new Set(lists)].sort());
    for (const log of arrivals(vector)) {
      const state = log.reduce((s, { id, op }) => applyLabelOp(s, id, op), emptyLabelState());
      expect([state.initialized, state.name, state.owner]).toEqual([
        vector.initialized,
        vector.name_,
        vector.owner,
      ]);
      expect(Object.fromEntries(labelMembers(state))).toEqual(vector.members);
      for (const [list, ids] of Object.entries(vector.live)) expect(liveLinkIds(state, list)).toEqual(ids);
    }
  });
});
