package voice.core.freebooks

internal class FeedEpisode(
  val title: String,
  val file: String = title,
  val season: Int? = null,
  val number: Int? = null,
  val type: String? = null,
  val published: String? = "Tue, 01 Dec 2026 05:00:00 GMT",
  val duration: String? = "600",
  val guid: String? = file,
)

internal fun feed(
  vararg episodes: FeedEpisode,
  explicit: String? = "no",
): String {
  val items =
    episodes.joinToString("\n") { episode ->
      listOfNotNull(
          "<title>${episode.title}</title>",
          "<description>What happens in ${episode.title}.</description>",
          """<enclosure url="https://host.test/${episode.file}.mp3" length="1000" type="audio/mpeg"/>""",
          episode.guid?.let { "<guid>$it</guid>" },
          episode.published?.let { "<pubDate>$it</pubDate>" },
          episode.duration?.let { "<itunes:duration>$it</itunes:duration>" },
          episode.season?.let { "<itunes:season>$it</itunes:season>" },
          episode.number?.let { "<itunes:episode>$it</itunes:episode>" },
          episode.type?.let { "<itunes:episodeType>$it</itunes:episodeType>" },
        )
        .joinToString(separator = "", prefix = "<item>", postfix = "</item>")
    }
  return """<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
  <channel>
    <title>Wolf 359</title>
    <description><![CDATA[<p>Life aboard a space station.</p>]]></description>
    <image><url>https://host.test/cover.jpg</url><title>Wolf 359</title></image>
    <itunes:type>serial</itunes:type>
    ${explicit?.let { "<itunes:explicit>$it</itunes:explicit>" }.orEmpty()}
    $items
  </channel>
</rss>"""
}

internal fun fullEpisodes(count: Int): Array<FeedEpisode> =
  // format: a feed lists its newest episode first
  (count downTo 1)
    .map { number ->
      FeedEpisode(
        title = "Episode $number",
        file = "$number",
        number = number,
        published = "Tue, %02d Dec 2026 05:00:00 GMT".format(number),
      )
    }
    .toTypedArray()

internal fun url(file: String) = "https://host.test/$file.mp3"
