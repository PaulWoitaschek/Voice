package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.Inject
import java.security.MessageDigest
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.flow.first
import voice.core.audiobookshelf.AudiobookshelfIds
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.data.ServerListeningSession
import voice.core.data.repo.ListeningStatsRepo

@Inject
internal class ListeningSessionSync(
  private val preferencesStore: PreferencesStore,
  private val stats: ListeningStatsRepo,
) {
  suspend fun sync(
    account: Account,
    api: AudiobookshelfApi,
    progress: List<AbsMediaProgress>,
  ) {
    val source =
      MessageDigest.getInstance("SHA-256")
        .digest("${account.serverUrl}\n${account.userId}".encodeToByteArray())
        .toHexString()
    val sessions = mutableListOf<ServerListeningSession>()
    val latest = System.currentTimeMillis() + 1.days.inWholeMilliseconds
    var page = 0
    do {
      val response = api.listeningSessions(page, itemsPerPage = 500)
      val deviceId = preferencesStore.data.first().deviceId
      for (session in response.sessions) {
        if (session.mediaType != "book" || session.episodeId != null) continue
        if (deviceId != null && session.deviceInfo?.deviceId == deviceId) continue
        val itemId = session.libraryItemId ?: "book:${session.bookId ?: session.id}"
        if (session.startedAt !in 1..latest) continue
        val listened = (session.timeListening * 1000).roundToLong()
        if (listened !in 1..7.days.inWholeMilliseconds) continue
        sessions +=
          ServerListeningSession(
            source = source,
            sessionId = session.id,
            bookId = AudiobookshelfIds.bookId(itemId),
            title = session.displayTitle.ifBlank { itemId },
            startedAtMillis = session.startedAt,
            listenedMillis = listened,
            finishedAtMillis = null,
          )
      }
      page++
    } while (page < response.numPages)

    // format: a book can finish on the server even when all its listening was local
    for (entry in progress) {
      val itemId = entry.libraryItemId ?: continue
      val finishedAt = entry.finishedAt ?: continue
      if (!entry.isFinished || entry.episodeId != null || finishedAt !in 1..latest) continue
      sessions +=
        ServerListeningSession(
          source = source,
          sessionId = "finish:$itemId",
          bookId = AudiobookshelfIds.bookId(itemId),
          title = "",
          startedAtMillis = finishedAt,
          listenedMillis = 0,
          finishedAtMillis = finishedAt,
        )
    }
    stats.saveServerSessions(source, sessions)
  }
}
