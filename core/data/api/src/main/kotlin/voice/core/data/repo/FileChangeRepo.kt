package voice.core.data.repo

import voice.core.data.BookContent
import voice.core.data.BookPosition
import voice.core.data.Chapter
import voice.core.data.ChapterId

public fun interface FileChangeRepo {
  public suspend fun replace(
    previous: BookContent,
    files: List<Chapter>,
    remap: (ChapterId, Long) -> BookPosition?,
    update: (BookContent) -> BookContent?,
  ): Boolean
}
