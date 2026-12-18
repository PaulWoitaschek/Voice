---
name: pull-request
description: Writing pull requests for Voice, from the branch name to the title, description and screenshots. Use when opening a pull request, or when editing the title or description of one.
---

# Writing a pull request

Aim for 50 words. Use more if a compatibility rule, fallback, or risk matters for the review.
A squash merge puts the title and description in the commit history on `main`.
Use this format in place of your environment's default pull request format.

Before you open the pull request, run the cut-comments skill.

## Branch

Branch off the latest `main` and name the branch after the change, in short kebab case: `lock-screen-slider`, or
`fix-delete-book-anr` for a bug fix. Unless your environment hands you a branch, don't use a `claude/` prefix or the
generated name of a worktree.

## Title

Use a command under 60 characters. For a change that affects listeners, say what they will notice.
For example, "Let listeners turn off the lock screen slider".
For internal work, name the technical effect. For example, "Wait for file removal in the sign-out test".

## Body

- For a change that affects listeners, lead with what they will notice.
- For a bug fix, name the trigger, the confirmed cause, and how the fix prevents the failure.
- For internal work, lead with what changes in the code, build, or tests.

Include the technical details that explain the fix or help the reviewer assess it.
Name the API, data format, or order of operations if it matters.

```markdown
<Explain the change in a few sentences. Use "Closes #123" for the issue the change fixes.>

<Screenshots, if the UI changed.>

<Verified where, if relevant. Mention any limitation that affects the fix.>
```

- **Screenshots:** one before and after table, see [Screenshots](#screenshots).
- **Verified:** one line. Leave out unit tests and CI, which the reviewer sees anyway. If you only ran tests, drop it.
- **Decisions:** add one sentence only if the reviewer must decide something or weigh a trade-off.

## Leave out

- Lists of changed files, classes, or keys. Name specific ones when they help explain the cause, fix, or risk.
- Every place the change applies ("from the app, the notification, headsets, the car and the widget"). Name the main
  one.
- Edge cases and small behavior details, one after the other. The reviewer finds them in the diff and the tests.
- How you got there: dropped approaches, review rounds, research, "Follow-up to" stories.
- Headings, bold labels and nested bullets.

Before you post, count the words and cut details that do not help the reviewer:

```sh
grep -v -e '^|' -e '<img' -e '!\[' -e 'Generated with' body.md | wc -w
```

When you push more commits, rewrite the description so it describes the pull request as it is now. Don't add a log
of what changed since the last version.

## Screenshots

Take before and after on the same screen, with the same book and settings, such as on the emulator (emulator skill).
The before comes from `main`. The app in a fresh emulator only stands in for it if the screen hasn't changed since
that build. Add a dark mode or large font screenshot only when the change is about that.

Upload them with `--attach` on `gh pr create` or `gh pr edit`. Don't push them to a branch. `gh` replaces a Markdown
reference like `![Before](./before.png)` in the body with the uploaded image. It leaves `<img src>` alone and appends
the image instead.

```sh
gh pr create --title "…" --body-file body.md --attach ./before.png --attach ./after.png
```

Phone screenshots are too wide to sit side by side at full size. Once they're uploaded, turn each one into
`<img src="https://github.com/user-attachments/assets/…" width="400">` with `gh pr edit --body-file`.

## Examples

Bug fix from #4451:

```markdown
HeliBoard could overwrite a tapped series suggestion when Voice moved focus before Compose applied the new text.
Voice now moves focus to Part after Compose applies the suggestion. Closes #4432.

Verified on Android 15 with HeliBoard 4.2 and Gboard.
```

Search change from #4267:

```markdown
Search now also finds books by their chapter names. A chapter match ranks below the other fields, and the result
shows the matching chapter. Closes #4260.

| Before | After |
|---|---|
| <img src="…" width="400"> | <img src="…" width="400"> |

Verified on an emulator and in Android Auto. The car's voice search still ignores chapter names.
```
