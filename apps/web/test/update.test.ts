import { describe, expect, it } from "vitest";
import { fullReloadTarget } from "#lib/app/update.ts";

const to = { url: new URL("https://app.tomu.foo/list/abc") };

describe("fullReloadTarget", () => {
  it("returns the target when a new version is live", () => {
    expect(fullReloadTarget(true, { willUnload: false, to })).toBe("https://app.tomu.foo/list/abc");
  });

  it("returns nothing while the running version is current", () => {
    expect(fullReloadTarget(false, { willUnload: false, to })).toBeNull();
  });

  it("returns nothing when the page unloads anyway", () => {
    expect(fullReloadTarget(true, { willUnload: true, to })).toBeNull();
  });

  it("returns nothing without a target", () => {
    expect(fullReloadTarget(true, { willUnload: false, to: null })).toBeNull();
  });
});
