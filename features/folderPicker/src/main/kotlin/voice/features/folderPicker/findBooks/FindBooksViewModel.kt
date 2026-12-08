package voice.features.folderPicker.findBooks

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.common.comparator.NaturalOrderComparator
import voice.core.data.BookId
import voice.core.data.audioFileCount
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.repo.BookRepository
import voice.core.documentfile.CachedDocumentFile
import voice.core.documentfile.CachedDocumentFileFactory
import voice.core.documentfile.nameWithoutExtension
import voice.core.documentfile.walk
import voice.core.logging.api.Logger
import voice.core.scanner.BookPreview
import voice.core.scanner.BookPreviewer
import voice.core.scanner.FoundBook
import voice.core.scanner.MediaScanTrigger
import voice.core.scanner.bookCandidates
import voice.core.scanner.canSplit
import voice.core.scanner.findBooks
import voice.core.scanner.guessContent
import voice.features.folderPicker.selectType.findsOtherBooks
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

// a folder inside the chosen one with more entries shows only its first ones
private const val MAX_ENTRIES = 8
private const val FOLDED_ENTRIES = 3

@AssistedInject
class FindBooksViewModel(
  private val dispatcherProvider: DispatcherProvider,
  private val audiobookFolders: AudiobookFolders,
  private val folderContents: FolderContentStore,
  private val bookRepository: BookRepository,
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
  @Assisted private val focus: Uri?,
) {

  private val scope = MainScope(dispatcherProvider)

  // read once, so adding the folder doesn't read all of its files again
  private val folder: CachedDocumentFile by lazy { documentFileFactory.create(documentFile.uri) }
  private var adding: Job? = null

  // where the listener came from, to tell how they get to splitting and joining
  private val from =
    when {
      !added -> "add"
      focus != null -> "library"
      else -> "settings"
    }

  // what the listener split and joined here, kept with the folder once it's added or saved
  private val answers = mutableStateMapOf<Uri, FolderContent>()
  private val unfolded = mutableStateSetOf<Uri>()
  private var found: Found? = null

  // The order of each folder's rows as the listener saw it first. A row that changes between book
  // and folder keeps its place while the preview is open.
  private val shownOrder = ConcurrentHashMap<Uri, List<Uri>>()
  private var sheetFolder by mutableStateOf<Uri?>(null)

  // A folder that is being added shows its books first, and offers Split and Join only when the
  // listener says something looks wrong. A folder of the library is opened to fix it.
  private var fixing by mutableStateOf(added)
  private var confirmSave by mutableStateOf(false)

  // The books on screen are read one after the other. A book that leaves the screen first is not
  // read, and a book that was read is not read again.
  private val previews = mutableStateMapOf<Uri, BookPreview>()
  private val visibleBooks = MutableStateFlow<Set<Uri>>(emptySet())

  internal fun onBooksVisible(uris: Set<Uri>) {
    visibleBooks.value = uris
  }

  private suspend fun readVisibleBooks() {
    visibleBooks.collectLatest { uris ->
      uris.forEach { uri ->
        // a read that is under way can't always stop, so the books after it are checked again
        if (uri in previews || uri !in visibleBooks.value) return@forEach
        val book = found?.books?.find { it.file.uri == uri } ?: return@forEach
        try {
          val preview = withContext(dispatcherProvider.io) { bookPreviewer.preview(book) }
          if (preview != null) previews[uri] = preview
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Logger.w(e, "Could not preview a book")
        }
      }
    }
  }

  internal fun onRowClick(entry: FindBooksViewState.Entry) {
    if (entry.action != null) sheetFolder = entry.uri
  }

  internal fun onFixClick() {
    fixing = true
    analytics.event("find_books_fix_opened")
  }

  internal fun onDoneClick() {
    sheetFolder = null
    fixing = false
  }

  internal fun onSheetDismiss() {
    sheetFolder = null
  }

  internal fun onShowMore(row: FindBooksViewState.More) {
    unfolded += row.folder
  }

  internal fun split(folder: Uri) = set(folder, FolderContent.Books)

  internal fun join(folder: Uri) = set(folder, FolderContent.Book)

  internal fun joinAll() {
    join(folder.uri)
  }

  private fun set(
    folder: Uri,
    content: FolderContent,
  ) {
    sheetFolder = null
    if (found?.contents?.get(folder) == content) return
    // what is inside a folder that is split now shows its books first
    if (content == FolderContent.Books) shownOrder.remove(folder)
    answers[folder] = content
    analytics.event(
      if (content == FolderContent.Books) "books_split" else "books_joined",
      mapOf("from" to from),
    )
  }

  internal fun onCloseClick() {
    // back from fixing shows the books again, with what the listener changed
    if (fixing && !added) onDoneClick() else navigator.goBack()
  }

  internal fun onConfirmSaveDismiss() {
    confirmSave = false
  }

  internal fun add() {
    val found = found ?: return
    // a second tap while the folder is being added would add it twice
    if (adding?.isActive == true) return
    adding = scope.launch {
      if (added) {
        if (!confirmSave && found.losesEdits()) {
          confirmSave = true
          return@launch
        }
        confirmSave = false
        if (answers.isNotEmpty()) {
          val _ = folderContents.updateData { it + answers }
          mediaScanTrigger.scan(restartIfScanning = true)
        }
        navigator.goBack()
        return@launch
      }
      val findsOtherBooks = withContext(dispatcherProvider.io) { folder.findsOtherBooks() }
      findBooksExperiment.settle(findsOtherBooks, preview = true)
      // also what is below a joined folder, so a later split brings it back as it was
      val _ = folderContents.updateData { it + found.contents + answers }
      audiobookFolders.add(uri, FolderType.Auto)
      when (origin) {
        Origin.Default -> navigator.setRoot(Destination.BookOverview)
        Origin.Onboarding -> navigator.goTo(Destination.OnboardingCompletion)
      }
    }
  }

  // a book that is gone after the change loses the name and cover the listener set
  private suspend fun Found.losesEdits(): Boolean {
    val kept = books.map { it.file.uri }.toSet()
    return (booksBefore - kept).any { gone ->
      val custom = bookRepository.get(BookId(gone))?.custom
      custom?.name != null || custom?.cover != null
    }
  }

  @Composable
  internal fun viewState(): FindBooksViewState {
    val folderName by
      produceState(initialValue = "") {
        value = withContext(dispatcherProvider.io) { folder.nameWithoutExtension() }
      }
    val answers = answers.toMap()
    val unfolded = unfolded.toSet()
    val found by
      produceState<Found?>(initialValue = null, answers, unfolded) {
        val stored = folderContents.data.first()
        val loaded = withContext(dispatcherProvider.io) { folder.find(stored, answers, unfolded) }
        if (value == null && !added) {
          analytics.event("folder_review", mapOf("books" to loaded.books.size.toString()))
        }
        this@FindBooksViewModel.found = loaded
        value = loaded
      }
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
    LaunchedEffect(Unit) { readVisibleBooks() }
    val previews = previews.toMap()
    val loaded = found
    val fixing = fixing
    return FindBooksViewState(
      folderName = folderName,
      loading = loaded == null,
      bookCount = loaded?.books?.size ?: 0,
      rows =
        loaded?.rows.orEmpty().map { row ->
          (row as? FindBooksViewState.Entry)?.let { entry ->
            entry.copy(
              preview = previews[entry.uri],
              action = entry.action.takeIf { fixing },
            )
          } ?: row
        },
      focusedRow =
        loaded
          ?.rows
          ?.indexOfFirst { it is FindBooksViewState.Entry && it.uri == focus }
          ?.takeIf { it >= 0 },
      fixing = fixing,
      joinAll =
        fixing &&
          loaded != null &&
          loaded.contents[folder.uri] == FolderContent.Books &&
          loaded.canJoinAll,
      sheet = sheet,
      confirmSave = confirmSave,
      editing = added,
      onboarding = origin == Origin.Onboarding,
    )
  }

  private fun CachedDocumentFile.find(
    stored: Map<Uri, FolderContent>,
    answers: Map<Uri, FolderContent>,
    unfolded: Set<Uri>,
  ): Found {
    val contents = mutableMapOf<Uri, FolderContent>()
    val folders = mutableMapOf<Uri, CachedDocumentFile>()
    fun contentOf(
      folder: CachedDocumentFile,
      answers: Map<Uri, FolderContent>,
    ): FolderContent = answers[folder.uri] ?: stored[folder.uri] ?: folder.guessContent()
    val books = findBooks { folder ->
      folders[folder.uri] = folder
      contents.getOrPut(folder.uri) { contentOf(folder, answers) }
    }
    val series = books.filter { it.series != null }.mapNotNull { it.folder?.uri }.toSet()

    fun CachedDocumentFile.bookRow(depth: Int): FindBooksViewState.Entry {
      return FindBooksViewState.Entry(
        uri = uri,
        name = nameWithoutExtension(),
        depth = depth,
        content =
          if (isFile) FindBooksViewState.Content.File
          else FindBooksViewState.Content.Book(chapters = audioFileCount()),
        action = FindBooksViewState.Action.Split.takeIf { canSplit() },
      )
    }

    fun CachedDocumentFile.rowsInside(depth: Int): List<FindBooksViewState.Row> {
      // books first, so nothing of a folder follows its last folder and their panels end together
      val booksFirst =
        bookCandidates()
          .sortedWith(
            compareBy<CachedDocumentFile> {
                it.isDirectory && contents[it.uri] != FolderContent.Book
              }
              .thenBy(NaturalOrderComparator.stringComparator) { it.name.orEmpty() },
          )
      val order = shownOrder.getOrPut(uri) { booksFirst.map { it.uri } }
      // a stable sort, so an entry that is new keeps its place among the new ones, after the others
      val entries = booksFirst.sortedBy { entry ->
        order.indexOf(entry.uri).takeIf { it >= 0 } ?: Int.MAX_VALUE
      }
      // the chosen folder shows everything
      val folded =
        depth > 0 &&
          entries.size > MAX_ENTRIES &&
          uri !in unfolded &&
          // the row the library asked for stays in sight
          entries.drop(FOLDED_ENTRIES).none { entry -> entry.walk().any { it.uri == focus } }
      val shown = if (folded) entries.take(FOLDED_ENTRIES) else entries
      return shown.flatMap { entry ->
        if (entry.isFile || contents[entry.uri] == FolderContent.Book) {
          listOf(entry.bookRow(depth))
        } else {
          val inside = entry.findBooks { contents[it.uri] ?: contentOf(it, answers) }
          listOf(
            FindBooksViewState.Entry(
              uri = entry.uri,
              name = entry.nameWithoutExtension(),
              depth = depth,
              content =
                FindBooksViewState.Content.Books(
                  count = inside.size,
                  series = entry.uri in series,
                ),
              // a book of one file can't be split, so its join couldn't be undone
              action = FindBooksViewState.Action.Join.takeIf { entry.canSplit() },
            ),
          ) + entry.rowsInside(depth + 1)
        }
      } +
        listOfNotNull(
          FindBooksViewState.More(uri, entries.size - shown.size, depth).takeIf { folded },
        )
    }

    return Found(
      books = books,
      booksBefore = findBooks { contentOf(it, emptyMap()) }.map { it.file.uri }.toSet(),
      canJoinAll = canSplit(),
      rows =
        when {
          books.isEmpty() -> emptyList()
          contents[uri] == FolderContent.Book -> listOf(bookRow(depth = 0))
          else -> rowsInside(depth = 0)
        },
      contents = contents,
      folders = folders,
      contentOf = { contents[it.uri] ?: contentOf(it, answers) },
    )
  }

  private fun Found.sheet(uri: Uri): FindBooksViewState.Sheet? {
    val folder = folders[uri] ?: return null
    val name = folder.nameWithoutExtension()
    return if (contents[uri] == FolderContent.Book) {
      // a folder inside keeps its own content, so it can turn into several books
      val split = folder.findBooks { if (it.uri == uri) FolderContent.Books else contentOf(it) }
      FindBooksViewState.Sheet.Split(
        uri = uri,
        name = name,
        books =
          split
            .map { it.file.nameWithoutExtension() }
            .sortedWith(NaturalOrderComparator.stringComparator),
      )
    } else {
      FindBooksViewState.Sheet.Join(
        uri = uri,
        name = name,
        books = folder.findBooks(contentOf).size,
        chapters = folder.audioFileCount(),
      )
    }
  }

  private class Found(
    val books: List<FoundBook>,
    // the books before the listener split or joined anything here
    val booksBefore: Set<Uri>,
    val canJoinAll: Boolean,
    val rows: List<FindBooksViewState.Row>,
    val contents: Map<Uri, FolderContent>,
    val folders: Map<Uri, CachedDocumentFile>,
    val contentOf: (CachedDocumentFile) -> FolderContent,
  )

  @AssistedFactory
  interface Factory {
    fun create(
      uri: Uri,
      documentFile: DocumentFile,
      origin: Origin,
      added: Boolean,
      focus: Uri?,
    ): FindBooksViewModel
  }
}
