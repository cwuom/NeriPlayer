/**
 * @name 洛雪音源脚本
 * @name:en LX Music script
 * @description 洛雪自定义源的写法，也能在洛雪音乐里使用
 * @description:en The custom source format of LX Music. Also works in LX Music itself
 * @version 1.0.0
 * @author
 * @result “洛雪音源”里多一个脚本，平台歌曲可以用它给的地址播放
 * @result:en A new script under LX Music sources that supplies stream addresses for platform songs
 * @needs 一个能按歌曲编号返回播放地址的接口
 * @needs:en An API that returns a stream address for a song number
 * @needs 它支持哪些平台和音质
 * @needs:en Which platforms and qualities it supports
 */

//zh 没有 @neri 的脚本按洛雪自定义源运行，只提供播放地址和歌词。
//en Without @neri the script runs as an LX custom source. It only provides streams and lyrics.
//zh 它没有权限声明，安装时会告诉用户它能访问任意网址。只在 NeriPlayer 里用的话，建议选“音源”。
//en It declares no permissions, so users are told it can reach any address. For NeriPlayer alone, prefer "Music source".
const { EVENT_NAMES, request, on, send } = globalThis.lx

//zh TODO: 换成你的接口地址
//en TODO: use the address of your API
const BASE = 'https://api.example.com'

const getJson = (path) => new Promise((resolve, reject) => {
  request(BASE + path, { method: 'get', timeout: 10000 }, (error, response) => {
    if (error) reject(error)
    else if (response.statusCode !== 200) reject(new Error(`HTTP ${response.statusCode}`))
    else resolve(response.body)
  })
})

//zh source 是平台：wy 网易云、tx QQ、kg 酷狗、kw 酷我、mg 咪咕。info.type 是音质
//en source is the platform: wy NetEase, tx QQ, kg KuGou, kw KuWo, mg MiGu. info.type is the quality
on(EVENT_NAMES.request, async ({ source, action, info }) => {
  if (action !== 'musicUrl') throw new Error('action not support')
  const id = source === 'kg' ? info.musicInfo.hash : info.musicInfo.songmid
  const data = await getJson(`/${source}/url?id=${encodeURIComponent(id)}&quality=${info.type}`)
  return data.url
})

//zh TODO: 写上你的接口支持的平台和音质
//en TODO: list the platforms and qualities your API supports
const platform = (name) => ({ name, type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac'] })
send(EVENT_NAMES.inited, { sources: { wy: platform('{{网易云音乐|NetEase}}'), tx: platform('{{QQ音乐|QQ Music}}') } })
