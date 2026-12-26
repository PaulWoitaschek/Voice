package voice.core.scanner

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.SetSerializer
import voice.core.analytics.api.Analytics
import voice.core.analytics.api.AnalyticsConsentStore
import voice.core.common.serialization.UriSerializer
import voice.core.data.folders.FolderType
import voice.core.data.isAudioFile
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.walk
import voice.core.logging.api.Logger
import voice.core.store.Store
import voice.core.store.StoreFactory

@Inject
internal class FolderGuessTracker(
  private val analytics: Analytics,
  private val analyticsConsent: AnalyticsConsentStore,
  private val reportedFolders: ReportedFoldersStore,
  private val bookFinder: BookFinder,
) {

  suspend fun track(folders: Map<FolderType, List<CachedDocumentFile>>) {
    try {
      // product: a folder counts once Voice may send its result, also when the listener agrees
      // later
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
    val books =
      bookFinder.books(type, folder).map { it.file.audioFiles() }.filter { it.isNotEmpty() }
    // guard: a folder that's empty for now, like on a card that's not in the phone, counts when its
    // books are back
    if (books.isEmpty()) return
    val guessed = folder.findBooks { it.guessContent() }.map { it.file.audioFiles() }
    // order: before the event, so that a scan that stops here can't send it a second time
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

@BindingContainer
@ContributesTo(AppScope::class)
public object ReportedFoldersStoreModule {
  @Provides @IntoSet private fun store(store: ReportedFoldersStore): Store<*> = store
}

@SingleIn(AppScope::class)
internal class ReportedFoldersStore(store: Store<Set<Uri>>) : Store<Set<Uri>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = SetSerializer(UriSerializer),
      defaultValue = emptySet(),
      fileName = "guessReportedFolders",
    ),
  )
}

private fun CachedDocumentFile.audioFiles(): List<Uri> {
  return walk().filter { it.isAudioFile() }.map { it.uri }.toList()
}

private fun List<List<Uri>>.countSpreadOver(others: List<List<Uri>>): Int {
  val otherOf = others.flatMapIndexed { index, files -> files.map { it to index } }.toMap()
  return count { files -> files.mapNotNull { otherOf[it] }.distinct().size > 1 }
}
