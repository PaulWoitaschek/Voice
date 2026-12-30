package voice.core.playback

import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.ListeningEvent
import voice.core.playback.misc.Decibel

interface PlayerController {

  fun setPosition(
    bookId: BookId,
    time: Long,
    id: ChapterId,
    type: ListeningEvent.Type = ListeningEvent.Type.Seek,
  )

  fun jumpFromHistory(bookId: BookId, time: Long, id: ChapterId)

  fun jumpToBookmark(bookId: BookId, time: Long, id: ChapterId)

  suspend fun markBook(bookId: BookId, category: BookCategory)

  fun openBook(bookId: BookId)

  fun playBook(bookId: BookId)

  fun pause()

  fun unload(id: BookId)

  fun refreshSeries(id: BookId)

  fun skipSilence(bookId: BookId, skip: Boolean)

  fun fastForward(bookId: BookId)

  fun rewind(bookId: BookId)

  fun previous(bookId: BookId)

  fun next(bookId: BookId)

  fun playSelected(bookId: BookId, source: ListeningEvent.Source = ListeningEvent.Source.App)

  fun resumeLoadedBook()

  fun playPause(bookId: BookId)

  fun record(
    type: ListeningEvent.Type,
    source: ListeningEvent.Source,
  )

  fun pauseForSleepTimer(rewind: Duration)

  fun setSpeed(bookId: BookId, speed: Float)

  fun setGain(bookId: BookId, gain: Decibel)

  fun setVolume(volume: Float)

  suspend fun savePositionForSync(bookId: BookId): Boolean

  suspend fun livePlaybackState(bookId: BookId? = null): LivePlaybackState?

  fun livePlaybackStateFlow(bookId: BookId? = null): Flow<LivePlaybackState?>
}
