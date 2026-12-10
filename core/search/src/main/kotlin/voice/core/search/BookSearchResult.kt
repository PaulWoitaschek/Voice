package voice.core.search

import voice.core.data.Book

data class BookSearchResult(
  val book: Book,
  // mirror: the ranges point into [BookSearchField.text], which adds the part to a series
  val matches: Map<BookSearchField, List<IntRange>>,
  val nameScores: Map<BookSearchField, Int>,
  val score: Int,
  val chapter: String? = null,
) {

  fun text(field: BookSearchField): String? =
    if (field == BookSearchField.Chapters) chapter else field.text(book)
}

enum class BookSearchField {
  Title,
  Author,
  Series,
  Narrator,
  Genre,
  Chapters;

  // mirror: a book has many chapters, which [BookSearch] gets from chapterNames instead
  internal fun text(book: Book): String? {
    val text =
      when (this) {
        Title -> book.name
        Author -> book.author
        Series ->
          book.series?.let { series ->
            listOfNotNull(series, book.part?.takeIf { it.isNotBlank() }).joinToString(" ")
          }
        Narrator -> book.content.metadata.narrator
        Genre -> book.content.metadata.genre
        Chapters -> null
      }
    return text?.takeIf { it.isNotBlank() }
  }
}
