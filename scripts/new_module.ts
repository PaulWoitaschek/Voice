#!/usr/bin/env node
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { parseArgs } from "node:util";
import { Exit, fail } from "./lib/cli.ts";

const USAGE = "Usage: new_module.ts <name>\n\nCreates a new feature module\n\nname  The new module name, i.e. :unicorn:wings";

function gradleContent(name: string): string {
  const plugin = name.startsWith(":features:") ? "voice.feature" : "voice.library";
  return `plugins {\n  id("${plugin}")\n}\n\ndependencies {\n  // todo\n}\n`;
}

function addModuleToSettingsGradle(name: string) {
  const settingsGradle = "settings.gradle.kts";
  const lines = readFileSync(settingsGradle, "utf8").split(/\r\n|\n|\r/);
  if (lines.at(-1) === "") {
    lines.pop();
  }
  if (lines.at(-1)?.trim() === "") {
    lines.pop();
  }
  lines.push(`include("${name}")`);
  writeFileSync(settingsGradle, lines.join("\n"));
}

function newModule(name: string) {
  if (!name.startsWith(":") || !/^[\p{L}:]+$/u.test(name)) {
    fail(`${USAGE}\n\nError: invalid value for <name>: Invalid module name`);
  }
  const components = name.slice(1).split(":");
  const moduleRoot = components.join("/");

  const buildGradle = join(moduleRoot, "build.gradle.kts");
  mkdirSync(dirname(buildGradle), { recursive: true });
  writeFileSync(buildGradle, gradleContent(name));

  for (const sourceSet of ["main", "test"]) {
    mkdirSync(join(moduleRoot, "src", sourceSet, "kotlin", "voice", ...components), { recursive: true });
  }

  addModuleToSettingsGradle(name);
}

try {
  const { values, positionals } = parseArgs({ options: { help: { type: "boolean", short: "h" } }, allowPositionals: true });
  if (values.help) {
    console.log(USAGE);
  } else if (positionals.length !== 1) {
    fail(`${USAGE}\n\nError: ${positionals.length ? `got unexpected extra argument (${positionals[1]})` : "missing argument <name>"}`);
  } else {
    newModule(positionals[0]!);
  }
} catch (error) {
  if (!(error instanceof Exit) && !String((error as { code?: string }).code).startsWith("ERR_PARSE_ARGS")) {
    throw error;
  }
  console.error((error as Error).message);
  process.exitCode = 1;
}
