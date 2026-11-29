#!/usr/bin/env node
// Lists strings that still need translating, plus translations whose placeholders don't match the English source.
// Usage, from the repository root: missing_translations.ts [locale ...], e.g. `de pt-rBR`. No locale means all.
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { Exit, fail } from "../../../../scripts/lib/cli.ts";

const STRINGS_DIR = "core/strings/src/main/res";

interface Resource {
  name: string;
  // Plural items by quantity. A plain string has a single entry with an empty key.
  texts: Map<string, string>;
  comment?: string;
}

const ENTITIES: Record<string, string> = { lt: "<", gt: ">", amp: "&", quot: '"', apos: "'" };

function textContent(xml: string): string {
  return xml
    .replace(/<!--[\s\S]*?-->/g, "")
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, (_, data: string) => data.replace(/&/g, "&amp;").replace(/</g, "&lt;"))
    .replace(/<[^>]*>/g, "")
    .replace(/&(#x[0-9a-fA-F]+|#\d+|\w+);/g, (entity, name: string) => {
      if (name.startsWith("#x")) return String.fromCodePoint(parseInt(name.slice(2), 16));
      if (name.startsWith("#")) return String.fromCodePoint(parseInt(name.slice(1), 10));
      return ENTITIES[name] ?? entity;
    });
}

function attribute(attributes: string, name: string): string {
  const match = new RegExp(`(?:^|\\s)${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)')`).exec(attributes);
  return match ? textContent(match[1] ?? match[2] ?? "") : "";
}

function parse(file: string): Map<string, Resource> {
  const xml = readFileSync(file, "utf8");
  const root = /<resources\b[^>]*>([\s\S]*)<\/resources\s*>/.exec(xml);
  if (!root) {
    fail(`${file} has no <resources> element.`);
  }
  const resources = new Map<string, Resource>();
  let comment: string | undefined;
  for (const node of root[1]!.matchAll(/<!--([\s\S]*?)-->|<([\w:-]+)\b([^>]*?)(?:\/>|>([\s\S]*?)<\/\2\s*>)/g)) {
    const [, commentText, tag, attributes = "", inner = ""] = node;
    if (commentText !== undefined) {
      comment = commentText.trim();
      continue;
    }
    const texts = new Map<string, string>();
    if (tag === "plurals") {
      for (const item of inner.matchAll(/<item\b([^>]*?)(?:\/>|>([\s\S]*?)<\/item\s*>)/g)) {
        texts.set(attribute(item[1]!, "quantity"), textContent(item[2] ?? ""));
      }
    } else {
      texts.set("", textContent(inner));
    }
    const name = attribute(attributes, "name");
    if (attribute(attributes, "translatable") !== "false") {
      resources.set(name, { name, texts, comment });
    }
    comment = undefined;
  }
  return resources;
}

const PLACEHOLDER = /%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z%])/g;

// Normalizes `%s` and `%1$s` to the same form, so only the argument positions and types are compared.
function placeholders(text: string): string[] {
  let next = 1;
  return [...text.matchAll(PLACEHOLDER)]
    .filter((match) => match[2] !== "%")
    .map((match) => `%${match[1] || next++}$${match[2]}`)
    .sort();
}

function sourceText(resource: Resource): string {
  return resource.texts.get("") ?? resource.texts.get("other")!;
}

function display(resource: Resource): string {
  return [...resource.texts].map(([quantity, text]) => (quantity ? `${quantity}=${text}` : text)).join(" | ");
}

function list(values: string[]): string {
  return `[${values.join(", ")}]`;
}

function check(args: string[]) {
  if (!existsSync(STRINGS_DIR) || !statSync(STRINGS_DIR).isDirectory()) {
    fail("Run this from the repository root.");
  }
  const source = parse(join(STRINGS_DIR, "values/strings.xml"));
  const allLocales = readdirSync(STRINGS_DIR)
    .filter((name) => name.startsWith("values-") && statSync(join(STRINGS_DIR, name)).isDirectory())
    .map((name) => name.slice("values-".length))
    .sort();
  const requested = args.map((arg) => arg.replace(/^values-/, ""));
  const unknown = requested.filter((locale) => !allLocales.includes(locale));
  if (unknown.length) {
    fail(`Unknown locales: ${list(unknown)}. Known: ${list(allLocales)}`);
  }
  const locales = requested.length ? requested : allLocales;
  const translations = new Map(locales.map((locale) => [locale, parse(join(STRINGS_DIR, `values-${locale}/strings.xml`))]));

  const missing = [...source.values()]
    .map((resource) => ({ resource, missingIn: locales.filter((locale) => !translations.get(locale)!.has(resource.name)) }))
    .filter(({ missingIn }) => missingIn.length);
  for (const { resource, missingIn } of missing) {
    const where = missingIn.length === locales.length && locales.length > 1 ? "all" : missingIn.join(" ");
    console.log(`${resource.name} (missing in: ${where})`);
    console.log(`  en: ${display(resource)}`);
    if (resource.comment !== undefined) {
      console.log(`  note: ${resource.comment}`);
    }
  }

  const problems: string[] = [];
  for (const [locale, resources] of translations) {
    for (const translation of resources.values()) {
      const original = source.get(translation.name);
      if (!original) {
        problems.push(`${locale} ${translation.name}: not in values/strings.xml anymore, remove it`);
        continue;
      }
      const expected = placeholders(sourceText(original));
      for (const [quantity, text] of translation.texts) {
        const actual = placeholders(text);
        if (list(actual) !== list(expected)) {
          const key = quantity ? `${translation.name}[${quantity}]` : translation.name;
          problems.push(`${locale} ${key}: has ${list(actual)}, English has ${list(expected)}: ${text}`);
        }
      }
    }
  }
  if (problems.length) {
    console.log();
    console.log("Problems:");
    for (const problem of problems) {
      console.log(`- ${problem}`);
    }
  }

  console.log();
  console.log(`Untranslated strings: ${missing.length}. Problems: ${problems.length}. Locales checked: ${locales.length}.`);
  if (problems.length) {
    process.exitCode = 1;
  }
}

if (import.meta.main) {
  try {
    check(process.argv.slice(2));
  } catch (error) {
    if (!(error instanceof Exit)) {
      throw error;
    }
    console.error(error.message);
    process.exitCode = 1;
  }
}
