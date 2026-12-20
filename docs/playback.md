# Playback and sync

The service owns the player and its live position. The app owns the writes that must survive a service restart.
The repository holds the position that Voice reads on the next start.

- **Commands** use a short connection to the media session. Closing the connection leaves the player running.
- **Readers** observe the live position without connecting. They can use the saved position while the service is absent.
- **Sync** submits a proposed position. The coordinator checks the loaded book and pending writes. Local commands take priority.

## Where to make a change

| Change | Owner |
| --- | --- |
| App or widget commands | [`PlayerControllerImpl`](../core/playback/impl/src/main/kotlin/voice/core/playback/PlayerControllerImpl.kt) connects to the media session. |
| Headset, car and notification commands | [`VoicePlayer`](../core/playback/impl/src/main/kotlin/voice/core/playback/player/VoicePlayer.kt) handles commands from the session. |
| Play, skip and bookmark decisions | [`PlaybackFacts.actionFor`](../core/playback/impl/src/main/kotlin/voice/core/playback/PlaybackFacts.kt) uses current facts from Media3. |
| File positions and chapter marks | [`ChapterMarkPlayer`](../core/playback/impl/src/main/kotlin/voice/core/playback/player/ChapterMarkPlayer.kt) and [`PlaybackItems.kt`](../core/playback/impl/src/main/kotlin/voice/core/playback/session/PlaybackItems.kt) translate between the two. |
| Local saves, book loads and imports | [`PlaybackCoordinator`](../core/playback/impl/src/main/kotlin/voice/core/playback/PlaybackCoordinator.kt) orders work for each book across service restarts. |
| Progress from another device | [`RemoteProgressImpl`](../core/playback/impl/src/main/kotlin/voice/core/playback/RemoteProgressImpl.kt) checks each proposal and groups writes for unloaded books. |
| Playback position on disk | [`PositionUpdater`](../core/playback/impl/src/main/kotlin/voice/core/playback/playstate/PositionUpdater.kt) saves the loaded book through `BookRepository`. |
| Server conflicts and uploads | [`ProgressSync`](../core/audiobookshelf/impl/src/main/kotlin/voice/core/audiobookshelf/sync/ProgressSync.kt) compares the server progress with the last sync. |
| Folder copies | [`FolderSync`](../core/foldersync/src/main/kotlin/voice/core/foldersync/FolderSync.kt) matches files, validates speed and merges copies. |

## Commands

The app and widgets use `PlayerController`. The notification, headset and car use the standard commands of the media session.
A headset skip moves by the configured time. The chapter buttons in the app move between chapters.

The app records its command with the original source. `CommandSourceResolver` excludes these controllers from external history.
For an external command, `VoicePlayer` records the source from the session.
A remote seek records one jump from `OtherDevice`. Rejecting a proposal before the seek adds no jump.
A local seek during the write keeps the earlier jump in history. A retry at the same target adds no jump.

The controller decides whether to prepare the book before it sends a command.
The service applies the same rules to commands from other controllers.
Read the facts again after waiting for a connection or a load.
App commands keep the book selected before the connection opens. A new playlist cancels delayed skips and automatic rewinds.
After the book ends, both command paths [check the latest playlist](../core/playback/impl/src/main/kotlin/voice/core/playback/LoadForCommand.kt).
If a scan added another file, Play continues from the old end.

| State | Command | Result |
| --- | --- | --- |
| Paused | Skip or bookmark | Move and stay paused. |
| Playing | Skip or bookmark | Move and continue. Count no extra Play. |
| Ended | Skip back or bookmark | Clear the old play request before loading. Stay paused. |
| Ended | Play | Start at zero if the last item still ends the book. |
| Error | Skip | Clear the play request and prepare again. Stay paused. |
| Error | Play | Retry at the live position if the file still matches. |
| Interrupted | Pause | Stay paused when audio focus returns. |

## Controller lifetime

App and widget commands share one [controller connection](../core/playback/impl/src/main/kotlin/voice/core/playback/MediaControllerConnection.kt) on Main.
The first command opens it. Overlapping commands keep it until they all finish.
Voice waits five seconds after the last command so rapid taps can reuse the connection.
The next command cancels that wait or opens a new connection.
Releasing the controller leaves playback under the control of the service.
Recording a sleep timer event uses the live or saved position without opening a connection.
Selecting a different book needs no connection when the service is absent and no command is pending.

## Reading live progress

The playback service supplies the [live position](../core/playback/impl/src/main/kotlin/voice/core/playback/LivePlayback.kt) while it runs.
Opening the library or reading progress for a widget or sync does not start the service.
These reads do not need a MediaController.

A single read takes a fresh snapshot on Main.
Without a matching player, the caller gets `null` and can use the saved position.
A screen can keep observing while the service stops and starts again.
The service detaches the live source before it releases the player.

## Saving a position

`PositionUpdater` reads the player on Main when playback changes and every 30 seconds during playback.
It gives the book, chapter, time and timestamp to the coordinator before the callback returns.
The app owns these writes. Speed, gain and silence settings use the same queue.
Each local write waits for the previous write for that book.

When the service stops, it takes one last reading and releases the player without waiting for storage.
A new load waits for local writes to that book and any active import before reading the start position.
If Android stops the process first, Voice can lose a pending write.

The [repository](../core/data/impl/src/main/kotlin/voice/core/data/repo/BookRepositoryImpl.kt) protects changes with a lock on the IO dispatcher.
The scanner applies its changes to the latest record under the same lock.
This preserves progress that changed while the scanner read the files.

## Three playback signals

[`Player.playbackFacts()`](../core/playback/impl/src/main/kotlin/voice/core/playback/LivePlaybackStateSnapshot.kt) reads Media3 on Main. Voice does not store a second copy of the Media3 state.

| Question | Signal | Use |
| --- | --- | --- |
| Does the listener want playback? | `wantsPlayback` excludes an idle, failed or ended player. | Protect local progress during buffering or a call. |
| Does time advance? | `isPlaying` comes from Media3. | Update the display every 250 ms while the matching book plays. |
| Which button should Voice show? | `showsPauseButton` follows the Media3 button rule. | Keep Pause available during a call or TalkBack speech. |

The recorder measures listening time with its own clock.
A call can stop the clock while playback remains requested. The listener can still pause the book.
`LivePlaybackState` carries all three signals with the book, chapter, position, speed and any playback error.
The screen uses the live position only when the book matches and the chapter still exists.
`PlayStateManager` exposes playback intent for the loaded book. Only `PlayStateDelegatingListener` updates this state.

## Progress from another device

Both sources submit positions through [`RemoteProgress`](../core/playback/api/src/main/kotlin/voice/core/playback/RemoteProgress.kt) in `:core:playback:api`. The implementation lives in `:core:playback:impl`.
A proposal contains the original book, target chapter, time in milliseconds, timestamp and optional speed.
Audiobookshelf converts the time in the book. Folder sync resolves the file number.
Only playback converts these coordinates to a Media3 item and an offset.

### Loaded book

`PlaybackService` registers [`RemotePlayback`](../core/playback/impl/src/main/kotlin/voice/core/playback/session/RemotePlayback.kt) when it starts. The coordinator uses this handler until the service detaches it.
The handler reads the controller only when one already exists. Sync cannot open or prolong a connection.

1. Check the original chapter list, position and timestamp. Check the original speed if the proposal includes speed.
2. Reject a proposal while a local save, load or command is in progress. This includes the connection attempt.
   Protect pending skips while the service reads the skip interval.
   Check the player and any connected controller on Main. A command can reach either one first.
3. Check the target against the playlist. Seek while paused.
4. Read the actual position. The final chapter mark can end one millisecond before the file ends.
   Keep the requested file time and the timestamp from the proposal.
5. Check the original data again under the repository lock. Report success only after the write completes.
6. Apply the speed after the write if the book still matches. Keep any later local speed change.

Media3 can report a jump several times. `PositionUpdater` ignores duplicate reports at the same position.
A new local seek counts even when it lands at that position.
A relative skip starts at the position the player shows, even while the import waits for storage.

If the final check rejects the write, restore the previous position unless a newer command took over.
A storage error leaves the player at the new position. The next sync can retry the write.
A local speed change replaces only the speed in the pending proposal.

### Unloaded books

Audiobookshelf groups proposals by sync run. Folder sync groups them by folder.
Use one `updateBooks` call per group. Check each book again under the repository lock.
This path starts no service and adds no history.
The book selected in the app can differ from the book in the player.

`PlaybackCoordinator.loadBook` marks a load before Voice reads the start position.
An import skips a book that already started loading.
If a batch write started first, the load waits for that write.
Keep network and folder access outside this lock.

### Results

| Result | Meaning |
| --- | --- |
| `Applied` | Voice saved the position. |
| `AlreadyCurrent` | The stored position and requested speed already match. |
| `LocalChange` | Local playback or a data change blocked the proposal. |
| `Retry` | Voice could not map or save the proposal. Read fresh data on the next sync. |

An IO or SQLite error during a batch write gives each unconfirmed proposal in that batch `Retry`.
Earlier successful writes keep their results.
Audiobookshelf acknowledges only the first two results. Folder sync reads the saved positions again before it updates its copies.
Bookmark sync runs separately.

## Tests

Run `./gradlew :core:playback:impl:testDebugUnitTest` for the rules and Media3 integration.
Run `./gradlew voiceUnitTest` for both sync sources and the screens.

- `PlaybackFactsTest` checks the rules without Android.
- `VoicePlayerTest` sends commands through a media session. It also delays writes and injects errors.
- `LivePlaybackStateFlowTest` checks interruptions, service restarts and progress updates.
- `MediaControllerConnectionTest` checks connection reuse, cancellation and release after the last command.
- `LibrarySessionCallbackTest` covers loads during imports.
- `PositionUpdaterTest` checks that the next load waits for the final write.
- `BookRepositoryImplTest` and `MediaScannerTest` cover concurrent changes during storage and scans.
- `ProgressSyncTest` and `FolderSyncTest` check acknowledgments and local changes.
