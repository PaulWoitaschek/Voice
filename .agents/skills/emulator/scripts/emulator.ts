#!/usr/bin/env node
import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, join, relative } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { Exit, fail, main, repoRoot, run, type RunOptions, shellQuote, sleep, which } from "../../../../scripts/lib/cli.ts";

const BASELINE = "voice";
const DEVICE = "Pixel 9";
const API_LEVEL = "36";
// format: simlock's longest lease. `start` again renews it.
const TTL = "4h";
export const PACKAGE = "de.ph1b.audiobook";
export const ACTIVITY = `${PACKAGE}/voice.app.MainActivity`;
const DESTINATION_PREFIX = "voice.navigation.Destination.";
const SMOKE_SNAPSHOT = "voice-smoke";
const INSTALL_HINT = "Install it with: npm install -g simlock agent-device";
const TRAILBLAZE_RUNNER = "xyz.block.trailblaze.runner";

interface Lease {
  id: string;
  serial: string;
}

function requireTools() {
  for (const tool of ["simlock", "agent-device"]) {
    if (!which(tool)) {
      fail(`${tool} is missing. ${INSTALL_HINT}`);
    }
  }
}

class SimlockError extends Exit {
  readonly code: string;
  readonly detail: string;

  constructor(code: string, message: string) {
    super(`simlock failed: ${code}: ${message}`);
    this.code = code;
    this.detail = `${code}: ${message}`;
  }
}

function simlock(...args: string[]): string {
  const result = run("simlock", args);
  if (result.status !== 0) {
    // format: Every failure writes one JSON line on stderr.
    for (const line of result.stderr.trim().split("\n").reverse()) {
      try {
        const error = JSON.parse(line).error;
        if (error) {
          throw new SimlockError(error.code ?? "UNKNOWN", error.message ?? "");
        }
      } catch (error) {
        if (error instanceof SimlockError) {
          throw error;
        }
      }
    }
    throw new SimlockError("UNKNOWN", result.stderr.trim() || `simlock ${args.join(" ")} failed`);
  }
  return result.stdout;
}

function simlockJson(...args: string[]) {
  return JSON.parse(simlock(...args, "--json"));
}

function adbServerPort(): string {
  try {
    return String(JSON.parse(simlock("config", "get", "drivers.android.adbServerPort")));
  } catch {
    return "5038";
  }
}

function ownLease(): Lease | undefined {
  const id = process.env.VOICE_EMULATOR_LEASE_ID;
  if (!id) {
    return;
  }
  const principal = simlockJson("whoami").principal;
  const leases: { id: string; ownerId: string; deviceId: string }[] = simlockJson("status").leases;
  const lease = leases.find((entry) => entry.id === id && entry.ownerId === principal);
  if (!lease) {
    return;
  }
  // platform: status leaves out the serials, list has them
  const devices: { id: string; address: string }[] = JSON.parse(simlock("list"));
  const serial = devices.find((device) => device.id === lease.deviceId)?.address;
  if (!serial || serial !== process.env.ANDROID_SERIAL) {
    fail("The emulator does not match the lease. Use the complete export line from start.");
  }
  return { id, serial };
}

function sessionName(lease: Lease): string {
  // guard: One agent-device session per lease, so a later lease on the same serial starts clean.
  return `voice-${lease.id.replace(/^lse_/, "").slice(0, 8)}`;
}

function deviceEnv(lease: Lease): Record<string, string> {
  return {
    ANDROID_SERIAL: lease.serial,
    VOICE_EMULATOR_LEASE_ID: lease.id,
    ANDROID_ADB_SERVER_PORT: adbServerPort(),
    AGENT_DEVICE_ANDROID_DEVICE_ALLOWLIST: lease.serial,
    AGENT_DEVICE_SESSION: sessionName(lease),
    AGENT_DEVICE_SCREENSHOT_SCALE: "0.5",
  };
}

function leaseFromGrant(grant: { lease: { id: string }; device: { address: string } }): Lease {
  return { id: grant.lease.id, serial: grant.device.address };
}

function leaseArgs(ttl: string): string[] {
  return ["lease", "--platform", "android", "--device", DEVICE, "--os", API_LEVEL, "--detach", "--ttl", ttl, "--agent-id", randomUUID()];
}

function leaseDevice(): Lease {
  const args = [...leaseArgs(TTL), "--baseline", BASELINE];
  return leaseFromGrant(JSON.parse(simlock(...args)));
}

export function serial(): string {
  const value = process.env.ANDROID_SERIAL;
  if (!value) {
    fail("Run the export line that emulator.ts start printed first. It sets ANDROID_SERIAL and simlock's adb port.");
  }
  return value;
}

export function adb(args: string[], options: RunOptions = {}) {
  return run("adb", ["-s", serial(), ...args], { check: true, ...options });
}

export function agent(args: string[], options: RunOptions = {}) {
  return run("agent-device", args, { check: true, ...options });
}

function requireTrailblaze() {
  if (!which("trailblaze")) {
    fail("trailblaze is missing. Install it with: brew install block/tap/trailblaze");
  }
}

function trailblazeStatus(work: string) {
  const devices = run("trailblaze", ["device", "list"], { cwd: work }).stdout;
  const voiceTools = run("trailblaze", ["toolbox", "-n", "voice_tapWithAdb"], { cwd: work }).status === 0;
  const status = JSON.parse(run("trailblaze", ["status", "--json"], { cwd: work, check: true }).stdout);
  // platform: The daemon can still list a tool after Git removes its worktree.
  const voice = status.servedTrailmaps?.voice?.voice;
  const hasSource = voice && existsSync(join(voice, "tools", "voice_tapWithAdb.ts"));
  return {
    ready: devices.includes(`android/${serial()}`) && voiceTools && hasSource,
    running: status.running,
    activeRuns: status.activeRuns,
  };
}

function trailblazeWorkDir(root: string): string {
  // platform: Trailblaze writes its settings into the working directory.
  const work = join(root, "build", "smoke");
  mkdirSync(work, { recursive: true });
  const status = trailblazeStatus(work);
  if (status.ready) {
    return work;
  }
  if (status.running) {
    if (status.activeRuns !== 0) {
      fail("Trailblaze needs a restart. Wait for active runs to finish, then try again.");
    }
    run("trailblaze", ["app", "--stop"], { cwd: work, check: true });
  }
  run("trailblaze", ["app", "--headless"], { cwd: join(root, "smoke-tests"), check: true });
  if (!trailblazeStatus(work).ready) {
    fail(`Trailblaze still can't use ${serial()} or voice_tapWithAdb. Check trailblaze device list and trailblaze status --json.`);
  }
  return work;
}

function checkTrails(root: string) {
  const result = run("trailblaze", ["check"], { cwd: join(root, "smoke-tests") });
  const output = result.stdout + result.stderr;
  // platform: A trail that doesn't load, or that the check skips, is in the output but not in the exit code.
  if (result.status !== 0 || output.includes("Load/run errors") || output.includes("Skipped (no manifest)")) {
    fail(`${output}\ntrailblaze check failed. Correct the trail or the tool that it names.`);
  }
}

function trailPath(root: string, name: string): string {
  const path = join(root, "smoke-tests", `${name}.trail.yaml`);
  if (!existsSync(path)) {
    fail(`There is no trail ${relative(root, path)}.`);
  }
  return path;
}

function trailName(path: string): string {
  return basename(path).replace(/\.trail\.yaml$/, "");
}

let runningTrail: ReturnType<typeof spawn> | undefined;

async function runTrail(work: string, path: string): Promise<boolean> {
  console.log(`Trail ${trailName(path)}`);
  // platform: Async, so that a SIGINT or SIGTERM reaches the handler in smoke while the trail runs.
  const trail = spawn("trailblaze", ["run", path, "-d", `android/${serial()}`, "--no-save-recording"], { cwd: work, stdio: "inherit" });
  runningTrail = trail;
  const status = await new Promise<number | null>((resolve) => trail.on("close", resolve));
  runningTrail = undefined;
  // platform: agent-device can't read the screen while the Trailblaze app runs.
  adb(["shell", "am", "force-stop", TRAILBLAZE_RUNNER], { check: false });
  return status === 0;
}

async function runTrailsInOrder(root: string, names: string[]) {
  const work = trailblazeWorkDir(root);
  for (const name of names) {
    if (!(await runTrail(work, trailPath(root, name)))) {
      fail(`The trail ${name} failed.`);
    }
  }
}

function installLibrary(root: string) {
  // platform: Right after boot, the shared storage refuses new files for a while.
  const deadline = Date.now() + 60_000;
  while (adb(["shell", "touch /sdcard/.voice-probe && rm /sdcard/.voice-probe"], { check: false }).status !== 0) {
    if (Date.now() > deadline) {
      fail("The emulator's shared storage didn't become writable.");
    }
    sleep(1000);
  }
  adb(["push", join(root, "build", "testfiles"), "/sdcard/testfiles"]);
  adb(["install", "-r", join(root, "app/build/outputs/apk/foss/debug/app-foss-debug.apk")]);
}

function leaseInBackground() {
  const lease = spawn("simlock", leaseArgs("1h"));
  let stdout = "";
  let stderr = "";
  lease.stdout.on("data", (data) => (stdout += data));
  lease.stderr.on("data", (data) => (stderr += data));
  const result = new Promise<{ status: number | null; stdout: string; stderr: string }>((resolve) =>
    lease.on("close", (status) => resolve({ status, stdout, stderr })),
  );
  return { result, kill: () => lease.kill() };
}

async function prepare() {
  requireTrailblaze();
  const root = repoRoot();
  if (ownLease()) {
    fail("You hold an emulator. prepare needs a lease of its own: run emulator.ts stop first.");
  }
  console.log("Leasing a plain emulator and building the app and test library meanwhile");
  const leasing = leaseInBackground();
  const build: [string, string[]][] = [
    [process.execPath, ["scripts/populate_test_files.ts", "--skip-adb"]],
    [join(root, "gradlew"), [":app:assembleFossDebug", "-q"]],
  ];
  for (const [command, args] of build) {
    const result = run(command, args, { cwd: root });
    if (result.status !== 0) {
      leasing.kill();
      fail(`${result.stdout}${result.stderr}\n${shellQuote([command, ...args])} failed.`);
    }
  }
  const { status, stdout, stderr } = await leasing.result;
  if (status !== 0) {
    fail(`simlock couldn't lease an emulator: ${stderr.trim() ? stderr.trim().split("\n").at(-1) : "no output"}`);
  }
  const lease = leaseFromGrant(JSON.parse(stdout));
  Object.assign(process.env, deviceEnv(lease));
  let saved = false;
  const release = () => {
    try {
      simlock("release", lease.id);
    } catch {}
  };
  const interrupted = () => {
    release();
    process.exit(130);
  };
  process.once("SIGINT", interrupted);
  try {
    installLibrary(root);
    await runTrailsInOrder(root, ["first-start", "listen"]);
    let commit = run("git", ["log", "-1", "--format=%h %s"], { cwd: root }).stdout.trim();
    if (run("git", ["status", "--porcelain"], { cwd: root }).stdout.trim()) {
      commit += " with local changes";
    }
    console.log(simlock("baseline", "save", BASELINE, "--lease", lease.id, "--note", `app from ${commit}`.slice(0, 200)).trim());
    saved = true;
  } catch (error) {
    if (error instanceof SimlockError && error.code === "FORBIDDEN") {
      fail("Saving a baseline needs simlock's admin role. Ask the user to run emulator.ts prepare.");
    }
    throw error;
  } finally {
    process.off("SIGINT", interrupted);
    if (!saved) {
      release();
    }
  }
}

function printEnv(lease: Lease) {
  const exports = Object.entries(deviceEnv(lease))
    .map(([key, value]) => `${key}=${value}`)
    .join(" ");
  console.log(`export ${exports}`);
}

async function start() {
  requireTools();
  let lease = ownLease();
  if (lease) {
    simlock("lease", "renew", lease.id, "--ttl", TTL);
    console.log(`Reusing your emulator, renewed for ${TTL}.`);
    printEnv(lease);
    return;
  }
  try {
    lease = leaseDevice();
  } catch (error) {
    if (!(error instanceof SimlockError)) {
      throw error;
    }
    if (!["UNKNOWN_BASELINE", "BASELINE_STALE"].includes(error.code)) {
      fail(`simlock couldn't lease an emulator: ${error.detail}`);
    }
    console.log(`The ${BASELINE} baseline is missing or stale, preparing it first. That takes about 5 minutes.`);
    await prepare();
    lease = leaseDevice();
  }
  try {
    Object.assign(process.env, deviceEnv(lease));
    agent(["open", PACKAGE, "--platform", "android"]);
  } catch (error) {
    simlock("release", lease.id);
    throw error;
  }
  printEnv(lease);
}

function stop() {
  const lease = ownLease();
  if (!lease) {
    console.log("No active lease for this export. Use the export line from start.");
    return;
  }
  Object.assign(process.env, deviceEnv(lease));
  agent(["close"], { check: false });
  simlock("release", lease.id);
  console.log(`Released ${lease.serial}.`);
}

async function setup() {
  requireTrailblaze();
  const root = repoRoot();
  installLibrary(root);
  await runTrailsInOrder(root, ["first-start"]);
}

function destinationJson(entry: string) {
  const destination = entry.startsWith("{") ? JSON.parse(entry) : { type: entry };
  if (!destination.type.includes(".")) {
    destination.type = DESTINATION_PREFIX + destination.type;
  }
  return destination;
}

export function open(destinations: string[]) {
  const backStack = JSON.stringify(destinations.map(destinationJson));
  adb(["logcat", "-b", "crash", "-c"]);
  adb(["shell", shellQuote(["am", "start", "-W", "-S", "-n", ACTIVITY, "--es", "debugBackStack", backStack])]);
  sleep(1000);
  const crash = adb(["logcat", "-b", "crash", "-d"]).stdout;
  if (crash.trim()) {
    const reason = crash.split("\n").find((line) => line.includes("Exception") && !line.includes("FATAL")) ?? crash;
    fail(`The app crashed on start: ${reason.split("AndroidRuntime: ").slice(1).join("AndroidRuntime: ") || reason}`);
  }
  console.log(`Opened ${backStack}`);
}

function books(all: boolean) {
  const directory = mkdtempSync(join(tmpdir(), "voice-books-"));
  let rows: { id: string; name: string; author: string | null; isActive: number }[];
  try {
    for (const suffix of ["", "-wal", "-shm"]) {
      const name = `autoBookDB${suffix}`;
      const result = adb(["exec-out", "run-as", PACKAGE, "cat", `databases/${name}`], { check: false });
      if (result.status === 0 && result.bytes.length > 0) {
        writeFileSync(join(directory, name), result.bytes);
      }
    }
    const path = join(directory, "autoBookDB");
    if (!existsSync(path)) {
      fail("No database yet. Is the debug app installed and was it started once?");
    }
    const database = new DatabaseSync(path);
    const columns = database.prepare("PRAGMA table_info(content2)").all().map((column) => column.name);
    // compat: databases from before the listener's name was stored apart have no customName
    const name = columns.includes("customName") ? "coalesce(customName, name)" : "name";
    rows = database.prepare(`SELECT id, ${name} AS name, author, isActive FROM content2 ORDER BY lastPlayedAt DESC`).all() as typeof rows;
    database.close();
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
  for (const row of rows) {
    if (row.isActive || all) {
      console.log(`${row.name} | ${row.author || "-"} | ${row.id}`);
    }
  }
}

function packageManagerAnswers(): boolean {
  return run("adb", ["-s", serial(), "shell", "pm", "path", "android"], { timeout: 10_000 }).stdout.includes("package:");
}

function emulatorSnapshot(action: "save" | "load") {
  const output = adb(["emu", "avd", "snapshot", action, SMOKE_SNAPSHOT]).stdout;
  if (output.includes("KO")) {
    fail(`The emulator couldn't ${action} the snapshot ${SMOKE_SNAPSHOT}: ${output.trim()}`);
  }
  // platform: adb loses the emulator for a moment after a load, and a load can also crash the emulator.
  const deadline = Date.now() + 60_000;
  while (!packageManagerAnswers()) {
    if (Date.now() > deadline) {
      const state = run("adb", ["-s", serial(), "get-state"]);
      fail(`The emulator didn't come back after the ${action} of the snapshot ${SMOKE_SNAPSHOT}. adb: ${(state.stdout + state.stderr).trim()}`);
    }
    // platform: adb can keep a loaded emulator as offline until it connects again.
    run("adb", ["reconnect", "offline"]);
    sleep(1000);
  }
}

function check() {
  requireTrailblaze();
  checkTrails(repoRoot());
  console.log("trailblaze check passed.");
}

async function smoke(names: string[]) {
  requireTrailblaze();
  const root = repoRoot();
  const trails = join(root, "smoke-tests");
  const paths = names.length
    ? names.map((name) => trailPath(root, name))
    : readdirSync(trails)
        .filter((file) => file.endsWith(".trail.yaml"))
        .sort()
        .map((file) => join(trails, file));
  checkTrails(root);
  const work = trailblazeWorkDir(root);
  adb(["shell", "am", "force-stop", TRAILBLAZE_RUNNER], { check: false });
  // guard: Without the last load, the next run would save the state that a trail left behind.
  let stopped = false;
  for (const signal of ["SIGINT", "SIGTERM"]) {
    process.on(signal, () => {
      stopped = true;
      runningTrail?.kill();
    });
  }
  emulatorSnapshot("save");
  const failed: string[] = [];
  try {
    for (const path of paths) {
      if (stopped) {
        break;
      }
      emulatorSnapshot("load");
      if (!(await runTrail(work, path))) {
        failed.push(trailName(path));
      }
    }
  } finally {
    emulatorSnapshot("load");
  }
  if (stopped) {
    fail("smoke was stopped.");
  }
  if (failed.length) {
    fail(`Failed trails: ${failed.join(", ")}`);
  }
  console.log(`All ${paths.length} trails passed.`);
}

if (import.meta.main) {
  await main("Leases every agent its own emulator from simlock, a copy of the voice baseline with the app and a real test library.", {
      start: { help: "lease or reuse your emulator and print the export line for it", run: start },
      stop: { help: "give your emulator back", run: stop },
      prepare: {
        help: `(re)build the ${BASELINE} baseline from your worktree's app`,
        run: () => {
          requireTools();
          return prepare();
        },
      },
      setup: {
        help: "put the built app and the generated test library on a plain emulator and run first-start, as CI does",
        run: setup,
      },
      open: {
        help: "restart the debug app on a back stack: open BookOverview Settings",
        usage: `<destination>...\n\nDestination names, or JSON for one with arguments: '{"type":"Playback","bookId":"…"}'`,
        positionals: [1, Infinity],
        run: ({ positionals }) => open(positionals),
      },
      books: {
        help: "list the library with book ids, last played first",
        usage: "[--all]\n\n--all  also books whose files are gone",
        options: { all: { type: "boolean" } },
        run: ({ values }) => books(values.all === true),
      },
      check: { help: "check the trails and the tools of the smoke test, without an emulator", run: check },
      smoke: {
        help: "run the smoke test trails on your emulator, each from the same state",
        usage: "[trail...]\n\nnames of the trails to run, like listen. Default: all",
        positionals: [0, Infinity],
        run: ({ positionals }) => smoke(positionals),
      },
  });
}
