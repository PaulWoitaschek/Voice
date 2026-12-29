package voice.core.playback.session

import android.app.Application
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE
import androidx.media3.session.MediaConstants.EXTRAS_KEY_COMPLETION_STATUS
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.MarkData
import voice.core.data.repo.BookRepository
import voice.core.playback.session.search.book

@RunWith(AndroidJUnit4::class)
class MediaItemProviderTest {

  private val books = mutableListOf<Book>()
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val provider =
    MediaItemProvider(
      bookRepository =
        mockk<BookRepository> {
          coEvery { all() } answers { books }
          coEvery { this@mockk.get(any()) } answers { books.find { it.id == firstArg() } }
        },
      application = application,
      imageFileProvider = ImageFileProvider(application),
      currentBookStoreId = mockk(),
    )

  @Test
  fun `the library is split into the groups of the app, leaving out empty ones`() = runTest {
    books += libraryBook("Current", position = 30_000)
    books += libraryBook("Finished", position = 60_000)
    books += libraryBook("Hidden", position = 0, hidden = true)

    assertEquals(
      expected =
        listOf(MediaId.Category(BookCategory.CURRENT), MediaId.Category(BookCategory.FINISHED)),
      actual = children(MediaId.Root).map { it.mediaId.toMediaIdOrNull() },
    )
  }

  @Test
  fun `each group is sorted like in the app and leaves out hidden books`() = runTest {
    books += libraryBook("B", position = 0)
    books += libraryBook("A", position = 0)
    books += libraryBook("Hidden", position = 0, hidden = true)
    books += libraryBook("Old", position = 30_000, lastPlayedAt = Instant.fromEpochSeconds(1))
    books += libraryBook("New", position = 30_000, lastPlayedAt = Instant.fromEpochSeconds(2))

    assertEquals(
      expected = listOf("A", "B"),
      actual = titles(BookCategory.NOT_STARTED),
    )
    assertEquals(
      expected = listOf("New", "Old"),
      actual = titles(BookCategory.CURRENT),
    )
  }

  @Test
  fun `a book shows its author and how far it was listened to`() {
    val metadata = provider.mediaItem(libraryBook("Current", position = 15_000)).mediaMetadata

    assertEquals(expected = "Author", actual = metadata.artist)
    assertEquals(expected = "Author · 00:30 left", actual = metadata.subtitle?.toString())
    assertEquals(
      expected = EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED,
      actual = metadata.extras!!.getInt(EXTRAS_KEY_COMPLETION_STATUS),
    )
    assertEquals(
      expected = 0.25,
      actual = metadata.extras!!.getDouble(EXTRAS_KEY_COMPLETION_PERCENTAGE),
    )
  }

  @Test
  fun `cold play restarts a finished book even when its place is in the middle`() {
    val current = libraryBook("Current", 30_000)
    val finished = current.update { it.copy(status = BookCategory.FINISHED) }
    assertEquals(0L, finished.startForPlay().position)
    assertEquals(30_000L, current.startForPlay().position)
    assertEquals(59_999L, libraryBook("Current", 59_999).startForPlay().position)
  }

  @Test
  fun `books not started and finished show only their author`() {
    val subtitles =
      listOf(0L, 60_000L).map { position ->
        provider.mediaItem(libraryBook("Book", position)).mediaMetadata.subtitle
      }

    assertEquals(expected = listOf(null, null), actual = subtitles)
  }

  @Test
  fun `books not started and finished get their badge`() {
    assertEquals(
      expected =
        listOf(
          EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED,
          EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED,
        ),
      actual =
        listOf(0L, 60_000L).map { position ->
          provider
            .mediaItem(libraryBook("Book", position))
            .mediaMetadata
            .extras!!
            .getInt(EXTRAS_KEY_COMPLETION_STATUS)
        },
    )
  }

  @Test
  fun `a chapter picked in the car plays the whole book from that chapter`() {
    val chapters =
      listOf("First", "Second").map {
        Chapter(
          id = ChapterId(it),
          name = it,
          duration = 60_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          markData = emptyList(),
          fileSize = 0,
        )
      }
    val book = book(chapters)
    val marks = provider.playbackItems(book)

    val items = provider.mediaItemsWithStartPosition(book, book.playbackItems()[1].mediaId)

    assertEquals(expected = marks.map { it.mediaId }, actual = items.mediaItems.map { it.mediaId })
    assertEquals(expected = 1, actual = items.startIndex)
    assertEquals(expected = 0, actual = items.startPositionMs)
  }

  @Test
  fun `the notification shows the book, then the chapter, and the radio adds the author`() {
    val metadata = provider.playbackItems(hobbit()).first().mediaMetadata

    assertEquals(expected = "The Hobbit", actual = metadata.title)
    assertEquals(expected = "Ch. 1 · An Unexpected Party", actual = metadata.artist)
    assertEquals(expected = "J.R.R. Tolkien", actual = metadata.albumTitle)
  }

  @Test
  fun `a chapter name that starts with its track number keeps the number in the car`() = runTest {
    val chapters =
      (1..3).map {
        Chapter(
          id = ChapterId("$it.mp3"),
          name = "%03d_SB 125 - Fels der Einsamkeit".format(it),
          duration = 60_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          markData = emptyList(),
          fileSize = 0,
        )
      }
    val book = book(chapters)
    books += book

    for (items in listOf(provider.playbackItems(book), children(MediaId.Book(book.id)))) {
      assertEquals(
        expected = (1..3).map { "Ch. $it · SB 125 - Fels der Einsamkeit" },
        actual = items.map { it.mediaMetadata.displayTitle.toString() },
      )
      assertEquals(
        expected = "Ch. 2 · SB 125 - Fels der Einsamkeit",
        actual = items[1].mediaMetadata.artist.toString(),
      )
    }
  }

  @Test
  fun `a chapter name with its own number gets no second number in the car`() {
    val chapter =
      Chapter(
        id = ChapterId("file"),
        name = "file",
        duration = 30_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData =
          listOf(
            MarkData(0, "Opening Credits"),
            MarkData(10_000, "Chapter 1"),
            MarkData(20_000, "Chapter 2"),
          ),
        fileSize = 0,
      )

    assertEquals(
      expected = listOf("Ch. 1 · Opening Credits", "Chapter 1", "Chapter 2"),
      actual =
        provider.playbackItems(book(listOf(chapter))).map {
          it.mediaMetadata.displayTitle.toString()
        },
    )
  }

  @Test
  fun `the notification of a chapter without a name shows the book, then its number`() {
    val metadata = provider.playbackItems(hobbit())[2].mediaMetadata

    assertEquals(expected = "The Hobbit", actual = metadata.title)
    assertEquals(expected = "Chapter 3", actual = metadata.artist)
  }

  @Test
  fun `the notification of a book without an author shows the book and the chapter, and no album`() {
    val metadata = provider.playbackItems(hobbit(author = null)).first().mediaMetadata

    assertEquals(expected = "The Hobbit", actual = metadata.title)
    assertEquals(expected = "Ch. 1 · An Unexpected Party", actual = metadata.artist)
    assertEquals(
      expected = "",
      actual =
        MediaMetadata.Builder()
          .setAlbumTitle("Album tag of the file")
          .populate(metadata)
          .build()
          .albumTitle,
    )
  }

  @Test
  fun `the queue in the car shows the chapter, then the author`() = runTest {
    val book = hobbit()
    books += book

    for (chapters in listOf(provider.playbackItems(book), children(MediaId.Book(book.id)))) {
      assertEquals(
        expected = listOf("Ch. 1 · An Unexpected Party", "Ch. 2 · Roast Mutton", "Chapter 3"),
        actual = chapters.map { it.mediaMetadata.displayTitle.toString() },
      )
      assertEquals(
        expected = List(3) { "J.R.R. Tolkien" },
        actual = chapters.map { it.mediaMetadata.subtitle.toString() },
      )
    }
  }

  @Test
  fun `the notification of a book with one chapter shows the book, then the author`() {
    val chapter =
      Chapter(
        id = ChapterId("Track 01.mp3"),
        name = "Track 01.mp3",
        duration = 60_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = emptyList(),
        fileSize = 0,
      )
    val book = book(listOf(chapter))

    val metadata = provider.playbackItems(book).single().mediaMetadata

    assertEquals(expected = book.name, actual = metadata.title)
    assertEquals(expected = book.author, actual = metadata.artist)
    assertNull(metadata.albumTitle)
    assertNull(metadata.displayTitle)
  }

  @Test
  fun `a chapter mark whose end moved since the car got it still plays from that mark`() {
    val chapter =
      Chapter(
        id = ChapterId("file"),
        name = "file",
        duration = 20_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = listOf(MarkData(0, "One"), MarkData(12_000, "Two")),
        fileSize = 0,
      )
    val book = book(listOf(chapter))
    val outdated = book.playbackItems()[1].mediaId.copy(endMs = 15_000)

    val items = provider.mediaItemsWithStartPosition(book, outdated)

    assertEquals(expected = 1, actual = items.startIndex)
  }

  @Test
  fun `a chapter mark that a rescan removed starts where the book stopped`() {
    val chapter =
      Chapter(
        id = ChapterId("file"),
        name = "file",
        duration = 20_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = listOf(MarkData(0, "One"), MarkData(12_000, "Two")),
        fileSize = 0,
      )
    val book = book(listOf(chapter), positionInChapter = 15_000)
    val removed = book.playbackItems()[1].mediaId.copy(markIndex = 2)

    val items = provider.mediaItemsWithStartPosition(book, removed)

    assertEquals(expected = 1, actual = items.startIndex)
    assertEquals(expected = 3_000, actual = items.startPositionMs)
  }

  @Test
  fun `a book starts in the chapter mark where it stopped`() {
    val chapter =
      Chapter(
        id = ChapterId("file"),
        name = "file",
        duration = 20_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = listOf(MarkData(0, "One"), MarkData(12_000, "Two")),
        fileSize = 0,
      )

    val items =
      provider.mediaItemsWithStartPosition(book(listOf(chapter), positionInChapter = 15_000))

    assertEquals(expected = 1, actual = items.startIndex)
    assertEquals(expected = 3_000, actual = items.startPositionMs)
  }

  @Test
  fun `the car gets the cover of a server book from Voice, never from the server`() {
    val cover = provider.mediaItem(serverBook()).mediaMetadata.artworkUri!!

    assertEquals(
      "content://${application.packageName}.coverprovider",
      "${cover.scheme}://${cover.authority}",
    )
    assertEquals(listOf("cache", "abs://item/item/cover?ts=2000&format=webp"), cover.pathSegments)
  }

  @Test
  fun `the car gets the cover file of a server book that has one`() {
    val file = File("abs-item-2000.jpg")
    val fileUri = Uri.parse("content://cover/file")
    val imageFileProvider = mockk<ImageFileProvider> { every { uri(file) } returns fileUri }
    val book =
      serverBook().let {
        it.copy(content = it.content.copy(metadata = it.content.metadata.copy(cover = file)))
      }

    val provider =
      MediaItemProvider(
        bookRepository = mockk(),
        application = application,
        imageFileProvider = imageFileProvider,
        currentBookStoreId = mockk(),
      )

    assertEquals(fileUri, provider.mediaItem(book).mediaMetadata.artworkUri)
  }

  private fun serverBook(): Book {
    val chapter =
      Chapter(
        id = ChapterId("abs://item/item/track/1/ino"),
        name = "Track",
        duration = 60_000,
        fileLastModified = Instant.fromEpochMilliseconds(2_000),
        markData = emptyList(),
        fileSize = 0,
      )
    return book(chapters = listOf(chapter), id = BookId("abs://item/item"))
  }

  private fun hobbit(author: String? = "J.R.R. Tolkien"): Book {
    val chapters =
      listOf("01 - An Unexpected Party.mp3", "02 - Roast Mutton.mp3", "003.mp3").map {
        Chapter(
          id = ChapterId(it),
          name = it,
          duration = 60_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          markData = emptyList(),
          fileSize = 0,
        )
      }
    val book = book(chapters)
    return book.copy(
      content =
        book.content.copy(
          metadata = book.content.metadata.copy(name = "The Hobbit", author = author),
        ),
    )
  }

  private suspend fun titles(category: BookCategory): List<String> =
    children(MediaId.Category(category)).map { it.mediaMetadata.title.toString() }

  private suspend fun children(mediaId: MediaId) =
    provider.children(Json.encodeToString(MediaId.serializer(), mediaId))!!

  private fun libraryBook(
    name: String,
    position: Long,
    lastPlayedAt: Instant = Instant.fromEpochMilliseconds(0),
    hidden: Boolean = false,
  ): Book {
    val chapter =
      Chapter(
        id = ChapterId(name),
        name = name,
        duration = 60_000,
        fileLastModified = Instant.fromEpochMilliseconds(0),
        markData = emptyList(),
        fileSize = 0,
      )
    val book = book(chapters = listOf(chapter), positionInChapter = position)
    return book.copy(
      content =
        book.content.copy(
          lastPlayedAt = lastPlayedAt,
          status = if (position == chapter.duration) BookCategory.FINISHED else book.content.status,
          playbackSpeed = 1.5F,
          metadata = book.content.metadata.copy(name = name, author = "Author"),
        ),
      custom = book.custom.copy(hidden = hidden),
    )
  }
}
