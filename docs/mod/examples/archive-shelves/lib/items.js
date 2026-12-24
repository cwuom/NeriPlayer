import { coverOf } from './archive.js'
import { isMusic } from './formats.js'
import { first, millis, stem } from './names.js'

// archive.org 以“条目”为单位，一个条目是一张专辑，里面有很多音频文件，
// 所以这里把条目当作歌单，把条目里的文件当作歌曲。

export const playlistOf = (found) => ({
  id: found.identifier, title: first(found.title), description: first(found.creator), coverUrl: coverOf(found.identifier),
})

/** 歌曲的 id 是“条目/文件名”。搜索时还不知道有哪些文件，后半段先空着，播放时用第一首 */
export const songOfItem = (found) => ({
  id: `${found.identifier}/`, title: first(found.title), artist: first(found.creator), coverUrl: coverOf(found.identifier),
})

export function songsOf(item) {
  const songs = new Map()
  for (const file of item.files.filter(({ name }) => isMusic(name))) {
    const key = stem(file.name)
    const known = songs.get(key)
    songs.set(key, {
      id: `${item.id}/${key}`,
      title: known?.title || first(file.title) || key.split('/').pop(),
      artist: known?.artist || first(file.artist) || first(file.creator) || first(item.metadata.creator),
      album: first(item.metadata.title),
      durationMs: known?.durationMs || millis(file.length),
      coverUrl: coverOf(item.id),
    })
  }
  return [...songs.values()]
}
