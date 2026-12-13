// guard: Only known extensions, so that no part of a file name ends up in a public bug report.
const EXTENSIONS = ['aa', 'aac', 'aax', 'aaxc', 'ac3', 'aif', 'aiff', 'amr', 'ape', 'caf', 'flac', 'm4a', 'm4b', 'm4p', 'mka', 'mkv', 'mp2', 'mp3', 'mp4', 'oga', 'ogg', 'opus', 'wav', 'webm', 'wma']

export function knownExtension(file: File): string | undefined {
  const extension = file.name.match(/\.([^.]+)$/)?.[1].toLowerCase()
  return extension && EXTENSIONS.includes(extension) ? extension : undefined
}
