import { FFFSType, FFmpeg } from '@ffmpeg/ffmpeg'
import coreURL from '@ffmpeg/core?url'
import wasmURL from '@ffmpeg/core/wasm?url'
import { knownExtension } from './extension'

type Fields = Record<string, unknown>
type Probe = { format?: Fields; streams?: Fields[]; chapters?: Fields[]; error?: Fields }

export async function probe(file: File): Promise<string> {
  const ffmpeg = new FFmpeg()
  try {
    await ffmpeg.load({ coreURL, wasmURL })
    await ffmpeg.createDir('/in')
    // guard: The neutral name keeps the file name out of the details, which end up in a public bug report.
    const name = ['audio', knownExtension(file)].filter(Boolean).join('.')
    // perf: WORKERFS reads the parts ffprobe asks for, instead of copying a book of several GB into memory.
    await ffmpeg.mount(FFFSType.WORKERFS, { blobs: [{ name, data: file }] }, '/in')
    const args = ['-v', 'error', '-of', 'json', '-show_error', '-show_format', '-show_streams', '-show_chapters']
    await ffmpeg.ffprobe([...args, `/in/${name}`, '-o', '/probe.json'])
    return describe(JSON.parse(String(await ffmpeg.readFile('/probe.json', 'utf8'))))
  } finally {
    ffmpeg.terminate()
  }
}

function describe({ format, streams = [], chapters = [], error }: Probe): string {
  const lines: string[] = []
  if (error) lines.push(`Error: ${clean('error', error.string)}`)
  if (format) {
    const { filename: _, ...rest } = format
    lines.push('Format', ...fields(rest, '  '))
  }
  for (const { index, ...rest } of streams) lines.push(`Stream #${index}`, ...fields(rest, '  '))
  chapters.forEach(({ start_time, end_time, tags = {} }, i) => {
    const names = Object.entries(tags as Fields).map(([key, value]) => `, ${key}: ${clean(key, value)}`)
    lines.push(`Chapter #${i}: ${clock(start_time)} - ${clock(end_time)}${names.join('')}`)
  })
  return lines.join('\n')
}

function fields(values: Fields, indent: string): string[] {
  return Object.entries(values).flatMap(([key, value]) => {
    if (key === 'disposition') {
      const set = Object.entries(value as Fields).flatMap(([flag, on]) => (on ? [flag] : []))
      return set.length ? [`${indent}${key}: ${set.join(', ')}`] : []
    }
    if (value && typeof value === 'object') return [`${indent}${key}:`, ...fields(value as Fields, `${indent}  `)]
    return [`${indent}${key}: ${clean(key, value)}`]
  })
}

// product: Account and purchase tags from Apple and iTunes can name the listener and don't help to debug.
// ffprobe calls apID account_id, akID account_type and purd purchase_date.
const REMOVED = ['apid', 'ownr', 'purd', 'cnid', 'atid', 'plid', 'geid', 'sfid', 'akid', 'account_id', 'account_type', 'purchase_date']
const EMAIL = /[\p{L}\p{M}\p{N}.!#$%&'*+/=?^_`{|}~-]+@[\p{L}\p{M}\p{N}-]+(?:\.[\p{L}\p{M}\p{N}-]+)+/gu
const MAX_LENGTH = 200

function clean(key: string, value: unknown): string {
  if (REMOVED.includes(key.toLowerCase())) return '[removed]'
  const text = [...String(value).replace(EMAIL, '[email]').replace(/\r\n?|\n/g, '\\n')]
  return text.length > MAX_LENGTH ? `${text.slice(0, MAX_LENGTH).join('')}…` : text.join('')
}

const clock = (seconds: unknown) => {
  const ms = Math.round(Number(seconds) * 1000)
  const pad = (value: number, length = 2) => String(value).padStart(length, '0')
  return `${Math.floor(ms / 3_600_000)}:${pad(Math.floor(ms / 60_000) % 60)}:${pad(Math.floor(ms / 1000) % 60)}.${pad(ms % 1000, 3)}`
}
