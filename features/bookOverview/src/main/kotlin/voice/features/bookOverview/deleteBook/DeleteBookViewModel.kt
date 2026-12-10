package voice.features.bookOverview.deleteBook

import android.app.Application
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.documentfile.provider.DocumentFile
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController
import voice.core.scanner.MediaScanTrigger
import voice.features.bookOverview.bottomSheet.BottomSheetItem
import voice.features.bookOverview.bottomSheet.BottomSheetItemViewModel
import voice.features.bookOverview.di.BookActionsScope
import voice.navigation.Destination
import voice.navigation.Navigator

@SingleIn(BookActionsScope::class)
@ContributesIntoSet(BookActionsScope::class)
class DeleteBookViewModel(
  private val application: Application,
  private val mediaScanTrigger: MediaScanTrigger,
  private val repo: BookRepository,
  private val navigator: Navigator,
  private val playerController: PlayerController,
  private val currentBookStore: CurrentBookStore,
  private val dispatcherProvider: DispatcherProvider,
) : BottomSheetItemViewModel {

  private val scope = MainScope(dispatcherProvider)

  private val _state = mutableStateOf<DeleteBookViewState?>(null)
  internal val state: State<DeleteBookViewState?>
    get() = _state

  override suspend fun items(bookId: BookId): List<BottomSheetItem> {
    // product: Voice never deletes files on a server
    if (bookId.isRemote) return emptyList()
    return listOf(BottomSheetItem.DeleteBook)
  }

  override suspend fun onItemClick(
    bookId: BookId,
    item: BottomSheetItem,
  ) {
    if (item != BottomSheetItem.DeleteBook) return
    val book = repo.get(bookId)

    _state.value =
      DeleteBookViewState(
        id = bookId,
        name = book?.name,
        cover = book?.coverUrl,
        fileCount = book?.chapters?.size,
        deleteCheckBoxChecked = false,
        fileToDelete =
          bookId.toUri().pathSegments.let { segments ->
            val result = segments.lastOrNull()?.removePrefix("primary:")
            if (result.isNullOrEmpty()) {
              Logger.w("Could not determine the file name to show (${segments.size} segments)")
              segments.joinToString(separator = "\"")
            } else {
              result
            }
          },
      )
  }

  internal fun onDismiss() {
    _state.value = null
  }

  internal fun onDeleteCheckBoxCheck(checked: Boolean) {
    _state.value = _state.value?.copy(deleteCheckBoxChecked = checked)
  }

  internal fun onConfirmDeletion() {
    val state = _state.value
    if (state != null) {
      check(state.confirmButtonEnabled)
      scope.launch {
        val deleted =
          withContext(dispatcherProvider.io) {
            DocumentFile.fromSingleUri(application, state.id.toUri())?.delete() == true
          }
        if (deleted) {
          // guard: the player of a deleted book would be left without a book
          navigator.remove(Destination.Playback(state.id))
          // order: first, so that the player cannot load the book again before it unloads it
          currentBookStore.updateData { if (it == state.id) null else it }
          playerController.unload(state.id)
        }
        mediaScanTrigger.scan(restartIfScanning = true)
      }
    }
    _state.value = null
  }
}

data class DeleteBookViewState(
  val id: BookId,
  val name: String?,
  val cover: String?,
  val fileCount: Int?,
  val deleteCheckBoxChecked: Boolean,
  val fileToDelete: String,
) {

  val confirmButtonEnabled = deleteCheckBoxChecked
}
