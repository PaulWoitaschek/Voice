package voice.core.freebooks

// format: the catalog has no list of genres. Volunteers tag each book with free words, in English
// or in the language of the book, so a genre asks for all of its words.
enum class FreeBookGenre(
  val analyticsName: String,
  internal val subjects: List<String>,
) {
  Mystery(
    "mystery",
    listOf(
      "mystery",
      "detective",
      "crime",
      "krimi",
      "detektiv",
      "mystère",
      "policier",
      "misterio",
      "crimen",
      "giallo",
    ),
  ),
  Adventure(
    "adventure",
    listOf("adventure", "abenteuer", "aventure", "aventures", "aventuras", "avventura"),
  ),
  Romance("romance", listOf("romance", "love", "liebe", "amour", "amor", "amore")),
  Children(
    "children",
    listOf(
      "children",
      "juvenile",
      "fairy tales",
      "märchen",
      "kinder",
      "enfants",
      "contes",
      "cuentos de hadas",
      "niños",
      "fiabe",
    ),
  ),
  ScienceFiction("science_fiction", listOf("science fiction", "scifi", "ciencia ficción")),
  Horror(
    "horror",
    listOf("horror", "ghost", "gothic", "supernatural", "terror", "grusel", "horreur"),
  ),
  Humor("humor", listOf("humor", "humour", "comedy", "satire", "komödie", "comédie")),
}
