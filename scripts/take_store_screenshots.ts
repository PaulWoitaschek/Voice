#!/usr/bin/env node
import { mkdirSync, rmSync, unlinkSync, writeFileSync } from "node:fs";
import { join, relative } from "node:path";
import { ACTIVITY, adb as runAdb, open, PACKAGE } from "../.agents/skills/emulator/scripts/emulator.ts";
import { fail, guard, run, sleep, which } from "./lib/cli.ts";

const ROOT = join(import.meta.dirname, "..");
const EMULATOR_SCRIPT = join(ROOT, ".agents", "skills", "emulator", "scripts", "emulator.ts");
const RAW = join(ROOT, "artwork", "public", "raw");
const LIBRARY = join(ROOT, "build", "store-library");
const DEMO_DATA = join(ROOT, "artwork", "demo-data");
const APP_LABEL = "Voice [Debug]";

interface DemoBook {
  title: string;
  author: string;
  cover: string;
  duration: string;
  chapters: string[];
}

function bookId(book: DemoBook): string {
  return `content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2F${encodeURIComponent(book.title)}`;
}

function chapterSeconds(book: DemoBook): number[] {
  const [hours, minutes, seconds] = book.duration.split(":").map(Number);
  const weights = book.chapters.map((_, index) => 1 + 0.2 * Math.sin(index * 1.7));
  const total = weights.reduce((sum, weight) => sum + weight, 0);
  return weights.map((weight) => ((hours * 3600 + minutes * 60 + seconds) * weight) / total);
}

// mirror: The books of [KioskModeDemoData], so that the kiosk screens and the real ones show the same library.
const ECHOES: DemoBook = {
  title: "Echoes of Tomorrow",
  author: "Daniel Hartwell",
  cover: "echoes.webp",
  duration: "14:27:33",
  chapters: [
    "Departure", "The Long Quiet", "Static on the Line", "Night Shift", "Orbit", "The Archive", "Cold Light", "Mira",
    "Dead Reckoning", "Second Sun", "Interference", "The Signal", "Decoding", "Static", "The Choir", "Drift",
    "Old Frequencies", "Contact", "The Answer", "Fault Lines", "Homeward", "Glass Harbor", "Tomorrow's Echo", "Arrival",
  ],
};
const BOOKSHOP: DemoBook = {
  title: "The Bookshop on Maple Street",
  author: "Lena Morgan",
  cover: "bookshop.webp",
  duration: "8:19:47",
  chapters: [
    "The Bell Above the Door", "First Editions", "Rain on Maple Street", "The Regulars", "A Missing Ledger",
    "Tea and Alibis", "The Strange Receipt", "After Closing", "Footprints in the Dust", "The Locked Cabinet",
    "A Clue in the Window", "Margins", "The Night Market", "Confessions", "Closing Time", "Open Again",
  ],
};
const HORIZON: DemoBook = {
  title: "Beyond the Horizon",
  author: "Alexander Reeves",
  cover: "horizon.webp",
  duration: "11:05:22",
  chapters: [
    "The Letter", "Harbor Town", "Northbound", "The Pass", "The Old Map", "Crossing the Ridge", "River of Stones",
    "The Compass Turns", "Snowline", "The Hermit", "Glacier Light", "Lost Bearings", "Storm Camp", "The Summit Road",
    "Echo Valley", "Far Shore", "The Lighthouse", "Driftwood", "Homecoming", "Beyond",
  ],
};
const KIOSK_BOOK_ID = "echoes_of_tomorrow";

type Point = [x: number, y: number];

class UiNode {
  readonly parent: UiNode | undefined;
  readonly children: UiNode[] = [];
  readonly text: string;
  readonly desc: string;
  readonly resourceId: string;
  readonly cls: string;
  readonly clickable: boolean;
  readonly checkable: boolean;
  readonly bounds: [left: number, top: number, right: number, bottom: number];

  constructor(attributes: Map<string, string>, parent: UiNode | undefined) {
    this.parent = parent;
    this.text = attributes.get("text") ?? "";
    this.desc = attributes.get("content-desc") ?? "";
    this.resourceId = (attributes.get("resource-id") ?? "").split("/").at(-1) ?? "";
    this.cls = (attributes.get("class") ?? "").split(".").at(-1) ?? "";
    this.clickable = attributes.get("clickable") === "true" || attributes.get("long-clickable") === "true";
    this.checkable = attributes.get("checkable") === "true";
    const [left, top, right, bottom] = (attributes.get("bounds") ?? "[0,0][0,0]").match(/-?\d+/g)!.map(Number);
    this.bounds = [left, top, right, bottom];
  }

  get center(): Point {
    const [left, top, right, bottom] = this.bounds;
    return [Math.floor((left + right) / 2), Math.floor((top + bottom) / 2)];
  }

  get ownLabel(): string {
    return this.text || this.desc;
  }

  innerLabels(): string[] {
    return this.children
      .filter((child) => !child.isControl())
      .flatMap((child) => [...(child.ownLabel ? [child.ownLabel] : []), ...child.innerLabels()]);
  }

  get label(): string {
    return this.ownLabel || this.innerLabels().join(" · ");
  }

  isControl(): boolean {
    return this.clickable || this.checkable || this.cls === "EditText";
  }
}

function unescapeXml(value: string): string {
  return value.replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos);/gi, (_, entity: string) => {
    const named: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'" };
    if (entity.startsWith("#x") || entity.startsWith("#X")) {
      return String.fromCodePoint(parseInt(entity.slice(2), 16));
    }
    if (entity.startsWith("#")) {
      return String.fromCodePoint(parseInt(entity.slice(1), 10));
    }
    return named[entity.toLowerCase()];
  });
}

function parseHierarchy(xml: string): UiNode[] {
  const nodes: UiNode[] = [];
  const open: UiNode[] = [];
  for (const [, closing, attributes, selfClosing] of xml.matchAll(/<(\/?)node\b([^>]*?)(\/?)>/g)) {
    if (closing) {
      open.pop();
      continue;
    }
    const values = new Map([...attributes.matchAll(/([\w-]+)="([^"]*)"/g)].map(([, key, value]) => [key, unescapeXml(value)]));
    const parent = open.at(-1);
    const node = new UiNode(values, parent);
    parent?.children.push(node);
    nodes.push(node);
    if (!selfClosing) {
      open.push(node);
    }
  }
  return nodes;
}

function dump(): UiNode[] {
  let lastError = "";
  for (let attempt = 0; attempt < 5; attempt++) {
    const result = runAdb(["exec-out", "uiautomator", "dump", "/dev/tty"], { check: false });
    const start = result.stdout.indexOf("<?xml");
    const end = result.stdout.lastIndexOf("</hierarchy>");
    if (start !== -1 && end !== -1) {
      return parseHierarchy(result.stdout.slice(start, end + "</hierarchy>".length));
    }
    lastError = result.stdout.trim() || result.stderr.trim();
    sleep(500);
  }
  fail(`uiautomator dump failed: ${lastError}`);
}

function clickableTarget(node: UiNode): UiNode {
  for (let current: UiNode | undefined = node; current; current = current.parent) {
    if (current.clickable) {
      return current;
    }
  }
  return node;
}

function find(nodes: UiNode[], query: string, exact: boolean): UiNode[] {
  const lower = query.toLowerCase();
  const keys = (node: UiNode) => [node.ownLabel, node.label, node.resourceId].filter(Boolean).map((key) => key.toLowerCase());
  let matches = nodes.filter((node) => keys(node).includes(lower));
  if (!matches.length && !exact) {
    matches = nodes.filter((node) => keys(node).some((key) => key.includes(lower)));
  }
  return [...new Set(matches.map(clickableTarget))];
}

function ffmpeg(...args: (string | number)[]) {
  run("ffmpeg", ["-hide_banner", "-loglevel", "error", "-y", ...args.map(String)], { check: true });
}

function generateLibrary() {
  rmSync(LIBRARY, { recursive: true, force: true });
  mkdirSync(LIBRARY, { recursive: true });
  // perf: The chapters loop this with stream copy, which keeps 34 hours of audio at about 20 MB.
  const silence = join(LIBRARY, "silence.m4a");
  ffmpeg("-f", "lavfi", "-i", "anullsrc=r=22050:cl=mono", "-t", 600, "-c:a", "aac", "-b:a", "16k", silence);
  for (const book of [ECHOES, BOOKSHOP, HORIZON]) {
    const folder = join(LIBRARY, "Audiobooks", book.title);
    mkdirSync(folder, { recursive: true });
    ffmpeg("-i", join(DEMO_DATA, book.cover), join(folder, "cover.jpg"));
    const seconds = chapterSeconds(book);
    book.chapters.forEach((chapter, index) => {
      const tags = { title: chapter, album: book.title, artist: book.author, track: `${index + 1}/${book.chapters.length}` };
      ffmpeg(
        "-stream_loop", -1, "-i", silence, "-t", seconds[index].toFixed(3), "-c", "copy", "-map_metadata", -1,
        ...Object.entries(tags).flatMap(([key, value]) => ["-metadata", `${key}=${value}`]),
        join(folder, `${String(index + 1).padStart(2, "0")} - ${chapter}.m4a`),
      );
    });
  }
  unlinkSync(silence);
}

function adb(...args: (string | number)[]): string {
  return runAdb(args.map(String)).stdout.trim();
}

function emulator(command: string) {
  return run(process.execPath, [EMULATOR_SCRIPT, command], { cwd: ROOT });
}

function startEmulator() {
  const result = emulator("start");
  const exports = result.stdout.match(/^export (.+)$/m);
  if (result.status !== 0 || !exports) {
    fail(`The emulator didn't start:\n${result.stdout}${result.stderr}`);
  }
  if (result.stdout.includes("Reusing your emulator")) {
    fail("You hold an emulator. The screenshots need one of their own: run emulator.ts stop first.");
  }
  for (const pair of exports[1].split(" ")) {
    const [key, ...value] = pair.split("=");
    process.env[key] = value.join("=");
  }
}

function waitFor(query: string, exact = true, timeout = 30): UiNode {
  const deadline = Date.now() + timeout * 1000;
  while (Date.now() < deadline) {
    const matches = find(dump(), query, exact);
    if (matches.length) {
      return matches[0];
    }
    sleep(500);
  }
  const stuck = join(LIBRARY, "stuck.png");
  writeFileSync(stuck, runAdb(["exec-out", "screencap", "-p"]).bytes);
  fail(`"${query}" didn't show up. This is the screen: ${stuck}`);
}

function tap(query: string, exact = true) {
  const [x, y] = waitFor(query, exact).center;
  adb("shell", "input", "tap", x, y);
  sleep(1000);
}

function longPress(x: number, y: number) {
  adb("shell", "input", "swipe", x, y, x, y, 1000);
  sleep(1000);
}

function drag([x1, y1]: Point, [x2, y2]: Point) {
  // platform: `input draganddrop` is too quick for the launcher to pick an icon up
  const moves = [1, 2, 3, 4]
    .map((step) => `input motionevent MOVE ${x1 + Math.floor(((x2 - x1) * step) / 4)} ${y1 + Math.floor(((y2 - y1) * step) / 4)}`)
    .join("; ");
  adb(
    "shell",
    `input motionevent DOWN ${x1} ${y1}; sleep 1.5; ${moves}; sleep 0.5; ` +
      `input motionevent MOVE ${x2 + 2} ${y2 + 2}; sleep 0.5; input motionevent UP ${x2 + 2} ${y2 + 2}`,
  );
  sleep(1000);
}

function openScreen(...destinations: (string | object)[]) {
  open(destinations.map((destination) => (typeof destination === "string" ? destination : JSON.stringify(destination))));
  sleep(2000);
}

function capture(name: string) {
  sleep(2000);
  const path = join(RAW, name);
  writeFileSync(path, runAdb(["exec-out", "screencap", "-p"]).bytes);
  console.log(`Captured ${relative(ROOT, path)}`);
}

function demoMode(command: string, ...extras: (string | number)[]) {
  adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", command, ...extras);
}

function setTime(hour: number, minute: number) {
  const now = new Date();
  now.setHours(hour, minute, 0, 0);
  adb("shell", "cmd", "alarm", "set-time", now.getTime());
  demoMode("clock", "-e", "hhmm", `${String(hour).padStart(2, "0")}${String(minute).padStart(2, "0")}`);
}

function setUpDevice() {
  run(join(ROOT, "gradlew"), [":app:installFossDebug", "-q"], { cwd: ROOT, inherit: true, check: true });
  adb("shell", "rm", "-rf", "/sdcard/Audiobooks");
  adb("push", join(LIBRARY, "Audiobooks"), "/sdcard/Audiobooks");
  adb("shell", "pm", "clear", PACKAGE);
  adb("shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS");
  adb("shell", "cmd", "time_detector", "set_auto_detection_enabled", "false");
  // ux: Animations off keep the sleep timer's digits from rolling mid capture. The waves still show.
  for (const scale of ["animator_duration_scale", "window_animation_scale", "transition_animation_scale"]) {
    adb("shell", "settings", "put", "global", scale, 0);
  }
  adb("shell", "cmd", "uimode", "night", "no");
  adb("shell", "settings", "put", "global", "sysui_demo_allowed", 1);
  demoMode("enter");
  demoMode("battery", "-e", "level", 100, "-e", "plugged", "false");
  demoMode("network", "-e", "wifi", "show", "-e", "level", 4, "-e", "fully", "true");
  demoMode("network", "-e", "mobile", "hide");
  demoMode("notifications", "-e", "visible", "false");
}

function addLibrary() {
  adb("shell", "am", "start", "-W", "-n", ACTIVITY);
  for (const query of ["Let's go", "Next", "Choose a folder"]) {
    tap(query);
  }
  // platform: the picker opens where the base AVD added its test library, so this goes back to the storage root
  waitFor("breadcrumb_text");
  const storage = dump().find((node) => node.resourceId === "breadcrumb_text")!;
  adb("shell", "input", "tap", ...storage.center);
  waitFor("Alarms");
  tap("Audiobooks");
  waitFor(ECHOES.title);
  tap("Use this folder");
  tap("Allow");
  waitFor("We found 3 books");
  capture("phone/9.png");
  tap("Add 3 books");
  tap("Start listening");
}

function seek(fraction: number) {
  const slider = dump().find((node) => node.cls === "SeekBar")!;
  const [left, , right] = slider.bounds;
  adb("shell", "input", "tap", Math.trunc(left + (right - left) * fraction), slider.center[1]);
  sleep(1000);
}

function openChapter(book: DemoBook, chapter: string) {
  openScreen("BookOverview", { type: "Playback", bookId: bookId(book) });
  tap("Chapters");
  for (let attempt = 0; attempt < 5; attempt++) {
    if (find(dump(), chapter, true).length) {
      break;
    }
    adb("shell", "input", "swipe", 540, 2000, 540, 1000, 1000);
  }
  tap(chapter);
}

function scrollTo(query: string, y: number) {
  for (let attempt = 0; attempt < 3; attempt++) {
    const distance = waitFor(query).center[1] - y;
    if (Math.abs(distance) < 40) {
      return;
    }
    adb("shell", "input", "swipe", 540, 1800, 540, 1800 - distance, 1500);
    sleep(1000);
  }
}

function addWidget(name: string) {
  longPress(540, 1300);
  tap("Widgets");
  tap("Search");
  adb("shell", "input", "text", "Voice");
  tap(APP_LABEL);
  const widget = `${name} widget, 4 wide by 2 high`;
  for (let attempt = 0; attempt < 5; attempt++) {
    if (find(dump(), widget, false).length) {
      break;
    }
    adb("shell", "input", "swipe", 540, 2000, 540, 1000, 1000);
  }
  tap(widget, false);
  tap("Add");
  // platform: dismisses the resize frame
  adb("shell", "input", "keyevent", "KEYCODE_BACK");
}

function setUpHomeScreen() {
  adb("shell", "input", "keyevent", "KEYCODE_HOME");
  const dockY = waitFor("Phone").center[1];
  // platform: The dump only shows the "Item removed" snackbar after a drag, so everything is looked up once.
  const nodes = dump();
  // ux: Two 4×2 widgets only fit without the row of apps above the dock.
  const icons = nodes
    .filter((node) => node.clickable && ["Play Store", "Gmail", "Photos", "YouTube"].includes(node.ownLabel) && node.center[1] < dockY)
    .map((node) => node.center);
  const lastInDock = nodes
    .filter((node) => node.clickable && node.center[1] === dockY)
    .map((node) => node.center)
    .reduce((last, center) => (center[0] > last[0] ? center : last));
  for (const icon of icons) {
    // platform: the Remove target only shows up while dragging
    drag(icon, [540, 300]);
  }
  // platform: otherwise the launcher suggests another app in the last spot of the dock
  adb("shell", "input", "swipe", 540, 1700, 540, 600, 300);
  drag(waitFor(APP_LABEL).center, lastInDock);
  addWidget("Now playing");
  addWidget("Shelf");
  // platform: the launcher puts a widget that doesn't fit on a new page and shows that one
  waitFor("Now playing");
}

function enableKioskMode() {
  openScreen("BookOverview", "Settings", "DeveloperSettings");
  tap("kiosk_mode", false);
  waitFor("Override active", false);
}

function takeScreenshots() {
  for (const tool of ["ffmpeg", "adb"]) {
    if (!which(tool)) {
      fail(`${tool} is missing.`);
    }
  }
  generateLibrary();
  startEmulator();
  try {
    for (const folder of ["phone", "feature"]) {
      mkdirSync(join(RAW, folder), { recursive: true });
    }
    setUpDevice();
    setTime(9, 30);
    addLibrary();

    openChapter(BOOKSHOP, "After Closing");
    seek(0.4);

    openChapter(HORIZON, "The Compass Turns");
    seek(0.25);
    seek(0.6);
    waitFor("Back to", false);
    capture("phone/2.png");

    openScreen("BookOverview", "Settings");
    scrollTo("Appearance", 420);
    capture("phone/7.png");

    openScreen("BookOverview", { type: "AudiobookshelfLogin", origin: "Default" });
    tap("Server address");
    adb("shell", "input", "text", "audiobooks.example.com");
    capture("phone/8.png");

    setTime(22, 41);
    adb("shell", "cmd", "uimode", "night", "yes");
    openChapter(ECHOES, "The Signal");
    seek(0.55);
    tap("Play");
    tap("Sleep timer");
    tap("30 minutes");
    capture("phone/3.png");

    adb("shell", "cmd", "uimode", "night", "no");
    setUpHomeScreen();
    capture("phone/6.png");

    setTime(9, 30);
    enableKioskMode();
    openScreen("BookOverview");
    capture("phone/1.png");
    openScreen("BookOverview", { type: "Playback", bookId: KIOSK_BOOK_ID });
    capture("feature/1.png");
    openScreen("BookOverview", { type: "Playback", bookId: KIOSK_BOOK_ID }, { type: "Bookmarks", bookId: KIOSK_BOOK_ID });
    capture("phone/4.png");
    tap("History");
    capture("phone/5.png");
  } finally {
    emulator("stop");
  }
  console.log("Done. Render the store images with `npm run render -w artwork`.");
}

await guard(takeScreenshots);
