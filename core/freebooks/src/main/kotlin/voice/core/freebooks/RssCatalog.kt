package voice.core.freebooks

import kotlinx.serialization.Serializable
import voice.core.data.BookId

data class RssSource(val id: String, val title: String, val author: String?, val bookCount: Int)

data class RssCatalog(
  val feed: RssFeed,
  val sourceId: String? = null,
  val books: Map<BookId, String> = emptyMap(),
  val owners: Map<String, BookId> = emptyMap(),
  val follows: Set<RssFollow> = emptySet(),
  val hidden: Set<BookId> = emptySet(),
  val seasons: Map<RssFollow, BookId> = emptyMap(),
)

@Serializable
data class RssFollow(val series: String, val season: Int? = null) {
  internal fun includes(story: RssStory): Boolean =
    story.series == series && story.season != null && (season == null || season == story.season)
}

data class RssChoice(
  val episodes: List<FreeBookChapter>,
  val title: String? = null,
  val appendTo: BookId? = null,
  val scope: RssFollow? = null,
  val follow: Boolean = false,
) {
  internal fun update(follows: Set<RssFollow>): Set<RssFollow> {
    val scope = scope ?: return follows
    if (scope.season == null && !follow && scope !in follows) return follows
    val others =
      follows.filterTo(mutableSetOf()) {
        it.series != scope.series || (scope.season != null && scope.season != it.season)
      }
    if (follow && RssFollow(scope.series) !in others) others.add(scope)
    return others
  }
}

data class RssChanges(val chapters: Int, val seasons: Int, val stories: Int)
