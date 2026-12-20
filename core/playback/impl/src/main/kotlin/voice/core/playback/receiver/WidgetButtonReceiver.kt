package voice.core.playback.receiver

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import voice.core.common.rootGraphAs
import voice.core.data.BookId
import voice.core.data.ListeningEvent
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.PlayerControllerImpl

class WidgetButtonReceiver : BroadcastReceiver() {

  private val scope = MainScope()

  @Inject lateinit var player: PlayerControllerImpl

  @Inject lateinit var bookRepository: BookRepository

  @Inject lateinit var currentBookStore: CurrentBookStore

  override fun onReceive(
    context: Context,
    intent: Intent?,
  ) {
    val action = Action.parse(intent) ?: return

    rootGraphAs<Graph>().inject(this)

    val result = goAsync()
    scope.launch {
      try {
        withTimeout(20.seconds) { execute(action, intent?.getStringExtra(BOOK_ID_KEY)) }
      } finally {
        result.finish()
      }
    }
  }

  private suspend fun execute(action: Action, requestedId: String?) {
    val selected = currentBookStore.data.first()
    val source = ListeningEvent.Source.Widget
    when (action) {
      Action.PlayBook -> {
        val id = BookId(requestedId ?: return)
        if (bookRepository.get(id)?.content?.isActive != true) {
          Logger.d("Can't play a book that's not in the library")
          return
        }
        player.withBook(id, selected) {
          if (selected != id) select(selected, source)
          play(source, toggle = selected == id)
        }
      }
      Action.StartOver -> {
        val id = selected ?: return
        val book = bookRepository.get(id)?.takeIf { it.content.isActive } ?: return
        player.withBook(id) {
          seek(0, book.chapters.first().id, ListeningEvent.Type.Seek, source)
          play(source, toggle = false)
        }
      }
      Action.PlayPause,
      Action.Play ->
        player.withBook(selected ?: return) { play(source, toggle = action == Action.PlayPause) }
      Action.FastForward -> player.withBook(selected ?: return) { fastForward(source) }
      Action.Rewind -> player.withBook(selected ?: return) { rewind(source) }
    }
  }

  @ContributesTo(AppScope::class)
  interface Graph {
    fun inject(target: WidgetButtonReceiver)
  }

  // format: the names are sent by automation apps like Tasker, so they must not change
  enum class Action {
    PlayPause,
    Play,
    FastForward,
    Rewind,
    PlayBook,
    StartOver;

    companion object {
      fun parse(intent: Intent?): Action? {
        return when (intent?.action) {
          WIDGET_ACTION -> {
            entries.find { it.name == intent.getStringExtra(ACTION_KEY) }
          }
          else -> null
        }
      }
    }
  }
}

@ContributesBinding(AppScope::class)
@Inject
class WidgetButtonIntentsImpl(private val context: Context) : WidgetButtonIntents {

  override fun playPause(): Intent = intent(WidgetButtonReceiver.Action.PlayPause)

  override fun rewind(): Intent = intent(WidgetButtonReceiver.Action.Rewind)

  override fun fastForward(): Intent = intent(WidgetButtonReceiver.Action.FastForward)

  override fun startOver(): Intent = intent(WidgetButtonReceiver.Action.StartOver)

  override fun playBook(id: BookId): Intent {
    return intent(WidgetButtonReceiver.Action.PlayBook).putExtra(BOOK_ID_KEY, id.value)
  }

  private fun intent(action: WidgetButtonReceiver.Action): Intent {
    return Intent(WIDGET_ACTION)
      .setComponent(ComponentName(context, WidgetButtonReceiver::class.java))
      .putExtra(ACTION_KEY, action.name)
  }
}

private const val ACTION_KEY = "action"
private const val BOOK_ID_KEY = "bookId"
private const val WIDGET_ACTION = "voice.WidgetAction"
