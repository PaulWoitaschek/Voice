package voice.core.freebooks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.json.Json

class RssFeedTest {

  private val babylon =
    RssFeed(
      "https://example.org/podcast",
      "Babylon Berlin",
      "ARD",
      null,
      listOf("Der nasse Fisch" to 8, "Der stumme Tod" to 6, "Goldstein" to 4).flatMapIndexed {
        index,
        (name, count) ->
        (1..count).map { number ->
          FreeBookChapter(
            "https://example.org/$index/$number",
            "$name ($number/$count): Chapter $number",
            20.minutes,
            0,
            season = index + 1,
          )
        }
      },
    )
  private val initial = babylon.initialLayout()

  @Test
  fun `Babylon Berlin gives three books of eight, six and four chapters`() {
    val books = babylon.groups(initial)
    assertEquals(listOf(8, 6, 4), books.map { it.episodes.size })
    assertEquals(listOf("Der nasse Fisch", "Der stumme Tod", "Goldstein"), books.map { it.title })
    assertEquals(3, count(initial))
  }

  @Test
  fun `split Goldstein for six books and join it again for three`() {
    val layout = initial.toggle(3)
    assertEquals(6, count(layout))
    assertEquals(listOf(false, false, true), babylon.groups(layout).map { it.split })
    assertEquals(initial, layout.toggle(3))
    assertEquals(18, count(layout.toggle(1).toggle(2)))
  }

  @Test
  fun `join all and then restore the six books even after saving the layout`() {
    val six = initial.toggle(3)
    val joined = six.joinAll()
    assertEquals(1, count(joined))
    assertEquals(18, babylon.groups(joined).single().episodes.size)
    assertEquals(six, Json.decodeFromString<RssLayout>(Json.encodeToString(joined)).restore())
  }

  @Test
  fun `joining seasons preserves the order shown in the preview`() {
    val mixed =
      RssFeed(
        babylon.url,
        babylon.title,
        null,
        null,
        babylon.episodes.sortedByDescending { it.season },
      )
    val all = mixed.groups(mixed.initialLayout().joinAll()).single()
    assertEquals(babylon.episodes, all.episodes)
  }

  @Test
  fun `without complete season numbers one book splits into individual episodes`() {
    val mixed = babylon.episodes.toMutableList()
    mixed[0] = mixed[0].copy(season = null)
    val feed = RssFeed(babylon.url, babylon.title, null, null, mixed)
    val layout = feed.initialLayout()
    assertFalse(layout.bySeason)
    assertEquals(1, count(layout))
    assertEquals(18, count(layout.toggle(null)))
    assertEquals(
      listOf(8, 6, 4, 1),
      RssFeed(
          babylon.url,
          babylon.title,
          null,
          null,
          babylon.episodes + mixed.first(),
        )
        .groups(initial)
        .map { it.episodes.size },
    )
  }

  private fun count(layout: RssLayout) =
    babylon.groups(layout).sumOf { if (it.split) it.episodes.size else 1 }
}
