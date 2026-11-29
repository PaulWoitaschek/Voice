#!/usr/bin/env node
import { type ChildProcess, spawn } from "node:child_process";
import {
  closeSync,
  constants,
  cpSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  openSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
  writeSync,
} from "node:fs";
import { homedir, tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fail, main, repoRoot, run, sleep } from "../../../../scripts/lib/cli.ts";
import { adb, agent, PACKAGE, serial } from "../../emulator/scripts/emulator.ts";

const GEARHEAD = "com.google.android.projection.gearhead";
const NOTIFICATION_LISTENER = `${GEARHEAD}/com.google.android.gearhead.notifications.SharedNotificationListenerManager$ListenerService`;
const HEAD_UNIT_PORT = 5277;
const APK_DIR = join(homedir(), ".android", "voice-agent", "android-auto");
const STATE_DIR = join(homedir(), ".android", "voice-agent", "dhu");

interface Node {
  label?: string;
  identifier?: string;
  checked?: boolean;
  rect: { x: number; y: number; width: number; height: number };
}

interface State {
  pid: number;
  port: string;
}

function nodes(): Node[] {
  // The full tree, as -i leaves out a checkbox when its row takes the click.
  return JSON.parse(agent(["snapshot", "--json"]).stdout).data.nodes;
}

function label(text: string): string {
  return `label="${text}"`;
}

function wait(text: string, timeout = 30) {
  if (agent(["wait", label(text), String(timeout * 1000)], { check: false }).status !== 0) {
    fail(`"${text}" didn't show up. Look with agent-device screenshot.`);
  }
}

function tap(text: string) {
  wait(text);
  console.log(`tap ${text}`);
  agent(["press", label(text), "--settle"]);
}

function dhuBinary(): string {
  const roots: string[] = [];
  const properties = join(repoRoot(), "local.properties");
  if (existsSync(properties)) {
    for (const line of readFileSync(properties, "utf8").split("\n")) {
      if (line.startsWith("sdk.dir=")) {
        roots.push(line.slice("sdk.dir=".length));
      }
    }
  }
  roots.push(process.env.ANDROID_HOME ?? "", process.env.ANDROID_SDK_ROOT ?? "", join(homedir(), "Library", "Android", "sdk"));
  const emulator = run("which", ["emulator"]).stdout.trim();
  if (emulator) {
    roots.push(dirname(dirname(run("realpath", [emulator]).stdout.trim())));
  }
  for (const root of roots.filter(Boolean)) {
    const binary = join(root, "extras", "google", "auto", "desktop-head-unit");
    if (existsSync(binary)) {
      return binary;
    }
  }
  fail("The DHU is missing. Install it with: sdkmanager 'extras;google;auto'");
}

function instanceDir(): string {
  return join(STATE_DIR, serial());
}

function readState(): State | undefined {
  const stateFile = join(instanceDir(), "state.json");
  if (!existsSync(stateFile)) {
    return undefined;
  }
  const state: State = JSON.parse(readFileSync(stateFile, "utf8"));
  const command = run("ps", ["-o", "command=", "-p", String(state.pid)]).stdout;
  if (command.includes("desktop-head-unit") && command.includes(`--adb=${state.port}`)) {
    return state;
  }
  rmSync(instanceDir(), { recursive: true, force: true });
  return undefined;
}

function shell(command: string): string {
  return adb(["shell", command], { check: false }).stdout;
}

function headUnitServerRunning(): boolean {
  return shell("netstat -ltn")
    .split("\n")
    .some((line) => {
      const columns = line.trim().split(/\s+/);
      return columns.includes("LISTEN") && (columns[3] ?? "").endsWith(`:${HEAD_UNIT_PORT}`);
    });
}

function center(node: Node): [number, number] {
  const { x, y, width, height } = node.rect;
  return [x + Math.floor(width / 2), y + Math.floor(height / 2)];
}

function scrollTo(text: string) {
  if (agent(["scroll", "down", "--until", label(text)], { check: false }).status !== 0) {
    fail(`"${text}" isn't in the Android Auto settings.`);
  }
}

function openMenu(): Set<string | undefined> {
  tap("More options");
  wait("Help & feedback");
  return new Set(nodes().map((node) => node.label));
}

function installAndroidAuto() {
  const apks = existsSync(APK_DIR)
    ? readdirSync(APK_DIR)
        .filter((file) => file.endsWith(".apk"))
        .sort()
    : [];
  if (!apks.includes("base.apk")) {
    fail(
      `No Android Auto APKs in ${APK_DIR}. The emulator only has a stub, and Play needs a Google account.\n` +
        "Ask the user to connect a phone with Android Auto from Play, then, with their OK, run: car.ts pull <phone serial>",
    );
  }
  console.log("Installing Android Auto");
  adb(["install-multiple", "-r", ...apks.map((apk) => join(APK_DIR, apk))]);
  // Voice granted its cover uris to the stub, and the car shows no covers until Voice grants them again.
  adb(["shell", "am", "force-stop", PACKAGE]);
}

function setUp() {
  if (!shell(`pm path ${GEARHEAD}`).includes("/data/app/")) {
    installAndroidAuto();
  }
  // Play updates Play services a few minutes after boot, which ends the projection.
  shell("pm disable-user --user 0 com.android.vending");
  shell(`cmd notification allow_listener '${NOTIFICATION_LISTENER}'`);
  console.log("Turning on Android Auto's developer settings and head unit server");
  adb(["shell", "am", "start", "-W", "-a", `${GEARHEAD}.SETTINGS`]);
  if (!openMenu().has("Developer settings")) {
    agent(["back", "--system", "--settle"]);
    scrollTo("Version");
    agent(["press", label("Version"), "--count", "10", "--interval-ms", "100"]);
    tap("OK");
    openMenu();
  }
  tap("Developer settings");
  scrollTo("Unknown sources");
  const screen = nodes();
  const unknownSources = screen.find((node) => (node.label ?? "").toLowerCase() === "unknown sources");
  if (!unknownSources) {
    fail('"Unknown sources" isn\'t in the Android Auto developer settings.');
  }
  const checkboxes = screen.filter((node) => (node.identifier ?? "").endsWith(":id/checkbox"));
  const distance = (node: Node) => Math.abs(center(node)[1] - center(unknownSources)[1]);
  const checkbox = checkboxes.reduce((closest, node) => (distance(node) < distance(closest) ? node : closest));
  if (!checkbox.checked) {
    tap("Unknown sources");
  }
  agent(["back", "--system", "--settle"]);
  openMenu();
  tap("Start head unit server");
  const deadline = Date.now() + 10_000;
  while (!headUnitServerRunning()) {
    if (Date.now() > deadline) {
      fail("The head unit server didn't start.");
    }
    sleep(500);
  }
  adb(["shell", "input", "keyevent", "KEYCODE_HOME"]);
}

function launchDhu(port: string, window: boolean, configs: string[]): ChildProcess {
  const directory = instanceDir();
  mkdirSync(directory, { recursive: true });
  const fifo = join(directory, "console");
  rmSync(fifo, { force: true });
  run("mkfifo", [fifo], { check: true });
  const binary = dhuBinary();
  const args = [`--adb=${port}`];
  if (!window) {
    args.push("--headless");
  }
  for (const config of configs) {
    const bundled = join(dirname(binary), "config", `${config}.ini`);
    args.push("-c", existsSync(bundled) ? bundled : resolve(config));
  }
  // Holding both ends of the pipe means the DHU never reads an end of file between commands.
  const consoleFd = openSync(fifo, constants.O_RDWR);
  const log = openSync(join(directory, "dhu.log"), "w");
  const dhu = spawn(binary, args, { stdio: [consoleFd, log, log], detached: true });
  closeSync(consoleFd);
  closeSync(log);
  dhu.unref();
  writeFileSync(join(directory, "state.json"), JSON.stringify({ pid: dhu.pid, port }));
  return dhu;
}

async function waitUntilProjecting(dhu: ChildProcess) {
  const deadline = Date.now() + 60_000;
  while (Date.now() < deadline) {
    if (dhu.exitCode !== null || dhu.signalCode !== null) {
      const log = readFileSync(join(instanceDir(), "dhu.log"), "utf8");
      fail(`The DHU quit:\n${log.slice(-1500)}`);
    }
    // The car's bottom bar gets a display of its own once Android Auto's home screen is up.
    if (shell("dumpsys display").includes('"GhFacetBar"')) {
      return;
    }
    // Android Auto asks to accept its terms on the phone the first time a car connects.
    const welcome = nodes().find((node) => node.identifier === `${GEARHEAD}:id/continue_button`);
    if (welcome) {
      // agent-device refuses a tap that leaves the session's app, and this one hands the screen to the car.
      adb(["shell", "input", "tap", ...center(welcome).map(String)]);
    }
    // Async, so that Node notices when the DHU quits.
    await delay(1000);
  }
  fail("Android Auto didn't connect to Voice within 60 seconds. Look with car.ts screenshot and agent-device screenshot.");
}

async function start(window: boolean, configs: string[]) {
  if (readState()) {
    console.log("The DHU is already running for this emulator.");
    return;
  }
  dhuBinary();
  if (!headUnitServerRunning()) {
    setUp();
  }
  const port = adb(["forward", "tcp:0", `tcp:${HEAD_UNIT_PORT}`]).stdout.trim();
  await waitUntilProjecting(launchDhu(port, window, configs));
  console.log("Android Auto runs on the DHU. car.ts screenshot shows the car screen.");
}

function send(command: string) {
  if (!readState()) {
    fail("No DHU runs for this emulator. Start it with car.ts start.");
  }
  const fifo = openSync(join(instanceDir(), "console"), constants.O_WRONLY | constants.O_NONBLOCK);
  writeSync(fifo, `${command}\n`);
  closeSync(fifo);
}

function screenshot(path?: string) {
  const target = resolve(path ?? join(mkdtempSync(join(tmpdir(), "car-")), "car.png"));
  rmSync(target, { force: true });
  send(`screenshot ${target}`);
  const deadline = Date.now() + 10_000;
  let size = -1;
  while (Date.now() < deadline) {
    const current = existsSync(target) ? statSync(target).size : -1;
    if (current === size && size > 0) {
      console.log(target);
      return;
    }
    size = current;
    sleep(300);
  }
  fail(`The DHU didn't save a screenshot. Its log: ${join(instanceDir(), "dhu.log")}`);
}

function stop() {
  const state = readState();
  if (!state) {
    console.log("No DHU runs for this emulator.");
    return;
  }
  send("quit");
  const deadline = Date.now() + 5000;
  while (readState() && Date.now() < deadline) {
    sleep(300);
  }
  if (readState()) {
    process.kill(state.pid, "SIGKILL");
  }
  adb(["forward", "--remove", `tcp:${state.port}`], { check: false });
  rmSync(instanceDir(), { recursive: true, force: true });
  console.log("Stopped the DHU.");
}

function pull(phone: string) {
  const fromPhone = (...command: string[]) => run("adb", ["-s", phone, ...command], { check: true }).stdout;
  const paths = fromPhone("shell", "pm", "path", GEARHEAD)
    .split(/\s+/)
    .filter(Boolean)
    .map((line) => line.replace(/^package:/, ""));
  if (!paths.length) {
    fail(`Android Auto isn't installed on ${phone}.`);
  }
  const directory = mkdtempSync(join(tmpdir(), "android-auto-"));
  try {
    for (const path of paths) {
      fromPhone("pull", path, directory);
    }
    rmSync(APK_DIR, { recursive: true, force: true });
    cpSync(directory, APK_DIR, { recursive: true });
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
  const version = fromPhone("shell", "dumpsys", "package", GEARHEAD)
    .split("\n")
    .find((line) => line.includes("versionName="));
  console.log(`Saved Android Auto ${version?.split("=")[1]} (${paths.length} APKs) to ${APK_DIR}.`);
}

function integer(value: string): string {
  if (!/^-?\d+$/.test(value)) {
    fail(`${value} isn't a whole number.`);
  }
  return value;
}

if (import.meta.main) {
  await main("Shows Voice from the emulator in ANDROID_SERIAL on the Android Auto Desktop Head Unit (DHU).", {
    start: {
      help: "set up Android Auto on the emulator and connect a DHU to it",
      usage:
        "[--window] [--config <car>]...\n\n" +
        "--window        show the DHU window, e.g. so the user can watch\n" +
        "--config <car>  a car from the DHU's config folder, like default_1080p or rotary, or an .ini path. Repeat to combine.",
      options: { window: { type: "boolean" }, config: { type: "string", multiple: true } },
      run: ({ values }) => start(values.window === true, (values.config as string[] | undefined) ?? []),
    },
    tap: {
      help: "tap the car screen at screenshot pixels",
      usage: "<x> <y>",
      positionals: [2, 2],
      run: ({ positionals: [x, y] }) => {
        send(`tap ${integer(x!)} ${integer(y!)}`);
        console.log(`tapped ${x},${y}`);
      },
    },
    screenshot: {
      help: "save the car screen and print its path",
      usage: "[path]",
      positionals: [0, 1],
      run: ({ positionals: [path] }) => screenshot(path),
    },
    send: {
      help: "run a DHU console command: send keycode media, send night",
      usage: "<command>...",
      positionals: [1, Infinity],
      run: ({ positionals }) => send(positionals.join(" ")),
    },
    stop: { help: "quit the DHU", run: stop },
    pull: {
      help: "copy Android Auto's APKs from a phone, only with the user's OK",
      usage: "<serial>\n\nserial  the phone's adb serial",
      positionals: [1, 1],
      run: ({ positionals: [phone] }) => pull(phone!),
    },
  });
}
