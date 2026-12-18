package voice.core.freebooks

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.data.isFreeBook
import voice.core.data.repo.ListeningStatsRepo
import voice.core.data.store.CurrentBookStore
import voice.core.initializer.AppInitializer

private val MILESTONE = 30.minutes.inWholeMilliseconds

@ContributesIntoSet(AppScope::class)
@Inject
class FreeBookListeningTracker(
  private val analytics: Analytics,
  private val scope: CoroutineScope,
  private val currentBookStore: CurrentBookStore,
  private val listeningStatsRepo: ListeningStatsRepo,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    scope.launch {
      currentBookStore.data
        .map { id -> id?.takeIf { it.isFreeBook } }
        .distinctUntilChanged()
        // perf: the sessions change all the time during playback, so only a free book reads them
        .collectLatest { id ->
          if (id == null) return@collectLatest
          var before: Long? = null
          listeningStatsRepo.sessions().collect { sessions ->
            val now = sessions.filter { it.bookId == id }.sumOf { it.listenedMillis }
            val passed = before?.let { it < MILESTONE && MILESTONE <= now } == true
            before = now
            if (passed) {
              analytics.event("free_book_listened_30_min", mapOf("kind" to id.analyticsKind))
            }
          }
        }
    }
  }
}
