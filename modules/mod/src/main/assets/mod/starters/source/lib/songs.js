//zh 把接口返回的一条数据变成应用认识的歌曲。id 会存进歌单，以后不能变
//en Turns one item of the API into a song. The id is stored in playlists and must never change
export const toSong = (item) => ({
  //zh TODO: 按接口返回的字段名修改
  //en TODO: adjust to the field names of your API
  id: item.id,
  title: item.title,
  artist: item.artist,
  album: item.album,
  durationMs: item.duration * 1000,
})
