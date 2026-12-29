package voice.core.audiobookshelf.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import voice.core.audiobookshelf.api.AbsAudioFile
import voice.core.audiobookshelf.api.AbsAudioFileMetadata
import voice.core.audiobookshelf.api.AbsBookMedia
import voice.core.audiobookshelf.api.AbsBookMetadata
import voice.core.audiobookshelf.api.AbsChapter
import voice.core.audiobookshelf.api.AbsFileMetadata
import voice.core.audiobookshelf.api.AbsLibraryItem
import voice.core.audiobookshelf.api.AbsSeries
import voice.core.audiobookshelf.api.AbsTrack
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.chapterId
import voice.core.audiobookshelf.testAccount
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookPosition
import voice.core.data.ChapterMark
import voice.core.data.CustomMetadata

class BookMappingTest {

  @Test
  fun `short opening clips do not take chapters from the main file`() {
    val item =
      item(
        tracks =
          listOf(
            track(1, 0.0, 1.0, "a.mp3"),
            track(2, 1.0, 1.0, "b.mp3"),
            track(3, 2.0, 600.0, "c.mp3"),
          ),
        chapters =
          listOf(
            AbsChapter(0.0, 3.5, "Intro"),
            AbsChapter(3.5, 6.0, "First"),
            AbsChapter(6.0, 602.0, "Second"),
          ),
      )

    assertEquals(
      listOf(0L, 1_500L, 4_000L),
      item.chapters(testAccount)!!.last().chapterMarks.map { it.startMs },
    )
  }

  @Test
  fun `small differences in file length do not split chapters as they add up`() {
    val tracks = List(507) { track(it + 1, it * 179.963, 179.963, "$it.mp3") }
    val chapters = List(507) { AbsChapter(it * 180.0, (it + 1) * 180.0, "Chapter $it") }

    val files = item(tracks = tracks, chapters = chapters).chapters(testAccount)!!

    assertEquals(507, files.sumOf { it.chapterMarks.size })
    files.forEachIndexed { index, file ->
      assertEquals(listOf(ChapterMark("Chapter $index", 0, 179_962)), file.chapterMarks)
    }
  }

  @Test
  fun `a chapter that starts a few seconds late still starts with its file`() {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
        chapters = listOf(AbsChapter(0.0, 62.5, "First"), AbsChapter(62.5, 120.0, "Second")),
      )

    assertEquals(
      listOf(ChapterMark("Second", 0, 59_999)),
      item.chapters(testAccount)!![1].chapterMarks,
    )
  }

  @Test
  fun `a chapter per file names each file after its chapter`() {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 54.0, "01.mp3"), track(2, 54.0, 51.0, "02.mp3")),
        chapters = listOf(AbsChapter(0.0, 54.0, "Kapitel 1"), AbsChapter(54.0, 105.0, "Kapitel 2")),
      )

    val chapters = item.chapters(testAccount)!!

    assertEquals(listOf("Kapitel 1", "Kapitel 2"), chapters.map { it.name })
    assertEquals(listOf(54_000L, 51_000L), chapters.map { it.duration })
    assertEquals(listOf(ChapterMark("Kapitel 1", 0, 53_999)), chapters.first().chapterMarks)
  }

  @Test
  fun `a single file gets the chapters of the book as its marks`() {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 107.4, "Das Kapitelbuch.m4b")),
        chapters =
          listOf(
            AbsChapter(0.0, 28.44, "Teil 1"),
            AbsChapter(28.44, 55.07, "Teil 2"),
            AbsChapter(55.07, 80.82, "Teil 3"),
            AbsChapter(80.82, 107.4, "Teil 4"),
          ),
      )

    val chapter = item.chapters(testAccount)!!.single()

    assertEquals("Das Kapitelbuch", chapter.name)
    assertEquals(
      listOf("Teil 1", "Teil 2", "Teil 3", "Teil 4"),
      chapter.chapterMarks.map { it.name },
    )
    assertEquals(listOf(0L, 28_440L, 55_070L, 80_820L), chapter.chapterMarks.map { it.startMs })
  }

  @Test
  fun `a chapter running into the next file goes on at its start`() {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
        chapters = listOf(AbsChapter(0.0, 90.0, "Long one"), AbsChapter(90.0, 120.0, "Short one")),
      )

    val second = item.chapters(testAccount)!![1]

    assertEquals(listOf("Long one", "Short one"), second.chapterMarks.map { it.name })
    assertEquals(listOf(0L, 30_000L), second.chapterMarks.map { it.startMs })
  }

  @Test
  fun `the tracks keep their order and become stable ids`() {
    val b = track(2, 10.0, 10.0, "b.mp3")
    val a = track(1, 0.0, 10.0, "a.mp3")
    val item =
      item(tracks = listOf(b, a), audioFiles = listOf(audioFile(b, "22"), audioFile(a, "11")))

    assertEquals(
      listOf(
        testAccount.chapterId("item", trackIndex = 1, ino = "11"),
        testAccount.chapterId("item", trackIndex = 2, ino = "22"),
      ),
      item.chapters(testAccount)!!.map { it.id },
    )
  }

  @Test
  fun `a book whose tracks have no ino shows with the file ids of its audio files`() {
    val file = """{"filename":"a.mp3","path":"/Books/Book/a.mp3","size":1}"""
    val item =
      audiobookshelfJson.decodeFromString<AbsLibraryItem>(
        """
        {"id":"7","libraryId":"1","mediaType":"book","media":{"metadata":{"title":"Book"},
        "audioFiles":[{"index":1,"ino":"88","metadata":$file}],
        "tracks":[{"index":1,"startOffset":0,"duration":60,"contentUrl":"/api/items/7/file/88",
        "metadata":$file}]}}
        """,
      )

    assertEquals(
      listOf(testAccount.chapterId("7", trackIndex = 1, ino = "88")),
      item.chapters(testAccount)?.map { it.id },
    )
  }

  @Test
  fun `a track takes the file id of the audio file at its path`() {
    val track = track(1, 0.0, 10.0, "a.mp3")
    val excluded = AbsAudioFile(ino = "1", AbsAudioFileMetadata(path = "/books/Book/x.mp3"))
    val item = item(tracks = listOf(track), audioFiles = listOf(excluded, audioFile(track, "4711")))

    assertEquals(
      listOf(testAccount.chapterId("item", trackIndex = 1, ino = "4711")),
      item.chapters(testAccount)?.map { it.id },
    )
  }

  @Test
  fun `a track without an audio file at its path leaves the book out`() {
    val item = item(tracks = listOf(track(1, 0.0, 10.0, "a.mp3")), audioFiles = emptyList())

    assertNull(item.chapters(testAccount))
  }

  @Test
  fun `a book in several series keeps showing the one it showed`() {
    val tracks = listOf(track(1, 0.0, 10.0, "a.mp3"))
    val series = listOf(AbsSeries("Space Operas", "4"), AbsSeries("The Expanse", "1"))
    val item =
      item(tracks = tracks, metadata = AbsBookMetadata(title = "Leviathan Wakes", series = series))
    val existing = item.toBookContent(testAccount, item.chapters(testAccount)!!, existing = null)

    val shown = existing.copy(metadata = existing.metadata.copy(series = "The Expanse", part = "1"))
    val gone = existing.copy(metadata = existing.metadata.copy(series = "Expanse", part = "1"))
    val otherCase =
      existing.copy(metadata = existing.metadata.copy(series = "the expanse", part = "1"))

    assertEquals("Space Operas", existing.metadata.series)
    assertEquals(
      "1",
      item.toBookContent(testAccount, item.chapters(testAccount)!!, shown).metadata.part,
    )
    assertEquals(
      "The Expanse",
      item.toBookContent(testAccount, item.chapters(testAccount)!!, shown).metadata.series,
    )
    assertEquals(
      "Space Operas",
      item.toBookContent(testAccount, item.chapters(testAccount)!!, gone).metadata.series,
    )
    assertEquals(
      "The Expanse",
      item.toBookContent(testAccount, item.chapters(testAccount)!!, otherCase).metadata.series,
    )
  }

  @Test
  fun `the book takes the metadata of the server`() {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 10.0, "a.mp3")),
        metadata =
          AbsBookMetadata(
            title = "Title",
            authorName = "Author",
            narratorName = "",
            series = listOf(AbsSeries("Series", "2")),
            genres = listOf("Fantasy", "Adventure"),
          ),
      )

    val content = item.toBookContent(testAccount, item.chapters(testAccount)!!, existing = null)

    assertEquals("Title", content.metadata.name)
    assertEquals("Author", content.metadata.author)
    assertEquals(null, content.metadata.narrator)
    assertEquals("Series", content.metadata.series)
    assertEquals("2", content.metadata.part)
    assertEquals("Fantasy, Adventure", content.metadata.genre)
    assertEquals(Instant.fromEpochMilliseconds(1_000), content.addedAt)
    assertEquals("library", content.serverLibraryId)
  }

  @Test
  fun `a finished book reopens at the first track the server appends`() {
    val tracks = listOf(track(1, 0.0, 10.0, "a.mp3"), track(2, 10.0, 10.0, "b.mp3"))
    val before = item(tracks)
    val chapters = before.chapters(testAccount)!!
    val existing =
      before
        .toBookContent(testAccount, chapters, existing = null)
        .copy(
          currentChapter = chapters[1].id,
          positionInChapter = 4_000,
          status = BookCategory.FINISHED,
          playbackSpeed = 1.5F,
          lastPlayedAt = Instant.fromEpochMilliseconds(5_000),
          markedCompletedAt = Instant.fromEpochMilliseconds(6_000),
          startedBeforeMark = true,
        )

    val replacement =
      item(
        tracks = tracks + listOf(track(3, 20.0, 25.0, "c.mp3"), track(4, 45.0, 15.0, "d.mp3")),
        metadata = AbsBookMetadata(title = "Renamed"),
      )
    val files = replacement.chapters(testAccount)!!
    val updated = replacement.toBookContent(testAccount, files, existing, chapters)

    assertEquals("Renamed", updated.metadata.name)
    assertEquals(files[2].id, updated.currentChapter)
    assertEquals(0, updated.positionInChapter)
    assertEquals(20_000L, Book(updated, files, CustomMetadata(updated.id)).position)
    assertEquals(BookCategory.CURRENT, updated.status)
    assertEquals(1.5F, updated.playbackSpeed)
    assertEquals(Instant.fromEpochMilliseconds(5_000), updated.lastPlayedAt)
    assertEquals(Instant.fromEpochMilliseconds(6_000), updated.markedCompletedAt)
    assertEquals(true, updated.startedBeforeMark)
  }

  @Test
  fun `replacing a finished book with a longer edition keeps it finished`() {
    val before = item(tracks = listOf(track(1, 0.0, 10.0, "a.mp3")))
    val chapters = before.chapters(testAccount)!!
    val existing =
      before
        .toBookContent(testAccount, chapters, existing = null)
        .copy(status = BookCategory.FINISHED)
    val tracks = listOf(track(1, 0.0, 20.0, "b.mp3"), track(2, 20.0, 25.0, "c.mp3"))
    val after = item(tracks, audioFiles = tracks.map { audioFile(it, "new${it.index}") })
    val files = after.chapters(testAccount)!!

    val updated = after.toBookContent(testAccount, files, existing, chapters)

    assertEquals(BookCategory.FINISHED, updated.status)
    assertEquals(45_000L, Book(updated, files, CustomMetadata(updated.id)).position)
  }

  @Test
  fun `files replaced on the server keep the place in the book`() {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")))
    val previousChapters = before.chapters(testAccount)!!
    val existing =
      before
        .toBookContent(testAccount, previousChapters, existing = null)
        .copy(
          currentChapter = previousChapters[1].id,
          positionInChapter = 10_000,
          status = BookCategory.CURRENT,
        )
    val merged = track(1, 0.0, 120.0, "book.m4b")
    val after = item(tracks = listOf(merged), audioFiles = listOf(audioFile(merged, "merged")))
    val chapters = after.chapters(testAccount)!!

    val updated = after.toBookContent(testAccount, chapters, existing, previousChapters)

    assertEquals(chapters.single().id, updated.currentChapter)
    assertEquals(70_000, updated.positionInChapter)
  }

  @Test
  fun `a different length of the first file keeps the time in the book even with the same files`() {
    val before = item(tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")))
    val old = before.chapters(testAccount)!!
    val existing =
      before
        .toBookContent(testAccount, old, existing = null)
        .copy(currentChapter = old[1].id, positionInChapter = 10_000, status = BookCategory.CURRENT)
    val after = item(tracks = listOf(track(1, 0.0, 80.0, "a.mp3"), track(2, 80.0, 40.0, "b.mp3")))
    val chapters = after.chapters(testAccount)!!

    val updated = after.toBookContent(testAccount, chapters, existing, old)

    assertEquals(chapters.first().id, updated.currentChapter)
    assertEquals(70_000, updated.positionInChapter)
  }

  @Test
  fun `a position in the book points into the right file`() {
    val item = item(tracks = listOf(track(1, 0.0, 54.0, "a.mp3"), track(2, 54.0, 51.0, "b.mp3")))
    val chapters = item.chapters(testAccount)!!
    val content = item.toBookContent(testAccount, chapters, existing = null)
    val book = Book(content, chapters, CustomMetadata(content.id))

    assertEquals(BookPosition(chapters[1].id, 26_000), book.positionAt(80_000))
    assertEquals(BookPosition(chapters[0].id, 0), book.positionAt(-5))
    assertEquals(BookPosition(chapters[1].id, 51_000), book.positionAt(1_000_000))
  }

  @Test
  fun `shorter files do not finish a book`() {
    val item = item(tracks = listOf(track(1, 0.0, 100.0, "a.mp3")))
    val chapters = item.chapters(testAccount)!!
    val content = item.toBookContent(testAccount, chapters, existing = null)
    val started = content.copy(positionInChapter = 92_000, status = BookCategory.CURRENT)

    val shorter = chapters.map { it.copy(duration = 80_000) }
    val updated = item.toBookContent(testAccount, shorter, started, chapters)

    assertEquals(BookCategory.NOT_STARTED, content.status)
    assertEquals(80_000L, updated.positionInChapter)
    assertEquals(BookCategory.CURRENT, updated.status)
  }
}

internal fun item(
  tracks: List<AbsTrack>,
  chapters: List<AbsChapter> = emptyList(),
  metadata: AbsBookMetadata = AbsBookMetadata(title = "Book"),
  id: String = "item",
  updatedAt: Long = 2_000,
  audioFiles: List<AbsAudioFile> = tracks.map { audioFile(it, "ino${it.index}") },
) =
  AbsLibraryItem(
    id = id,
    libraryId = "library",
    mediaType = "book",
    addedAt = 1_000,
    updatedAt = updatedAt,
    media =
      AbsBookMedia(
        metadata = metadata,
        duration = tracks.sumOf { it.duration ?: 0.0 },
        numTracks = tracks.size,
        audioFiles = audioFiles,
        tracks = tracks,
        chapters = chapters,
      ),
  )

internal fun track(
  index: Int,
  startOffset: Double,
  duration: Double,
  fileName: String,
) =
  AbsTrack(
    index = index,
    startOffset = startOffset,
    duration = duration,
    metadata = AbsFileMetadata(filename = fileName, path = "/books/Book/$fileName", size = 1_000),
  )

internal fun audioFile(
  track: AbsTrack,
  ino: String,
) = AbsAudioFile(ino = ino, metadata = AbsAudioFileMetadata(track.metadata?.path))
