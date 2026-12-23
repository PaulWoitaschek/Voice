#!/usr/bin/env node
import { createHash } from "node:crypto";
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { basename, join } from "node:path";
import { fail, main, repoRoot, run, type RunOptions, which } from "../../../../scripts/lib/cli.ts";

// compat: Voice needs 2.26 or newer. Pass --version to try another one, e.g. 2.20.0 for a server that is too old.
const VERSION = "2.37.2";
const IMAGE = "ghcr.io/advplyr/audiobookshelf";
const LIBRARY = "Audiobooks";
// guard: Test accounts of this local server only.
const ADMIN = { username: "root", password: "voice" };
const LISTENER = { username: "listener", password: "voice" };

const ROOT = repoRoot();
const NAME = "voice-abs-" + createHash("sha1").update(ROOT).digest("hex").slice(0, 8);
const DATA = join(ROOT, "build", "audiobookshelf");
const ADMIN_TOKEN_FILE = join(DATA, "admin-token");

class HttpError extends Error {
  readonly status: number;
  readonly body: string;

  constructor(status: number, statusText: string, body: string) {
    super(`${status} ${statusText}`);
    this.status = status;
    this.body = body;
  }
}

function docker(args: string[], options: RunOptions = {}) {
  return run("docker", args, { check: true, ...options });
}

function requireDocker() {
  if (!which("docker")) {
    fail("docker is missing. Install Docker Desktop, e.g. with `brew install --cask docker`.");
  }
  if (docker(["info"], { check: false }).status !== 0) {
    fail("The Docker daemon isn't running. Start Docker Desktop (`open -a Docker`), wait until it's up, and run this again.");
  }
}

function containerState(): string | undefined {
  const result = docker(["inspect", "--format", "{{.State.Status}}", NAME], { check: false });
  return result.status === 0 ? result.stdout.trim() : undefined;
}

let cachedPort: number | undefined;

function port(): number {
  if (cachedPort === undefined) {
    const out = docker(["port", NAME, "80/tcp"]).stdout.trim().split("\n")[0];
    cachedPort = Number(out.slice(out.lastIndexOf(":") + 1));
  }
  return cachedPort;
}

type Json = any;

async function request(method: string, path: string, body?: unknown, token?: string, timeout = 10_000): Promise<Json> {
  const headers: Record<string, string> = {};
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  const response = await fetch(`http://127.0.0.1:${port()}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(timeout),
  });
  const text = await response.text();
  if (!response.ok) {
    throw new HttpError(response.status, response.statusText, text);
  }
  try {
    return text ? JSON.parse(text) : null;
  } catch {
    return text;
  }
}

async function waitUntilUp(): Promise<Json> {
  const deadline = Date.now() + 90_000;
  while (Date.now() < deadline) {
    try {
      return await request("GET", "/status", undefined, undefined, 2000);
    } catch {
      await new Promise((resolve) => setTimeout(resolve, 1000));
    }
  }
  fail(`The server didn't come up. \`docker logs ${NAME}\` shows why.`);
}

async function loginAdmin(): Promise<string> {
  const user = (await request("POST", "/login", ADMIN)).user;
  const token = user.accessToken || user.token;
  writeFileSync(ADMIN_TOKEN_FILE, token, { mode: 0o600 });
  return token;
}

async function adminRequest(method: string, path: string, body: unknown): Promise<Json> {
  if (existsSync(ADMIN_TOKEN_FILE)) {
    const token = readFileSync(ADMIN_TOKEN_FILE, "utf8");
    try {
      return await request(method, path, body, token);
    } catch (error) {
      if (!(error instanceof HttpError) || error.status !== 401) {
        throw error;
      }
    }
  }
  return request(method, path, body, await loginAdmin());
}

function testBooks(): string {
  const books = join(ROOT, "build", "testfiles", "Audiobooks");
  if (!existsSync(books)) {
    console.log("Generating the test books with scripts/populate_test_files.ts");
    run(process.execPath, [join(ROOT, "scripts", "populate_test_files.ts"), "--skip-adb"], { check: true, inherit: true });
  }
  return books;
}

async function setUp(token: string): Promise<number> {
  await request(
    "POST",
    "/api/users",
    {
      username: LISTENER.username,
      password: LISTENER.password,
      type: "user",
      isActive: true,
      permissions: { download: true, update: false, delete: false, upload: false, accessAllLibraries: true, accessAllTags: true },
    },
    token,
  );
  const library = await request("POST", "/api/libraries", { name: LIBRARY, folders: [{ fullPath: "/audiobooks" }], mediaType: "book" }, token);
  await request("POST", `/api/libraries/${library.id}/scan`, undefined, token);
  const wanted = readdirSync(join(DATA, "audiobooks")).length;
  const deadline = Date.now() + 60_000;
  while (Date.now() < deadline) {
    const total = (await request("GET", `/api/libraries/${library.id}/items?limit=1`, undefined, token)).total;
    if (total >= wanted) {
      return total;
    }
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
  fail(`The scan found fewer than ${wanted} books. \`docker logs ${NAME}\` shows why.`);
}

async function start(version?: string) {
  requireDocker();
  let state = containerState();
  if (state && version && docker(["inspect", "--format", "{{.Config.Image}}", NAME]).stdout.trim() !== `${IMAGE}:${version}`) {
    console.log(`Replacing the server with Audiobookshelf ${version}`);
    remove();
    state = undefined;
  }
  if (state === undefined) {
    const books = testBooks();
    rmSync(DATA, { recursive: true, force: true });
    cpSync(books, join(DATA, "audiobooks"), { recursive: true, filter: (source) => !basename(source).startsWith(".") });
    mkdirSync(join(DATA, "config"), { recursive: true });
    mkdirSync(join(DATA, "metadata"), { recursive: true });
    docker([
      "run", "-d", "--name", NAME,
      "-p", "127.0.0.1::80",
      "-v", `${join(DATA, "audiobooks")}:/audiobooks`,
      "-v", `${join(DATA, "config")}:/config`,
      "-v", `${join(DATA, "metadata")}:/metadata`,
      `${IMAGE}:${version ?? VERSION}`,
    ]);
  } else if (state === "paused") {
    docker(["unpause", NAME]);
  } else if (state !== "running") {
    docker(["start", NAME]);
  }
  const status = await waitUntilUp();
  if (!status.isInit) {
    try {
      await request("POST", "/init", { newRoot: ADMIN });
      console.log(`Set up with ${await setUp(await loginAdmin())} books`);
    } catch (error) {
      // guard: A half set-up server would skip the setup on the next start, so the next start begins again.
      remove();
      console.error(`The setup failed, so ${NAME} is removed. Run \`start\` again.`);
      throw error;
    }
  }
  await printStatus();
}

function remove() {
  docker(["rm", "-f", NAME], { check: false });
  rmSync(DATA, { recursive: true, force: true });
}

function stop() {
  requireDocker();
  remove();
  console.log(`Removed ${NAME} and its data`);
}

function requireRunning() {
  requireDocker();
  const state = containerState();
  if (state !== "running") {
    fail(`No server runs for this worktree (${state || "none"}). Run \`start\`.`);
  }
}

async function printStatus() {
  requireRunning();
  const version = (await request("GET", "/status")).serverVersion;
  const p = port();
  console.log(`Audiobookshelf ${version} in ${NAME}`);
  console.log(`  On this Mac:      http://127.0.0.1:${p}`);
  console.log(`  In the emulator:  http://10.0.2.2:${p}`);
  console.log(`  Admin:            ${ADMIN.username} / ${ADMIN.password}`);
  console.log(`  Can't edit books: ${LISTENER.username} / ${LISTENER.password}`);
}

async function api(method: string, path: string, body?: string) {
  requireRunning();
  const json = body ? JSON.parse(body) : undefined;
  let result: Json;
  try {
    result = await adminRequest(method.toUpperCase(), path, json);
  } catch (error) {
    if (error instanceof HttpError) {
      fail(`${error.message}: ${error.body}`);
    }
    throw error;
  }
  console.log(typeof result === "string" ? result : JSON.stringify(result, null, 2));
}

function logs() {
  requireDocker();
  if (containerState() === undefined) {
    fail("No server for this worktree. Run `start`.");
  }
  process.stdout.write(docker(["logs", "--tail", "200", NAME]).stdout);
}

await main("Runs a local Audiobookshelf server in Docker with the Voice test books, one server per worktree.", {
  start: {
    help: "start the server, set it up on the first start, print its address",
    usage: `[--version <version>]\n\n--version  Audiobookshelf version, ${VERSION} when left out`,
    options: { version: { type: "string" } },
    run: ({ values }) => start(typeof values.version === "string" ? values.version : undefined),
  },
  status: { help: "print the address and the accounts", run: printStatus },
  stop: { help: "remove the server and its data", run: stop },
  logs: { help: "the last lines of the server log", run: logs },
  api: {
    help: "call the server API as the admin, e.g. api GET /api/libraries",
    usage: "<method> <path> [body]\n\nbody  JSON body",
    positionals: [2, 3],
    run: ({ positionals: [method, path, body] }) => api(method, path, body),
  },
});
