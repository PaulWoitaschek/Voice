package voice.core.playback.session

import dev.zacsweers.metro.Inject
import kotlin.math.abs
import voice.core.data.ListeningEvent
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.RemotePosition
import voice.core.playback.RemotePositionResult
import voice.core.playback.RemoteSeek
import voice.core.playback.check
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.history.playbackPosition
import voice.core.playback.playbackFacts
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PlayStateManager
import voice.core.playback.playstate.PositionUpdater

@Inject
class RemotePlayback(
  private val app: PlayerControllerImpl,
  private val player: VoicePlayer,
  private val positionUpdater: PositionUpdater,
  private val mediaItemProvider: MediaItemProvider,
  private val historyRecorder: ListeningHistoryRecorder,
  private val playStateManager: PlayStateManager,
) {
  private val handler: suspend (RemotePosition) -> RemoteSeek = ::seek

  fun attach() {
    app.livePlayback.attach(player)
    app.remoteSeek = handler
  }

  fun detach() {
    if (app.remoteSeek === handler) app.remoteSeek = null
    app.livePlayback.detach(player)
  }

  private suspend fun seek(position: RemotePosition): RemoteSeek {
    val book = position.book
    val speed = position.speed
    if (player.currentBookId() != book.id) return RemoteSeek.StoreOnly
    val commands = positionUpdater.localCommands
    val controller = app.awaitConnect()
    if (app.remoteSeek !== handler || commands != positionUpdater.localCommands)
      return RemoteSeek.Rejected
    val from = player.playbackPosition()
    if (from == null || from.bookId != book.id || from.chapterId !in book.content.chapters)
      return RemoteSeek.StoreOnly
    // order: A local command can reach the player or the controller first.
    if (
      controller != null &&
        (controller.playbackFacts().wantsPlayback || controller.playbackPosition() != from)
    )
      return RemoteSeek.Rejected
    val facts = player.playbackFacts()
    if (facts.wantsPlayback) return RemoteSeek.Rejected
    val pending =
      positionUpdater.pendingPosition(from)?.takeIf {
        it.check(book.content, playStateManager) == RemotePositionResult.Applied
      }
    if (speed != null) {
      val previousSpeed = pending?.speed ?: book.content.playbackSpeed
      if (
        player.playbackParameters.speed != previousSpeed ||
          (controller != null && controller.playbackParameters.speed != previousSpeed)
      )
        return RemoteSeek.Rejected
    }
    // mirror: The last mark in [Chapter.chapterMarks] ends 1 ms before the file ends.
    if (
      pending == null &&
        (from.chapterId != book.content.currentChapter ||
          abs(from.time - book.content.positionInChapter) > 1)
    )
      return RemoteSeek.Rejected

    val id = position.chapterId
    val time = position.positionInChapter
    val target = book.playbackItemForPosition(id, time) ?: return RemoteSeek.Rejected
    val reload = facts.needsPreparation
    if (
      !reload &&
        (target.index >= player.mediaItemCount ||
          player.getMediaItemAt(target.index).mediaId.toMediaIdOrNull() != target.mediaId)
    )
      return RemoteSeek.Rejected
    val offset = target.positionInMediaItem(time)
    return positionUpdater.applyRemotePosition(position) jump@{
      if (pending?.chapterId == id && pending.positionInChapter == time) {
        if (speed != null) player.applyRemoteSpeed(speed)
        return@jump
      }
      historyRecorder.record(
        ListeningEvent.Type.Seek,
        ListeningEvent.Source.OtherDevice,
        from,
        PlaybackPosition(book.id, id, time),
      )
      if (reload) {
        player.pause()
        player.setMediaItems(mediaItemProvider.playbackItems(book), target.index, offset)
        player.prepare()
      } else {
        player.seekTo(target.index, offset)
      }
      if (speed != null) player.applyRemoteSpeed(speed)
    }
  }
}
