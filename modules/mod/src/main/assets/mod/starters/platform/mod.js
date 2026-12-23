/**
 * @neri 1
 * @id starter.platform
 * @name 完整的音乐平台
 * @name:en Full music platform
 * @description 用起来和自带平台一样：自己的音质、试听和会员提示、首页推荐、专辑和歌手页
 * @description:en Works like a built-in platform: its own quality levels, previews and membership notes, Home sections, album and artist pages
 * @color #2F7D6B
 * @icon M4 13V11H6V13ZM8 17V7H10V17ZM12 21V3H14V21ZM16 16V8H18V16ZM20 13V11H22V13Z
 * @permission source
 * @permission network api.example.com
 * @result 探索页多一个标签，首页多一排推荐。放不了的歌会说清楚原因，专辑和歌手都能点开
 * @result:en A new tab in Explore and a new row on Home. Songs that cannot be played say why, albums and artists open their own pages
 * @needs 这个平台的几个接口：搜索、播放地址、专辑、歌手，返回 JSON
 * @needs:en The API of the platform for search, stream addresses, albums and artists, answering in JSON
 * @needs 接口怎样说一首歌要会员或者只能试听，每个平台都不一样
 * @needs:en How the API says that a song needs a membership or is only a preview. Every platform does it differently
 * @needs 封面和歌曲文件放在哪些网站上，也要写进允许访问的网站
 * @needs:en The websites that hold the covers and the audio files. They belong on the list of allowed websites too
 */

import { getJson } from './lib/api.js'
import { toArtist, toPage, toSong } from './lib/convert.js'

//zh 这里只登记：应用要什么就来找哪个函数。发请求和换算字段在 lib 里
//en Only the registration lives here: the app calls the function for what it needs. Requests and field names are handled in lib
neri.source({
  name: neri.mod.name,
  //zh 从低到高。自己起名的那一档用 like 说明它相当于哪一档
  //en From low to high. For a level of your own, like says which common level comes closest
  qualities: ['standard', 'high', 'lossless', { id: 'master', title: neri.t('quality.master'), detail: '192 kHz', like: 'hires' }],

  searchKinds: ['songs', 'albums', 'artists'],
  search: async (query, page, kind) => toPage(await getJson('/search', { q: query, page, kind }), kind),

  async url(song, quality) {
    const data = await getJson(`/songs/${encodeURIComponent(song.id)}/url`, { quality })
    //zh TODO: 换成你的平台说“放不了”的写法。tryLower 让应用换低一档再试
    //en TODO: use the way your platform says that a song cannot be played. tryLower makes the app try the next lower level
    if (data.needsMember && !data.url) {
      throw neri.source.refused({ reason: 'member', message: neri.t('member.needed'), tryLower: true })
    }
    return {
      url: data.url,
      //zh 只有一段试听时写上从哪里到哪里，应用不会把它当成整首歌
      //en For a preview, say where it starts and ends. The app will not take it for the whole song
      preview: data.preview && { startMs: data.preview.from, endMs: data.preview.to },
      notice: data.preview && neri.t('preview'),
    }
  },
  lyric: async (song) => (await getJson(`/songs/${encodeURIComponent(song.id)}/lyric`)).lyric,

  album: async (id, page) => toPage(await getJson(`/albums/${encodeURIComponent(id)}`, { page }), 'songs'),
  async artist(id) {
    const data = await getJson(`/artists/${encodeURIComponent(id)}`)
    return { ...toArtist(data), description: data.about, tabs: ['songs', 'albums'] }
  },
  artistItems: async (id, tab, page) => toPage(await getJson(`/artists/${encodeURIComponent(id)}/${tab}`, { page }), tab),

  //zh 应用首页里的几排，用户可以挪动和隐藏。id 定了就不要改
  //en Rows on the Home page of the app. People can move and hide them, so never change an id
  async home() {
    const data = await getJson('/recommended')
    return [{ id: 'recommended', title: neri.t('recommended'), type: 'songs', items: data.items.map(toSong) }]
  },
})
