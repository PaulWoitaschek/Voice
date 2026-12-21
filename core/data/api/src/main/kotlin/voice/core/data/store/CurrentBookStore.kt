package voice.core.data.store

import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.nullable
import voice.core.data.BookId
import voice.core.datastore.VoiceDataStoreFactory

@SingleIn(AppScope::class)
public class CurrentBookStore(private val store: DataStore<BookId?>) {

  @Inject
  public constructor(
    factory: VoiceDataStoreFactory,
  ) : this(
    factory.create(
      serializer = BookId.serializer().nullable,
      fileName = "currentBook",
      defaultValue = null,
    ),
  )

  public val data: Flow<BookId?> = store.data

  public suspend fun selectPlaying(bookId: BookId) {
    store.updateData { bookId }
  }

  @IgnorableReturnValue
  public suspend fun replaceIfCurrent(
    expected: BookId?,
    next: BookId?,
    allowed: suspend () -> Boolean = { true },
  ): BookId? = store.updateData { current ->
    if (current == expected && allowed()) next else current
  }

  public suspend fun clearIf(matches: (BookId) -> Boolean) {
    store.updateData { it?.takeUnless(matches) }
  }

  public suspend fun followMove(sources: Set<BookId>, destination: BookId) {
    if (sources.isEmpty()) return
    store.updateData { if (it in sources) destination else it }
  }
}
