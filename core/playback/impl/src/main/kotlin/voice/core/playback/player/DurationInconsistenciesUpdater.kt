package voice.core.playback.player

import androidx.media3.common.Player
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import voice.core.data.repo.ChapterRepo
import voice.core.logging.api.Logger
import voice.core.playback.session.MediaId
import voice.core.playback.session.toMediaIdOrNull

@Inject
class DurationInconsistenciesUpdater(private val chapterRepo: ChapterRepo) : Player.Listener {

  private val scope = MainScope()

  fun attachTo(player: Player) {
    player.addListener(this)
  }

  override fun onEvents(player: Player, events: Player.Events) {
    if (
      !events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)
    )
      return
    if (player.playbackState != Player.STATE_READY) return
    val mediaId = player.currentMediaItem?.mediaId?.toMediaIdOrNull() ?: return
    if (mediaId is MediaId.Chapter) {
      val playerDuration = player.duration
      if (playerDuration <= 0) return
      scope.launch {
        val chapter = chapterRepo.get(mediaId.chapterId)
        if (chapter != null && chapter.duration != playerDuration) {
          Logger.d("Correcting a chapter duration from ${chapter.duration} to $playerDuration ms")
          chapterRepo.put(chapter.copy(duration = playerDuration))
        }
      }
    }
  }
}
