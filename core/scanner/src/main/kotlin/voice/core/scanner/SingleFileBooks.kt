package voice.core.scanner

import voice.core.data.BookMetadata

// In a folder where Voice finds the books, a split book leaves many books from single files with
// the same album. So each of them is named after its own title, and the album is their series.

internal fun FoundBook.isFoundFile(): Boolean = folder != null && file.isFile

// "07" and "Track 01" name no book
internal fun String.isOwnTitle(): Boolean = isNotBlank() && !numberedTitle.matches(trim())

private val numberedTitle = Regex("""(?i)^(track|titel|title)?[\s._#-]*\d+$""")

// A book that was read before this rule is named after its album. Its title is stored, so it gets
// its own name without reading the file again.
internal fun BookMetadata.withOwnTitle(book: FoundBook): BookMetadata {
  val own = title?.takeIf { book.isFoundFile() && it.isOwnTitle() } ?: return this
  return if (name == album) copy(name = own) else this
}

// what tools write when they know no album
internal fun String.isSeriesAlbum(): Boolean = trim().lowercase() !in genericAlbums

private val genericAlbums =
  setOf(
    "",
    "unknown",
    "unknown album",
    "audiobook",
    "audiobooks",
    "hörbuch",
    "hörbücher",
    "untitled",
  )
