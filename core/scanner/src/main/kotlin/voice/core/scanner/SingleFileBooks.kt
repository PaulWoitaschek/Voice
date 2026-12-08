package voice.core.scanner

import voice.core.data.BookMetadata

// A split leaves many single-file books with the same album, so each gets its own title.

internal fun FoundBook.isFoundFile(): Boolean = folder != null && file.isFile

// "07" and "Track 01" name no book
internal fun String.isOwnTitle(): Boolean = isNotBlank() && !numberedTitle.matches(trim())

private val numberedTitle = Regex("""(?i)^(track|titel|title)?[\s._#-]*\d+$""")

// also for stored books, so they get their own name without reading the file again
internal fun BookMetadata.withOwnTitle(book: FoundBook): BookMetadata {
  val own = title?.takeIf { book.isFoundFile() && it.isOwnTitle() } ?: return this
  return if (name == album) copy(name = own) else this
}
