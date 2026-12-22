package voice.core.audiobookshelf

import kotlin.time.Instant
import voice.core.audiobookshelf.account.Account
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata

internal val testAccount =
  Account(
    serverUrl = "https://audiobooks.example.com/",
    userId = "user",
    username = "paul",
    accessToken = "access",
    refreshToken = "refresh",
    libraryIds = listOf("library"),
    serverVersion = "2.37.1",
  )

internal fun serverBook(itemId: String = "dune", account: Account = testAccount): Book =
  streamedBook(
    id = account.bookId(itemId).value,
    chapter = account.chapterId(itemId, 1, "ino").value,
  )

internal fun freeBook(identifier: String = "emma"): Book =
  streamedBook(
    id = "podcast://series/$identifier",
    chapter = "https://host.test/$identifier/1.mp3",
  )

internal fun streamedBook(
  id: String,
  chapter: String,
): Book {
  val chapterId = ChapterId(chapter)
  return Book(
    content =
      BookContent(
        id = BookId(id),
        playbackSpeed = 1F,
        skipSilence = false,
        isActive = true,
        lastPlayedAt = Instant.fromEpochMilliseconds(0),
        addedAt = Instant.fromEpochMilliseconds(0),
        chapters = listOf(chapterId),
        currentChapter = chapterId,
        positionInChapter = 0,
        status = BookCategory.NOT_STARTED,
        gain = 0F,
        metadata =
          BookMetadata(
            name = id,
            author = null,
            album = null,
            title = null,
            genre = null,
            narrator = null,
            series = null,
            part = null,
            cover = null,
            fileLastModified = null,
          ),
      ),
    chapters =
      listOf(
        Chapter(
          id = chapterId,
          name = null,
          duration = 60_000,
          fileLastModified = Instant.fromEpochMilliseconds(0),
          fileSize = 100,
          markData = emptyList(),
        ),
      ),
    custom = CustomMetadata(BookId(id)),
  )
}
