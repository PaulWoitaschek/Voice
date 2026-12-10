import { spawnSync } from "node:child_process";
import { accessSync, constants } from "node:fs";
import { delimiter, join } from "node:path";
import { parseArgs, type ParseArgsOptionsConfig } from "node:util";

// platform: Thrown, not process.exit, so that finally blocks still give back what they hold.
export class Exit extends Error {}

export function fail(message: string): never {
  throw new Exit(message);
}

export function sleep(milliseconds: number) {
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, milliseconds);
}

export function which(tool: string): boolean {
  return (process.env.PATH ?? "").split(delimiter).some((directory) => {
    try {
      accessSync(join(directory, tool), constants.X_OK);
      return true;
    } catch {
      return false;
    }
  });
}

export interface Result {
  status: number;
  bytes: Buffer;
  stdout: string;
  stderr: string;
}

export interface RunOptions {
  cwd?: string;
  timeout?: number;
  env?: NodeJS.ProcessEnv;
  inherit?: boolean;
  check?: boolean;
}

export function run(command: string, args: string[], options: RunOptions = {}): Result {
  const result = spawnSync(command, args, {
    cwd: options.cwd,
    timeout: options.timeout,
    env: options.env,
    stdio: options.inherit ? "inherit" : "pipe",
    maxBuffer: 1 << 30,
  });
  const bytes = result.stdout ?? Buffer.alloc(0);
  const stderr = (result.stderr?.toString() ?? "") + (result.error ? result.error.message : "");
  const status = result.status ?? 1;
  if (options.check && status !== 0) {
    fail(`${[command, ...args].join(" ")} failed:\n${(bytes.toString() + stderr).trim()}`);
  }
  return { status, bytes, stdout: bytes.toString(), stderr };
}

export function repoRoot(): string {
  return run("git", ["rev-parse", "--show-toplevel"], { check: true }).stdout.trim();
}

export function shellQuote(args: string[]): string {
  return args.map((arg) => (/^[\w@%+=:,./-]+$/.test(arg) ? arg : `'${arg.replaceAll("'", `'"'"'`)}'`)).join(" ");
}

export interface Parsed {
  values: Record<string, string | boolean | (string | boolean)[] | undefined>;
  positionals: string[];
}

export interface Command {
  help: string;
  usage?: string;
  options?: ParseArgsOptionsConfig;
  positionals?: [min: number, max: number];
  run(args: Parsed): void | Promise<void>;
}

export async function guard(work: () => unknown) {
  try {
    await work();
  } catch (error) {
    if (!(error instanceof Exit) && !String((error as { code?: unknown }).code).startsWith("ERR_PARSE_ARGS")) {
      throw error;
    }
    console.error((error as Error).message);
    process.exitCode = 1;
  }
}

export async function main(description: string, commands: Record<string, Command>) {
  await guard(() => dispatch(description, commands));
}

async function dispatch(description: string, commands: Record<string, Command>) {
  const [name, ...rest] = process.argv.slice(2);
  const width = Math.max(...Object.keys(commands).map((key) => key.length));
  const overview = [
    description,
    "",
    "Commands:",
    ...Object.entries(commands).map(([key, command]) => `  ${key.padEnd(width)}  ${command.help}`),
  ].join("\n");
  const command = name === undefined ? undefined : commands[name];
  if (command === undefined) {
    if (name === "-h" || name === "--help") {
      console.log(overview);
      return;
    }
    fail(name === undefined ? overview : `${overview}\n\nThere is no command ${name}.`);
  }
  const usage = `Usage: ${name} ${command.usage ?? ""}\n\n${command.help}`;
  if (rest.includes("-h") || rest.includes("--help")) {
    console.log(usage);
    return;
  }
  let parsed: Parsed;
  try {
    parsed = parseArgs({ args: rest, options: command.options ?? {}, allowPositionals: true, strict: true });
  } catch (error) {
    fail(`${(error as Error).message}\n${usage}`);
  }
  const [min, max] = command.positionals ?? [0, 0];
  if (parsed.positionals.length < min || parsed.positionals.length > max) {
    fail(usage);
  }
  await command.run(parsed);
}
