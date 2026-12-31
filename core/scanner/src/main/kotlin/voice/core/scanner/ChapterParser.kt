package voice.core.scanner

import androidx.media3.inspector.MetadataRetriever
import dev.zacsweers.metro.Inject
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import voice.core.common.comparator.NaturalOrderComparator
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.isAudioFile
import voice.core.data.repo.ChapterRepo
import voice.core.documentfile.CachedDocumentFile

// compat: Only files that can contain Vorbis comments need a new scan for chapter ranges.
private fun CachedDocumentFile.scanVersion(): Int =
  when (name?.substringAfterLast('.')?.lowercase()) {
    "opus",
    "ogg",
    "oga",
    "ogx",
    "flac" -> 3
    else -> 2
  }

internal data class ChapterParseResult(
  val chapters: List<Chapter>,
  val firstChapterMetadata: Metadata?,
  val replacements: List<Chapter>,
)

@Inject
internal class ChapterParser(
  private val chapterRepo: ChapterRepo,
  private val mediaAnalyzer: MediaAnalyzer,
) {

  // perf: shared by the books scanned at once, since media3 doesn't read more files at once anyway
  private val parallelAnalyses = Semaphore(MetadataRetriever.DEFAULT_MAXIMUM_PARALLEL_RETRIEVALS)

  suspend fun parse(documentFile: CachedDocumentFile): ChapterParseResult = coroutineScope {
    val files =
      documentFile
        .audioFilesInOrder()
        .map { file -> async { parallelAnalyses.withPermit { parseFile(file) } } }
        .awaitAll()
        .filterNotNull()
    ChapterParseResult(
      chapters = files.map { it.chapter },
      firstChapterMetadata = files.firstOrNull()?.metadata,
      replacements = files.filter { it.replacesTimeline }.map { it.chapter },
    )
  }

  private suspend fun parseFile(file: CachedDocumentFile): ParsedFile? {
    val id = ChapterId(file.uri)
    val modified = Instant.fromEpochMilliseconds(file.lastModified)
    val scanVersion = file.scanVersion()
    val stored = chapterRepo.get(id)
    if (
      stored != null &&
        stored.fileLastModified == modified &&
        stored.fileSize == file.length &&
        stored.scanVersion == scanVersion
    )
      return ParsedFile(stored)

    // guard: An unreadable cloud file keeps its old chapter until the next scan.
    val metadata = mediaAnalyzer.analyze(file) ?: return stored?.let { ParsedFile(it) }
    val chapter =
      Chapter(
        id = id,
        duration = metadata.duration,
        fileLastModified = modified,
        name = metadata.title ?: metadata.fileName,
        markData = metadata.chapters,
        fileSize = file.length,
        scanVersion = scanVersion,
      )
    // order: Only a scan can replace chapters in a loaded playlist.
    val replacesTimeline =
      stored != null && (stored.duration != chapter.duration || stored.markData != chapter.markData)
    if (!replacesTimeline) chapterRepo.put(chapter)
    return ParsedFile(chapter, metadata, replacesTimeline)
  }

  private class ParsedFile(
    val chapter: Chapter,
    val metadata: Metadata? = null,
    val replacesTimeline: Boolean = false,
  )
}

// platform: Cloud providers like Nextcloud put ids into their uris instead of the file names, so
// the uris can't give the order.
private fun CachedDocumentFile.audioFilesInOrder(): List<CachedDocumentFile> =
  when {
    isDirectory ->
      children
        .sortedWith(
          compareBy<CachedDocumentFile> { it.isFile }
            .thenBy(NaturalOrderComparator.stringComparator) { it.name.orEmpty() },
        )
        .flatMap { it.audioFilesInOrder() }
    isAudioFile() -> listOf(this)
    else -> emptyList()
  }
