# Playback and sync

Check the [accepted limits](accepted-limits.md) when a finding looks like a playback or sync bug.

The listener opens book B while book A plays. The widget offers A and the headset controls A.
If the listener pauses A before opening B, the widget can offer B while the headset still controls A.

| Question | Where to look |
| --- | --- |
| Which book does the screen show? | The navigation destination names the book. |
| Which book does Voice offer to resume? | [`CurrentBookStore`](../core/data/api/src/main/kotlin/voice/core/data/store/CurrentBookStore.kt) keeps the selection on this device. |
| Which book does the headset control? | [`ActivePlayback`](../core/playback/impl/src/main/kotlin/voice/core/playback/session/ActivePlayback.kt) exposes the player that the service owns. |
| Where does playback resume after a restart? | [`BookRepositoryImpl`](../core/data/impl/src/main/kotlin/voice/core/data/repo/BookRepositoryImpl.kt) reads the last saved position. |
| Which positions does sync compare? | Audiobookshelf uses the last confirmation. Folder sync compares the saved positions from each device. |

## Commands

Pass the book ID and the action to [`PlayerController`](../core/playback/api/src/main/kotlin/voice/core/playback/PlayerController.kt).
Let playback handle the switch.

- Opening an active book can select it when the player has no request to play. This requires no connection.
- Play, settings and jumps from bookmarks or history name their target.
  Voice checks the book and any target file before switching. A switch pauses the previous book.
- The shortcut and ordinary widget controls require the same selection after a wait.
  A widget that names a book can switch to it.
- Pause, timer volume and resume after a shake act on the loaded book.
- Removal and moves change the selection only if it still points to that book.
  After a scan, folder sync can fill an empty selection with the last book the listener played.

`CurrentBookStore` checks availability whenever it selects a new book.
It checks any required selection and playback conditions in the same write.
A headset can select the loaded book again only while that book stays active.

### How commands reach the player

[`PlayerControllerImpl`](../core/playback/impl/src/main/kotlin/voice/core/playback/PlayerControllerImpl.kt)
and the [widget](../core/playback/impl/src/main/kotlin/voice/core/playback/receiver/WidgetButtonReceiver.kt)
share a short [MediaController connection](../core/playback/impl/src/main/kotlin/voice/core/playback/MediaControllerConnection.kt).
The connection starts the service if necessary. Voice then calls the attached player directly on Main.
Voice releases the connection five seconds after the last command. Playback continues.
Commands that only need the loaded player can use it without connecting.

[`PlaybackOrder`](../core/playback/impl/src/main/kotlin/voice/core/playback/PlaybackOrder.kt)
orders commands and writes by book. The app owns the writes across service restarts.
The player can still have a scheduled rewind or wait for the latest book before restarting playback.
Replacing the playlist cancels both, even for the same book.

| When this happens | What happens to earlier work |
| --- | --- |
| Jump to a bookmark or skip | Cancel a pending automatic rewind. Count each skip. |
| Mark a book | Cancel pending position commands from the app and widget for that book. Discard old readings only after a successful save. |
| Change speed or gain | Keep a pending position import. |
| Switch books | Cancel pending commands for other books that need a connection. A command for the selection cannot switch back. |

Commands that need a connection run in order for the same book.
Check the selection, service and target again after waiting. A lost connection can require another tap.

Headsets, cars and notifications send standard commands through the media session.
Offer Next and Previous only when Media3 allows seeking in the current file.
Ignore earlier presses. Keep both commands available in the first and last chapters when seeking works.
[`LibrarySessionCallback`](../core/playback/impl/src/main/kotlin/voice/core/playback/session/LibrarySessionCallback.kt)
handles requests for books, chapter marks, search results and resumption.
[`VoicePlayer`](../core/playback/impl/src/main/kotlin/voice/core/playback/player/VoicePlayer.kt)
resolves the external source when the command arrives. The app and widget supply their source directly.
Pass the source to history and statistics together. A second command can change the latest history entry.

### Loads and jumps

Voice starts loading all stores in parallel at startup. Play can start before the intervals load.
A skip reads the interval when the command arrives. A first read can block until the setting loads.
If the read fails, Voice uses the default and retries on the next access.
After a successful read, commands use the value in memory. Each successful save updates it immediately.
A skip cannot move the player after a later bookmark jump.

Wait for any active import, register the load and wait for earlier writes to this book.
Loading a new local book for a setting shows the current default speed without saving it.
The first Play or saved position uses the latest speed on this device unless the book has its own speed.
Read the active book again and build the playlist once with its settings.
Use [`PlaybackFacts`](../core/playback/impl/src/main/kotlin/voice/core/playback/PlaybackFacts.kt)
to decide whether the player needs preparation. App and widget skips can wait for the command to become available.

Voice stores a book ID, a file ID (`ChapterId`) and milliseconds in that file.
[`PlaybackItems`](../core/playback/impl/src/main/kotlin/voice/core/playback/session/PlaybackItems.kt)
and [`ChapterMarkPlayer`](../core/playback/impl/src/main/kotlin/voice/core/playback/player/ChapterMarkPlayer.kt)
translate between file positions and chapter marks in Media3.
A car can request a mark by file and mark index. If the mark disappeared, Voice uses the saved position.

| Command | Result |
| --- | --- |
| Skip or jump within a book | Keep playing or stay paused. Count no extra Play. |
| Next or Previous on a headset or in a car | Skip by the configured time. Forward stops at the next chapter. Back can cross chapters. |
| Next in the app on the last chapter | Move to the end and stop. |
| Jump after an error, at the end or into another book | Clear any old request to play. Stay paused. |
| Change settings on the loaded book | Apply the settings without loading the book again. |
| Play after an error | Retry at the live position if the item still matches. |
| Play after the book ends | [Check the latest playlist](../core/playback/impl/src/main/kotlin/voice/core/playback/LoadForCommand.kt). Restart a finished book even if its length changed. Continue from the old end if the scan appended files. |
| Pause during a call | Stay paused when audio focus returns. |

### Book status and position

[`ReadingProgress`](../core/data/api/src/main/kotlin/voice/core/data/ReadingProgress.kt) has three states.
Only `InProgress` carries a listening position. `NotStarted` resolves to the beginning and `Finished` to the end.
Room keeps its existing file and offset columns. For a finished book, it writes the last file and a zero offset.
Use `Book.currentChapter` and `Book.positionInChapter` to read the position with the latest durations.
Play sets the status to current. Pause keeps it. A rewind to zero keeps the book current.
The player reports completion at the end of the last file. Pausing in the last seconds keeps the book current.

The library passes the book ID and category to `markBook`.
Read the active record under the repository lock. Use the live position during playback.

| Category | Position after a manual change | Next Play |
| --- | --- | --- |
| `NOT_STARTED` | Start of the first file | Start at zero. |
| `CURRENT` | Keep a current position. Start at zero after a finish or reset. | Resume there. |
| `FINISHED` | Discard the position and show the end. | Start at zero. |

Before finishing a series, Voice warns how many current books will lose their positions.
A jump to a bookmark or chapter makes the book current at the chosen position.
The [upgrade to version 74](../core/data/impl/src/main/kotlin/voice/core/data/repo/internals/migrations/Migration73.kt)
keeps existing categories and the exact positions of current books. It applies the old five-second rule once.
If file lengths are missing, a started book stays current.

A mark updates the playback timestamp and uses the local default speed if necessary.
It waits for earlier writes and takes priority over pending Play and seek commands from the app and widget.
Voice can ignore another such command until the mark finishes. Settings and other books can proceed.

A failed save leaves the player, history and queued readings intact. After success, discard readings from the old position.
If the player still holds the marked book, pause and reload at the saved position. Only a reset can record a jump.
Marks keep the selection and start no service. Marking another book leaves playback alone.

## Reading and saving progress

[`LivePlayback`](../core/playback/impl/src/main/kotlin/voice/core/playback/LivePlayback.kt)
reads Media3 on Main. A snapshot or subscription never opens a connection.
Use [`Book.overlay`](../core/playback/api/src/main/kotlin/voice/core/playback/LivePlaybackState.kt)
for the live position and speed only when the book matches and the file still exists.
Otherwise use the saved book. Observers can stay active across service restarts.

| [Signal](../core/playback/impl/src/main/kotlin/voice/core/playback/LivePlaybackStateSnapshot.kt) | Use |
| --- | --- |
| `wantsPlayback` | Protect the position during buffering or a call. Exclude an idle, failed or ended player. |
| `isPlaying` | Count listening time and refresh a visible position every 250 ms. |
| `showsPauseButton` | Keep Pause available during interruptions such as TalkBack speech. |

[`PositionUpdater`](../core/playback/impl/src/main/kotlin/voice/core/playback/playstate/PositionUpdater.kt)
takes a reading on playback changes, jumps and every 30 seconds during playback.
It queues the write before the callback returns.
Speed, gain and silence settings use the same queue. Change only the relevant fields on the latest record.

When the service stops, it detaches the player, queues a final reading and stops measuring time.
It releases the player without waiting for storage. A new service waits for pending writes before loading the book.
If Android ends the process first, Voice can lose the last command or the time since the last save.

## Progress from another device

Both sources submit proposals through [`RemoteProgress`](../core/playback/api/src/main/kotlin/voice/core/playback/RemoteProgress.kt).
Include the original book, the proposed reading progress and its timestamp. Resolve a finish against the local files.
Folder sync converts a file number. Audiobookshelf converts time in the whole book.

1. [Check](../core/playback/impl/src/main/kotlin/voice/core/playback/RemoteProgressRules.kt) the files, original position, status and timestamp.
   A load, playback request, pending local seek or position write can block the import.
   A seek to the same position counts. A setting alone does not block the import.
2. For a [loaded book](../core/playback/impl/src/main/kotlin/voice/core/playback/LoadedBookProgress.kt),
   check the player and target on Main. The last chapter mark can end one millisecond before the file ends.
   For [unloaded books](../core/playback/impl/src/main/kotlin/voice/core/playback/RemoteProgressImpl.kt),
   group writes by folder or server sync. Start no service and record no jump.
3. Check each proposal again under the repository lock. Save before moving the player.
   Cancellation before the final check stops a loaded import. After that check, finish the save and check playback again.
4. Seek only if the same player still waits at the original position and the playlist allows the jump.
   Record one `OtherDevice` seek when the player reaches the target.
   If a local command intervenes, preserve the local position even if that requires another write.

For example, A pauses at 0:00. A tablet proposes 1:20. The listener skips forward 20 seconds during the save.
The skip starts at the visible 0:00. Voice saves 0:20 and adds no jump to 1:20.
If the listener starts B instead, A can keep the import without moving B.

`RemoteProgress.apply` returns the set of book IDs that sync can confirm.
Voice includes a book if it saved the proposal or the position and status already matched.
A matching proposal causes no write, seek or history entry.
Voice excludes missing books, proposals that fail a check and writes that fail.
A failed batch does not affect a separate save for the loaded book.
A later local command can still change a saved position.

## Folder sync

[`FolderSync`](../core/foldersync/src/main/kotlin/voice/core/foldersync/FolderSync.kt)
matches copies by ordered file names and sizes. Each device writes its own `.voice/sync-<device>.json`.
Skip folders without write access. Keep entries for missing books, including books on a disconnected SD card.
Compare positions within 1.5 seconds only for current books in the same file. Write the end for older readers.
Older devices ignore the status field. For older files, infer the category from the position with the previous rules.
Read back saved changes before exporting so a rejected import cannot appear as a local edit.

[`SyncedBooks`](../core/foldersync/src/main/kotlin/voice/core/foldersync/SyncedBooks.kt)
compares timestamps separately for position, title, author, series, part, visibility and each bookmark.
Device clocks can disagree. A local title edit during sync still permits a new author.
Export custom values and explicit resets. Omit names that come from the files. Covers stay local.
Match bookmarks by ID across copies. A newer edit can undo a deletion.
Check the original bookmark before replacing or deleting it. Keep bookmarks that moved to other files.

Speed stays local to each book and device. Ignore speeds in older files and write zero for older readers.
A speed change alone preserves the sync file and playback timestamp.
Voice treats 1× without a playback timestamp as unset. The first folder import then uses the last local speed.
Audiobookshelf leaves the speed alone.

## Audiobookshelf

### Accounts and upgrades

[`AccountStore`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/account/AccountStore.kt)
identifies an owner by server URL and user ID.
[Book and track IDs](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/AudiobookshelfIds.kt)
include that owner. A download keeps the same owner.
Each sign-in has its own ID. Refreshing tokens keeps that ID.
Check the login before sending requests and accepting results, even if the same person signs in again.

Sign-out stops sync, unloads server playback, hides server books and requests removal of server downloads.
Voice checks ownership before reading cached audio, even when an SD card returns after sign-out.
Sync resumes from the last confirmation when the owner returns. Statistics can still include several accounts.

Older book IDs lack an owner. Voice hides those books and never uploads their unsent changes.
The old records stay on the device. Old local sessions lack an owner.
After an upgrade, statistics can count a finish twice or miss it.
Sync fetches the library under the new IDs. Listeners must download those books again for offline playback.

### Progress and confirmations

[`AudiobookshelfSync`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/AudiobookshelfSync.kt)
checks progress before and after the library refresh. A changed duration can require the new files first.
The shortcut waits up to three seconds for server progress.
[`ProgressAction`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/ProgressAction.kt)
compares local and server values with the last confirmation. Compare status before applying the 1.5-second tolerance.
A finish uses the full duration, even when another device reported a partial time. Audiobookshelf treats a current book at zero like a new book. Voice keeps the difference in its local confirmation.
The server can finish a book during a session in the last ten seconds. Voice corrects that automatic finish.
A library with an earlier completion threshold can still report a finish on the next sync.
If the correction fails, Voice retries it once. It sends the listening time only once.
After two failures, Voice expects a finish on the server. The next sync retries the correction for a current book.
Clearing a finish can reset the server position. Voice sends both changes together to restore the saved time.
Voice trusts the batch response. After access changes, the server can skip both updates and still report success.
If the catalog request fails, defer changes for books whose durations differ.
When both sides changed, active playback takes priority. For a paused book, use the newer change, including a rewind.

[`ProgressSync`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/ProgressSync.kt)
orders uploads and session reports per book. Other books can proceed during a slow request.
The first reading sets the starting positions. For a paused book, Voice waits three seconds after the last seek.
A position change in another book can trigger a retry after a failed upload.
Wait for local writes and save active playback before sending the stored position.
If a paused seek fails to save, the loaded player keeps the latest write with its original time.
Retry it before comparing progress, even when storage still matches the last confirmation.
If the retry fails, skip the report and confirmation for this book. A later sync can try again.
A reply confirms only the position sent. Confirm imports only for the IDs that `RemoteProgress.apply` returns.
If a confirmation arrived during a server read, read that book again.
For example, an old reply with 10:00 cannot undo a confirmed rewind to 8:00.

### Bookmarks and metadata

[`BookmarkSync`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/BookmarkSync.kt)
matches a book and a whole second. Use the exact server time for edits and deletions.
Skip ambiguous matches on either side. Use the last common title to identify renames and deletions.
If both sides rename the bookmark, the local title wins. A missing response gives no evidence of deletion.
When both sides remove a bookmark, forget the match so a new bookmark can use that second.
Defer a bookmark beyond the available audio. A missing local copy at that time cannot prove deletion.

[`ServerBookUpdate`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/ServerBookUpdate.kt)
applies metadata edits locally after server confirmation. Preserve the other series on the server.
Hiding a server book affects only this device.

## History, statistics and the timer

History keeps the source, original position and any target. Undo uses the original position.
Offer Undo for chapter changes, bookmark jumps and seeks across files.
A seek within one file needs a change of at least 30 seconds. Skip buttons never offer Undo.
Voice keeps 250 recent events per book plus legacy timer bookmarks. History stays local.

[`ListeningTime`](../core/playback/api/src/main/kotlin/voice/core/playback/ListeningTime.kt)
uses a monotonic clock while Media3 plays. Buffering, interruptions and seeks add no listening time.
Ten minutes at 2× count as ten minutes of listening and twenty minutes of audio.
The [sleep timer](../core/sleeptimer/impl/src/main/kotlin/voice/core/sleeptimer/SleepTimerImpl.kt)
counts only listening time for a fixed duration. The chapter timer follows the chapter boundary.

| Resume the same book after a six-minute pause | Result |
| --- | --- |
| [Local statistics](../core/playback/impl/src/main/kotlin/voice/core/playback/stats/ListeningSessionRecorder.kt) | Start a second session. Pauses of up to five minutes keep the first session open. |
| [Audiobookshelf](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/ListeningSessionReporter.kt) | Keep the open session. Voice closes it after ten minutes. |
| [History](../features/bookmark/src/main/kotlin/voice/features/bookmark/history/HistoryTimeline.kt) | Show one card. A pause of 30 minutes starts a new card. |

Voice reports listening time and position every 30 seconds of listening and on pause.
A failed report can still trigger a position upload.
After a lost reply, Voice skips the uncertain interval to avoid counting it twice.
If an existing session returns HTTP 404, Voice starts another session and retries the current interval.
If the local confirmation fails, keep reporting new intervals without adding the old time again.

Imports skip this device and update each session by owner and session ID.
A later total of 40 minutes replaces an earlier 20 minutes. Marking a book finished adds no listening time.

## File changes

Use [`FileChangePlayback`](../core/playback/api/src/main/kotlin/voice/core/playback/FileChangePlayback.kt)
when files move or change. Discover files outside the lock. Defer changes during playback, loads or pending seeks.
Retry after pause. Save the paused position before replacing files. A failed save keeps the old playlist.
After success, discard old readings, clear stale undo targets and reload or unload the affected player.
Apply headset commands accepted during the save to the replacement in order.
Each accepted skip keeps its interval. A later jump or playlist change cancels pending skips.

- The [scanner](../core/scanner/src/main/kotlin/voice/core/scanner/ProgressCarryOver.kt)
  matches documents or ordered file names and sizes. Only one copy can claim a file.
  On a split, bookmarks and history follow their files. Sessions and counts follow the last playback position.
  A merge keeps the newest matching position. Custom metadata follows the same book.
  Appending files reopens a finished book at the start of the first new file.
  A duration change alone keeps the book finished.
- [Audiobookshelf](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/LibrarySync.kt)
  uses old file lengths to map positions, bookmarks and history through time in the book.
  Appending tracks reopens a finished book at the start of the first new track.
  Hold back imports for pending replacements.
  Shorter files limit playback to the new end. Keep later bookmarks and history entries at their original times.
  Listeners can edit the title of a later bookmark. Time controls stay disabled until the audio reaches that bookmark.
- [Audio series](../core/freebooks/src/main/kotlin/voice/core/freebooks/AudioSeriesRefresh.kt)
  match moved episodes by GUID and retain downloads. Appending episodes can extend the playlist during playback.
  New episodes reopen a finished series at the first new episode.
  If the current episode disappears without a download, start the next episode.
  If none follows, use the end of the last remaining episode.

[`ScannedBookRepoImpl`](../core/data/impl/src/main/kotlin/voice/core/data/repo/ScannedBookRepoImpl.kt)
and [`FileChangeRepoImpl`](../core/data/impl/src/main/kotlin/voice/core/data/repo/FileChangeRepoImpl.kt)
check the original files and commit related changes together in Room. Publish cached values after the commit.
The selection follows separately in DataStore. If the process stops between writes, the next scan checks the selection.
It restores a unique match by file fingerprints and addition time or clears the stale selection.

## Tests

Run `./gradlew :core:playback:impl:testDebugUnitTest` for commands, live progress and Media3.
Run `./gradlew voiceUnitTest` for all sources, storage and screens.
Use `VoicePlayerFixture` to delay saves or replace a service in the `VoicePlayer*Test` classes.
Use `AccountSwitchDuringPlaybackTest` to control server replies and `MediaScannerTest` to check repeated scans.
