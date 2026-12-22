package voice.core.freebooks

import android.content.Context
import android.database.sqlite.SQLiteFullException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.audioSeriesIdentifier
import voice.core.data.fitIntoOneBook
import voice.core.data.repo.BookContentRepo
import voice.core.data.rssFeedId
import voice.core.strings.R as StringsR

@SingleIn(AppScope::class)
@Inject
class RssLibrary(
  private val context: Context,
  private val catalog: AudioSeriesCatalog,
  private val library: FreeBookLibrary,
  private val store: AudioSeriesStore,
  private val contents: BookContentRepo,
  private val updates: AudioSeriesRefresh,
  private val clock: Clock,
) {

  private val writes = Mutex()

  suspend fun preview(link: String): RssPreview {
    val url = link.rssFeedUrl() ?: return RssPreview.InvalidLink
    existing(url)?.let {
      return RssPreview.Existing(it)
    }
    return catalog.preview(url)
  }

  private suspend fun existing(url: String): BookId? {
    val stored = store.data.first()
    val matching = stored.filterValues { it.feedUrl.rssFeedUrl() == url }.keys
    if (matching.isEmpty()) return null
    return contents
      .all()
      .filter { book ->
        book.isActive &&
          (book.id.rssFeedId?.let { "rss/$it" } ?: book.id.audioSeriesIdentifier) in matching
      }
      .maxByOrNull { it.lastPlayedAt }
      ?.id
  }

  suspend fun add(feed: RssFeed, layout: RssLayout): BookId? = writes.withLock {
    existing(feed.url)?.let {
      return it
    }
    val id = Uuid.random().toString()
    val books = save(id, feed, layout, previous = null)
    return books.firstOrNull()?.book?.id
  }

  suspend fun refresh(bookId: BookId): Boolean {
    val id = bookId.rssFeedId ?: return false
    val before = store.data.first()["rss/$id"] ?: return false
    val result = catalog.preview(before.feedUrl) as? RssPreview.Ready ?: return false
    return writes.withLock {
      if (store.data.first()["rss/$id"] != before) return false
      update(id, result.feed, before)
    }
  }

  suspend fun replace(bookId: BookId, feed: RssFeed): Boolean = writes.withLock {
    val id = bookId.rssFeedId ?: return false
    val before = store.data.first()["rss/$id"] ?: return false
    if (existing(feed.url) != null) return false
    update(id, feed, before)
  }

  private suspend fun update(id: String, feed: RssFeed, before: StoredAudioSeries): Boolean {
    val layout = before.rss?.layout ?: return false
    return save(id, feed, layout, before).isNotEmpty()
  }

  private suspend fun save(
    id: String,
    feed: RssFeed,
    layout: RssLayout,
    previous: StoredAudioSeries?,
  ): List<FreeBookDetail> {
    val old = previous?.rss?.urls.orEmpty()
    val byUrl = old.entries.associate { it.value to it.key }
    val guids = feed.episodes.guidByUrl()
    val incoming = feed.episodes.mapTo(mutableSetOf()) { it.url }
    val moved =
      previous
        ?.movedEpisodes(guids)
        .orEmpty()
        .entries
        .filter { it.key.value !in incoming }
        .associate { it.value.value to it.key.value }
    val urls = old.toMutableMap()
    // guard: private addresses change and different subscriptions can use the same media URL
    val chapters =
      feed.episodes.associate { episode ->
        val url = episode.url
        val key = byUrl[url] ?: byUrl[moved[url]] ?: "rss://$id/" + Uuid.random()
        urls[key] = url
        url to episode.copy(url = key, guid = null)
      }
    if (previous != null && previous.feedUrl != feed.url && chapters.values.none { it.url in old })
      return emptyList()
    val books = feed.books(id, layout, chapters)
    val existing = contents.all().filter { it.id.rssFeedId == id }.associateBy { it.id }
    val known = existing.values.flatMap { it.chapters }.toSet()
    val additions = books.mapNotNull { detail ->
      val added = detail.chapters.filter { ChapterId(it.url) !in known }
      if (added.isEmpty()) null else detail.copy(chapters = added)
    }
    for (book in additions) {
      val chapters =
        existing[book.book.id]?.chapters.orEmpty() + book.chapters.map { ChapterId(it.url) }
      if (!chapters.fitIntoOneBook()) return emptyList()
    }
    val stored =
      StoredAudioSeries(
        feed.url,
        feed.coverUrl.orEmpty(),
        clock.now().toEpochMilliseconds(),
        guidByUrl = (previous?.guidByUrl.orEmpty() - moved.values.toSet()) + guids,
        rss = StoredRss(feed.title, layout, urls),
      )
    try {
      store.updateData { it + ("rss/$id" to stored) }
      try {
        val (new, changed) = additions.partition { it.book.id !in existing }
        library.addBooks(new)
        for (book in changed) {
          if (!updates.update(book.book.id, book.chapters, catalogSeries = null)) return emptyList()
        }
      } catch (_: SQLiteFullException) {
        if (previous == null) store.updateData { it - "rss/$id" }
        return emptyList()
      }
    } catch (_: IOException) {
      return emptyList()
    }
    return books
  }

  private fun RssFeed.books(
    id: String,
    layout: RssLayout,
    chapters: Map<String, FreeBookChapter>,
  ): List<FreeBookDetail> = buildList {
    fun book(suffix: String, name: String, episodes: List<FreeBookChapter>) {
      val book = FreeBook("rss/$id/$suffix", name, author, url, coverUrl.orEmpty())
      add(FreeBookDetail(book, episodes))
    }
    for (group in groups(layout)) {
      val parts = group.episodes.map { chapters.getValue(it.url) }
      val season = group.season
      val seasonal = layout.bySeason && !layout.joined
      val name =
        if (seasonal && (season == null || group.title == title)) {
          val label =
            if (season == null) context.getString(StringsR.string.rss_no_season)
            else context.getString(StringsR.string.rss_season, season)
          "$title · $label"
        } else group.title
      if (group.split) {
        parts.forEachIndexed { index, episode ->
          book(
            episode.url.substringAfterLast('/'),
            group.episodeName(index),
            listOf(episode),
          )
        }
      } else {
        book(if (seasonal) season?.toString() ?: "other" else "all", name, parts)
      }
    }
  }
}
