package voice.features.folderPicker.findBooks

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.CachedDocumentFileFactory
import voice.core.documentfile.nameWithoutExtension
import voice.core.logging.api.Logger
import voice.core.scanner.BookPreview
import voice.core.scanner.BookPreviewer
import voice.core.scanner.FoundBook
import voice.core.scanner.MediaScanTrigger
import voice.core.scanner.findBooks
import voice.core.scanner.guessContent
import voice.features.folderPicker.selectType.findsOtherBooks
import voice.features.folderPicker.selectType.toFolderBook
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@AssistedInject
class FindBooksViewModel(
  private val dispatcherProvider: DispatcherProvider,
  private val audiobookFolders: AudiobookFolders,
  private val folderContents: FolderContentStore,
  private val navigator: Navigator,
  private val documentFileFactory: CachedDocumentFileFactory,
  private val bookPreviewer: BookPreviewer,
  private val mediaScanTrigger: MediaScanTrigger,
  private val analytics: Analytics,
  private val findBooksExperiment: FindBooksExperiment,
  @Assisted private val uri: Uri,
  @Assisted private val documentFile: DocumentFile,
  @Assisted private val origin: Origin,
  @Assisted private val added: Boolean,
) {

  private val scope = MainScope(dispatcherProvider)

  // what the listener picked here, kept with the folder once it's added or saved
  private val answers = mutableStateMapOf<Uri, FolderContent>()
  private var found: Found? = null
  private var sheetFolder by mutableStateOf<Uri?>(null)

  // books without playable files map to null
  private val previews = mutableStateMapOf<Uri, BookPreview?>()

  // books whose analysis failed keep showing what their files tell
  private val failedPreviews = mutableStateSetOf<Uri>()

  internal fun onEntryClick(entry: FindBooksViewState.Entry) {
    sheetFolder = entry.folder
  }

  internal fun onFolderOptionClick() {
    sheetFolder = found?.added
  }

  internal fun joinParent() {
    val parent = found?.parents?.get(sheetFolder) ?: return
    sheetFolder = null
    answers[parent.uri] = FolderContent.Book
    analytics.event("books_joined", mapOf("from" to "preview"))
  }

  internal fun onSheetDismiss() {
    sheetFolder = null
  }

  internal fun select(content: FolderContent) {
    val folder = sheetFolder ?: return
    sheetFolder = null
    if (found?.contents?.get(folder) == content) return
    answers[folder] = content
    analytics.event(
      if (content == FolderContent.Books) "books_split" else "books_joined",
      mapOf("from" to "preview"),
    )
  }

  internal fun onCloseClick() {
    navigator.goBack()
  }

  internal fun add() {
    val contents = found?.contents ?: return
    scope.launch {
      if (added) {
        if (answers.isNotEmpty()) {
          val _ = folderContents.updateData { it + answers }
          mediaScanTrigger.scan(restartIfScanning = true)
        }
        navigator.goBack()
        return@launch
      }
      val findsOtherBooks =
        withContext(dispatcherProvider.io) {
          documentFileFactory.create(documentFile.uri).findsOtherBooks()
        }
      findBooksExperiment.settle(findsOtherBooks)
      val _ = folderContents.updateData { it + contents }
      audiobookFolders.add(uri, FolderType.Auto)
      when (origin) {
        Origin.Default -> navigator.setRoot(Destination.BookOverview)
        Origin.Onboarding -> navigator.goTo(Destination.OnboardingCompletion)
      }
    }
  }

  @Composable
  internal fun viewState(): FindBooksViewState {
    val folder: CachedDocumentFile = remember {
      documentFileFactory.create(documentFile.uri)
    }
    val folderName by
      produceState(initialValue = "") {
        value = withContext(dispatcherProvider.io) { folder.nameWithoutExtension() }
      }
    val answers = answers.toMap()
    val found by
      produceState<Found?>(initialValue = null, answers) {
        val stored = folderContents.data.first()
        val loaded = withContext(dispatcherProvider.io) { folder.find(stored + answers) }
        if (value == null && !added) {
          analytics.event("folder_review", mapOf("books" to loaded.books.size.toString()))
        }
        this@FindBooksViewModel.found = loaded
        value = loaded
      }
    val books = found?.books.orEmpty().filter { it.series == null }
    LaunchedEffect(books) {
      analyze(books)
    }
    // the books are analyzed from the top, so this is the one in the works
    val analyzing = books.firstOrNull { !it.isAnalyzed() }?.file?.uri
    val entries = found?.entries.orEmpty().mapNotNull { it.withPreview(analyzing) }
    val sheet by
      produceState<FindBooksViewState.Sheet?>(initialValue = null, sheetFolder, found) {
        val sheetFolder = sheetFolder
        val loaded = found
        value =
          if (sheetFolder == null || loaded == null) {
            null
          } else {
            withContext(dispatcherProvider.io) { loaded.sheet(sheetFolder) }
          }
      }
    return FindBooksViewState(
      folderName = folderName,
      loading = found == null,
      bookCount = entries.sumOf { if (it is FindBooksViewState.Series) it.bookCount else 1 },
      entries = entries,
      sheet = sheet,
      hint = entries.any { it.folder != null },
      folderOption = found?.let { it.contents[it.added] } == FolderContent.Books,
      editing = added,
      onboarding = origin == Origin.Onboarding && !added,
    )
  }

  // one book after the other, so the books on top fill in first
  private suspend fun analyze(books: List<FoundBook>) {
    books.forEach { book ->
      if (book.isAnalyzed()) return@forEach
      val uri = book.file.uri
      try {
        previews[uri] =
          withContext(dispatcherProvider.io) {
            bookPreviewer.preview(book)
          }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Logger.w(e, "Could not preview a book")
        failedPreviews += uri
      }
    }
  }

  private fun FoundBook.isAnalyzed(): Boolean = file.uri in previews || file.uri in failedPreviews

  // books without playable files are left out, the scan skips them as well
  private fun FoundEntry.withPreview(analyzing: Uri?): FindBooksViewState.Entry? {
    val book = entry as? FindBooksViewState.Book ?: return entry
    if (uri !in previews) return book.copy(book = book.book.copy(analyzing = uri == analyzing))
    val preview = previews[uri] ?: return null
    return book.copy(
      book =
        book.book.copy(name = preview.name, author = preview.author, duration = preview.duration),
    )
  }

  private fun CachedDocumentFile.find(answers: Map<Uri, FolderContent>): Found {
    val contents = mutableMapOf<Uri, FolderContent>()
    val folders = mutableMapOf<Uri, CachedDocumentFile>()
    val books = findBooks { folder ->
      folders[folder.uri] = folder
      contents.getOrPut(folder.uri) { answers[folder.uri] ?: folder.guessContent() }
    }
    val entries =
      books
        .groupBy { book -> book.folder?.uri.takeIf { book.series != null } ?: book.file.uri }
        .map { (uri, books) ->
          val book = books.first()
          val entry =
            if (book.series == null) {
              FindBooksViewState.Book(
                book = book.file.toFolderBook(book.author).book.copy(possibleBookCount = 0),
                folder = book.askedFolder(added = this),
              )
            } else {
              FindBooksViewState.Series(
                name = book.series.orEmpty(),
                author = book.author,
                bookCount = books.size,
                folder = uri,
              )
            }
          FoundEntry(uri, entry)
        }
    val parents =
      folders.values
        .filter { it.uri != uri && contents[it.uri] == FolderContent.Books }
        .flatMap { parent -> parent.children.filter { it.uri in folders }.map { it.uri to parent } }
        .toMap()
    return Found(
      added = uri,
      books = books,
      entries = entries,
      contents = contents,
      folders = folders,
      parents = parents,
    )
  }

  // a file directly in the chosen folder has nothing to ask about
  private fun FoundBook.askedFolder(added: CachedDocumentFile): Uri? {
    return if (file.isDirectory) file.uri else folder?.uri.takeIf { it != added.uri }
  }

  private fun Found.sheet(uri: Uri): FindBooksViewState.Sheet? {
    val folder = folders[uri] ?: return null
    return FindBooksViewState.Sheet(
      folderName = folder.nameWithoutExtension(),
      selected = contents.getValue(uri),
      guessed = folder.guessContent(),
      books =
        folder
          .findBooks {
            if (it.uri == uri) FolderContent.Books else contents[it.uri] ?: it.guessContent()
          }
          .map { it.file.nameWithoutExtension() },
      parentName = parents[uri]?.nameWithoutExtension(),
    )
  }

  private class Found(
    val added: Uri,
    val books: List<FoundBook>,
    val entries: List<FoundEntry>,
    val contents: Map<Uri, FolderContent>,
    val folders: Map<Uri, CachedDocumentFile>,
    // the folder with books around a folder, without the chosen folder
    val parents: Map<Uri, CachedDocumentFile>,
  )

  private class FoundEntry(
    val uri: Uri,
    val entry: FindBooksViewState.Entry,
  )

  @AssistedFactory
  interface Factory {
    fun create(
      uri: Uri,
      documentFile: DocumentFile,
      origin: Origin,
      added: Boolean,
    ): FindBooksViewModel
  }
}
