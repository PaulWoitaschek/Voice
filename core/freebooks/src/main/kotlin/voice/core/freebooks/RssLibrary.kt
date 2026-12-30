package voice.core.freebooks

import android.content.Context
import android.database.sqlite.SQLiteFullException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import voice.core.data.BookContent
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
    val matching = store.data.first().filterValues { it.feedUrl.rssFeedUrl() == url }.keys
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

  suspend fun sources(): List<RssSource> = library.savedFeeds.first()

  suspend fun catalog(id: String): RssCatalog? {
    val stored = store.data.first()["rss/$id"] ?: return null
    val rss = stored.rss ?: return null
    val books =
      contents.all().filter { it.id.rssFeedId == id }.mapNotNull { library.rssBook(it.id) }
    val episodes =
      rss.displayEpisodes().ifEmpty {
        books
          .flatMap { it.chapters }
          .map {
            FreeBookChapter(
              it.id.value,
              it.name?.rssLabel().orEmpty(),
              it.duration.milliseconds,
              it.fileSize,
            )
          }
      }
    val feed =
      RssFeed(
        stored.feedUrl,
        rss.displayTitle,
        rss.displayAuthor,
        stored.coverUrl,
        episodes,
        rss.serial,
      )
    return RssCatalog(
      feed,
      id,
      books.associate { it.id to (it.name.rssLabel() ?: feed.title) },
      buildMap {
        for (book in books) for (chapter in book.chapters) put(chapter.id.value, book.id)
      },
      rss.displayFollows(),
      books.filter { it.custom.hidden }.mapTo(mutableSetOf()) { it.id },
      books.mapNotNull { book -> book.content.season(rss)?.let { it to book.id } }.toMap(),
    )
  }

  suspend fun show(id: BookId) {
    if (id.rssFeedId != null) library.show(id)
  }

  suspend fun save(catalog: RssCatalog, choice: RssChoice): List<BookId> = writes.withLock {
    val feed = catalog.feed
    val id = catalog.sourceId ?: Uuid.random().toString()
    val previous = store.data.first()["rss/$id"]
    if (catalog.sourceId == null) {
      existing(feed.url)?.let {
        return listOf(it)
      }
    } else if (previous?.rss == null || previous.feedUrl != feed.url) return emptyList()
    val stored = previous ?: snapshot(id, feed, null)
    val rss = stored.rss ?: return emptyList()
    val episodes = rss.displayEpisodes().ifEmpty { feed.episodes }
    if (episodes.size != feed.episodes.size || previous != null && episodes != feed.episodes)
      return emptyList()
    val byUrl = feed.episodes.mapIndexed { i, part -> part.url to episodes[i] }.toMap()
    val stories = feed.stories(catalog.owners.keys)
    val scope = choice.scope
    val selected =
      when {
        scope != null -> stories.filter(scope::includes)
        choice.episodes.isEmpty() -> return emptyList()
        else -> {
          val title =
            choice.title ?: stories.find { it.episodes == choice.episodes }?.title ?: feed.title
          listOf(RssStory(title, choice.episodes))
        }
      }
    val books = selected.map { story ->
      story.copy(episodes = story.episodes.map { byUrl[it.url] ?: return emptyList() })
    }
    val updated = stored.copy(rss = rss.copy(follows = choice.update(rss.displayFollows())))
    return apply(id, updated, books, choice.appendTo)?.ids.orEmpty()
  }

  suspend fun refresh(id: String): RssChanges? {
    val before = store.data.first()["rss/$id"] ?: return null
    val result = catalog.preview(before.feedUrl) as? RssPreview.Ready ?: return null
    return writes.withLock {
      if (store.data.first()["rss/$id"] != before) return null
      update(id, result.feed, before)
    }
  }

  suspend fun replace(id: String, feed: RssFeed): Boolean = writes.withLock {
    val before = store.data.first()["rss/$id"] ?: return false
    if (existing(feed.url) != null) return false
    update(id, feed, before) != null
  }

  private suspend fun ownedEpisodes(id: String): Set<String> =
    contents
      .all()
      .filter { it.id.rssFeedId == id }
      .flatMap { it.chapters }
      .mapTo(mutableSetOf()) { it.value }

  private suspend fun update(id: String, feed: RssFeed, before: StoredAudioSeries): RssChanges? {
    val old = before.rss ?: return null
    val fresh = snapshot(id, feed, before)
    val current = requireNotNull(fresh.rss)
    val incoming = current.episodes.mapTo(mutableSetOf()) { it.url }
    if (before.feedUrl != feed.url && incoming.none { it in old.urls }) return null
    // guard: an alternate recording can take the number of a saved episode the host dropped
    val owned = ownedEpisodes(id)
    val missing = old.episodes.filter { it.url !in incoming && it.url in owned }
    val rss = current.copy(episodes = current.episodes + missing)
    val stored = fresh.copy(rss = rss)
    val stories =
      RssFeed(feed.url, feed.title, feed.author, feed.coverUrl, rss.episodes, feed.serial)
        .stories(owned)
    val (followed, remaining) =
      stories.partition { story -> rss.follows.any { it.includes(story) } }
    val result = apply(id, stored, followed, null) ?: return null
    val available = remaining.count { story -> story.episodes.all { it.url !in old.urls } }
    return RssChanges(result.appended, result.created, available)
  }

  private fun snapshot(id: String, feed: RssFeed, previous: StoredAudioSeries?): StoredAudioSeries {
    val urls = previous?.rss?.urls.orEmpty().toMutableMap()
    val byUrl = urls.entries.associate { it.value to it.key }
    val guids = feed.episodes.guidByUrl()
    val incoming = feed.episodes.mapTo(mutableSetOf()) { it.url }
    val moved =
      previous
        ?.movedEpisodes(guids)
        .orEmpty()
        .entries
        .filter { it.key.value !in incoming }
        .associate { it.value.value to it.key.value }
    // guard: private addresses change and different subscriptions can use the same media URL
    val chapters =
      feed.episodes.map { episode ->
        val url = episode.url
        val key = byUrl[url] ?: byUrl[moved[url]] ?: "rss://$id/" + Uuid.random()
        urls[key] = url
        episode.copy(url = key, guid = null)
      }
    return StoredAudioSeries(
      feed.url,
      feed.coverUrl.orEmpty(),
      clock.now().toEpochMilliseconds(),
      guidByUrl = (previous?.guidByUrl.orEmpty() - moved.values.toSet()) + guids,
      rss =
        StoredRss(
          feed.title,
          urls,
          feed.author,
          feed.serial,
          chapters,
          previous?.rss?.follows.orEmpty(),
        ),
    )
  }

  private data class Result(val ids: List<BookId>, val appended: Int, val created: Int)

  private suspend fun apply(
    id: String,
    stored: StoredAudioSeries,
    stories: List<RssStory>,
    appendTo: BookId?,
  ): Result? {
    val rss = requireNotNull(stored.rss)
    val books = contents.all().filter { it.id.rssFeedId == id }.associateBy { it.id }
    if (appendTo != null && appendTo !in books) return null
    val owners = buildMap {
      for (book in books.values) for (chapter in book.chapters) put(chapter.value, book.id)
    }
    val seasons = mutableMapOf<BookId, RssFollow>()
    val new = mutableListOf<FreeBookDetail>()
    val additions = mutableMapOf<BookId, List<FreeBookChapter>>()
    val ids = mutableSetOf<BookId>()
    for (story in stories) {
      val season = story.season
      val series = story.series
      val scope = if (season != null && series != null) RssFollow(series, season) else null
      val target = appendTo ?: scope?.let { books.values.find { it.season(rss) == scope }?.id }
      val parts = story.episodes.distinctBy { it.url }.filter { it.url !in owners }
      if (parts.isEmpty()) {
        target?.let { ids.add(it) } ?: story.episodes.mapNotNullTo(ids) { owners[it.url] }
        continue
      }
      val chapters = books[target]?.chapters.orEmpty() + parts.map { ChapterId(it.url) }
      if (!chapters.fitIntoOneBook()) return null
      if (target != null) {
        additions[target] = parts
        ids.add(target)
      } else {
        val name =
          if (season != null && story.title == series) {
            "$series · " + context.getString(StringsR.string.rss_season, season)
          } else story.title
        val book =
          FreeBook(
            "rss/$id/" + Uuid.random(),
            name,
            rss.displayAuthor,
            stored.feedUrl,
            stored.coverUrl,
          )
        if (scope != null) seasons[book.id] = scope
        new.add(FreeBookDetail(book, parts))
        ids.add(book.id)
      }
    }
    if (books.isEmpty() && new.isEmpty()) return null
    val key = "rss/$id"
    val previous = store.data.first()[key]
    try {
      store.updateData { it + (key to stored) }
      var success = false
      try {
        library.addBooks(new, seasons)
        for ((bookId, chapters) in additions) {
          if (!updates.update(bookId, chapters, catalogSeries = null)) return null
        }
        success = true
      } finally {
        if (!success) {
          val restored = restoreSource(id, previous, stored)
          store.updateData { if (restored == null) it - key else it + (key to restored) }
        }
      }
    } catch (_: SQLiteFullException) {
      return null
    } catch (_: IOException) {
      return null
    }
    return Result(ids.toList(), additions.values.sumOf { it.size }, new.size)
  }

  // guard: a retry must recognize episodes saved before the next book failed
  private suspend fun restoreSource(
    id: String,
    previous: StoredAudioSeries?,
    attempted: StoredAudioSeries,
  ): StoredAudioSeries? {
    val prior = previous?.rss ?: return previous
    val current = requireNotNull(attempted.rss)
    val saved = ownedEpisodes(id)
    val parts = current.episodes.filter { it.url in saved && it.url !in prior.urls }
    if (parts.isEmpty()) return previous
    val urls = parts.associate { it.url to current.urls.getValue(it.url) }
    val guids = attempted.guidByUrl.filterKeys { it in urls.values }
    return previous.copy(
      guidByUrl = previous.guidByUrl + guids,
      rss = prior.copy(urls = prior.urls + urls, episodes = prior.episodes + parts),
    )
  }

  private fun StoredRss.displayEpisodes() = episodes.map { episode ->
    if ("://" in episode.name) episode.copy(name = "") else episode
  }

  private fun StoredRss.displayFollows() =
    follows.mapTo(mutableSetOf()) { it.copy(series = seriesName(it.series)) }

  private fun StoredRss.seriesName(series: String) = if (series == title) displayTitle else series

  private fun BookContent.season(rss: StoredRss): RssFollow? {
    val series = metadata.series ?: return null
    val part = metadata.part?.toIntOrNull() ?: return null
    return RssFollow(rss.seriesName(series), part)
  }
}
