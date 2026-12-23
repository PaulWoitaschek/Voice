# Accepted limits for playback and sync

These are deliberate trade-offs. Use the [playback rules](playback.md) for all other cases.

## Check a finding

1. Match the trigger **and** the effect on the version under investigation. A similar symptom alone proves nothing.
2. Check the last column. Change one condition and repeat the test when possible.
3. If only the allowed effect occurs, record the case ID, revision and evidence. Skip the fix.
4. Investigate any extra effect, regression or uncertain match. Keep the original report.

Always investigate crashes, ANRs, data loss, access across accounts and commands on the wrong book.
Data loss includes unintended deletion and the loss of a saved position.
A lost pending write never explains a change to a position that Voice already saved.

Keep the IDs stable. Add or widen a limit only after the maintainer accepts the trade-off.
When a rule changes, update its entry and the corresponding test together.

### Conditions that a test creates

For these two cases, check how the trigger could occur in normal use.
Skip the fix only if you find no plausible way. Record what the test forced and why normal use differs.
A test can force a real race to happen every time. Rarity alone does not justify skipping a fix.

| ID | Trigger | Example effect | Investigate if … |
| --- | --- | --- | --- |
| `forced-timing` | A test forces two commands to overlap. | An earlier skip moves playback past a bookmark after a jump. | A listener could jump to the bookmark while Voice reads how far to skip. |
| `invalid-test-data` | A test supplies invalid data. | A newer sync entry with an invalid file number blocks a valid position. | A device or service could produce the same data in normal use. |

## Playback

| ID | Trigger | Allowed effect and reason | Investigate if … |
| --- | --- | --- | --- |
| `connection` | [The service disconnects during a command.](playback.md#how-commands-reach-the-player) | The listener may need another tap. Repeating a command could skip twice. | A command runs twice or a retry targets another book. |
| `mark` | [A manual status change overlaps an app or widget command for that book.](playback.md#book-status-and-position) | The status change takes priority. A pending Play or seek can disappear. | A setting disappears, another book changes or a failed save discards earlier readings. |
| `process` | [Android ends the process before a write completes.](playback.md#reading-and-saving-progress) | The last unsaved command or listening interval can disappear. Pending writes live in memory. | Only the service restarts, saved progress disappears or sync sends stale progress after a failed save. |

## Folder sync and scanning

| ID | Trigger | Allowed effect and reason | Investigate if … |
| --- | --- | --- | --- |
| `clocks` | [Two devices edit the same field with different clock settings.](playback.md#folder-sync) | An older edit can win because Voice compares timestamps per field. | An unrelated field changes or a sync overwrites an edit made during that sync. |
| `folder-position` | [Two current positions in the same file differ by at most 1,500 ms.](playback.md#folder-sync) | Voice can ignore the difference to avoid repeated small corrections. | Voice applies the tolerance across files or ignores a status change. |
| `copy-title` | [Two copies share a folder sync key.](https://github.com/PaulWoitaschek/Voice/pull/4551) | The folder carries one shared title. Each copy can keep its own local title. | A remote rename overwrites a distinct local title. |
| `split` | [A scan splits one book into several books.](playback.md#file-changes) | Sessions and counts follow the last position. Voice cannot reliably divide earlier listening time. | Counts disappear or double, or bookmarks and history stop following their files. |

## Audiobookshelf

| ID | Trigger | Allowed effect and reason | Investigate if … |
| --- | --- | --- | --- |
| `server-position` | [Two current positions differ by at most 1,500 ms.](playback.md#progress-and-confirmations) | Voice can ignore rounding differences, even across files. It compares each side with the last confirmation. On import it also compares the incoming and local positions. | Voice ignores a status change or treats a server move between zero and a positive time as rounding. |
| `bookmark-second` | [Several bookmarks on either side share a second in the same book.](playback.md#bookmarks-and-metadata) | Voice skips that second because it cannot identify each match. | A bookmark disappears or another second stops syncing. |
| `lost-reply` | [Voice sends listening time and loses the reply.](playback.md#history-statistics-and-the-timer) | The server may miss that interval. Resending it could count it twice. | Later reports stop or local time disappears. If an existing session returns HTTP 404, Voice should retry the current interval once. |
| `track-order` | [The server changes the order of the audio files.](playback.md#file-changes) | Different words can play at 12:09. The server stores time in the whole book. | The same available time moves, or Voice sends a different position solely because the order changed. |

## Upgrades and server constraints

| ID | Trigger | Allowed effect and reason | Investigate if … |
| --- | --- | --- | --- |
| `legacy-owner` | [An upgrade finds old Audiobookshelf records without an owner.](playback.md#accounts-and-upgrades) | Voice hides them and keeps unsent edits local. Downloads need another fetch. Old completion counts can be wrong. | Voice assigns old edits to an account or hides records with a known matching owner. |
| `server-zero` | [A current book is at zero.](playback.md#progress-and-confirmations) | Audiobookshelf can show it as new. The server represents both states with zero. | Voice loses the distinction in its local confirmation. |
| `server-finish` | [The server uses an earlier completion threshold.](playback.md#progress-and-confirmations) | A later sync can show the book as finished again under that server rule. | Voice skips the correction for the usual automatic finish in the last ten seconds. |
| `permissions` | [Access changes and the server silently skips a batch that clears a finish and restores a position.](playback.md#progress-and-confirmations) | Voice trusts the success response. The server may still have the old progress. | Voice confirms an explicit failure or accepts a reply from an earlier login. |
