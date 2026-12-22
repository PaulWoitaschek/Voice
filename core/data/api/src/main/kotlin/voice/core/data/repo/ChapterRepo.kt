package voice.core.data.repo

import voice.core.data.Chapter
import voice.core.data.ChapterId

public interface ChapterRepo {
  public suspend fun get(id: ChapterId): Chapter?

  public suspend fun get(ids: List<ChapterId>): List<Chapter>

  public suspend fun put(chapter: Chapter)

  public suspend fun put(chapters: List<Chapter>)
}
