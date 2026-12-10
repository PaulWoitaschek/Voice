#!/usr/bin/env node
import { readFileSync } from "node:fs";
import { guard, run } from "./lib/cli.ts";

const HELP = `Checks that each code comment starts with the marker of its reason.

Usage: scripts/check_comment_reasons.ts [--staged]
Without --staged it checks all files. With --staged it checks the staged files, as they are staged.`;

const MARKERS: Record<string, string> = {
  platform: "Android, a library or a tool behaves in a surprising way",
  order: "the order must stay as it is",
  format: "a rule from outside, like a file format, a server, Play or a license",
  guard: "protects against a case that looks impossible, like a broken file or a second tap",
  perf: "makes the code fast or keeps memory low",
  compat: "keeps old data or old versions working",
  mirror: "must match code at another place, which the comment names, like [BookSearch] or a file path",
  ux: "how a screen looks or feels, like no jump, flicker or clipped content",
  a11y: "makes the app work with TalkBack and other accessibility services",
  product: "what Voice does, like a rule for books, sync or the listener, that looks arbitrary in the code",
};

interface Comment {
  file: string;
  line: number;
  text: string;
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
    found.push({ file, line: start + 1, text });
  }
  return found;
}

function hasReason(text: string): boolean {
  const marker = /^([a-z0-9]+): /.exec(text)?.[1];
  if (marker === "mirror") return /\[[^\]]+\]|[\w./-]+\.(kt|kts|ts|xml|yml|json|toml)\b/.test(text);
  if (marker !== undefined && marker in MARKERS) return true;
  if (text.split(/\s+/).every((word) => /^https?:\/\//.test(word))) return true;
  return text.startsWith("renovate:");
}

function check(staged: boolean) {
  const extensions = ["*.kt", "*.kts", "*.ts"];
  const files = run(
    "git",
    staged ? ["diff", "--cached", "--name-only", "--diff-filter=ACMR", "--", ...extensions] : ["ls-files", "--", ...extensions],
    { check: true },
  )
    .stdout.split("\n")
    .filter((file) => file !== "");
  const missing: Comment[] = [];
  for (const file of files) {
    const source = staged ? run("git", ["show", `:${file}`], { check: true }).stdout : readFileSync(file, "utf8");
    missing.push(...comments(file, source).filter((comment) => !hasReason(comment.text)));
  }
  if (missing.length === 0) return;

  const width = Math.max(...Object.keys(MARKERS).map((marker) => marker.length)) + 1;
  console.error(
    [
      "These comments have no marker for their reason, or a mirror: that doesn't name the other place:",
      ...missing.map((comment) => `  ${comment.file}:${comment.line}  ${comment.text.slice(0, 100)}`),
      "",
      "A comment only stays when it says why, and the code can't say it. Delete the others.",
      'Start each comment that stays with its marker, like "// guard: a second tap would add the folder twice":',
      ...Object.entries(MARKERS).map(([marker, reason]) => `  ${`${marker}:`.padEnd(width)}  ${reason}`),
    ].join("\n"),
  );
  process.exitCode = 1;
}

const args = process.argv.slice(2);
if (args.length > 1 || (args.length === 1 && args[0] !== "--staged")) {
  console.log(HELP);
} else {
  await guard(() => check(args[0] === "--staged"));
}
