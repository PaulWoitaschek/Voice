package voice.core.playback

import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.playback.misc.Decibel

enum class RemoteSeek {
  Rejected,
  StoreOnly,
  Applied,
}

interface PlayerController {

  fun setPosition(
    time: Long,
    id: ChapterId,
    type: ListeningEvent.Type = ListeningEvent.Type.Seek,
    source: ListeningEvent.Source = ListeningEvent.Source.App,
  )

  fun jumpFromHistory(time: Long, id: ChapterId)

  suspend fun applyRemotePosition(
    book: Book,
    time: Long,
    id: ChapterId,
    speed: Float? = null,
  ): RemoteSeek

  fun pauseIfCurrentBookDifferentFrom(
    id: BookId,
    source: ListeningEvent.Source = ListeningEvent.Source.App,
  )

  fun pause()

  fun unload(id: BookId)

  fun refreshSeries(id: BookId)

  fun skipSilence(skip: Boolean)

  fun fastForward(source: ListeningEvent.Source = ListeningEvent.Source.App)

  fun rewind(source: ListeningEvent.Source = ListeningEvent.Source.App)

  fun previous()

  fun next()

  fun play(source: ListeningEvent.Source? = ListeningEvent.Source.App)

  fun playPause(source: ListeningEvent.Source = ListeningEvent.Source.App)

  fun record(
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
  )

  fun pauseWithRewind(rewind: Duration)

  fun setSpeed(speed: Float)

  fun setGain(gain: Decibel)

  fun setVolume(volume: Float)

  suspend fun livePlaybackState(bookId: BookId? = null): LivePlaybackState?

  fun livePlaybackStateFlow(bookId: BookId? = null): Flow<LivePlaybackState?>
}
