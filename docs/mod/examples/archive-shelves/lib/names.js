/** 同一首歌的 flac、mp3、ogg 只差后缀，去掉后缀归到一起 */
export const stem = (name) => name.replace(/\.[^.]+$/, '')

/** archive.org 的字段有时是一个值，有时是一组 */
export const first = (value) => (Array.isArray(value) ? value[0] : value) ?? ''

/** 长度有时是秒数，有时是“分:秒” */
export const millis = (length) =>
  String(length ?? 0).split(':').reduce((total, part) => total * 60 + (Number(part) || 0), 0) * 1000
