package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.PickedLibrary
import voice.core.audiobookshelf.ServerBookEdit
import voice.core.audiobookshelf.ServerEdit
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.data.BookId
import voice.core.data.isAudioSeries
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository

@ContributesBinding(AppScope::class)
@Inject
class AudiobookshelfServerLibrary
internal constructor(
  private val audiobookshelfSync: AudiobookshelfSync,
  private val serverBookUpdate: ServerBookUpdate,
  accountStore: AccountStore,
  downloads: AudiobookshelfDownloads,
  bookRepository: BookRepository,
  networkState: NetworkState,
) : ServerLibrary {

  override val syncing: StateFlow<Boolean> = audiobookshelfSync.syncing

  override val reachability: StateFlow<ServerReachability> = audiobookshelfSync.reachability

  // perf: only a library with a free book asks Android to watch the network
  @OptIn(ExperimentalCoroutinesApi::class)
  private val online: Flow<Boolean> =
    bookRepository
      .flow()
      .map { books -> books.any { it.id.isAudioSeries } }
      .distinctUntilChanged()
      .flatMapLatest { hasSeries -> if (hasSeries) networkState.online else flowOf(true) }

  override val unavailableBooks: Flow<Set<BookId>> =
    combine(
        audiobookshelfSync.reachability,
        online,
        downloads.states,
        bookRepository.flow(),
      ) { reachability, online, downloadStates, books ->
        val serverUnreachable = reachability == ServerReachability.Unreachable
        books
          .map { it.id }
          .filter { id ->
            // product: a free book only needs a network, Voice doesn't ask whether its host answers
            val unreachable = if (id.isRemote) serverUnreachable else id.isAudioSeries && !online
            unreachable && downloadStates[id] !is BookDownloadState.Downloaded
          }
          .toSet()
      }
      .distinctUntilChanged()

  override val libraries: Flow<List<PickedLibrary>> =
    accountStore.data
      .map { account ->
        if (account == null) return@map emptyList()
        account.libraryIds.mapNotNull { id ->
          account.libraryNames[id]?.let { PickedLibrary(id, it) }
        }
      }
      .distinctUntilChanged()

  override fun sync(force: Boolean) {
    audiobookshelfSync.sync(force)
  }

  override fun refreshBook(bookId: BookId) {
    val _ = audiobookshelfSync.refreshBook(bookId)
  }

  override suspend fun refreshProgress(bookId: BookId) {
    audiobookshelfSync.refreshProgress(bookId)
  }

  override suspend fun updateBook(
    bookId: BookId,
    edit: ServerBookEdit,
  ): ServerEdit = serverBookUpdate.update(bookId, edit)
}
