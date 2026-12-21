package voice.features.bookOverview.editBookCategory

import dev.zacsweers.metro.Inject
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.playback.LastPlaybackSpeedStore
import voice.core.playback.PlayerController
import voice.core.playback.withDefaultSpeed

@Inject
class BookCategoryChanger(
  private val repo: BookRepository,
  private val playerController: PlayerController,
  private val currentBookStore: CurrentBookStore,
  private val lastPlaybackSpeedStore: LastPlaybackSpeedStore,
) {

  internal suspend fun change(
    bookId: BookId,
    category: BookCategory,
  ) {
    if (category == BookCategory.NOT_STARTED) {
      playerController.resetBook(bookId, lastPlaybackSpeedStore.data.first())
      return
    }

    val book = repo.get(bookId) ?: return
    val completed = category == BookCategory.FINISHED
    val chapter = if (completed) book.chapters.last() else book.chapters.first()
    val positionInChapter = if (completed) chapter.duration else 1L
    val speed = book.withDefaultSpeed { lastPlaybackSpeedStore.data.first() }.content.playbackSpeed
    val now = Clock.System.now()
    val update: (BookContent) -> BookContent = {
      it.copy(
        currentChapter = chapter.id,
        positionInChapter = positionInChapter,
        // guard: newer than the place other devices wrote, so their place doesn't undo this
        lastPlayedAt = now,
        playbackSpeed = speed,
        markedCompletedAt = now.takeIf { completed },
        startedBeforeMark = completed && book.category != BookCategory.NOT_STARTED,
      )
    }
    // order: The selected book must reach the end while playing so its chapter timer stops.
    if (
      completed &&
        currentBookStore.data.first() != book.id &&
        playerController.livePlaybackState(book.id) != null
    ) {
      playerController.replaceBookPosition(book.id) { content ->
        if (content.chapters.last() == chapter.id) update(content) else content
      }
      return
    }
    repo.updateBook(book.id, update)
    if (
      currentBookStore.data.first() == book.id &&
        playerController.livePlaybackState(book.id) != null
    ) {
      playerController.setPosition(positionInChapter, chapter.id)
    }
  }
}
