#!/usr/bin/env node
import { copyFileSync, existsSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { basename, dirname, extname, join } from "node:path";
import { parseArgs } from "node:util";
import { Exit, fail, run, which } from "./lib/cli.ts";

const ROOT = dirname(import.meta.dirname);
const TEST_FILES = join(ROOT, "build", "testfiles");
const WORK_DIR = join(ROOT, "build", "testfiles-work");
const SAMPLES = join(ROOT, "core", "scanner", "src", "test", "resources");
const ARTWORK = join(ROOT, "artwork", "demo-data");

interface Chapter {
  title: string;
  loopCount: number;
}

interface Book {
  title: string;
  author: string;
  artwork: string;
  extension: string;
  chapters: Chapter[];
}

function cover(book: Book): string {
  return join(ARTWORK, book.artwork);
}

function chapterFileName(book: Book, index: number): string {
  if (book.chapters.length === 1) {
    return `${book.title}.${book.extension}`;
  }
  return `${String(index + 1).padStart(2, "0")} - ${book.chapters[index].title}.${book.extension}`;
}

function metadata(book: Book, title: string, track?: number): string[] {
  const tags: Record<string, string | undefined> = {
    title,
    album: book.title,
    album_artist: book.author,
    artist: book.author,
    track: track ? `${track}/${book.chapters.length}` : undefined,
    genre: "Audiobook",
    comment: "Generated for Voice test library",
    date: "2024",
  };
  return Object.entries(tags).flatMap(([key, value]) => (value ? ["-metadata", `${key}=${value}`] : []));
}

const BOOKS: Book[] = [
  {
    title: "Dream in a Boat",
    author: "Amelia Winters",
    artwork: "horizon.webp",
    extension: "mp3",
    chapters: [
      { title: "Gliding into Dawn", loopCount: 4 },
      { title: "Harbor Whispers", loopCount: 5 },
      { title: "Nightfall Reflections", loopCount: 6 },
    ],
  },
  {
    title: "El Guitarrero",
    author: "Lucia Marquez",
    artwork: "bookshop.webp",
    extension: "mp3",
    chapters: [
      { title: "Strings Awake", loopCount: 4 },
      { title: "Courtyard Echoes", loopCount: 5 },
      { title: "Flamenco Midnight", loopCount: 6 },
    ],
  },
  {
    title: "The Fabulous Geysha",
    author: "Lucia Marquez",
    artwork: "echoes.webp",
    extension: "m4b",
    chapters: [
      { title: "Lantern Lights", loopCount: 4 },
      { title: "Winding Garden", loopCount: 4 },
      { title: "Moonlit Stage", loopCount: 5 },
    ],
  },
  {
    title: "The Boy and the Cave",
    author: "June Porter",
    artwork: "horizon.webp",
    extension: "opus",
    chapters: [
      { title: "Footsteps Below", loopCount: 3 },
      { title: "Hidden Paintings", loopCount: 4 },
      { title: "Echoes of Fire", loopCount: 5 },
    ],
  },
  {
    title: "Treeman",
    author: "Amelia Winters",
    artwork: "bookshop.webp",
    extension: "mp3",
    chapters: [{ title: "Treeman", loopCount: 8 }],
  },
  {
    title: "Snakey",
    author: "Harlan Pike",
    artwork: "echoes.webp",
    extension: "mp3",
    chapters: [{ title: "Snakey", loopCount: 7 }],
  },
];

function ffmpeg(...args: (string | number)[]) {
  run("ffmpeg", ["-hide_banner", "-loglevel", "error", "-y", ...args.map(String)], { check: true });
}

function audioDurationSeconds(file: string): number {
  const args = ["-v", "error", "-select_streams", "a:0", "-show_entries", "stream=duration", "-of", "csv=p=0", file];
  return Number.parseFloat(run("ffprobe", args, { check: true }).stdout);
}

// Silent, so that no emulator plays sound at the desk.
function silentSample(extension: string, codec: string): string {
  const sample = join(WORK_DIR, `sample.${extension}`);
  const source = join(SAMPLES, `auphonic_chapters_demo.${extension}`);
  ffmpeg("-i", source, "-map", "0:a", "-ac", "1", "-af", "volume=0", "-c:a", codec, "-b:a", "64k", sample);
  return sample;
}

function escapeFfmetadata(value: string): string {
  return value.replace(/([=;#\\\n])/g, "\\$1");
}

function generate(book: Book, sample: string): string[] {
  const outputDir = join(WORK_DIR, book.title);
  mkdirSync(outputDir, { recursive: true });
  if (book.extension === "mp3") {
    return book.chapters.map((chapter, index) => {
      const output = join(outputDir, chapterFileName(book, index));
      ffmpeg(
        "-stream_loop", chapter.loopCount,
        "-i", sample,
        "-i", cover(book),
        "-map", "0:a",
        "-map", "1:0",
        "-c:a", "copy",
        "-c:v", "mjpeg",
        "-disposition:v", "attached_pic",
        "-id3v2_version", "3",
        "-metadata:s:v", "title=Cover",
        "-metadata:s:v", "comment=Cover (front)",
        "-map_metadata", "-1",
        ...metadata(book, chapter.title, index + 1),
        output,
      );
      return output;
    });
  }
  if (book.extension === "opus") {
    const files = book.chapters.map((chapter, index) => {
      const output = join(outputDir, chapterFileName(book, index));
      ffmpeg(
        "-stream_loop", chapter.loopCount,
        "-i", sample,
        "-map", "0:a",
        "-map_chapters", "-1",
        "-map_metadata", "-1",
        "-c:a", "copy",
        ...metadata(book, chapter.title, index + 1),
        output,
      );
      return output;
    });
    // tests covers that are found next to the files
    const coverFile = join(outputDir, "cover.jpg");
    ffmpeg("-i", cover(book), coverFile);
    return [...files, coverFile];
  }
  if (book.extension === "m4b") {
    const sampleMs = Math.trunc(audioDurationSeconds(sample) * 1000);
    const lines = [";FFMETADATA1"];
    let startMs = 0;
    for (const chapter of book.chapters) {
      const endMs = startMs + (chapter.loopCount + 1) * sampleMs;
      lines.push("[CHAPTER]", "TIMEBASE=1/1000", `START=${startMs}`, `END=${endMs}`, `title=${escapeFfmetadata(chapter.title)}`);
      startMs = endMs;
    }
    const chaptersFile = join(WORK_DIR, `${book.title}.chapters.txt`);
    writeFileSync(chaptersFile, lines.join("\n") + "\n");
    const output = join(outputDir, `${book.title}.${book.extension}`);
    ffmpeg(
      "-stream_loop", book.chapters.reduce((sum, chapter) => sum + chapter.loopCount + 1, 0) - 1,
      "-i", sample,
      "-i", cover(book),
      "-i", chaptersFile,
      "-map", "0:a",
      "-map", "1:0",
      // the chapter titles come along with the metadata of the chapters file
      "-map_metadata", "2",
      "-map_chapters", "2",
      "-c:a", "copy",
      "-c:v", "mjpeg",
      "-disposition:v", "attached_pic",
      ...metadata(book, book.title),
      output,
    );
    return [output];
  }
  fail(`Unknown format ${book.extension}`);
}

function copyFile(source: string, target: string) {
  mkdirSync(dirname(target), { recursive: true });
  copyFileSync(source, target);
}

function copyInto(book: Book, files: string[], parent: string) {
  if (files.length === 1) {
    copyFile(files[0], join(parent, `${book.title}${extname(files[0])}`));
  } else {
    for (const file of files) {
      copyFile(file, join(parent, book.title, basename(file)));
    }
  }
}

function populate(skipAdb: boolean) {
  for (const tool of ["ffmpeg", "ffprobe"]) {
    if (!which(tool)) {
      fail(`${tool} is missing. Install ffmpeg, e.g. with \`brew install ffmpeg\`.`);
    }
  }
  for (const book of BOOKS) {
    if (!existsSync(cover(book))) {
      fail(`Missing demo artwork for ${book.title}: ${cover(book)}`);
    }
  }

  rmSync(TEST_FILES, { recursive: true, force: true });
  rmSync(WORK_DIR, { recursive: true, force: true });
  mkdirSync(WORK_DIR, { recursive: true });

  // Chapters loop these with stream copy instead of re-encoding, which keeps the generation instant.
  const samples: Record<string, string> = {
    mp3: silentSample("mp3", "libmp3lame"),
    m4b: silentSample("m4a", "aac"),
    opus: silentSample("opus", "libopus"),
  };
  console.log(`Generating ${BOOKS.length} audiobooks`);
  const generated = BOOKS.map((book) => {
    console.log(`- ${book.title} by ${book.author} (${book.extension})`);
    return { book, files: generate(book, samples[book.extension]) };
  });

  console.log("Copying books into /Audiobooks, /SingleAudiobook and /Authors");
  for (const { book, files } of generated) {
    copyInto(book, files, join(TEST_FILES, "Audiobooks"));
    copyInto(book, files, join(TEST_FILES, "Authors", book.author));
  }
  for (const file of generated[0].files) {
    copyFile(file, join(TEST_FILES, "SingleAudiobook", basename(file)));
  }
  rmSync(WORK_DIR, { recursive: true, force: true });

  if (skipAdb) {
    console.log("Skipping adb push (run without --skip-adb to push to a device).");
  } else {
    console.log("Pushing generated audiobooks to adb");
    run("adb", ["shell", "rm", "-rf", "/sdcard/testfiles"], { check: true, inherit: true });
    run("adb", ["push", TEST_FILES, "/sdcard/testfiles"], { check: true, inherit: true });
  }
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({ options: { "skip-adb": { type: "boolean" }, help: { type: "boolean", short: "h" } } });
    if (values.help) {
      console.log(
        "Populates realistic audiobook test files: MP3 folders and single files, an M4B with chapters, and Opus.\n\n" +
          "--skip-adb  only generate into build/testfiles, don't push",
      );
    } else {
      populate(values["skip-adb"] === true);
    }
  } catch (error) {
    if (!(error instanceof Exit) && !String((error as { code?: string }).code).startsWith("ERR_PARSE_ARGS")) {
      throw error;
    }
    console.error((error as Error).message);
    process.exitCode = 1;
  }
}
