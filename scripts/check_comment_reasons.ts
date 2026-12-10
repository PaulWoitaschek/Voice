#!/usr/bin/env node
import { guard, run } from "./lib/cli.ts";

const HELP = `Checks that each code comment a change adds or edits starts with the marker of its reason.

Usage: scripts/check_comment_reasons.ts [base]
Without a base it checks the staged changes. With a base it checks the changes from base to HEAD.`;

const MARKERS: Record<string, string> = {
  platform: "Android, a library or a tool behaves in a surprising way",
  order: "the order must stay as it is",
  format: "a rule from outside, like a file format, a server or Play",
  guard: "protects against a case that looks impossible, like a broken file or a second tap",
  perf: "makes the code fast or keeps memory low",
  compat: "keeps old data or old versions working",
  mirror: "must match code at another place",
  ux: "prevents a visible jump, flicker or clipped content",
  a11y: "makes the app work with TalkBack and other accessibility services",
  product: "a product decision that looks arbitrary in the code",
};

interface Comment {
  file: string;
  start: number;
  end: number;
  text: string;
}

function addedLines(diff: string): Map<string, Set<number>> {
  const added = new Map<string, Set<number>>();
  let lines: Set<number> | undefined;
  for (const line of diff.split("\n")) {
    if (line.startsWith("+++ ")) {
      lines = new Set();
      added.set(line.slice("+++ b/".length), lines);
      continue;
    }
    const hunk = /^@@ -\S+ \+(\d+)(?:,(\d+))? @@/.exec(line);
    if (hunk && lines) {
      const start = Number(hunk[1]);
      const count = hunk[2] === undefined ? 1 : Number(hunk[2]);
      for (let number = start; number < start + count; number++) lines.add(number);
    }
  }
  return added;
}

function comments(file: string, source: string): Comment[] {
  const lines = source.split("\n");
  const found: Comment[] = [];
  for (let index = 0; index < lines.length; index++) {
    const line = lines[index].trim();
    const start = index;
    if (line.startsWith("//")) {
      while (index + 1 < lines.length && lines[index + 1].trim().startsWith("//")) index++;
    } else if (line.startsWith("/*")) {
      while (!lines[index].includes("*/") && index + 1 < lines.length) index++;
    } else {
      continue;
    }
    const text = lines
      .slice(start, index + 1)
      .map((part) =>
        part
          .trim()
          .replace(/^\/\/+|^\/\*+|\*\/$/g, "")
          .replace(/^\s*\*(?!\/)/, "")
          .trim(),
      )
      .filter((part) => part !== "")
      .join(" ");
    found.push({ file, start: start + 1, end: index + 1, text });
  }
  return found;
}

function hasReason(text: string): boolean {
  const marker = /^([a-z0-9]+): /.exec(text)?.[1];
  if (marker !== undefined && marker in MARKERS) return true;
  if (text.split(/\s+/).every((word) => /^https?:\/\//.test(word))) return true;
  return text.startsWith("renovate:");
}

function check(base: string | undefined) {
  const range = base === undefined ? ["--cached"] : [`${base}...HEAD`];
  const diff = run(
    "git",
    [
      "diff",
      ...range,
      "-U0",
      "--no-color",
      "--no-ext-diff",
      "--src-prefix=a/",
      "--dst-prefix=b/",
      "--diff-filter=AMR",
      "--",
      "*.kt",
      "*.kts",
      "*.ts",
    ],
    { check: true },
  ).stdout;
  const missing: Comment[] = [];
  for (const [file, lines] of addedLines(diff)) {
    const source = run("git", ["show", `${base === undefined ? "" : "HEAD"}:${file}`], { check: true }).stdout;
    for (const comment of comments(file, source)) {
      let changed = false;
      for (let number = comment.start; number <= comment.end; number++) changed ||= lines.has(number);
      if (changed && !hasReason(comment.text)) missing.push(comment);
    }
  }
  if (missing.length === 0) return;

  const width = Math.max(...Object.keys(MARKERS).map((marker) => marker.length)) + 1;
  console.error(
    [
      "These comments have no marker for their reason:",
      ...missing.map((comment) => `  ${comment.file}:${comment.start}  ${comment.text.slice(0, 100)}`),
      "",
      "A comment only stays when it says why, and the code can't say it. Delete the others.",
      'Start each comment that stays with its marker, like "// guard: a second tap would add the folder twice":',
      ...Object.entries(MARKERS).map(([marker, reason]) => `  ${`${marker}:`.padEnd(width)}  ${reason}`),
    ].join("\n"),
  );
  process.exitCode = 1;
}

const args = process.argv.slice(2);
if (args.includes("-h") || args.includes("--help") || args.length > 1) {
  console.log(HELP);
} else {
  await guard(() => check(args[0]));
}
