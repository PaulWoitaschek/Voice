package voice.core.playback.session

import dev.zacsweers.metro.Inject
import kotlin.math.abs
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.ListeningEvent
import voice.core.data.category
import voice.core.data.status
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.RemotePosition
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.historyJumpType
import voice.core.playback.playbackFacts
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.target

@Inject
class ActivePlayback(
  private val app: PlayerControllerImpl,
  internal val player: VoicePlayer,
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
    player.cancelPendingSeeks()
    if (coordinator.session === this) coordinator.session = null
    app.livePlayback.detach(player)
  }

  internal fun position(): PlaybackPosition? = player.playbackPosition()

  internal fun playingOrSeeking(ids: Set<BookId>): Boolean =
    player.currentBookId() in ids && (player.playbackFacts().wantsPlayback || player.hasPendingSeek)

  internal fun applyMarkIfLoaded(book: Book) {
    if (player.currentBookId() != book.id) return
    val target = PlaybackPosition(book.id, book.currentChapter.id, book.positionInChapter)
    position()
      ?.takeIf { book.category == BookCategory.NOT_STARTED && it != target }
      ?.let { from ->
        historyRecorder.record(ListeningEvent.Type.Seek, ListeningEvent.Source.App, from, target)
      }
    player.setBookStatus(book.id, book.category)
    player.applyDefaultSpeed(book.content.playbackSpeed)
    positionUpdater.localCommand()
    positionUpdater.applySavedPosition {
      player.pause()
      val items = mediaItemProvider.mediaItemsWithStartPosition(book)
      player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
      player.prepare()
    }
  }

  internal fun target(position: RemotePosition): PlaybackItem? {
    val to = position.target
    val time = to.time
    val item = position.book.playbackItemForPosition(to.chapterId, time) ?: return null
    // mirror: The final mark in [Chapter.chapterMarks] can end 1 ms before the file ends.
    return item.takeIf { abs(it.mark.startMs + it.positionInMediaItem(time) - time) <= 1 }
  }

  internal fun readyAt(from: PlaybackPosition, target: PlaybackItem): Boolean {
    val facts = player.playbackFacts()
    if (player.hasPendingSeek || facts.wantsPlayback || position() != from) return false
    if (
      !facts.needsPreparation &&
        (target.index >= player.mediaItemCount ||
          player.getMediaItemAt(target.index).mediaId.toMediaIdOrNull() != target.mediaId)
    )
      return false
    return true
  }

  internal fun seek(position: RemotePosition, from: PlaybackPosition, target: PlaybackItem) {
    val to = position.target
    val time = to.time
    if (from == to) {
      positionUpdater.applySavedPosition {
        player.setBookStatus(to.bookId, position.progress.status)
      }
      return
    }
    val offset = target.positionInMediaItem(time)
    positionUpdater.applySavedPosition {
      if (player.playbackFacts().needsPreparation) {
        player.pause()
        player.setMediaItems(mediaItemProvider.playbackItems(position.book), target.index, offset)
        player.prepare()
      } else {
        player.seekTo(target.index, offset)
      }
      player.setBookStatus(to.bookId, position.progress.status)
    }
    val actual = player.playbackPosition() ?: return
    if (
      actual.bookId == to.bookId && actual.chapterId == to.chapterId && abs(actual.time - time) <= 1
    ) {
      historyRecorder.record(
        target.historyJumpType(from, time),
        ListeningEvent.Source.OtherDevice,
        from,
        to,
      )
    } else {
      positionUpdater.saveCurrentPosition()
    }
  }
}
