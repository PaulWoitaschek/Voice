---
name: cut-comments
description: Cutting the code comments and commit messages of a branch down to what Voice keeps, before its pull request opens. Use before opening a pull request, when the pull-request skill names it, or when asked to cut or clean up comments or commit messages.
---

# Cutting comments and commits

A comment stays only when it explains a non-obvious *why*, and starts with the marker of that reason (see
`AGENTS.md`). Commit messages stay one short line. Only touch what the branch added or changed, not older code.

## Comments

The writer of a comment tends to keep it. So a subagent that didn't write the code does the cut. Give it this section
and the diff, but not your chat or your view of the change:

```sh
git fetch origin main
git diff origin/main...HEAD
```

Without subagents, do it yourself, but read only the diff.

For each comment the branch adds or changes:

- **Delete** it when the code or a name can say the same: it restates the code, labels a part, says what a field
  holds, describes the steps of a test, describes the change ("now uses", "new"), or tells how you got there. Delete
  commented-out code too.
- **Delete** it when the marker doesn't fit. `// ux: the added folder` names no jump or flicker. A clause with "so"
  that only says what the next line does is no reason.
- **Keep** it when a reader can't see the reason in the code, and the marker names that reason. Cut it to one
  sentence in Simplified Technical English. Change the marker when another one fits better.
- **Leave** the comments in `core/strings/src/main/res/values/strings.xml`. Translators need them, see the
  translate-strings skill.

If a comment explains code that is hard to follow, a better name or a smaller function often replaces it.

Then this must pass:

```sh
scripts/check_comment_reasons.ts origin/main
```

Commit the cut as its own commit, or amend it into the last commit when the branch isn't pushed.

## Commit messages

The squash merge takes the pull request title and description, so commit messages don't reach `main`. Reviewers
still read them. Write one line in the imperative, under 60 characters, with no body except the trailers your
environment asks for.

When the branch isn't pushed and has long messages or many small commits, squash them into one:

```sh
git reset --soft "$(git merge-base origin/main HEAD)"
git commit -m "Let listeners turn off the lock screen slider"
```

Don't rewrite commits that are already pushed, unless the user asks.
