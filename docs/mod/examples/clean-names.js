/**
 * @neri 1
 * @id com.example.clean-names
 * @name 干净的歌名
 * @version 1.0.0
 * @author NeriPlayer
 * @description 去掉歌名里的 Official Video、4K 这类字样，去掉频道名后面的 Topic。只改显示，歌单里存的不动
 * @permission metadata.modify
 * @permission lists.modify
 * @setting {"key":"words","type":"text","title":"括号里有这些词就去掉","description":"多个词用空格分开","default":"official video audio lyric lyrics mv 4k hd 官方 完整版 高清"}
 */

const cleaned = ({ title, artist }) => {
  const words = new Set(String(neri.settings.get('words') ?? '').toLowerCase().split(/\s+/).filter(Boolean))
  const short = title.replace(/\s*[([【（]([^)\]】）]*)[)\]】）]/g, (part, inside) =>
    inside.toLowerCase().split(/[\s/|]+/).some((word) => words.has(word)) ? '' : part).trim()
  // 整个歌名都在括号里时留着原来的，总比什么都没有好
  return { title: short || title, artist: artist.replace(/ - Topic$/i, '') }
}

// 正在播放的歌：通知、桌面歌词和找歌词时也用改过的名字
neri.hook('metadata.load', ({ song }) => cleaned(song))

// 歌单里的歌。本地歌单只能挑选和排序，改了也不算，不用白忙一趟
neri.hook('playlist.load', ({ source, items }) =>
  source === 'local' ? undefined : items.map((song) => ({ ...song, ...cleaned(song) })))
