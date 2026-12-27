// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/svelte";
import { afterEach, expect, test } from "vitest";
import legal from "#lib/content/legal.json";
import { setLocale } from "#lib/paraglide/runtime.js";
import German from "../../src/routes/datenschutz/+page.svelte";
import English from "../../src/routes/privacy/+page.svelte";
import { renderLegal } from "../../vite/legal-markdown.ts";

afterEach(() => {
  cleanup();
  setLocale("de", { reload: false });
});

test("each address keeps its language whatever the app is set to, and links the other one", () => {
  setLocale("en", { reload: false });
  render(German);
  expect(document.title).toBe("Datenschutzerklärung · Tomu");
  expect(screen.getByRole("link", { name: "Alle Listen" })).toBeTruthy();
  expect(screen.getByRole("link", { name: "English version" }).getAttribute("href")).toBe("/privacy");
  cleanup();
  setLocale("de", { reload: false });
  render(English);
  expect(document.title).toBe("Privacy policy · Tomu");
  expect(screen.getByRole("link", { name: "All lists" })).toBeTruthy();
  expect(screen.getByRole("link", { name: "Deutsche Fassung" }).getAttribute("href")).toBe("/datenschutz");
});

test("both versions name the controller and the host and have the same sections", () => {
  const read = (page: typeof German) => {
    const { container } = render(page);
    const text = container.textContent;
    const counts = ["h1", "h2", "li", "p"].map((tag) => container.querySelectorAll(tag).length);
    cleanup();
    return { text, counts };
  };
  const [de, en] = [read(German), read(English)];
  for (const { text, counts } of [de, en]) {
    for (const part of [legal.name, ...legal.addressLines, legal.email, legal.hostingDomain])
      expect(text).toContain(part);
    expect(text).not.toContain("{{");
    expect(counts[0]).toBe(1);
  }
  expect(en.counts).toEqual(de.counts);
});

test("an unknown placeholder or a missing title stops the build", () => {
  expect(() => renderLegal("# T\n\n{{nope}}\n")).toThrow("{{nope}}");
  expect(() => renderLegal("No title\n")).toThrow("title");
});
