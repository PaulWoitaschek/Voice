package voice.core.freebooks

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.repo.BookContentRepo

class MemoryBookContentRepo : BookContentRepo {

  private val contents = MutableStateFlow(emptyList<BookContent>())

  override fun flow(): Flow<List<BookContent>> = contents

  override suspend fun all(): List<BookContent> = contents.value

  override fun flow(id: BookId): Flow<BookContent?> = contents.map { contents ->
    contents.find { it.id == id }
  }

  override suspend fun get(id: BookId): BookContent? = contents.value.find { it.id == id }

  override suspend fun setAllInactiveExcept(ids: List<BookId>) {
    throw NotImplementedError()
  }

  override suspend fun put(content: BookContent) {
    put(listOf(content))
  }

  override suspend fun put(contents: List<BookContent>) {
    val ids = contents.map { it.id }
    this.contents.update { current -> current.filterNot { it.id in ids } + contents }
  }
}
