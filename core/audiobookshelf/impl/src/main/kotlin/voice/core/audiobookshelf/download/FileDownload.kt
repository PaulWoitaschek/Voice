package voice.core.audiobookshelf.download

import androidx.media3.exoplayer.offline.Download
import voice.core.data.BookId
import voice.core.data.Chapter

internal fun Int.isActive(): Boolean {
  return this == Download.STATE_QUEUED ||
    this == Download.STATE_DOWNLOADING ||
    this == Download.STATE_RESTARTING
}

internal data class FileDownload(
  val bookId: BookId?,
  @param:Download.State val state: Int,
  val bytesDownloaded: Long,
)

internal fun bookDownloadState(
  chapters: List<Chapter>,
  files: Map<String, FileDownload>,
  waitingFor: WaitingFor?,
): BookDownloadState? {
  // platform: a stopped download is on its way out
  val tracked = chapters.map { chapter ->
    chapter to files[chapter.id.value]?.takeUnless { it.state == Download.STATE_REMOVING }
  }
  if (tracked.all { it.second == null }) return null
  if (tracked.all { it.second?.state == Download.STATE_COMPLETED }) {
    return BookDownloadState.Downloaded(bytes = tracked.sumOf { it.second!!.bytesDownloaded })
  }
  // product: the other files go on after one failed, the book only failed once they are done
  val active = tracked.any { (_, file) -> file != null && file.state.isActive() }
  if (!active && tracked.any { it.second?.state == Download.STATE_FAILED })
    return BookDownloadState.Failed

  val downloadedBytes = tracked.sumOf { it.second?.bytesDownloaded ?: 0L }
  val sizesKnown = chapters.all { it.fileSize > 0 }
  val totalBytes = if (sizesKnown) chapters.sumOf { it.fileSize } else 0L
  val progress =
    if (sizesKnown) {
      downloadedBytes.toFloat() / totalBytes
    } else {
      tracked.count { it.second?.state == Download.STATE_COMPLETED }.toFloat() / chapters.size
    }
  return BookDownloadState.Downloading(
    progress = progress.coerceIn(0F, 1F),
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    waitingFor = waitingFor,
  )
}
