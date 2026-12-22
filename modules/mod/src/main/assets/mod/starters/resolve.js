/**
 * @neri 1
 * @id starter.resolve
 * @name 换一个播放地址
 * @name:en Another stream address
 * @description 平台放不了的歌，从你的接口找一个能播放的地址
 * @description:en Finds a playable address on your API when the platform cannot play a song
 * @color #D9574F
 * @icon M7 7H17V4L21 8L17 12V9H7ZM17 17H7V20L3 16L7 12V15H17Z
 * @permission playback.modify
 * @permission network api.example.com
 * @result 原来放不了的歌，从你的接口拿到地址继续播放
 * @result:en Songs that could not be played continue with an address from your API
 * @needs 一个能按歌名和歌手找到播放地址的接口
 * @needs:en An API that finds a stream address by title and artist
 */

neri.hook('playback.resolve', async ({ song, quality, reason }) => {
  //zh reason 是 play 时平台还没试过，是 unavailable 时平台已经放不了。只在放不了时帮忙，平时不拖慢播放
  //en play means the platform has not tried yet, unavailable means it failed. Only help then, so playback stays fast
  if (reason !== 'unavailable') return undefined
  const words = encodeURIComponent(`${song.title} ${song.artist}`)
  //zh TODO: 换成你的接口，上面 @permission network 后面的主机也要一起改
  //en TODO: use your API, and change the host after @permission network as well
  const response = await neri.http.fetch(`https://api.example.com/find?q=${words}&quality=${quality}`, { timeout: 8000 })
  //zh 返回 undefined 表示没有找到，应用会接着试别的办法
  //en undefined means nothing was found. The app then tries something else
  return response.ok ? response.json().url : undefined
})
