#!/usr/bin/env node
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { guard, run } from "./lib/cli.ts";

// format: Writes the chapter_track_*.m4b and chpl_version_0.m4b test files of the scanner.
// ffmpeg writes a Nero chpl box, ASCII names and one chunk for the chapter track.
// This script removes the chpl box and patches the chapter track for each case.

const SAMPLES = join(dirname(import.meta.dirname), "core", "scanner", "src", "test", "resources");
const CONTAINERS = ["moov", "trak", "mdia", "minf", "stbl", "udta", "tref"];
const TITLES = ["AAAAAAAAAAAA", "BBBBBBBBBBBB", "CCCCCCCCCCCC"];
const STARTS = [0, 4000, 9000, 12000];

interface Box {
  type: string;
  start: number;
  size: number;
  children: Box[];
}

interface Variant {
  oneChunk?: boolean;
  names?: Buffer[];
  trackId?: number;
  co64?: boolean;
  neroVersion0?: boolean;
}

function parse(file: Buffer, start: number, end: number): Box[] {
  const boxes: Box[] = [];
  while (start + 8 <= end) {
    const size = file.readUInt32BE(start);
    const type = file.toString("latin1", start + 4, start + 8);
    const children = CONTAINERS.includes(type) ? parse(file, start + 8, start + size) : [];
    boxes.push({ type, start, size, children });
    start += size;
  }
  return boxes;
}

function find(boxes: Box[], ...path: string[]): Box[] {
  return boxes
    .filter((box) => box.type === path[0])
    .flatMap((box) => (path.length === 1 ? [box] : find(box.children, ...path.slice(1))));
}

function box(type: string, body: Buffer): Buffer {
  const header = Buffer.alloc(8);
  header.writeUInt32BE(body.length + 8);
  header.write(type, 4, "latin1");
  return Buffer.concat([header, body]);
}

function uint32(...values: number[]): Buffer {
  const buffer = Buffer.alloc(4 * values.length);
  values.forEach((value, index) => buffer.writeUInt32BE(value, 4 * index));
  return buffer;
}

function build(file: Buffer, node: Box, replaced: Map<number, Buffer>): Buffer {
  const replacement = replaced.get(node.start);
  if (replacement) return replacement;
  if (node.children.length === 0) return file.subarray(node.start, node.start + node.size);
  return box(node.type, Buffer.concat(node.children.map((child) => build(file, child, replaced))));
}

function write(name: string, base: Buffer, variant: Variant) {
  const file = Buffer.from(base);
  const tree = parse(file, 0, file.length);
  const [moov] = find(tree, "moov");
  const [chpl] = find(tree, "moov", "udta", "chpl");
  const replaced = new Map<number, Buffer>();
  if (variant.neroVersion0) {
    // format: version 0 has no 4 reserved bytes before the count; the lower case names tell it from the chapter track
    const entries = file.subarray(chpl.start + 16, chpl.start + chpl.size);
    replaced.set(chpl.start, box("chpl", Buffer.concat([uint32(0), Buffer.from(entries.toString("latin1").toLowerCase(), "latin1")])));
  } else {
    file.write("free", chpl.start + 4, "latin1");
  }
  const [audio, text] = find(tree, "moov", "trak");
  const table = (type: string) => find([text], "trak", "mdia", "minf", "stbl", type)[0];
  const stsz = table("stsz");
  // platform: the names have the same length, so ffmpeg writes one size for all samples
  const sampleSize = file.readUInt32BE(stsz.start + 12);
  const count = file.readUInt32BE(stsz.start + 16);
  const firstOffset = file.readUInt32BE(table("stco").start + 16);
  const offsets = Array.from({ length: count }, (_, index) => firstOffset + index * sampleSize);
  variant.names?.forEach((name, index) => {
    if (name.length !== file.readUInt16BE(offsets[index])) throw new Error(`${name} has the wrong length`);
    name.copy(file, offsets[index] + 2);
  });
  if (!variant.oneChunk) {
    replaced.set(table("stsc").start, box("stsc", uint32(0, 1, 1, 1, 1)));
    const entries = variant.co64 ? offsets.flatMap((offset) => [0, offset]) : offsets;
    replaced.set(table("stco").start, box(variant.co64 ? "co64" : "stco", uint32(0, count, ...entries)));
  }
  if (variant.trackId) {
    file.writeUInt32BE(variant.trackId, find([text], "trak", "tkhd")[0].start + 20);
    file.writeUInt32BE(variant.trackId, find([audio], "trak", "tref", "chap")[0].start + 8);
  }
  writeFileSync(join(SAMPLES, name), Buffer.concat([file.subarray(0, moov.start), build(file, moov, replaced)]));
}

function utf16(order: "be" | "le"): Buffer[] {
  return ["Вступ", "Глава", "Конец"].map((name) => {
    const text = Buffer.from(name, "utf16le");
    return order === "le" ? Buffer.concat([Buffer.from([0xff, 0xfe]), text]) : Buffer.concat([Buffer.from([0xfe, 0xff]), text.swap16()]);
  });
}

await guard(() => {
  const workDir = mkdtempSync(join(tmpdir(), "chapter-tracks-"));
  const metadata = join(workDir, "chapters.txt");
  const chapters = TITLES.map(
    (title, index) => `[CHAPTER]\nTIMEBASE=1/1000\nSTART=${STARTS[index]}\nEND=${STARTS[index + 1]}\ntitle=${title}\n`,
  );
  writeFileSync(metadata, `;FFMETADATA1\n${chapters.join("")}`);
  const baseFile = join(workDir, "base.m4b");
  run(
    "ffmpeg",
    [
      "-y",
      "-f", "lavfi", "-i", "anullsrc=r=8000:cl=mono",
      "-f", "ffmetadata", "-i", metadata,
      "-map", "0:a", "-map_metadata", "1", "-map_chapters", "1",
      "-codec:a", "aac", "-b:a", "8k",
      "-t", "12",
      baseFile,
    ],
    { check: true },
  );
  const base = readFileSync(baseFile);
  rmSync(workDir, { recursive: true });

  write("chapter_track_one_chunk.m4b", base, { oneChunk: true });
  write("chapter_track_utf8.m4b", base, { names: ["Начало", "Вторая", "Третья"].map((name) => Buffer.from(name)) });
  write("chapter_track_utf16_be.m4b", base, { names: utf16("be") });
  write("chapter_track_utf16_le.m4b", base, { names: utf16("le") });
  write("chapter_track_other_id.m4b", base, { trackId: 7 });
  write("chapter_track_co64.m4b", base, { co64: true });
  write("chpl_version_0.m4b", base, { neroVersion0: true });
});
