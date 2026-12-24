const MAX_SONGS = 100

/** { calm: [歌, 歌…], rain: […] }，新的在前面 */
export const readDiary = async () => (await neri.storage.get('diary')) ?? {}

const isSame = (one, other) => one.source === other.source && one.id === other.id && one.partId === other.partId

async function change(mood, edit) {
  const diary = await readDiary()
  await neri.storage.set('diary', { ...diary, [mood]: edit(diary[mood] ?? []).slice(0, MAX_SONGS) })
}

/**
 * 只留下再次播放用得到的几项
 * @param {string} mood
 * @param {Neri.Song} song
 */
export const keep = (mood, { id, source, title, artist, partId, durationMs, coverUrl }) => {
  const song = { id, source, title, artist, partId, durationMs, coverUrl }
  return change(mood, (songs) => [song, ...songs.filter((other) => !isSame(other, song))])
}

export const remove = (mood) => change(mood, (songs) => songs.slice(1))
