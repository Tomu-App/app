// Runs the vectors shared with the other clients, see protocol/README.md.
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "vitest";
import { cleanMultiline } from "../src/lib/tomu/items.ts";

// Vitest runs in apps/web.
const vectors: { input: string; output: string }[] = JSON.parse(
  readFileSync(resolve(process.cwd(), "../../protocol/vectors/clean-text.json"), "utf8"),
);

// `test.each` over an empty array runs nothing, so an emptied file would otherwise pass.
test("the clean-text vectors are not empty", () => expect(vectors.length).toBeGreaterThan(0));

test.each(vectors)("cleanMultiline #$#", ({ input, output }) => expect(cleanMultiline(input)).toBe(output));
