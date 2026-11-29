#!/usr/bin/env node
import { statSync } from "node:fs";
import { run } from "./lib/cli.ts";

const HELP = `Removes worktrees and local branches whose work is done, and lists the rest.

Work is done when the tip commit is on the default branch, or when it is the
head commit of a merged pull request. Squash merges count, but only if
nothing was committed after the pull request merged.

Kept, and listed with the reason:
  - the main checkout, and the worktree this script runs in
  - locked worktrees
  - worktrees with uncommitted changes
  - worktrees used in the last day (probably an open session)
  - branches and detached worktrees with commits that are not done

Usage: scripts/clean_worktrees.ts [--apply] [repo path]
Without --apply it only prints what it would remove.`;

const RECENT_MILLISECONDS = 24 * 60 * 60 * 1000;

interface Worktree {
  path: string;
  head: string;
  branch: string;
  locked: boolean;
}

function git(args: string[], cwd?: string): string {
  const result = run("git", args, { cwd });
  if (result.status !== 0) {
    process.stderr.write(result.stderr);
    process.exit(result.status);
  }
  return result.stdout;
}

function worktrees(): Worktree[] {
  const list: Worktree[] = [];
  let current: Worktree = { path: "", head: "", branch: "", locked: false };
  for (const line of git(["worktree", "list", "--porcelain"]).split("\n")) {
    if (line.startsWith("worktree ")) {
      current.path = line.slice("worktree ".length);
    } else if (line.startsWith("HEAD ")) {
      current.head = line.split(" ")[1] ?? "";
    } else if (line.startsWith("branch ")) {
      current.branch = (line.split(" ")[1] ?? "").slice("refs/heads/".length);
    } else if (line.startsWith("detached")) {
      current.branch = "";
    } else if (line.startsWith("locked")) {
      current.locked = true;
    } else if (line === "" && current.path) {
      list.push(current);
      current = { path: "", head: "", branch: "", locked: false };
    }
  }
  return list;
}

function lastUsed(gitDir: string): number {
  try {
    return statSync(`${gitDir}/index`).mtimeMs;
  } catch {
    return statSync(`${gitDir}/HEAD`).mtimeMs;
  }
}

function main() {
  let apply = false;
  let repo = ".";
  for (const arg of process.argv.slice(2)) {
    if (arg === "--apply") {
      apply = true;
    } else if (arg === "-h" || arg === "--help") {
      console.log(HELP);
      return;
    } else if (arg.startsWith("-")) {
      console.error(`Unknown option: ${arg}`);
      console.error(HELP.split("\n").slice(-2).join("\n"));
      process.exit(2);
    } else {
      repo = arg;
    }
  }

  process.chdir(git(["-C", repo, "rev-parse", "--show-toplevel"]).trim());
  const here = process.cwd();
  // The first worktree git lists is always the main checkout.
  const mainCheckout = git(["worktree", "list", "--porcelain"]).split("\n")[0]!.slice("worktree ".length);

  git(["fetch", "--prune", "--quiet", "origin"]);
  let defaultRef = run("git", ["symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD"]);
  if (defaultRef.status !== 0) {
    git(["remote", "set-head", "origin", "--auto"]);
    defaultRef = run("git", ["symbolic-ref", "--short", "refs/remotes/origin/HEAD"]);
  }
  const defaultBranchRef = defaultRef.stdout.trim();

  const prs = run("gh", ["pr", "list", "--state", "merged", "--limit", "2000", "--json", "headRefName,headRefOid", "--jq", '.[] | "\\(.headRefName) \\(.headRefOid)"']);
  if (prs.status !== 0) {
    process.stderr.write(prs.stderr);
    process.exit(prs.status);
  }
  // "branch-name head-oid" of every merged pull request.
  const mergedPrs = prs.stdout.split("\n").filter(Boolean);
  const mergedCommits = new Set(mergedPrs.map((line) => line.split(" ")[1]));
  const keptBranches = new Set<string>();
  const now = Date.now();

  const isDone = (commit: string, branch: string) =>
    run("git", ["merge-base", "--is-ancestor", commit, defaultBranchRef]).status === 0 ||
    (branch ? mergedPrs.includes(`${branch} ${commit}`) : mergedCommits.has(commit));

  const act = (label: string, command: string[]): boolean => {
    if (!apply) {
      console.log(`would remove  ${label}`);
      return true;
    }
    console.log(`remove  ${label}`);
    return run(command[0]!, command.slice(1), { inherit: true }).status === 0;
  };

  const keep = (label: string, reason: string) => console.log(`keep  ${label}  (${reason})`);

  const keepWorktree = (label: string, branch: string, reason: string) => {
    keep(label, reason);
    if (branch) {
      keptBranches.add(branch);
    }
  };

  console.log("== Worktrees");
  for (const { path, head, branch, locked } of worktrees()) {
    if (path === mainCheckout) {
      continue;
    }
    const label = `${path} [${branch || "detached"}]`;
    if (path === here || locked) {
      keepWorktree(label, branch, path === here ? "this script runs in it" : "locked");
      continue;
    }
    let exists = true;
    try {
      exists = statSync(path).isDirectory();
    } catch {
      exists = false;
    }
    if (!exists) {
      act(`${label} (folder is gone)`, ["git", "worktree", "prune"]);
      continue;
    }
    // Check this before git status, and keep git status from writing the
    // index, so that this script never makes a worktree look used.
    const gitDir = git(["-C", path, "rev-parse", "--absolute-git-dir"]).trim();
    if (now - lastUsed(gitDir) < RECENT_MILLISECONDS) {
      keepWorktree(label, branch, "used in the last day");
      continue;
    }
    const changes = run("git", ["-C", path, "--no-optional-locks", "status", "--porcelain"])
      .stdout
      .split("\n")
      .filter((line) => line && !line.endsWith(".DS_Store"));
    if (changes.length) {
      keepWorktree(label, branch, "uncommitted changes");
      continue;
    }
    if (!isDone(head, branch)) {
      keepWorktree(label, branch, "work not done");
      continue;
    }
    if (!act(label, ["git", "worktree", "remove", "--force", path])) {
      keep(label, "could not remove");
    }
  }
  if (apply) {
    git(["worktree", "prune"]);
  }

  console.log();
  console.log("== Branches");
  const currentBranch = git(["-C", mainCheckout, "branch", "--show-current"]).trim();
  const defaultBranch = defaultBranchRef.replace(/^origin\//, "");
  for (const line of git(["for-each-ref", "--format=%(refname:short) %(objectname)", "refs/heads"]).split("\n").filter(Boolean)) {
    const [branch = "", tip = ""] = line.split(" ");
    if (branch === defaultBranch) {
      continue;
    }
    if (branch === currentBranch) {
      keep(branch, "checked out in the main checkout");
      continue;
    }
    if (keptBranches.has(branch)) {
      continue;
    }
    if (!isDone(tip, branch)) {
      keep(branch, "work not done");
      continue;
    }
    // A branch can still be checked out in a worktree that was not removed.
    if (!act(branch, ["git", "branch", "-D", "--quiet", branch])) {
      keep(branch, "could not delete");
    }
  }

  if (!apply) {
    console.log();
    console.log("Dry run. Run again with --apply to remove.");
  }
}

main();
