#!/usr/bin/env node
import { existsSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { parseArgs } from "node:util";
import { Exit, fail, repoRoot, run } from "./lib/cli.ts";

const APP_ID = "1:789552645904:android:804ab75bd5031ced";
// renovate: datasource=npm depName=firebase-tools
const FIREBASE_TOOLS_VERSION = "15.37.0";
const APK = "app/build/outputs/apk/play/release/app-play-release.apk";
const USAGE =
  "Usage: firebase_app_distribution.ts --notes <what the build changes> [--groups <comma-separated tester group aliases>] [--upload-only]\n\n" +
  "--groups ''     only uploads, without notifying a group\n" +
  "--upload-only   uploads the APK that is already built, as the GitHub workflow does";

function build() {
  // Without these the release build is unsigned or lacks Firebase. Signing must use the app signing key so tester
  // builds install over Play Store installs.
  const mainCheckout = dirname(run("git", ["rev-parse", "--path-format=absolute", "--git-common-dir"], { check: true }).stdout.trim());
  for (const requiredFile of [join(mainCheckout, "signing/signing.properties"), "app/src/play/google-services.json"]) {
    if (!existsSync(requiredFile)) {
      fail(`Error: ${requiredFile} is missing.`);
    }
  }

  // Tester builds get a lower version code than the next release, so Play updates can replace them.
  run("git", ["fetch", "--tags", "--quiet", "origin"], { check: true, inherit: true });
  const directory = mkdtempSync(join(tmpdir(), "firebase-version-"));
  let versionOutput: string;
  try {
    const output = join(directory, "output");
    run("./scripts/determine_release_tag.ts", [], { check: true, inherit: true, env: { ...process.env, GITHUB_OUTPUT: output } });
    versionOutput = readFileSync(output, "utf8");
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
  const value = (key: string) => versionOutput.match(new RegExp(`^${key}=(.*)$`, "m"))?.[1] ?? "";

  let commit = run("git", ["rev-parse", "--short=7", "HEAD"], { check: true }).stdout.trim();
  if (run("git", ["status", "--porcelain"], { check: true }).stdout.trim()) {
    commit += "-dirty";
  }

  run("./gradlew", [":app:assemblePlayRelease", `-Pvoice.versionName=${value("version_name")}-${commit}`, `-Pvoice.versionCode=${value("version_code")}`], {
    check: true,
    inherit: true,
  });
}

function distribute(notes: string, groups: string, uploadOnly: boolean) {
  process.chdir(repoRoot());
  if (!uploadOnly) {
    build();
  }
  const args = ["--yes", `firebase-tools@${FIREBASE_TOOLS_VERSION}`, "appdistribution:distribute", APK, "--app", APP_ID, "--release-notes", notes];
  if (groups) {
    args.push("--groups", groups);
  }
  run("npx", args, { check: true, inherit: true });
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({
      options: {
        notes: { type: "string" },
        groups: { type: "string", default: "beta-testers" },
        "upload-only": { type: "boolean", default: false },
      },
    });
    if (!values.notes) {
      fail(USAGE);
    }
    distribute(values.notes, values.groups, values["upload-only"]);
  } catch (error) {
    if (!(error instanceof Exit) && !String((error as { code?: string }).code).startsWith("ERR_PARSE_ARGS")) {
      throw error;
    }
    console.error(error instanceof Exit ? error.message : `${(error as Error).message}\n${USAGE}`);
    process.exitCode = 1;
  }
}
