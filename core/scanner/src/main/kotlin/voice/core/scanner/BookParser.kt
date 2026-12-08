package voice.core.scanner

import dev.zacsweers.metro.Inject
import kotlin.time.Clock
import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.CustomMetadata
import voice.core.data.repo.BookContentRepo
import voice.core.data.repo.CustomMetadataRepo
import voice.core.data.toUri
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.CachedDocumentFileFactory
import voice.core.logging.api.Logger

@Inject
internal class BookParser(
  private val contentRepo: BookContentRepo,
  private val customMetadataRepo: CustomMetadataRepo,
  private val mediaAnalyzer: MediaAnalyzer,
  private val fileFactory: CachedDocumentFileFactory,
) {

  suspend fun parseAndStore(
    chapters: List<Chapter>,
    book: FoundBook,
    firstChapterMetadata: Metadata?,
  ): BookContent {
    val stored =
      contentRepo.get(BookId(book.file.uri))?.let { stored ->
        val renamed = stored.copy(metadata = stored.metadata.withOwnTitle(book))
        if (renamed != stored) contentRepo.put(renamed)
        renamed
      } ?: return parse(chapters, book, firstChapterMetadata).also { contentRepo.put(it) }
    val firstChapter = chapters.first()
    val sameFirstFile =
      stored.chapters.first() == firstChapter.id &&
        stored.metadata.fileLastModified == firstChapter.fileLastModified
    if (firstChapterMetadata == null && sameFirstFile) return stored
    // a file that can't be read right now, like on an offline cloud, keeps what was read before
    val analyzed = firstChapterMetadata ?: analyze(firstChapter) ?: return stored
    val metadata =
      metadata(chapters, book, analyzed)
        .copy(
          cover = stored.metadata.cover,
          // a file read again after an update still has no cover
          noEmbeddedCover = stored.metadata.noEmbeddedCover && sameFirstFile,
        )
    val custom = customMetadataRepo.get(stored.id)
    val updatedCustom = custom.followingFiles(metadata)
    if (updatedCustom != custom) customMetadataRepo.put(updatedCustom)
    val updated = stored.copy(metadata = metadata)
    if (updated != stored) contentRepo.put(updated)
    return updated
  }

  suspend fun parse(
    chapters: List<Chapter>,
    book: FoundBook,
    firstChapterMetadata: Metadata?,
  ): BookContent {
    return parse(
      chapters,
      BookId(book.file.uri),
      firstChapterMetadata ?: analyze(chapters.first()),
      book,
    )
  }

  fun parse(
    chapters: List<Chapter>,
    id: BookId,
    analyzed: Metadata?,
    book: FoundBook,
  ): BookContent {
    return BookContent(
        id = id,
        isActive = true,
        addedAt = Clock.System.now(),
        lastPlayedAt = Instant.fromEpochMilliseconds(0),
        playbackSpeed = 1F,
        skipSilence = false,
        chapters = chapters.map { it.id },
        positionInChapter = 0L,
        currentChapter = chapters.first().id,
        gain = 0F,
        metadata = metadata(chapters, book, analyzed),
      )
      .also {
        validateIntegrity(it, chapters)
      }
  }

  private suspend fun analyze(chapter: Chapter): Metadata? {
    return mediaAnalyzer.analyze(fileFactory.create(chapter.id.toUri()))
  }

  private fun metadata(
    chapters: List<Chapter>,
    book: FoundBook,
    analyzed: Metadata?,
  ): BookMetadata {
    val file = book.file
    // the tags come first, and a series from the tags keeps its own part
    val folderSeries = book.takeIf { analyzed?.series == null }
    return BookMetadata(
      name =
        analyzed?.title?.takeIf { book.isFoundFile() && it.isOwnTitle() }
          ?: analyzed?.album
          ?: (analyzed?.title ?: analyzed?.fileName)?.takeIf { file.isFile }
          ?: file.bookName(),
      author = analyzed?.artist ?: book.author,
      album = analyzed?.album,
      title = analyzed?.title,
      genre = analyzed?.genre,
      narrator = analyzed?.narrator,
      series = analyzed?.series ?: folderSeries?.series,
      part = analyzed?.part ?: folderSeries?.part,
      cover = null,
      fileLastModified = chapters.first().fileLastModified,
    )
  }

  private fun CachedDocumentFile.bookName(): String {
    val fileName = name
    return if (fileName == null) {
      uri
        .toString()
        .removePrefix("/storage/emulated/0/")
        .removePrefix("/storage/emulated/")
        .removePrefix("/storage/")
        .also {
          Logger.w("Document has no display name, using its URI as the book name")
        }
    } else {
      if (isFile) {
        fileName.substringBeforeLast(".")
      } else {
        fileName
      }
    }
  }
}

internal fun validateIntegrity(
  content: BookContent,
  chapters: List<Chapter>,
) {
  // the init block performs integrity validation
  @Suppress("RETURN_VALUE_NOT_USED") Book(content, chapters, CustomMetadata(content.id))
}
