#!/usr/bin/env node
import { appendFileSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fail, run } from "./lib/cli.ts";

const DESTINATION = "build/compose_compiler_reports";
const COMPOSABLES_DESTINATION = `${DESTINATION}/composables.txt`;
const CLASSES_DESTINATION = `${DESTINATION}/classes.txt`;

function find(root: string, matches: (path: string, directory: boolean) => boolean): string[] {
  const found: string[] = [];
  const walk = (directory: string) => {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      const path = join(directory, entry.name);
      if (matches(path, entry.isDirectory())) {
        found.push(path);
      }
      if (entry.isDirectory()) {
        walk(path);
      }
    }
  };
  walk(root);
  return found.sort();
}

function collect(composeDir: string, suffix: string, destination: string, moduleName: string): boolean {
  const reports = find(composeDir, (path, directory) => !directory && path.endsWith(suffix));
  for (const report of reports) {
    appendFileSync(destination, `## ${moduleName}\n${readFileSync(report, "utf8")}\n`);
  }
  return reports.length > 0;
}

try {
  run("./gradlew", [":app:assembleFossRelease", "-Pvoice.composeCompilerReports=true"], { check: true, inherit: true });

  rmSync(DESTINATION, { recursive: true, force: true });
  mkdirSync(DESTINATION, { recursive: true });
  writeFileSync(COMPOSABLES_DESTINATION, "");
  writeFileSync(CLASSES_DESTINATION, "");

  const composeDirs = find(".", (path, directory) => directory && `/${path}`.endsWith("/build/compose_compiler"));
  let composablesFound = false;
  let classesFound = false;
  for (const composeDir of composeDirs) {
    const moduleDir = composeDir.slice(0, -"build/compose_compiler".length).replace(/\/$/, "");
    const moduleName = moduleDir.replaceAll("/", "__") || "root";
    composablesFound = collect(composeDir, "-composables.txt", COMPOSABLES_DESTINATION, moduleName) || composablesFound;
    classesFound = collect(composeDir, "-classes.txt", CLASSES_DESTINATION, moduleName) || classesFound;
  }

  if (composeDirs.length === 0) {
    console.log("No Compose compiler reports found after build.");
    process.exit(1);
  }
  if (!composablesFound || !classesFound) {
    console.log("Compose compiler report files were not found under module reports directories.");
    process.exit(1);
  }

  console.log(`Collected Compose compiler reports in ${DESTINATION}`);
  console.log(` - ${COMPOSABLES_DESTINATION}`);
  console.log(` - ${CLASSES_DESTINATION}`);
} catch (error) {
  console.error((error as Error).message);
  process.exitCode = 1;
}
