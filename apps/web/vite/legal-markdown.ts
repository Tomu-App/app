import MarkdownIt from "markdown-it";
import type { Plugin } from "vite";
import legal from "../src/lib/content/legal.json" with { type: "json" };

const { addressLines, ...rest } = legal;
const values = new Map<string, string>(
  // A backslash at the end of a line is a markdown line break.
  Object.entries({ ...rest, address: addressLines.join("\\\n") }),
);

// Raw HTML in the markdown stays off (the default).
const md = new MarkdownIt();

/** Renders a legal text: fills `{{name}}` from legal.json and splits off the `# title` on its first line. */
export function renderLegal(source: string): { title: string; html: string } {
  const filled = source.replaceAll("\r\n", "\n").replace(/\{\{(.*?)\}\}/g, (_, key: string) => {
    const value = values.get(key.trim());
    if (value === undefined) throw new Error(`Unknown placeholder in legal text: {{${key}}}`);
    return value;
  });
  const [, title, body] = /^# (.+)\n([\s\S]*)$/.exec(filled) ?? [];
  if (!title || !body) throw new Error("A legal text must start with a '# title' line");
  return { title: title.trim(), html: md.render(body) };
}

/** Turns `import { title, html } from "x.md"` into rendered text at build time, so no renderer ships to the browser. */
export function legalMarkdown(): Plugin {
  return {
    name: "tomu-legal-markdown",
    enforce: "pre",
    transform(code, id) {
      if (!id.endsWith(".md")) return;
      const { title, html } = renderLegal(code);
      return {
        code: `export const title = ${JSON.stringify(title)};\nexport const html = ${JSON.stringify(html)};\n`,
        map: null,
        moduleType: "js",
      };
    },
  };
}
