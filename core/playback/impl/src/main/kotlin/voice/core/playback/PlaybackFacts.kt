package voice.core.playback

import voice.core.data.ListeningEvent

internal enum class PlaybackAction {
  Keep,
  Pause,
  Play,
  Restart,
}

internal data class PlaybackFacts(
  val idle: Boolean,
  val ended: Boolean,
  val failed: Boolean,
  val playWhenReady: Boolean,
  val atBookEnd: Boolean,
) {
  val wantsPlayback: Boolean
    get() = playWhenReady && !needsPreparation && !failed

  val needsPreparation: Boolean
    get() = idle || ended

  fun useLivePosition(command: ListeningEvent.Type?): Boolean =
    (failed || ended) &&
      when (command) {
        ListeningEvent.Type.Play,
        ListeningEvent.Type.SkipBack,
        ListeningEvent.Type.SkipForward -> true
        else -> false
      }

  fun actionForLoad(command: ListeningEvent.Type?, sameBook: Boolean): PlaybackAction =
    when {
      sameBook -> actionFor(command)
      command == ListeningEvent.Type.Play -> PlaybackAction.Play
      playWhenReady -> PlaybackAction.Pause
      else -> PlaybackAction.Keep
    }

  fun actionFor(
    command: ListeningEvent.Type?,
    stopped: Boolean = needsPreparation,
  ): PlaybackAction =
    when (command) {
      ListeningEvent.Type.Play ->
        when {
          playWhenReady && !stopped -> PlaybackAction.Keep
          atBookEnd && !failed -> PlaybackAction.Restart
          else -> PlaybackAction.Play
        }
      ListeningEvent.Type.Pause -> if (playWhenReady) PlaybackAction.Pause else PlaybackAction.Keep
      // platform: Media3 can retain a play request after an error or at the end.
      ListeningEvent.Type.SkipBack,
      ListeningEvent.Type.SkipForward ->
        if (ended || failed) PlaybackAction.Pause else PlaybackAction.Keep
      ListeningEvent.Type.BookmarkJump -> if (ended) PlaybackAction.Pause else PlaybackAction.Keep
      else -> PlaybackAction.Keep
    }
}
