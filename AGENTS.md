# AGENTS.md

Voice is a modular Android audiobook player.

- Build the app: `./gradlew :app:assembleFossDebug`.
- If installing a debug build fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the installed app was signed with a different key. Never uninstall it to get around this, as that wipes the user's library. Ask the user instead.
- Local builds take a version code from the clock, above every release so far. If an install still fails with `INSTALL_FAILED_VERSION_DOWNGRADE`, `adb install -r -d` works over an installed debug build. Otherwise ask the user, never uninstall.
- Write new scripts in TypeScript, in `scripts/` or in the `scripts/` folder of a skill. They run directly on Node 24.2+.
  After `npm ci`, `npm run typecheck` checks them with `artwork/` and `website/`. Only a few lines of CI glue, the git
  hooks and the ffmpeg commands next to test files stay in shell.
- Only write code comments when absolutely necessary, to explain a non-obvious *why*. Don't restate what the code does or describe the change you made. This includes KDoc.
- Start each comment with the marker of its reason: `platform:`, `order:`, `format:`, `guard:`, `perf:`, `compat:`, `mirror:`, `ux:`, `a11y:` or `product:`. For example, `// guard: a second tap would add the folder twice`. A `mirror:` comment names the other place, like `[BookSearch]` or a file path. If no marker fits, delete the comment. The commit hook and CI check this, and `scripts/check_comment_reasons.ts` says what each marker means.
- Keep complexity low, as every line of code is maintained for years. Build the simplest version that solves the problem listeners actually have. If an edge case would add a lot of code, stored data or a migration, leave it out and name it in the pull request, or ask first.
- In the Play build, logs from `Logger.d` up go to Crashlytics. Never log names, titles, URIs, ids, server addresses, what the listener typed or whole objects. Log counts, positions and types instead. Pass exceptions as the throwable, don't put them in the message. Use `Logger.nonFatal` only for what should never happen.

## Ownership

Before reporting or fixing a playback or sync bug, check [accepted limits](docs/accepted-limits.md).
Compare the trigger, allowed effect and counterexample. Investigate any additional harm or uncertain match.

If you know the next step and have permission, take it.
Verify your work under realistic conditions whenever possible.
Before your final reply, always check whether anything slowed your work.
If so, use the `voice-feedback` skill once. Skip it if the skill is unavailable.

## Work for the maintainer

Start with the `voice` skill, even if the maintainer does not name it.
For edits to an existing pull request's title or description alone, use `voice-pr` directly.

Use `voice-ship` when the maintainer asks you to implement a change, fix a bug or open a pull request.
This includes direct requests without a ticket. Use the conversation as the brief.

Use `voice-council` for branch reviews.
The maintainer allows OpenAI Codex and Anthropic Claude agents to review Voice changes.
Share only the relevant code, tests and a short description of the change.
Do not share private strategy information, credentials or personal data.

Before opening each pull request, follow the checklist in `voice-pr`.
Make sure the applicable tests pass. Include before and after screenshots for visible changes.
If a check is blocked, report the reason and wait to publish.

## Writing style

Write replies to the user, comments, commit messages, pull requests, issues and docs in ASD-STE100 Simplified Technical English: active voice, simple tenses, one word per meaning, noun clusters of three words or fewer, and sentences of 20 words or fewer. UI strings and the store listing follow the translate-strings skill instead.

Keep pull requests, commit messages and issues short. Describe what changes for listeners.
For a bug fix, the pull request also explains the trigger, the cause, and how the fix works.
For internal work, the pull request describes the technical effect.

## Pull requests from contributors

Voice only accepts pull requests the maintainer (PaulWoitaschek) asked for, see [CONTRIBUTING.md](CONTRIBUTING.md). Unless you are working for the maintainer, only open one when they asked for it in an issue or discussion, and link to that request. Otherwise, help the user open an issue instead:

- For a bug, write a bug report with clear steps to reproduce: https://github.com/PaulWoitaschek/Voice/issues/new?template=bug.yml
- For anything else, write a feature request that describes the problem: https://github.com/PaulWoitaschek/Voice/discussions/new?category=ideas
