package voice.core.playback.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.test.Test
import kotlin.time.Instant
import org.junit.runner.RunWith
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.repo.ChapterRepo
import voice.core.playback.FakePlayer
import voice.core.playback.session.MediaId
import voice.core.playback.session.encode

@RunWith(AndroidJUnit4::class)
class DurationInconsistenciesUpdaterTest {

  private val chapters = mockk<ChapterRepo>(relaxUnitFun = true)
  private val next =
    Chapter(ChapterId("next"), null, 0, Instant.fromEpochMilliseconds(0), 0, emptyList())

  @Test
  fun `saves the next file duration when the player stays ready`() {
    transitionTo(next, durationUs = 60_000_000)

    coVerify(exactly = 1) { chapters.put(next.copy(duration = 60_000)) }
  }

  @Test
  fun `keeps the saved duration when the player has no duration for the next file`() {
    transitionTo(next.copy(duration = 60_000), durationUs = C.TIME_UNSET)

    coVerify(exactly = 0) { chapters.put(any<Chapter>()) }
  }

  private fun transitionTo(chapter: Chapter, durationUs: Long) {
    val bookId = BookId("book")
    val player = FakePlayer(bookId)
    coEvery { chapters.get(chapter.id) } returns chapter
    val first = MediaItemData.Builder("first").setMediaItem(player.currentMediaItem!!).build()
    val mediaId = MediaId.Chapter(bookId, chapter.id)
    val item =
      MediaItemData.Builder(chapter.id)
        .setMediaItem(MediaItem.Builder().setMediaId(mediaId.encode()).build())
        .setDurationUs(durationUs)
        .build()

    player.update { it.setPlaylist(listOf(first, item)) }
    DurationInconsistenciesUpdater(chapters).attachTo(player)

    player.update { it.setCurrentMediaItemIndex(1) }
  }
}
