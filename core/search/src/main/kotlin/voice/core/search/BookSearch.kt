package voice.core.search

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import voice.core.common.DispatcherProvider
import voice.core.common.comparator.NaturalOrderComparator
import voice.core.data.Book
import voice.core.data.BookCategory
import voice.core.data.BookId
import voice.core.data.category
import voice.core.data.displayName
import voice.core.data.repo.BookRepository

@Inject
class BookSearch(
  private val repo: BookRepository,
  private val dispatcherProvider: DispatcherProvider,
) {

  // perf: splitting texts into words takes longer than matching them, and the search runs again on
  // every keystroke and every position update of the playing book
  private var searchableBooks = emptyMap<BookId, SearchableBook>()

  suspend fun search(query: String): List<BookSearchResult> {
    val terms = SearchText(query).words.map { it.text }.distinct()
    if (terms.isEmpty()) return emptyList()
    val allBooks = repo.all()
    return withContext(dispatcherProvider.default) {
      val previous = searchableBooks
      val books = allBooks.map { book ->
        previous[book.id]?.takeIf { it.book == book } ?: SearchableBook(book)
      }
      searchableBooks = books.associateBy { it.book.id }
      // product: typos only count when nothing matches as typed, so similar words don't pile up
      // below the right books. A chapter only counts there when no other field matches, because
      // chapters have many words and a chapter word often starts with a typo of a title.
      val asTyped = books.mapNotNull { rank(it, terms, typos = null, chapterTypos = false) }
      val results =
        if (asTyped.any { it.chapter == null }) {
          asTyped
        } else {
          // perf: chapter words repeat a lot over the library, so each typo check runs once per
          // word
          val typos = terms.associateWith { HashMap<String, Int>() }
          // product: with a chapter that matches as typed, typos in other chapters only add wrong
          // books
          val chapterTypos = asTyped.isEmpty()
          books.mapNotNull { rank(it, terms, typos, chapterTypos) }
        }
      results.sortedWith(resultComparator)
    }
  }

  private fun CoroutineScope.rank(
    book: SearchableBook,
    terms: List<String>,
    typos: Map<String, MutableMap<String, Int>>?,
    chapterTypos: Boolean,
  ): BookSearchResult? {
    // perf: a new keystroke or position update starts a new search
    ensureActive()
    val matches = mutableMapOf<Int, MutableList<IntRange>>()
    var score = 0
    var foundThroughChapter = false
    for (term in terms) {
      var bestTermScore = 0
      var matchesOutsideChapters = false
      book.texts.forEachIndexed { index, (field, _) ->
        book.words[index].forEach { word ->
          val fieldTypos =
            typos?.getValue(term)?.takeIf { field != BookSearchField.Chapters || chapterTypos }
          val match = match(word.text, term, fieldTypos)
          if (match != null) {
            matches.getOrPut(index) { mutableListOf() } += word.originalRange(match.length)
            bestTermScore = maxOf(bestTermScore, field.score(match.quality))
            if (field != BookSearchField.Chapters) matchesOutsideChapters = true
          }
        }
      }
      if (
        bestTermScore == 0 &&
          book.fileWords.none { match(it.text, term, typos?.getValue(term)) != null }
      )
        return null
      if (bestTermScore > 0 && !matchesOutsideChapters) foundThroughChapter = true
      score += bestTermScore
    }
    // product: a chapter line under a book that the other fields already explain is only noise
    val shown =
      matches.keys
        .sorted()
        .distinctBy { book.texts[it].first }
        .filter { foundThroughChapter || book.texts[it].first != BookSearchField.Chapters }
    return BookSearchResult(
      book = book.book,
      matches =
        shown.associate { index ->
          val (field, text) = book.texts[index]
          field to matches.getValue(index).merged(text)
        },
      nameScores =
        book.names
          .mapNotNull { (field, words) -> nameScore(words, terms, typos)?.let { field to it } }
          .toMap(),
      score = score,
      chapter =
        shown.firstNotNullOfOrNull { index ->
          book.texts[index].takeIf { it.first == BookSearchField.Chapters }?.second
        },
    )
  }

  private fun nameScore(
    words: List<SearchText.Word>,
    terms: List<String>,
    typos: Map<String, MutableMap<String, Int>>?,
  ): Int? {
    return terms.sumOf { term ->
      words
        .maxOfOrNull { match(it.text, term, typos?.getValue(term))?.quality ?: 0 }
        ?.takeIf { it > 0 } ?: return null
    }
  }

  private fun match(
    word: String,
    term: String,
    typos: MutableMap<String, Int>?,
  ): WordMatch? =
    when {
      word.startsWith(term) ->
        WordMatch(term.length, if (word.length == term.length) WHOLE_WORD else WORD_START)
      typos != null && term.length >= MIN_TYPO_LENGTH ->
        typos
          .getOrPut(word) { word.typoPrefixLength(term) ?: 0 }
          .takeIf { it > 0 }
          ?.let { WordMatch(it, TYPO) }
      else -> null
    }

  private class SearchableBook(val book: Book) {
    val texts =
      BookSearchField.entries.mapNotNull { field -> field.text(book)?.let { field to it } } +
        book.chapterNames().map { BookSearchField.Chapters to it }
    val words = texts.map { (_, text) -> SearchText(text).words }

    // mirror: without the part of the series, which isn't in its name
    val names =
      listOfNotNull(
        book.author?.let { BookSearchField.Author to SearchText(it).words },
        book.series?.let { BookSearchField.Series to SearchText(it).words },
      )

    // product: a book the listener edited is still found by what its files say, which isn't shown,
    // so it ranks below
    // visible matches
    val fileWords =
      listOfNotNull(
          book.content.metadata.name.takeIf { book.custom.name != null },
          book.content.metadata.author?.takeIf { book.custom.author != null },
        )
        .flatMap { SearchText(it).words }
  }

  private class WordMatch(
    val length: Int,
    val quality: Int,
  )

  private companion object {
    const val WHOLE_WORD = 20
    const val WORD_START = 10
    const val TYPO = 5

    // product: shorter words are one typo away from too many others
    const val MIN_TYPO_LENGTH = 5

    val resultComparator: Comparator<BookSearchResult> =
      compareByDescending<BookSearchResult> { it.score }
        .thenByDescending { it.book.category == BookCategory.CURRENT }
        .thenByDescending { it.book.content.lastPlayedAt }
        .thenBy(NaturalOrderComparator.stringComparator) { it.book.part.orEmpty() }
        .thenBy(NaturalOrderComparator.stringComparator) { it.book.name }
  }
}

private fun BookSearchField.score(quality: Int): Int =
  when (this) {
    BookSearchField.Title -> quality + 5
    BookSearchField.Author -> quality + 4
    BookSearchField.Series -> quality + 3
    BookSearchField.Narrator -> quality + 2
    BookSearchField.Genre -> quality + 1
    // product: below a typo in any other field, but still above zero, which is no match
    BookSearchField.Chapters -> quality / 5
  }

// mirror: the names the chapter list shows, so a chapter it calls "Chapter 3" isn't found by that
private fun Book.chapterNames(): List<String> {
  val marks = chapters.flatMap { it.chapterMarks }
  return marks.mapIndexedNotNull { index, mark -> mark.displayName(index + 1, marks.size) }
}

// ux: ranges only apart by spaces are joined too, so "stephen king" is highlighted as one
private fun List<IntRange>.merged(text: String): List<IntRange> {
  val result = mutableListOf<IntRange>()
  sortedBy { it.first }
    .forEach { range ->
      val last = result.lastOrNull()
      if (
        last != null && text.substring(minOf(last.last + 1, range.first), range.first).isBlank()
      ) {
        result[result.lastIndex] = last.first..maxOf(last.last, range.last)
      } else {
        result += range
      }
    }
  return result
}
