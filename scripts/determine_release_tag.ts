#!/usr/bin/env node
import { appendFileSync } from "node:fs";
import { Exit, fail, run } from "./lib/cli.ts";

interface Version {
  major: number;
  minor: number;
  patch: number;
}

function versionString(version: Version): string {
  return `${version.major}.${version.minor}.${version.patch}`;
}

function parseVersion(version: string): Version | undefined {
  const base = version.replace(/^v/, "").split("-")[0]!;
  const split = base
    .split(".")
    .filter((part) => /^[+-]?\d+$/.test(part) && Number.isSafeInteger(Number(part)))
    .map(Number);
  return split.length === 3 ? { major: split[0]!, minor: split[1]!, patch: split[2]! } : undefined;
}

function runCommand(...args: string[]): string {
  const result = run(args[0]!, args.slice(1));
  const output = (result.stdout + result.stderr).trim();
  if (result.status !== 0) {
    fail(`Command ${args.join(" ")} failed with exit ${result.status}${output ? `\n${output}` : ""}`);
  }
  return output;
}

function existingVersions(): Version[] {
  // A draft gets its tag only when it's published, but its version name is already taken.
  const releaseTags = runCommand("gh", "release", "list", "--json", "tagName", "--jq", ".[].tagName").split("\n");
  return [...runCommand("git", "tag").split("\n"), ...releaseTags].map(parseVersion).filter((version) => version !== undefined);
}

// Codes count the minutes since the switch from codes derived from the version name, whose
// highest one on Play or on a tester's phone was 5411002. So each build gets a higher code than
// every build before it, without looking up which codes are taken.
const MINUTE_CODES_START = new Date("2026-11-13T20:00:00Z");
const FIRST_MINUTE_CODE = 5411003;

// A clock that is far ahead would hand out codes that later builds can't go above.
const LATEST_PLAUSIBLE_BUILD = new Date("2040-01-01T00:00:00Z");

function versionCode(now: Date): number {
  if (now < MINUTE_CODES_START) {
    fail(`The clock says ${now.toISOString()}, before the version codes start at ${MINUTE_CODES_START.toISOString()}.`);
  }
  if (now >= LATEST_PLAUSIBLE_BUILD) {
    fail(`The clock says ${now.toISOString()}, not before ${LATEST_PLAUSIBLE_BUILD.toISOString()}. Is the clock wrong?`);
  }
  return FIRST_MINUTE_CODE + Math.floor((now.getTime() - MINUTE_CODES_START.getTime()) / 60_000);
}

function newVersion(today: Date, existing: Version[]): Version {
  const major = today.getUTCFullYear() - 2000;
  const minor = today.getUTCMonth() + 1;
  const patches = existing.filter((version) => version.major === major && version.minor === minor).map((version) => version.patch);
  const patch = patches.length ? Math.max(...patches) + 1 : 1;
  return { major, minor, patch };
}

function newVersionTests() {
  const test = (today: string, versions: string[], expectedVersion: string) => {
    const version = versionString(newVersion(new Date(`${today}T00:00:00Z`), versions.map((it) => parseVersion(it)!)));
    if (version !== versionString(parseVersion(expectedVersion)!)) {
      fail(`Expected ${expectedVersion} but got ${version}`);
    }
  };
  test("2025-01-01", [], "25.1.1");
  test("2025-01-01", ["25.1.5"], "25.1.6");
  test("2025-02-05", ["25.1.5"], "25.2.1");
  test("2024-12-01", ["24.11.2", "25.1.1"], "24.12.1");

  const testCode = (now: string, expectedCode: number) => {
    const code = versionCode(new Date(now));
    if (code !== expectedCode) {
      fail(`Expected ${expectedCode} at ${now} but got ${code}`);
    }
  };
  testCode("2026-11-13T20:00:00Z", 5411003);
  testCode("2026-11-13T20:00:59Z", 5411003);
  testCode("2026-11-14T20:00:00Z", 5412443);
  testCode("2039-12-31T23:59:00Z", 12317482);

  const testRejected = (now: string) => {
    let code: number;
    try {
      code = versionCode(new Date(now));
    } catch (error) {
      if (error instanceof Exit) {
        return;
      }
      throw error;
    }
    fail(`Expected no code at ${now} but got ${code}`);
  };
  testRejected("2026-11-13T19:59:59Z");
  testRejected("2040-01-01T00:00:00Z");
}

function release() {
  const now = new Date();
  const code = versionCode(now);
  const version = versionString(newVersion(now, existingVersions()));
  const tag = `${version}-${code}`;
  const githubOutput = process.env.GITHUB_OUTPUT;

  console.log(`Release tag: ${tag}`);

  if (githubOutput?.trim()) {
    appendFileSync(githubOutput, `tag=${tag}\nversion_name=${version}\nversion_code=${code}\n`);
  }
}

try {
  if (process.argv.slice(2).includes("--test")) {
    newVersionTests();
  } else {
    release();
  }
} catch (error) {
  if (!(error instanceof Exit)) {
    throw error;
  }
  console.error(error.message);
  process.exitCode = 1;
}
