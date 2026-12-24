//zh 把接口的内容换成应用认识的样子。id 会存进歌单，以后不能变
//en Turns the answers of the API into what the app understands. Ids are stored in playlists and must never change
//zh TODO: 按接口返回的字段名修改
//en TODO: adjust to the field names of your API
export const toSong = (item) => ({
  id: item.id,
  title: item.title,
  artists: item.artists.map(({ id, name }) => ({ id, name })),
  album: { id: item.album.id, title: item.album.title },
  coverUrl: item.cover,
  durationMs: item.duration * 1000,
  //zh 歌名旁边的小标签，写什么由你决定
  //en Small labels next to the title. The words are yours
  badges: item.member ? [neri.t('member.badge')] : [],
})

export const toAlbum = (item) => ({ id: item.id, title: item.title, artist: item.artist, coverUrl: item.cover, date: item.date })

export const toArtist = (item) => ({ id: item.id, name: item.name, coverUrl: item.photo })

const CONVERT = { songs: toSong, albums: toAlbum, artists: toArtist }

//zh hasMore 为 true 时，用户往下滑会继续要下一页
//en With hasMore the next page is requested while scrolling
export const toPage = (data, kind) => ({ items: data.items.map(CONVERT[kind]), hasMore: data.hasMore === true })
