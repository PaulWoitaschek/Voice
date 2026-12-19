package voice.core.playback.session

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE
import androidx.media3.session.MediaConstants.EXTRAS_KEY_COMPLETION_STATUS
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookComparator
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.displayName
import voice.core.data.durationMs
import voice.core.data.hasOwnNumber
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.data.toUri
import voice.core.strings.R as StringsR

@Inject
class MediaItemProvider(
  private val bookRepository: BookRepository,
  private val application: Application,
  private val imageFileProvider: ImageFileProvider,
  private val currentBookStoreId: CurrentBookStore,
) {

  fun root(): MediaItem =
    MediaItem(
      title = application.getString(StringsR.string.media_session_library_root),
      browsable = true,
      isPlayable = false,
      mediaId = MediaId.Root,
      mediaType = MediaType.AudioBookFolder,
    )

  // platform: Blocking on purpose: legacy browsers get the library root on the main thread and wait
  // for it there, so a
  // coroutine that resumes on the main thread would never finish.
  fun recent(): MediaItem? =
    MediaItem(
        title = application.getString(StringsR.string.media_session_library_recent),
        browsable = true,
        isPlayable = false,
        mediaId = MediaId.Recent,
        mediaType = MediaType.AudioBook,
      )
      .takeIf { runBlocking { currentBookStoreId.data.first() != null } }

  suspend fun item(id: String): MediaItem? {
    val mediaId = id.toMediaIdOrNull() ?: return null
    return when (mediaId) {
      MediaId.Root -> root()
      is MediaId.Book -> {
        bookRepository.get(mediaId.id)?.let(::mediaItem)
      }
      // guard: only the files inside the player have these ids, controllers never see them
      is MediaId.Chapter -> null
      is MediaId.ChapterMark -> {
        val book = bookRepository.get(mediaId.bookId) ?: return null
        val playbackItems = book.playbackItems()
        val playbackItem =
          playbackItems.firstOrNull {
            it.chapter.id == mediaId.chapterId && it.markIndex == mediaId.markIndex
          } ?: return null
        mediaItem(playbackItem, book, playbackItems.size)
      }
      MediaId.Recent -> recent()
      is MediaId.Category -> mediaItem(mediaId.category)
    }
  }

  fun mediaItemsWithStartPosition(book: Book): MediaItemsWithStartPosition {
    val startItem =
      book.playbackItemForPosition(
        chapterId = book.content.currentChapter,
        positionInChapterMs = book.content.positionInChapter,
      )
    return MediaItemsWithStartPosition(
      playbackItems(book),
      startItem?.index ?: 0,
      startItem?.positionInMediaItem(book.content.positionInChapter) ?: 0,
    )
  }

  suspend fun mediaItemsWithStartPosition(id: String): MediaItemsWithStartPosition? {
    return when (val mediaId = id.toMediaIdOrNull()) {
      is MediaId.Book -> {
        val book = bookRepository.get(mediaId.id) ?: return null
        mediaItemsWithStartPosition(book)
      }
      is MediaId.ChapterMark -> {
        val book = bookRepository.get(mediaId.bookId) ?: return null
        // compat: Not the whole id: the end of a mark moves when a file duration is corrected, so a
        // car can still hold an id with the old end, or the id of a mark that a rescan removed.
        val startItem =
          book.playbackItems().firstOrNull {
            it.chapter.id == mediaId.chapterId && it.markIndex == mediaId.markIndex
          } ?: return mediaItemsWithStartPosition(book)
        MediaItemsWithStartPosition(playbackItems(book), startItem.index, 0)
      }
      is MediaId.Chapter,
      is MediaId.Category,
      MediaId.Root,
      MediaId.Recent,
      null -> null
    }
  }

  suspend fun chapters(bookId: BookId): List<MediaItem>? {
    val book = bookRepository.get(bookId) ?: return null
    return playbackItems(book)
  }

  internal fun playbackItems(book: Book): List<MediaItem> {
    val playbackItems = book.playbackItems()
    return playbackItems.map { playbackItem ->
      mediaItem(playbackItem, book, playbackItems.size)
    }
  }

  suspend fun children(id: String): List<MediaItem>? {
    val mediaId = id.toMediaIdOrNull() ?: return null
    return when (mediaId) {
      // platform: Android Auto shows these as tabs
      MediaId.Root -> {
        val categories = libraryBooks().map { it.category }.toSet()
        BookCategory.entries.filter { it in categories }.map(::mediaItem)
      }
      is MediaId.Category -> {
        libraryBooks()
          .filter { it.category == mediaId.category }
          .sortedWith(mediaId.category.comparator)
          .map(::mediaItem)
      }
      is MediaId.Book -> chapters(mediaId.id)
      is MediaId.Chapter,
      is MediaId.ChapterMark -> null
      MediaId.Recent -> {
        val bookId = currentBookStoreId.data.first() ?: return null
        val book = bookRepository.get(bookId) ?: return null
        listOf(mediaItem(book))
      }
    }
  }

  private suspend fun libraryBooks(): List<Book> =
    bookRepository.all().filterNot { it.custom.hidden }

  fun mediaItem(book: Book): MediaItem =
    MediaItem(
      title = book.name,
      mediaId = MediaId.Book(book.id),
      browsable = false,
      isPlayable = true,
      imageUri = book.imageUri(),
      artist = book.author,
      subtitle = book.subtitle(),
      mediaType = MediaType.AudioBook,
      extras = book.completionExtras(),
    )

  // platform: Android Auto doesn't always draw the progress bar
  private fun Book.subtitle(): String? {
    if (category != BookCategory.CURRENT) return null
    val remainingSeconds = ((duration - position) / content.playbackSpeed / 1000).toLong()
    val remaining =
      application.getString(
        StringsR.string.playback_book_progress_remaining,
        DateUtils.formatElapsedTime(remainingSeconds),
      )
    return listOfNotNull(author, remaining).joinToString(" · ")
  }

  private fun mediaItem(category: BookCategory): MediaItem =
    MediaItem(
      title = application.getString(category.title),
      mediaId = MediaId.Category(category),
      browsable = true,
      isPlayable = false,
      mediaType = MediaType.AudioBookFolder,
    )

  private fun mediaItem(
    playbackItem: PlaybackItem,
    book: Book,
    chapterCount: Int,
  ): MediaItem {
    val number = playbackItem.index + 1
    // product: Nothing outside the app shows the chapter number, and displayName can drop it. A
    // name with its own number, like "Chapter 1" after a prologue, gets no second one.
    val chapterName =
      playbackItem.mark.displayName(number, chapterCount)?.let {
        if (it.hasOwnNumber()) it
        else application.getString(StringsR.string.widget_chapter, number, it)
      }
        ?: if (chapterCount > 1) {
          application.getString(StringsR.string.playback_chapter_unnamed, number)
        } else {
          null
        }
    // platform: What plays shows the title, the artist and the album, and the queue shows the
    // display title.
    return MediaItem(
      title = book.name,
      displayTitle = chapterName,
      subtitle = book.author.takeIf { chapterName != null },
      mediaId = playbackItem.mediaId,
      browsable = false,
      isPlayable = true,
      sourceUri = playbackItem.chapter.id.toUri(),
      imageUri = book.imageUri(),
      artist = chapterName ?: book.author,
      // platform: empty, so that the album tag of the file doesn't show
      album = book.author.orEmpty().takeIf { chapterName != null },
      durationMs = playbackItem.mark.durationMs,
      mediaType = MediaType.AudioBookChapter,
    )
  }

  internal fun coverUris(bookId: BookId): Flow<Uri?> =
    bookRepository
      .flow(bookId)
      .filterNotNull()
      .distinctUntilChangedBy { it.cover }
      .map { it.imageUri() }

  private fun Book.imageUri(): Uri? =
    cover?.let(imageFileProvider::uri) ?: serverCoverUrl?.let(imageFileProvider::uri)
}

// mirror: the same order as the library, see [BookCategory.entryComparator]
private val BookCategory.comparator: Comparator<Book>
  get() =
    when (this) {
      BookCategory.CURRENT,
      BookCategory.FINISHED -> BookComparator.ByLastPlayed
      BookCategory.NOT_STARTED -> BookComparator.ByName
    }

private val BookCategory.title: Int
  get() =
    when (this) {
      BookCategory.CURRENT -> StringsR.string.library_category_current_title
      BookCategory.NOT_STARTED -> StringsR.string.library_category_not_started_title
      BookCategory.FINISHED -> StringsR.string.library_category_completed_title
    }

private fun Book.completionExtras(): Bundle =
  Bundle().apply {
    when (category) {
      BookCategory.NOT_STARTED ->
        putInt(EXTRAS_KEY_COMPLETION_STATUS, EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED)
      BookCategory.CURRENT -> {
        putInt(EXTRAS_KEY_COMPLETION_STATUS, EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED)
        putDouble(EXTRAS_KEY_COMPLETION_PERCENTAGE, position.toDouble() / duration)
      }
      BookCategory.FINISHED ->
        putInt(EXTRAS_KEY_COMPLETION_STATUS, EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED)
    }
  }
