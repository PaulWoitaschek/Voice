package voice.core.data.store

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.nullable
import voice.core.data.BookId
import voice.core.data.repo.BookContentRepo
import voice.core.store.Store
import voice.core.store.StoreFactory

@SingleIn(AppScope::class)
public class CurrentBookStore(
  private val store: Store<BookId?>,
  private val isActive: suspend (BookId) -> Boolean,
) {

  @Inject
  public constructor(
    factory: StoreFactory,
    books: BookContentRepo,
  ) : this(
    factory.create(
      serializer = BookId.serializer().nullable,
      fileName = "currentBook",
      defaultValue = null,
    ),
    isActive = { books.get(it)?.isActive == true },
  )

  @BindingContainer
  @ContributesTo(AppScope::class)
  public object Bindings {
    @Provides @IntoSet private fun store(current: CurrentBookStore): Store<*> = current.store
  }

  public val data: Flow<BookId?> = store.data

  public suspend fun selectPlaying(bookId: BookId) {
    select(bookId) { true }
  }

  @IgnorableReturnValue
  public suspend fun replaceIfCurrent(
    expected: BookId?,
    next: BookId?,
    allowed: suspend () -> Boolean = { true },
  ): BookId? = select(next) { it == expected && allowed() }

  public suspend fun clearIf(matches: (BookId) -> Boolean) {
    select(null) { it != null && matches(it) }
  }

  public suspend fun followMove(sources: Set<BookId>, destination: BookId) {
    if (sources.isEmpty()) return
    select(destination) { it in sources }
  }

  @IgnorableReturnValue
  private suspend fun select(next: BookId?, allowed: suspend (BookId?) -> Boolean): BookId? =
    store.updateData { current ->
      if (current != next && (next == null || isActive(next)) && allowed(current)) next else current
    }
}
