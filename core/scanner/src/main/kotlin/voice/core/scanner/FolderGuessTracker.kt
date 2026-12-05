package voice.core.scanner

import android.net.Uri
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.SetSerializer
import voice.core.analytics.api.Analytics
import voice.core.analytics.api.AnalyticsConsentStore
import voice.core.common.serialization.UriSerializer
import voice.core.data.audioFileCount
import voice.core.data.folders.FolderType
import voice.core.data.isAudioFile
import voice.core.datastore.VoiceDataStoreFactory
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.walk
import voice.core.logging.api.Logger

@Inject
internal class FolderGuessTracker(
  private val analytics: Analytics,
  private val analyticsConsent: AnalyticsConsentStore,
  private val reportedFolders: ReportedFoldersStore,
) {

  suspend fun track(folders: Map<FolderType, List<CachedDocumentFile>>) {
    try {
      // a folder counts once Voice may send its result, also when the listener agrees later
      if (!analyticsConsent.data.first()) return
      folders.forEach { (type, files) ->
        if (type != FolderType.SingleFile) files.forEach { track(type, it) }
      }
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      Logger.w(e, "Could not guess the books of a folder")
    }
  }

  private suspend fun track(
    type: FolderType,
    folder: CachedDocumentFile,
  ) {
    if (folder.uri in reportedFolders.data.first()) return
    val books = folder.books(type).map { it.audioFiles() }.filter { it.isNotEmpty() }
    // a folder that's empty for now, like on a card that's not in the phone, counts when its books
    // are back
    if (books.isEmpty()) return
    val guessed = folder.guessedBooks().map { it.audioFiles() }
    // before the event, so that a scan that stops here can't send it a second time
    reportedFolders.updateData { it + folder.uri }
    analytics.event(
      "folder_guess",
      mapOf(
        "type" to type.name,
        "books" to books.size.toString(),
        "guessed" to guessed.size.toString(),
        "split" to books.countSpreadOver(guessed).toString(),
        "joined" to guessed.countSpreadOver(books).toString(),
      ),
    )
  }
}

@SingleIn(AppScope::class)
internal class ReportedFoldersStore(store: DataStore<Set<Uri>>) : DataStore<Set<Uri>> by store {

  @Inject
  constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = SetSerializer(UriSerializer),
      defaultValue = emptySet(),
      fileName = "guessReportedFolders",
    ),
  )
}

internal fun CachedDocumentFile.books(type: FolderType): List<CachedDocumentFile> {
  return when (type) {
    FolderType.SingleFile,
    FolderType.SingleFolder -> listOf(this)
    FolderType.Root -> children
    FolderType.Author ->
      children.flatMap { author ->
        if (author.isFile) listOf(author) else author.children
      }
  }
}

private fun CachedDocumentFile.guessedBooks(): List<CachedDocumentFile> {
  val folders = children.filter { it.isDirectory && it.audioFileCount() > 0 }
  val files = children.filter { it.isAudioFile() }
  val wholeBooks = files.count { it.looksLikeWholeBook() }
  val isBook =
    folders.isNotEmpty() && folders.all { it.isDisc() } ||
      files.size - wholeBooks > folders.size + wholeBooks
  return if (isBook) listOf(this) else files + folders.flatMap { it.guessedBooks() }
}

private fun CachedDocumentFile.audioFiles(): List<Uri> {
  return walk().filter { it.isAudioFile() }.map { it.uri }.toList()
}

private fun List<List<Uri>>.countSpreadOver(others: List<List<Uri>>): Int {
  val otherOf = others.flatMapIndexed { index, files -> files.map { it to index } }.toMap()
  return count { files -> files.mapNotNull { otherOf[it] }.distinct().size > 1 }
}

private fun CachedDocumentFile.looksLikeWholeBook(): Boolean {
  return name.orEmpty().endsWith(".m4b", ignoreCase = true) || length > 200_000_000L
}

private fun CachedDocumentFile.isDisc(): Boolean = discName.matches(name.orEmpty().trim())

private val discName =
  Regex(
    """(?i)^(((.*[\s._-])?(cd|disc|disk|tape|side)|part|teil|vol\.?|volume)?[\s._-]*\d{1,3}|(cd|disc|disk)[\s._-]*\d{1,3}\D.*)$""",
  )
