/**
 * @name 洛雪示例
 * @description 洛雪自定义源的最小写法，接口是虚构的
 * @version 1.0.0
 * @author NeriPlayer
 * @homepage https://example.com
 */

// 开头没有 @neri 的脚本按洛雪自定义源处理，写法见洛雪音乐的文档，这里不需要任何改动。
// 如果你在写新的脚本，建议直接用 NeriPlayer 的写法：权限更清楚，功能也更多。

const { EVENT_NAMES, request, on, send } = globalThis.lx
const BASE = 'https://api.example.com'

const httpGet = (url) => new Promise((resolve, reject) => {
  request(url, { method: 'get', timeout: 10000 }, (error, response) => {
    if (error) reject(error)
    else if (response.statusCode !== 200) reject(new Error(`HTTP ${response.statusCode}`))
    else resolve(response.body)
  })
})

on(EVENT_NAMES.request, async ({ source, action, info }) => {
  if (action !== 'musicUrl') throw new Error('action not support')
  const id = source === 'kg' ? info.musicInfo.hash : info.musicInfo.songmid
  const result = await httpGet(`${BASE}/${source}/url?id=${encodeURIComponent(id)}&quality=${info.type}`)
  return result.url
})

const platform = (name) => ({ name, type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac'] })
send(EVENT_NAMES.inited, { sources: { wy: platform('网易云音乐'), tx: platform('QQ音乐') } })
