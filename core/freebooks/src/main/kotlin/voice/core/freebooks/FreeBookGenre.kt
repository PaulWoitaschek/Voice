package voice.core.freebooks

// mirror: the codes of scripts/build_free_books_catalog.ts
enum class FreeBookGenre(
  val analyticsName: String,
  internal val code: Char,
) {
  Mystery("mystery", 'm'),
  Adventure("adventure", 'a'),
  Romance("romance", 'r'),
  Children("children", 'c'),
  ScienceFiction("science_fiction", 's'),
  Horror("horror", 'h'),
  Humor("humor", 'u'),
}
