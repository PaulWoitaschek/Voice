package voice.core.playback

import dev.zacsweers.metro.Inject
import kotlin.time.Instant
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.repo.BookRepository
import voice.core.playback.playstate.PlayStateManager

enum class RemotePositionResult {
  Applied,
  AlreadyCurrent,
  LocalChange,
  Retry,
}

data class RemotePosition(
  val book: Book,
  val chapterId: ChapterId,
  val positionInChapter: Long,
  val playedAt: Instant,
  val speed: Float? = null,
) {
  fun check(
    current: BookContent,
    state: PlayStateManager,
    storeOnly: Boolean = false,
  ): RemotePositionResult =
    when {
      current.chapters != book.content.chapters || chapterId !in current.chapters ->
        RemotePositionResult.Retry
      !(if (storeOnly) state.canStoreRemotePosition(book.content, current)
      else state.canApplyRemotePosition(book.content, current)) ||
        (speed != null && book.content.playbackSpeed != current.playbackSpeed) ->
        RemotePositionResult.LocalChange
      current.currentChapter == chapterId &&
        current.positionInChapter == positionInChapter &&
        (speed == null || speed == current.playbackSpeed) -> RemotePositionResult.AlreadyCurrent
      else -> RemotePositionResult.Applied
    }

  fun applyTo(current: BookContent): BookContent =
    current.copy(
      currentChapter = chapterId,
      positionInChapter = positionInChapter,
      lastPlayedAt = playedAt,
      playbackSpeed = speed ?: current.playbackSpeed,
    )
}

@Inject
class RemoteProgress(
  private val bookRepository: BookRepository,
  private val playStateManager: PlayStateManager,
  private val playerController: PlayerController,
) {
  suspend fun apply(position: RemotePosition): RemotePositionResult =
    apply(listOf(position)).getValue(position.book.id)

  suspend fun apply(positions: List<RemotePosition>): Map<BookId, RemotePositionResult> {
    val results = mutableMapOf<BookId, RemotePositionResult>()
    val unloaded = mutableMapOf<BookId, RemotePosition>()
    for (position in positions) {
      val id = position.book.id
      val current = bookRepository.get(id)?.content
      val result =
        current?.let { position.check(it, playStateManager) } ?: RemotePositionResult.Retry
      results[id] = result
      if (result != RemotePositionResult.Applied) continue
      when (playerController.applyRemotePosition(position)) {
        RemoteSeek.Rejected -> results[id] = RemotePositionResult.LocalChange
        RemoteSeek.Applied -> Unit
        RemoteSeek.StoreOnly -> {
          unloaded[id] = position
          results[id] = RemotePositionResult.Retry
        }
      }
    }
    if (unloaded.isNotEmpty()) {
      playStateManager.writeRemotePositions {
        bookRepository.updateBooks(unloaded.keys) { current ->
          val position = unloaded.getValue(current.id)
          val result = position.check(current, playStateManager, storeOnly = true)
          results[current.id] = result
          if (result == RemotePositionResult.Applied) position.applyTo(current) else current
        }
      }
    }
    return results
  }
}
