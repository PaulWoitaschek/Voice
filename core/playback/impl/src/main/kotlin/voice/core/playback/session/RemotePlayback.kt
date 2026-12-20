package voice.core.playback.session

import dev.zacsweers.metro.Inject
import voice.core.data.ListeningEvent
import voice.core.playback.PlaybackCoordinator
import voice.core.playback.PlayerControllerImpl
import voice.core.playback.RemotePosition
import voice.core.playback.RemoteSeek
import voice.core.playback.history.ListeningHistoryRecorder
import voice.core.playback.history.PlaybackPosition
import voice.core.playback.player.VoicePlayer
import voice.core.playback.playstate.PositionUpdater

@Inject
class RemotePlayback(
  private val app: PlayerControllerImpl,
  internal val player: VoicePlayer,
  internal val positionUpdater: PositionUpdater,
  private val mediaItemProvider: MediaItemProvider,
  private val historyRecorder: ListeningHistoryRecorder,
  private val coordinator: PlaybackCoordinator,
) {
  internal val connection
    get() = app.connection

  fun attach() {
    app.livePlayback.attach(player)
    coordinator.session = this
  }

  fun detach() {
    if (coordinator.session === this) coordinator.session = null
    app.livePlayback.detach(player)
  }

  internal suspend fun seek(
    position: RemotePosition,
    from: PlaybackPosition,
    reload: Boolean,
    retry: Boolean,
  ): RemoteSeek {
    val book = position.book
    val id = position.chapterId
    val time = position.positionInChapter
    val target = book.playbackItemForPosition(id, time) ?: return RemoteSeek.Rejected
    if (
      !reload &&
        (target.index >= player.mediaItemCount ||
          player.getMediaItemAt(target.index).mediaId.toMediaIdOrNull() != target.mediaId)
    )
      return RemoteSeek.Rejected
    val offset = target.positionInMediaItem(time)
    return positionUpdater.applyRemotePosition(position) jump@{
      if (retry) return@jump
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
    }
  }
}
