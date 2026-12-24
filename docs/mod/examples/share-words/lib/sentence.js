/** 从几点开始算什么时候，后面的盖住前面的 */
const TIMES = [[0, 'night'], [5, 'morning'], [12, 'afternoon'], [18, 'evening'], [23, 'night']]

const timeOf = (hour) => TIMES.findLast(([start]) => hour >= start)[1]

/** 歌手有时是空的，这时用没有歌手的那一句 */
export function sentence(style, { title, artist }, hour) {
  const key = style === 'time' ? `time.${timeOf(hour)}` : style
  return neri.t(`words.${key}`, { song: neri.t(artist ? 'song.full' : 'song.title', { title, artist }) })
}
