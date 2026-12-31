package voice.core.playback

fun interface RssEpisodeUrls {
  suspend fun episodeUrl(id: String): String?
}
