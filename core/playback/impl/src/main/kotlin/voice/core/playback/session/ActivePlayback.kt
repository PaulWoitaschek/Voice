package voice.core.playback.session

import dev.zacsweers.metro.Inject
import kotlin.math.abs
import voice.core.data.Book
import voice.core.data.ListeningEvent
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.RemotePosition
import voice.core.playback.awaitState
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.playbackFacts
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.target

@Inject
class ActivePlayback(
  private val app: PlayerControllerImpl,
  private val player: VoicePlayer,
  internal val positionUpdater: PositionUpdater,
  private val mediaItemProvider: MediaItemProvider,
  private val historyRecorder: ListeningHistoryRecorder,
  private val coordinator: PlaybackCoordinator,
) {
  fun attach() {
    app.livePlayback.attach(player)
    coordinator.session = this
  }

  fun detach() {
    if (coordinator.session === this) coordinator.session = null
    app.livePlayback.detach(player)
  }

  internal fun position(): PlaybackPosition? = player.playbackPosition()

  internal suspend fun resetIfLoaded(book: Book) {
    if (player.currentBookId() != book.id) return
    val start = PlaybackPosition(book.id, book.chapters.first().id, 0)
    position()?.let { from ->
      historyRecorder.record(ListeningEvent.Type.Seek, ListeningEvent.Source.App, from, start)
    }
    positionUpdater.localCommand()
    positionUpdater.applySavedPosition {
      if (player.playbackFacts().needsPreparation || player.playbackPosition(0, 0) != start) {
        player.pause()
        player.setMediaItems(mediaItemProvider.playbackItems(book), 0, 0)
        player.prepare()
      } else {
        player.cancelPendingSeeks()
        player.seekTo(0, 0)
        player.pause()
      }
    }
    // order: A scan can add a new first chapter between the write and the playlist read.
    if (book.content.currentChapter != start.chapterId) positionUpdater.saveCurrentPosition()
    // order: Next and history read the controller, which can still report the previous chapter.
    val controller = app.connection.connected ?: return
    val _ = controller.awaitState {
      controller.currentBookId() != book.id ||
        (!controller.playWhenReady && controller.playbackPosition() == start) ||
        position() != start
    }
  }

  internal fun matchesSpeed(speed: Float): Boolean {
    val controller = app.connection.connected
    return player.playbackParameters.speed == speed &&
      (controller == null || controller.playbackParameters.speed == speed)
  }

  internal fun target(position: RemotePosition): PlaybackItem? {
    val time = position.positionInChapter
    val item = position.book.playbackItemForPosition(position.chapterId, time) ?: return null
    // mirror: The final mark in [Chapter.chapterMarks] can end 1 ms before the file ends.
    return item.takeIf { abs(it.mark.startMs + it.positionInMediaItem(time) - time) <= 1 }
  }

  internal fun readyAt(from: PlaybackPosition, target: PlaybackItem): Boolean {
    val facts = player.playbackFacts()
    if (player.pendingSeeks > 0 || facts.wantsPlayback || position() != from) return false
    if (
      !facts.needsPreparation &&
        (target.index >= player.mediaItemCount ||
          player.getMediaItemAt(target.index).mediaId.toMediaIdOrNull() != target.mediaId)
    )
      return false
    // order: A local command can reach the player or the controller first.
    val controller = app.connection.connected ?: return true
    return !controller.playbackFacts().wantsPlayback && controller.playbackPosition() == from
  }

  internal fun seek(position: RemotePosition, from: PlaybackPosition, target: PlaybackItem) {
    val time = position.positionInChapter
    val to = position.target
    if (from == to) return
    val offset = target.positionInMediaItem(time)
    positionUpdater.applySavedPosition {
      if (player.playbackFacts().needsPreparation) {
        player.pause()
        player.setMediaItems(mediaItemProvider.playbackItems(position.book), target.index, offset)
        player.prepare()
      } else {
        player.seekTo(target.index, offset)
      }
    }
    val actual = player.playbackPosition() ?: return
    if (
      actual.bookId == to.bookId && actual.chapterId == to.chapterId && abs(actual.time - time) <= 1
    ) {
      historyRecorder.record(ListeningEvent.Type.Seek, ListeningEvent.Source.OtherDevice, from, to)
    } else {
      positionUpdater.saveCurrentPosition()
    }
  }

  internal fun applySpeed(speed: Float) = player.applySavedSpeed(speed)
}
