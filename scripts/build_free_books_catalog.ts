#!/usr/bin/env node
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";

const ROOT = dirname(import.meta.dirname);
const CACHE = join(ROOT, "build", "free-books-catalog");
const OUTPUT = join(ROOT, "core", "freebooks", "src", "main", "assets", "free_books.tsv");

const LIBRIVOX = "https://librivox.org/api/feed/audiobooks?format=json";
const ARCHIVE = "https://archive.org/services/search/v1/scrape";
// compat: LibriVox answers with at most 500 books
const PAGE = 500;
// guard: volunteers run the LibriVox server, so the requests come one by one with a break
const PAUSE = 2000;

// mirror: the codes in core/freebooks/src/main/kotlin/voice/core/freebooks/FreeBookLanguage.kt
const languages: Record<string, string> = {
  English: "en",
  German: "de",
  Spanish: "es",
  French: "fr",
  Dutch: "nl",
  Portuguese: "pt",
  Italian: "it",
  Greek: "el",
  "Ancient Greek": "el",
  Russian: "ru",
  Japanese: "ja",
  Polish: "pl",
  Chinese: "zh",
  Hebrew: "he",
};

// mirror: the codes in core/freebooks/src/main/kotlin/voice/core/freebooks/FreeBookGenre.kt.
// LibriVox finds the genres whose name starts with the word.
const genres: Record<string, string[]> = {
  m: ["Crime & Mystery", "Detective"],
  a: ["Action & Adventure"],
  r: ["Romance"],
  c: ["Children", "Myths, Legends & Fairy Tales"],
  s: ["Science Fiction"],
  h: ["Horror", "Gothic"],
  u: ["Humor", "Satire"],
};

// product: a poem read by many readers is no book
const LEFT_OUT_GENRE = "Multi-version";
// product: a collection is many short works by many readers, not a book
const leftOutTitle = /\b(collection|sammlung)\b/i;

interface Author {
  first_name: string;
  last_name: string;
}

interface LibriVoxBook {
  id: string;
  title: string;
  language: string;
  url_zip_file?: string;
  authors?: Author[];
}

interface ArchiveItem {
  identifier: string;
  downloads?: number;
  avg_rating?: number;
  num_reviews?: number;
}

interface Recording {
  identifier: string;
  title: string;
  author: string;
  language: string;
  genres: Set<string>;
  work: string;
  downloads: number;
  average: number;
  reviews: number;
}

async function cached<T>(name: string, load: () => Promise<T>): Promise<T> {
  const file = join(CACHE, `${name}.json`);
  if (existsSync(file)) return JSON.parse(readFileSync(file, "utf8")) as T;
  const value = await load();
  mkdirSync(CACHE, { recursive: true });
  writeFileSync(file, JSON.stringify(value));
  return value;
}

async function get(url: string): Promise<unknown> {
  for (let attempt = 1; ; attempt++) {
    const response = await fetch(url, { headers: { "User-Agent": "voice-free-books-catalog" } });
    if (response.ok) {
      await new Promise((resolve) => setTimeout(resolve, PAUSE));
      return response.json();
    }
    if (attempt === 3) throw new Error(`${url} answered with HTTP ${response.status}`);
    await new Promise((resolve) => setTimeout(resolve, 30_000));
  }
}

async function libriVox(query: string, fields: string): Promise<LibriVoxBook[]> {
  const books: LibriVoxBook[] = [];
  for (let offset = 0; ; offset += PAGE) {
    const url = `${LIBRIVOX}&limit=${PAGE}&offset=${offset}&fields=${encodeURIComponent(`{${fields}}`)}${query}`;
    const page = ((await get(url)) as { books?: LibriVoxBook[] }).books ?? [];
    books.push(...page);
    process.stderr.write(`\r${query || "all books"}: ${books.length} `);
    if (page.length < PAGE) break;
  }
  process.stderr.write("\n");
  return books;
}

async function genreIds(word: string): Promise<string[]> {
  const books = await libriVox(`&genre=${encodeURIComponent(`^${word}`)}`, "id");
  return books.map((book) => book.id);
}

async function archiveItems(): Promise<ArchiveItem[]> {
  const items: ArchiveItem[] = [];
  let cursor = "";
  do {
    const url =
      `${ARCHIVE}?q=${encodeURIComponent("collection:librivoxaudio")}` +
      `&fields=identifier,downloads,avg_rating,num_reviews&count=10000${cursor}`;
    const page = (await get(url)) as { items: ArchiveItem[]; cursor?: string };
    items.push(...page.items);
    cursor = page.cursor ? `&cursor=${encodeURIComponent(page.cursor)}` : "";
  } while (cursor);
  return items;
}

const version = /\s*\((?:version|ver\.?)\s*\d+\)/gi;

function clean(text: string): string {
  return text.replace(/\s+/g, " ").trim();
}

// format: LibriVox doesn't link the recordings of one book. The title and the last name of the
// author are the same for most of them.
function work(title: string, authors: Author[], language: string): string {
  const name = title
    .toLowerCase()
    .replace(/\(.*?\)/g, "")
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim()
    .replace(/^the /, "");
  return `${language}|${name}|${(authors[0]?.last_name ?? "").toLowerCase()}`;
}

// product: few reviews say little, so each recording starts with five reviews of four stars
function score(recording: Recording): number {
  return (recording.average * recording.reviews + 4.0 * 5) / (recording.reviews + 5);
}

const books = await cached("books", () =>
  libriVox("", "id,title,authors,language,url_zip_file"),
);
const leftOut = new Set(await cached("left-out", () => genreIds(LEFT_OUT_GENRE)));
const genresOfBook = new Map<string, Set<string>>();
for (const [code, words] of Object.entries(genres)) {
  for (const word of words) {
    for (const id of await cached(`genre-${word.replace(/[^a-z]+/gi, "-")}`, () => genreIds(word))) {
      if (!genresOfBook.has(id)) genresOfBook.set(id, new Set());
      genresOfBook.get(id)!.add(code);
    }
  }
}
const archive = new Map(
  (await cached("archive", archiveItems)).map((item) => [item.identifier, item]),
);

const works = new Map<string, Recording[]>();
for (const book of books) {
  const language = languages[book.language];
  const identifier = book.url_zip_file?.match(/\/compress\/([^/]+)\//)?.[1];
  const item = identifier ? archive.get(identifier) : undefined;
  // guard: a book without its item at the archive has no audio to play
  if (!language || !identifier || !item) continue;
  if (leftOut.has(book.id) || leftOutTitle.test(book.title)) continue;
  const authors = book.authors ?? [];
  const reviews = item.num_reviews ?? 0;
  const recording: Recording = {
    identifier,
    title: clean(book.title.replace(version, "")),
    author: authors.map((author) => clean(`${author.first_name} ${author.last_name}`)).join(", "),
    language,
    genres: genresOfBook.get(book.id) ?? new Set(),
    work: work(book.title, authors, language),
    downloads: item.downloads ?? 0,
    // format: a review without stars counts as zero stars
    average: reviews > 0 && (item.avg_rating ?? 0) > 0 ? item.avg_rating! : 0,
    reviews: reviews > 0 && (item.avg_rating ?? 0) > 0 ? reviews : 0,
  };
  if (!works.has(recording.work)) works.set(recording.work, []);
  works.get(recording.work)!.push(recording);
}

const shelf = [...works.values()]
  .map((recordings) => {
    // product: a book with several recordings shows the best rated one
    const best = recordings.reduce((a, b) =>
      score(b) > score(a) || (score(b) === score(a) && b.downloads > a.downloads) ? b : a,
    );
    return {
      best,
      downloads: recordings.reduce((sum, recording) => sum + recording.downloads, 0),
      genres: [...new Set(recordings.flatMap((recording) => [...recording.genres]))].sort(),
    };
  })
  // product: the books most listeners downloaded come first
  .sort((a, b) => b.downloads - a.downloads || a.best.identifier.localeCompare(b.best.identifier));

const lines = shelf.map(({ best, genres }) =>
  [
    best.language,
    best.identifier,
    best.title,
    best.author,
    genres.join(""),
    best.reviews > 0 ? best.average.toFixed(1) : "",
    best.reviews > 0 ? best.reviews : "",
  ].join("\t"),
);
mkdirSync(dirname(OUTPUT), { recursive: true });
writeFileSync(OUTPUT, lines.join("\n") + "\n");

const perLanguage = new Map<string, number>();
for (const { best } of shelf) perLanguage.set(best.language, (perLanguage.get(best.language) ?? 0) + 1);
console.log(`${books.length} recordings at LibriVox, ${shelf.length} books in ${OUTPUT}`);
console.log([...perLanguage].map(([language, count]) => `${language} ${count}`).join(", "));
