package voice.core.audiobookshelf.download

import androidx.media3.exoplayer.offline.Download
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.audioSeriesId

class BookDownloadStateTest {

  private val bookId = BookId("abs://item/1")
  private val first = chapter("abs://item/1/track/1/a", size = 100)
  private val second = chapter("abs://item/1/track/2/b", size = 300)
  private val chapters = listOf(first, second)
  private val forest = audioSeriesId("forest")
  private val guest = chapter("https://host.test/guest.mp3", size = 0)
  private val forestEpisode = chapter("https://host.test/forest/2.mp3", size = 0)
  private val episodes = listOf(guest, forestEpisode)
  private val sharedDownload = FileDownload(audioSeriesId("river"), Download.STATE_COMPLETED, 100)

  @Test
  fun `the downloads of the server are told apart from the downloads of audio series`() {
    assertTrue(isServerFile(first.id.value))
    assertFalse(isServerFile("https://host.test/emma/episode-1.mp3"))
  }

  @Test
  fun `a book without downloaded files has no download`() {
    assertNull(bookDownloadState(bookId, chapters, emptyMap(), waitingFor = null))
  }

  @Test
  fun `a catalog series has no download if only another series requested a shared episode`() {
    val files = mapOf(guest.id.value to sharedDownload)

    assertNull(bookDownloadState(forest, episodes, files, waitingFor = null))
  }

  @Test
  fun `a series stays available offline when another series downloaded all its episodes`() {
    val files = mapOf(guest.id.value to sharedDownload)

    assertEquals(
      BookDownloadState.Downloaded(bytes = 100, onlyFromOtherSeries = true),
      bookDownloadState(forest, listOf(guest), files, waitingFor = null),
    )
  }

  @Test
  fun `a running catalog download counts the shared episode in its progress`() {
    val files =
      mapOf(
        guest.id.value to sharedDownload,
        forestEpisode.id.value to FileDownload(forest, Download.STATE_QUEUED, 0),
      )

    assertEquals(
      BookDownloadState.Downloading(0.5F, 100, 0, waitingFor = null),
      bookDownloadState(forest, episodes, files, waitingFor = null),
    )
  }

  @Test
  fun `a catalog series download counts an episode already downloaded for another series`() {
    val files =
      mapOf(
        guest.id.value to sharedDownload,
        forestEpisode.id.value to FileDownload(forest, Download.STATE_COMPLETED, 300),
      )

    assertEquals(
      BookDownloadState.Downloaded(bytes = 400),
      bookDownloadState(forest, episodes, files, waitingFor = null),
    )
  }

  @Test
  fun `the progress counts the bytes of all files of the book`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_DOWNLOADING, bytes = 100),
      )

    val state = bookDownloadState(bookId, chapters, files, waitingFor = null)

    assertEquals(
      BookDownloadState.Downloading(
        progress = 0.5F,
        downloadedBytes = 200,
        totalBytes = 400,
        waitingFor = null,
      ),
      state,
    )
  }

  @Test
  fun `files that haven't started yet keep the progress honest`() {
    val files = mapOf(first.id.value to file(Download.STATE_DOWNLOADING, bytes = 100))

    val state =
      bookDownloadState(bookId, chapters, files, waitingFor = null) as BookDownloadState.Downloading

    assertEquals(0.25F, state.progress)
  }

  @Test
  fun `without the sizes the progress counts the finished files`() {
    val unknown = listOf(first.copy(fileSize = 0), second.copy(fileSize = 0))
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_DOWNLOADING, bytes = 100),
      )

    val state =
      bookDownloadState(bookId, unknown, files, waitingFor = null) as BookDownloadState.Downloading

    assertEquals(0.5F, state.progress)
    assertEquals(0L, state.totalBytes)
  }

  @Test
  fun `a book is downloaded once all its files are`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_COMPLETED, bytes = 300),
      )

    assertEquals(
      BookDownloadState.Downloaded(bytes = 400),
      bookDownloadState(bookId, chapters, files, waitingFor = null),
    )
  }

  @Test
  fun `a new file on the server makes a downloaded book download again`() {
    val files = mapOf(first.id.value to file(Download.STATE_COMPLETED, bytes = 100))

    val state = bookDownloadState(bookId, chapters, files, waitingFor = null)

    assertEquals(BookDownloadState.Downloading(0.25F, 100, 400, waitingFor = null), state)
  }

  @Test
  fun `a failed file fails the book`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_FAILED, bytes = 10),
      )

    assertEquals(
      BookDownloadState.Failed,
      bookDownloadState(bookId, chapters, files, waitingFor = null),
    )
  }

  @Test
  fun `a failed file only fails the book once the other files are done`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_FAILED, bytes = 10),
        second.id.value to file(Download.STATE_DOWNLOADING, bytes = 100),
      )

    assertIs<BookDownloadState.Downloading>(
      bookDownloadState(bookId, chapters, files, waitingFor = null),
    )
  }

  @Test
  fun `a stopped download is gone right away`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_REMOVING, bytes = 100),
        second.id.value to file(Download.STATE_REMOVING, bytes = 0),
      )

    assertNull(bookDownloadState(bookId, chapters, files, waitingFor = null))
  }

  @Test
  fun `a waiting download tells what it waits for`() {
    val files = mapOf(first.id.value to file(Download.STATE_QUEUED, bytes = 0))

    val state =
      bookDownloadState(bookId, chapters, files, waitingFor = WaitingFor.Wifi)
        as BookDownloadState.Downloading

    assertEquals(WaitingFor.Wifi, state.waitingFor)
  }

  private fun file(
    state: Int,
    bytes: Long,
  ) = FileDownload(bookId = bookId, state = state, bytesDownloaded = bytes)

  private fun chapter(
    id: String,
    size: Long,
  ) =
    Chapter(
      id = ChapterId(id),
      name = null,
      duration = 60_000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      fileSize = size,
      markData = emptyList(),
    )
}
