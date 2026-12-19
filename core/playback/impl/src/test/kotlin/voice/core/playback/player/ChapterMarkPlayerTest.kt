package voice.core.playback.player

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.MarkData
import voice.core.playback.session.MediaItemProvider
import voice.core.playback.session.realChapterId
import voice.core.playback.session.search.book
import voice.core.playback.session.toMediaIdOrNull

@RunWith(AndroidJUnit4::class)
class ChapterMarkPlayerTest {

  private lateinit var book: Book

  private val resolvedDurations = mutableMapOf<ChapterId, Long>()
  private val scope = TestScope()
  private val storedBook = MutableStateFlow<Book?>(null)

  private val exoPlayer =
    TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
      .setMediaSourceFactory(
        mockk {
          every { createMediaSource(any()) } answers
            {
              val mediaItem = arg<MediaItem>(0)
              val chapter =
                book.chapters.single {
                  it.id == mediaItem.mediaId.toMediaIdOrNull()!!.realChapterId
                }
              FakeMediaSource(
                FakeTimeline(
                  FakeTimeline.TimelineWindowDefinition.Builder()
                    .setPeriodCount(1)
                    .setSeekable(true)
                    .setDurationUs(
                      TimeUnit.MILLISECONDS.toMicros(
                        resolvedDurations[chapter.id] ?: chapter.duration,
                      ),
                    )
                    .setMediaItem(mediaItem)
                    .build(),
                ),
              )
            }
        },
      )
      .build()

  private val mediaItemProvider =
    MediaItemProvider(
      mockk {
        every { flow(any()) } answers
          {
            val id = firstArg<BookId>()
            storedBook.filter { it?.id == id }
          }
      },
      ApplicationProvider.getApplicationContext(),
      mockk {
        every { uri(any<String>()) } returns Uri.EMPTY
        every { uri(any<File>()) } answers { Uri.fromFile(firstArg()) }
      },
      mockk(),
    )
  private val player = ChapterMarkPlayer(exoPlayer, mediaItemProvider, scope.backgroundScope)

  @Test
  fun `adding a cover while playing updates the current and next chapter without restarting`() =
    scope.runTest {
      setBook(listOf(singleFileWithThreeMarks()), positionInItemMs = 2_000)
      player.play()
      runCurrent()
      assertNull(player.mediaMetadata.artworkUri)

      val cover = File("cover.webp")
      storedBook.value = book.withCover(cover)
      runCurrent()

      assertEquals(Uri.fromFile(cover), player.mediaMetadata.artworkUri)
      assertTrue(player.isPlaying)
      assertEquals(2_000L, player.currentPosition)
      TestPlayerRunHelper.play(exoPlayer).untilPositionAtLeast(0, 6_000)
      assertEquals(1, player.currentMediaItemIndex)
      assertEquals(Uri.fromFile(cover), player.mediaMetadata.artworkUri)
    }

  @Test
  fun `replacing a cover while paused keeps the position and stays paused`() = scope.runTest {
    setBook(listOf(chapter(15_000)), positionInItemMs = 5_000)
    val original = File("original.webp")
    storedBook.value = book.withCover(original)
    runCurrent()
    assertEquals(Uri.fromFile(original), player.mediaMetadata.artworkUri)

    val replacement = File("replacement.webp")
    storedBook.value = book.withCover(replacement)
    runCurrent()

    assertEquals(Uri.fromFile(replacement), player.mediaMetadata.artworkUri)
    assertEquals(5_000L, player.currentPosition)
    assertEquals(Player.STATE_READY, player.playbackState)
    assertFalse(player.playWhenReady)
  }

  @Test
  fun `adding a cover to the previous book leaves the stream's cover in place`() = scope.runTest {
    setBook(listOf(chapter(15_000)))
    runCurrent()
    val previous = book
    book = book(listOf(chapter(20_000)), BookId("abs://book"))
    player.setMediaItems(mediaItemProvider.playbackItems(book), 0, 0)
    runCurrent()
    assertEquals(Uri.EMPTY, player.mediaMetadata.artworkUri)

    storedBook.value = previous.withCover(File("cover.webp"))
    runCurrent()

    assertEquals(Uri.EMPTY, player.mediaMetadata.artworkUri)
  }

  private fun Book.withCover(cover: File) = copy(custom = custom.copy(cover = cover))

  @Test
  fun `a new episode joins the queue without restarting the current episode`() {
    val first = chapter(15_000)
    val id = BookId("podcast://series/wolf-359")
    book = book(listOf(first), id)
    player.setMediaItems(mediaItemProvider.playbackItems(book), 0, 5_000)
    player.prepare()
    TestPlayerRunHelper.runUntilPlaybackState(exoPlayer, Player.STATE_READY)

    book = book(listOf(first, chapter(20_000)), id)
    player.refreshSeries(mediaItemProvider.mediaItemsWithStartPosition(book))

    assertEquals(Player.STATE_READY, player.playbackState)
    assertEquals(5_000L, player.currentPosition)
    assertEquals(1, player.nextMediaItemIndex)
    TestPlayerRunHelper.play(exoPlayer).untilPositionAtLeast(1, 1_000)
    assertEquals(1, player.currentMediaItemIndex)
  }

  @Test
  fun `the current episode disappears and playback moves to the start of the next episode`() {
    val first = chapter(15_000)
    val second = chapter(20_000)
    setBook(listOf(first, second), positionInItemMs = 5_000)
    book = book(listOf(second), book.id)

    player.refreshSeries(mediaItemProvider.mediaItemsWithStartPosition(book))
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(1, player.mediaItemCount)
    assertEquals(0L, player.currentPosition)
    assertEquals(second.id, player.currentMediaItem!!.mediaId.toMediaIdOrNull()!!.realChapterId)
  }

  @Test
  fun `presents one media item per mark while the wrapped player holds one per file`() {
    setBook(listOf(singleFileWithThreeMarks()))

    assertEquals(expected = 1, actual = exoPlayer.mediaItemCount)
    assertEquals(expected = 3, actual = player.mediaItemCount)
    assertEquals(expected = "Ch. 1 · Intro", actual = player.mediaMetadata.artist)
    assertEquals(expected = "Ch. 3 · Two", actual = player.getMediaItemAt(2).mediaMetadata.artist)
  }

  @Test
  fun `seeking reports mark relative positions`() {
    setBook(listOf(singleFileWithThreeMarks()))
    val seeks = recordDiscontinuities(Player.DISCONTINUITY_REASON_SEEK)

    player.seekTo(1, 500)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 1, actual = player.currentMediaItemIndex)
    assertEquals(expected = 500, actual = player.currentPosition)
    assertEquals(expected = 1, actual = seeks.size)
    val (old, new) = seeks.single()
    assertEquals(expected = 0, actual = old.mediaItemIndex)
    assertEquals(expected = 0, actual = old.positionMs)
    assertEquals(expected = 1, actual = new.mediaItemIndex)
    assertEquals(expected = 500, actual = new.positionMs)
  }

  @Test
  fun `seeking to the start of a mark does not report an auto transition`() {
    setBook(listOf(singleFileWithThreeMarks()))
    val autoTransitions = recordDiscontinuities(Player.DISCONTINUITY_REASON_AUTO_TRANSITION)

    player.seekTo(1, 0)
    TestPlayerRunHelper.play(exoPlayer).untilPositionAtLeast(0, 7_000)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 1, actual = player.currentMediaItemIndex)
    assertEquals(expected = emptyList(), actual = autoTransitions)
  }

  @Test
  fun `crossing a mark while playing reports a single auto transition`() {
    setBook(listOf(singleFileWithThreeMarks()))
    val autoTransitions = recordDiscontinuities(Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
    val transitions = mutableListOf<Pair<CharSequence?, Int>>()
    player.addListener(
      object : Player.Listener {
        override fun onMediaItemTransition(
          mediaItem: MediaItem?,
          reason: Int,
        ) {
          transitions += mediaItem?.mediaMetadata?.artist to reason
        }
      },
    )

    TestPlayerRunHelper.play(exoPlayer).untilPositionAtLeast(0, 6_000)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 1, actual = player.currentMediaItemIndex)
    assertEquals(expected = 1, actual = autoTransitions.size)
    assertEquals(expected = 0, actual = autoTransitions.single().first.mediaItemIndex)
    assertEquals(expected = 1, actual = autoTransitions.single().second.mediaItemIndex)
    assertEquals(
      expected =
        listOf<Pair<CharSequence?, Int>>("Ch. 2 · One" to Player.MEDIA_ITEM_TRANSITION_REASON_AUTO),
      actual = transitions,
    )
  }

  @Test
  fun `crossing a file boundary reports a single auto transition`() {
    val chapters =
      listOf(
        chapter(duration = 10_000, MarkData(0, "One"), MarkData(5_000, "Two")),
        chapter(duration = 10_000, MarkData(0, "Three"), MarkData(5_000, "Four")),
      )
    setBook(chapters, startItemIndex = 1, positionInItemMs = 4_500)
    val autoTransitions = recordDiscontinuities(Player.DISCONTINUITY_REASON_AUTO_TRANSITION)

    TestPlayerRunHelper.play(exoPlayer).untilPositionAtLeast(1, 0)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 2, actual = player.currentMediaItemIndex)
    assertEquals(expected = "Ch. 3 · Three", actual = player.mediaMetadata.artist)
    assertEquals(expected = 1, actual = autoTransitions.size)
    assertEquals(expected = 1, actual = autoTransitions.single().first.mediaItemIndex)
    assertEquals(expected = 2, actual = autoTransitions.single().second.mediaItemIndex)
    assertEquals(expected = 0, actual = autoTransitions.single().second.positionMs)
  }

  @Test
  fun `keeps next and previous available in the first and the last chapter`() {
    setBook(listOf(singleFileWithThreeMarks()))

    assertTrue(nextAndPrevious.all(player::isCommandAvailable))

    player.seekTo(2, 0)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertTrue(nextAndPrevious.all(player::isCommandAvailable))
  }

  @Test
  fun `next in the last chapter keeps the position`() {
    setBook(listOf(singleFileWithThreeMarks()))
    player.seekTo(2, 2_000)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    player.seekToNext()
    player.seekToNextMediaItem()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 2, actual = player.currentMediaItemIndex)
    assertEquals(expected = 2_000, actual = player.currentPosition)
  }

  @Test
  fun `follows the file duration resolved by the wrapped player`() {
    val chapter = chapter(duration = 10_000, MarkData(0, "One"), MarkData(5_000, "Two"))
    resolvedDurations[chapter.id] = 15_000
    setBook(listOf(chapter))

    player.seekTo(1, 8_000)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 9_999, actual = player.duration)
    assertEquals(expected = 9_999, actual = player.mediaMetadata.durationMs)
    assertEquals(expected = 8_000, actual = player.currentPosition)
    assertEquals(expected = 13_000, actual = exoPlayer.currentPosition)
  }

  @Test
  fun `ignores edits of single chapters`() {
    setBook(listOf(singleFileWithThreeMarks()))

    val lastItem = player.getMediaItemAt(2)

    player.removeMediaItem(0)
    player.addMediaItem(lastItem)
    player.moveMediaItem(0, 2)
    player.replaceMediaItem(1, lastItem)
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 1, actual = exoPlayer.mediaItemCount)
    assertEquals(expected = 3, actual = player.mediaItemCount)
    assertEquals(expected = "Ch. 1 · Intro", actual = player.getMediaItemAt(0).mediaMetadata.artist)
    assertEquals(expected = "Ch. 2 · One", actual = player.getMediaItemAt(1).mediaMetadata.artist)
  }

  @Test
  fun `clearing removes the whole book`() {
    setBook(listOf(singleFileWithThreeMarks()))

    player.clearMediaItems()
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 0, actual = exoPlayer.mediaItemCount)
    assertEquals(expected = 0, actual = player.mediaItemCount)
  }

  @Test
  fun `what plays shows the book, then the chapter, while the queue shows the chapter`() {
    setBook(listOf(singleFileWithThreeMarks()))

    assertEquals(expected = book.name, actual = player.mediaMetadata.title)
    assertEquals(expected = "Ch. 1 · Intro", actual = player.mediaMetadata.artist)
    assertNull(player.mediaMetadata.displayTitle)
    assertEquals(
      expected = "Ch. 1 · Intro",
      actual = player.getMediaItemAt(0).mediaMetadata.displayTitle,
    )
  }

  @Test
  fun `ignores chapters added while no book is loaded`() {
    book = book(listOf(singleFileWithThreeMarks()))

    player.addMediaItems(mediaItemProvider.playbackItems(book))
    TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(exoPlayer)

    assertEquals(expected = 0, actual = exoPlayer.mediaItemCount)
    assertEquals(expected = 0, actual = player.mediaItemCount)
  }

  @Test
  fun `does not offer repeat or shuffle because they would apply to whole files`() {
    setBook(listOf(singleFileWithThreeMarks()))

    assertFalse(player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
    assertFalse(player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))

    player.repeatMode = Player.REPEAT_MODE_ONE
    player.shuffleModeEnabled = true

    assertEquals(expected = Player.REPEAT_MODE_OFF, actual = exoPlayer.repeatMode)
    assertFalse(exoPlayer.shuffleModeEnabled)
  }

  private fun recordDiscontinuities(
    reason: Int,
  ): List<Pair<Player.PositionInfo, Player.PositionInfo>> {
    val recorded = mutableListOf<Pair<Player.PositionInfo, Player.PositionInfo>>()
    player.addListener(
      object : Player.Listener {
        override fun onPositionDiscontinuity(
          oldPosition: Player.PositionInfo,
          newPosition: Player.PositionInfo,
          discontinuityReason: Int,
        ) {
          if (discontinuityReason == reason) {
            recorded += oldPosition to newPosition
          }
        }
      },
    )
    return recorded
  }

  private fun setBook(
    chapters: List<Chapter>,
    startItemIndex: Int = 0,
    positionInItemMs: Long = 0,
  ) {
    book = book(chapters)
    storedBook.value = book
    player.setMediaItems(mediaItemProvider.playbackItems(book), startItemIndex, positionInItemMs)
    player.prepare()
    TestPlayerRunHelper.runUntilPlaybackState(exoPlayer, Player.STATE_READY)
  }

  private val nextAndPrevious =
    listOf(
      Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
      Player.COMMAND_SEEK_TO_PREVIOUS,
      Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
      Player.COMMAND_SEEK_TO_NEXT,
    )

  private fun singleFileWithThreeMarks(): Chapter {
    return chapter(
      duration = 15_000,
      MarkData(0, "Intro"),
      MarkData(5_000, "One"),
      MarkData(10_000, "Two"),
    )
  }

  private fun chapter(
    duration: Long,
    vararg marks: MarkData,
  ): Chapter {
    return Chapter(
      id = ChapterId(Uuid.random().toString()),
      name = "file",
      duration = duration,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      markData = marks.toList(),
      fileSize = 0,
    )
  }
}
