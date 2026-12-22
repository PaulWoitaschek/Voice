package voice.core.playback

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import voice.core.data.Book
import voice.core.data.BookId

internal enum class CommandEffect {
  Position,
  Settings,
}

internal class PlaybackOrder(private val scope: CoroutineScope) {
  private sealed class Operation(val id: BookId, val effect: CommandEffect) {
    fun changesPositionOf(bookId: BookId) = id == bookId && effect == CommandEffect.Position
  }

  private class Command(id: BookId, effect: CommandEffect, val job: Job?) : Operation(id, effect)

  private class Mark(id: BookId) : Operation(id, CommandEffect.Position)

  private class Write(id: BookId, effect: CommandEffect) : Operation(id, effect) {
    var superseded = false
  }

  private val operations = CopyOnWriteArrayList<Operation>()
  private val writes = ConcurrentHashMap<BookId, Job>()
  private var changingFiles: BookId? = null

  fun hasPositionChange(bookId: BookId): Boolean = operations.any { it.changesPositionOf(bookId) }

  suspend fun command(
    bookId: BookId,
    effect: CommandEffect,
    switch: Boolean,
    selection: suspend () -> BookId?,
    action: suspend (selected: BookId?) -> Unit,
  ) = coroutineScope {
    val command = Command(bookId, effect, coroutineContext.job)
    if (operations.any { it is Mark && command.changesPositionOf(it.id) }) return@coroutineScope
    var previous: Job? = null
    for (pending in operations) {
      if (pending !is Command || pending.job == null) continue
      when {
        pending.id == bookId -> previous = pending.job
        switch -> pending.job.cancel()
        else -> return@coroutineScope
      }
    }
    track(command) {
      val selected = selection()
      previous?.join()
      if (switch || selected == bookId) action(selected)
    }
  }

  suspend fun loadedCommand(bookId: BookId, effect: CommandEffect, action: suspend () -> Unit) =
    track(Command(bookId, effect, null), action)

  suspend fun mark(
    bookId: BookId,
    save: suspend () -> Boolean,
    read: suspend () -> Book?,
    apply: (Book) -> Unit,
  ) {
    for (command in operations) {
      if (command is Command && command.changesPositionOf(bookId)) command.job?.cancel()
    }
    enqueue(Mark(bookId)) {
        if (!save()) return@enqueue
        val book = read()
        discardReadings(bookId)
        if (book != null) apply(book)
      }
      .join()
  }

  // order: Until the player moves, even a new reading still reports the old position.
  fun discardReadings(bookId: BookId) {
    for (write in operations) {
      if (write is Write && write.changesPositionOf(bookId)) write.superseded = true
    }
  }

  fun save(bookId: BookId, effect: CommandEffect, write: suspend () -> Unit): Job {
    val pending = Write(bookId, effect)
    return enqueue(pending) {
      if (!pending.superseded) write()
    }
  }

  suspend fun awaitPositionSave(bookId: BookId) {
    writes[bookId]?.join()
  }

  suspend fun <T> duringFileChange(id: BookId, replace: suspend () -> T): T {
    val job = currentCoroutineContext().job
    changingFiles = id
    writes[id] = job
    try {
      return replace()
    } finally {
      changingFiles = null
      writes.remove(id, job)
    }
  }

  private fun enqueue(operation: Operation, write: suspend () -> Unit): Job =
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      // order: Register before a seek callback returns, even if the position did not change.
      val job = coroutineContext.job
      val previous = writes.put(operation.id, job)
      try {
        track(operation) {
          previous?.join()
          write()
        }
      } finally {
        writes.remove(operation.id, job)
      }
    }

  private suspend fun track(operation: Operation, action: suspend () -> Unit) {
    operations += operation
    try {
      if (operation is Command && changingFiles == operation.id) awaitPositionSave(operation.id)
      action()
    } finally {
      operations -= operation
    }
  }
}

internal class PendingSeeks(private val scope: CoroutineScope) {
  private var rewind: Job? = null
  private var restart: Job? = null
  private var generation = 0

  var count = 0
    private set

  fun clear() {
    generation++
    count = 0
    jump()
  }

  fun playOrPause() {
    restart?.cancel()
  }

  fun defaultPosition() {
    rewind?.cancel()
  }

  fun jump() {
    rewind?.cancel()
    restart?.cancel()
  }

  fun <T> autoRewind(read: suspend () -> T, seek: (T) -> Unit) {
    rewind?.cancel()
    rewind = launchSeek(CoroutineStart.DEFAULT, read, seek)
  }

  fun <T> restart(read: suspend () -> T, seek: (T) -> Unit) {
    restart = launchSeek(CoroutineStart.UNDISPATCHED, read, seek)
  }

  @IgnorableReturnValue
  fun <T> launchSkip(read: suspend () -> T, seek: (T) -> Unit): Job {
    jump()
    return launchSeek(CoroutineStart.UNDISPATCHED, read, seek)
  }

  private fun <T> launchSeek(start: CoroutineStart, read: suspend () -> T, seek: (T) -> Unit): Job {
    val playlist = generation
    count++
    val job =
      scope.launch(start = start) {
        val value = read()
        if (isActive && playlist == generation) seek(value)
      }
    // order: A jump can cancel the rewind before its coroutine starts.
    job.invokeOnCompletion { if (playlist == generation) count-- }
    return job
  }
}
