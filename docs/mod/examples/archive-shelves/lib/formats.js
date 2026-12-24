import { fileAddress } from './archive.js'
import { millis, stem } from './names.js'

/**
 * 从高到低排列，同一首歌有多种格式时按用户要的音质挑
 * @type {{ quality: Neri.Quality, mimeType: string, pattern: RegExp }[]}
 */
const FORMATS = [
  { quality: 'lossless', mimeType: 'audio/flac', pattern: /\.flac$/i },
  { quality: 'high', mimeType: 'audio/mpeg', pattern: /\.mp3$/i },
  { quality: 'standard', mimeType: 'audio/ogg', pattern: /\.ogg$/i },
]

export const isMusic = (name) => FORMATS.some((format) => format.pattern.test(name))

/** 没有写是哪一首时，用条目里的第一首。没有想要的格式时先往下找，再从最接近的往上找 */
export function chooseFile(item, song, quality) {
  const music = item.files.filter((file) => isMusic(file.name))
  const key = song || (music.length ? stem(music[0].name) : '')
  const files = music.filter((file) => stem(file.name) === key)
  const start = Math.max(0, FORMATS.findIndex((format) => format.quality === quality))
  for (const format of [...FORMATS.slice(start), ...FORMATS.slice(0, start).reverse()]) {
    const file = files.find(({ name }) => format.pattern.test(name))
    if (file) return { url: fileAddress(item.id, file.name), mimeType: format.mimeType, quality: format.quality, durationMs: millis(file.length) }
  }
  throw new Error(neri.t('error.silent'))
}
