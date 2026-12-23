/**
 * @neri 1
 * @id com.example.endless-queue
 * @name 接着放
 * @name:en Keep playing
 * @version 1.0.0
 * @author NeriPlayer
 * @description 队列放完以后接着放同一个歌手的歌，用流量时长的歌降低音质
 * @description:en Plays more songs of the same artist when the queue ends, and saves mobile data on long songs
 * @permission playback.modify
 * @permission platform.read
 * @setting {"key":"count","type":"slider","title":"一次接上几首","title:en":"Songs to add","min":5,"max":50,"step":5,"default":20}
 * @setting {"key":"minutes","type":"slider","title":"用流量时，超过几分钟的歌用标准音质","title:en":"On mobile data, standard quality for songs longer than (minutes)","min":0,"max":30,"step":1,"default":10}
 */

const platforms = ['netease', 'bilibili', 'youtube']

// 最后一首开始放的时候来问，有 15 秒可以找
neri.hook('queue.ending', async ({ song }) => {
  if (!song.artist) return undefined
  // 本地文件和其他音源的歌，去网易云找同一个歌手
  const platform = platforms.includes(song.source) ? song.source : 'netease'
  const found = await neri.platform.search(platform, song.artist)
  const others = found.filter((other) => other.id !== song.id && other.artist.includes(song.artist))
  return others.slice(0, Number(neri.settings.get('count')))
})

// 每首歌都会问，所以只看手里的资料，不联网
neri.hook('playback.quality', ({ song, network }) => {
  const minutes = Number(neri.settings.get('minutes'))
  if (network !== 'cellular' || minutes === 0) return undefined
  return song.durationMs > minutes * 60000 ? 'standard' : undefined
})
