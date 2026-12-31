package voice.core.freebooks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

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
      serial = false,
    )

  @Test
  fun `Babylon Berlin gives three books of eight, six and four chapters`() {
    val books = babylon.stories(emptySet())
    assertEquals(listOf(8, 6, 4), books.map { it.episodes.size })
    assertEquals(listOf("Der nasse Fisch", "Der stumme Tod", "Goldstein"), books.map { it.title })
    assertEquals(listOf(1, 2, 3), books.map { it.season })
    assertEquals(setOf("Babylon Berlin"), books.map { it.series }.toSet())
  }

  @Test
  fun `the four parts of Trolle nach Island stay in listening order and keep their subtitles`() {
    val episodes =
      chapters(
        "Trolle nach Island (4/4): Das Gericht der Vier",
        "Trolle nach Island (2/4): Der Drache erwacht",
        "Trolle nach Island (3/4): Die Bibliothek in den Felsen",
        "Trolle nach Island (1/4): Reise in die Mitternachtssonne",
        "Trolle nach Irland (2/2): Elfenball",
        "Trolle nach Irland (1/2): Per Anhalter",
        "Hörtipp: Ein anderes Hörspiel",
      )
    val stories = collection(episodes).stories(emptySet())
    assertEquals(3, stories.size)
    val island = stories.single { it.title == "Trolle nach Island" }
    assertEquals(listOf(3, 1, 2, 0).map { episodes[it] }, island.episodes)
    assertNull(island.series)
    assertNull(island.season)
  }

  @Test
  fun `a part number can follow the chapter title or the story title`() {
    val episodes =
      chapters(
        "Schwarze Häuser. Albtraum auf der Insel (1/2) | Krimi",
        "Schwarze Häuser. Mutige Mädchen (2/2) | Krimi",
        "Florentine Blix. Geheimakte Flaschenpost (1/2) | Krimi",
        "Florentine Blix. Geheimakte Flaschenpost (2/2) | Krimi",
      )
    assertEquals(
      setOf("Schwarze Häuser", "Florentine Blix. Geheimakte Flaschenpost"),
      collection(episodes).stories(emptySet()).map { it.title }.toSet(),
    )
  }

  @Test
  fun `part numbers can start over for each story in one tagged season`() {
    val episodes =
      chapters("A (1/2)", "A (2/2)", "B (1/3)", "B (2/3)", "B (3/3)").map { it.copy(season = 2) }
    val story = collection(episodes).stories(emptySet()).single()
    assertEquals(RssStory("Collection", episodes, "Collection", 2), story)
  }

  @Test
  fun `a missing episode tag does not add another recording to the season`() {
    val episodes = chapters("Mia (1/2)", "Mia (1/2)").map { it.copy(season = 1) }
    val saved = episodes.first().copy(number = 1)
    val other = episodes.last()
    val stories = collection(listOf(other, saved)).stories(setOf(saved.url))
    assertEquals(listOf(saved), stories.single { it.season == 1 }.episodes)
    assertEquals(listOf(other), stories.single { it.season == null }.episodes)
  }

  @Test
  fun `chapter subtitles do not change the order within a season`() {
    val episodes =
      chapters("The Raven. End (2/2)", "The Raven. Start (1/2)").map { it.copy(season = 1) }
    assertEquals(episodes.reversed(), collection(episodes).stories(emptySet()).single().episodes)
  }

  @Test
  fun `a single word can be the story title before chapter subtitles`() {
    val episodes = chapters("Dracula. Arrival (1/2)", "Dracula. Escape (2/2)")
    assertEquals(RssStory("Dracula", episodes), collection(episodes).stories(emptySet()).single())
  }

  @Test
  fun `two complete stories can share the name before a period`() {
    val episodes =
      chapters(
        "Florentine Blix. A (1/2)",
        "Florentine Blix. B (2/2)",
        "Florentine Blix. B (1/2)",
        "Florentine Blix. A (2/2)",
      )
    val stories = collection(episodes).stories(emptySet())
    assertEquals(
      listOf(
        RssStory("Florentine Blix. A", listOf(episodes[0], episodes[3])),
        RssStory("Florentine Blix. B", listOf(episodes[2], episodes[1])),
      ),
      stories,
    )
  }

  @Test
  fun `a lone part with a longer title cannot break a complete story`() {
    val episodes =
      chapters("Florentine Blix (1/2)", "Florentine Blix (2/2)", "Florentine Blix. A (1/2)")
    val stories = collection(episodes).stories(emptySet())
    assertEquals(episodes.take(2), stories.single { it.title == "Florentine Blix" }.episodes)
    assertEquals(episodes.takeLast(1), stories.single { it.title.endsWith("(1/2)") }.episodes)
  }

  @Test
  fun `a shared abbreviation does not join unrelated parts`() {
    val episodes = chapters("Dr. Siri (2/2)", "Dr. Caligari (1/2)")
    assertEquals(episodes, collection(episodes).stories(emptySet()).map { it.episodes.single() })
  }

  @Test
  fun `an unfinished serial novel already groups its published chapters`() {
    val episodes = chapters("The Raven (2/10)", "The Raven (1/10)")
    val novel = RssFeed(babylon.url, "The Raven", null, null, episodes, serial = true)
    assertEquals(RssStory("The Raven", episodes.reversed()), novel.stories(emptySet()).single())
    assertEquals(2, collection(episodes).stories(emptySet()).size)
  }

  @Test
  fun `Mia Meilenstein has two seasons even though the numbers only appear in the titles`() {
    val mia =
      ((1..6).map { "Mia Meilenstein (S01F0$it): Chapter $it" } +
          (1..3).map { "Mia Meilenstein (S02F0$it): Chapter $it" })
        .toTypedArray()
    val episodes = chapters(*mia)
    val stories =
      collection(episodes.reversed() + chapters("Other series (S01E01): Chapter 1", "Other story"))
        .stories(emptySet())
    assertEquals(4, stories.size)
    assertEquals(
      listOf(
        RssStory("Mia Meilenstein", episodes.take(6), "Mia Meilenstein", 1),
        RssStory("Mia Meilenstein", episodes.takeLast(3), "Mia Meilenstein", 2),
      ),
      stories.filter { it.series == "Mia Meilenstein" },
    )
  }

  @Test
  fun `two recordings of part one stay available for the listener to choose`() {
    val episodes = chapters("Dracula (1/2)", "Dracula (1/2)", "Dracula (2/2)")
    val stories = collection(episodes).stories(emptySet())
    assertEquals(episodes.toSet(), stories.map { it.episodes.single() }.toSet())
  }

  @Test
  fun `Erdsee follows episode numbers and keeps the introduction separate`() {
    val episodes = chapters("Second", "First", "Introduction")
    val first = episodes[1].copy(season = 1, number = 1)
    val second = episodes[0].copy(season = 1, number = 2)
    val stories =
      RssFeed(
          babylon.url,
          "Erdsee",
          null,
          null,
          listOf(second, first, episodes[2]),
          serial = true,
        )
        .stories(emptySet())
    assertEquals(RssStory("Erdsee", listOf(first, second), "Erdsee", 1), stories.first())
    assertEquals(RssStory("Introduction", episodes.takeLast(1)), stories.last())
  }

  @Test
  fun `a serial novel plays its numbered chapters in order without dates`() {
    val chapters =
      (1..44).map {
        FreeBookChapter(url("$it"), "Jane Eyre, Folge $it", 20.minutes, 0, number = it)
      }
    val feed = RssFeed(babylon.url, "Jane Eyre", null, null, chapters.reversed(), serial = true)
    assertEquals(RssStory("Jane Eyre", chapters), feed.stories(emptySet()).single())
  }

  private fun collection(episodes: List<FreeBookChapter>) =
    RssFeed(babylon.url, "Collection", null, null, episodes, serial = false)

  private fun chapters(vararg names: String) = names.mapIndexed { index, name ->
    FreeBookChapter(url("$index"), name, 20.minutes, 0)
  }
}
