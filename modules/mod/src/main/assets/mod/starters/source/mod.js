/**
 * @neri 1
 * @id starter.source
 * @name 音源
 * @name:en Music source
 * @description 从一个网站的接口搜索和播放，出现在探索页和媒体库
 * @description:en Searches and plays from a web API. Appears in Explore and Library
 * @color #E0703C
 * @icon M9 4L20 2V15.500A3 3 0 1 1 18 12.700V6.400L11 7.700V17.500A3 3 0 1 1 9 14.700Z
 * @permission source
 * @permission network api.example.com
 * @result 探索页多一个标签，可以搜索和播放这个网站上的歌
 * @result:en A new tab in Explore that searches and plays songs from this website
 * @needs 一个能搜索歌曲的接口地址，返回 JSON
 * @needs:en The address of an API that searches songs and answers in JSON
 * @needs 一个能拿到播放地址的接口，或者搜索结果里已经带着播放地址
 * @needs:en An API that returns the stream address, unless the search results already contain it
 * @needs 接口的一份返回样例，用来对照字段名
 * @needs:en A sample answer of the API, to compare the field names
 */

import { getJson } from './lib/api.js'
import { toSong } from './lib/songs.js'

//zh 这里只登记：应用需要搜索结果、播放地址、歌词的时候来找这几个函数，具体的活在 lib 里
//en Only the registration lives here: the app calls these functions for results, stream addresses and lyrics. The work is done in lib
neri.source({
  name: neri.mod.name,
  qualities: ['high', 'lossless'],

  //zh page 从 1 开始，hasMore 为 true 时用户往下滑会继续要下一页
  //en page starts at 1. With hasMore the next page is requested while scrolling
  async search(query, page) {
    const data = await getJson('/search', { q: query, page })
    return { items: data.songs.map(toSong), hasMore: data.hasMore === true }
  },

  async url(song, quality) {
    const data = await getJson(`/songs/${encodeURIComponent(song.id)}/url`, { quality })
    return { url: data.url }
  },

  async lyric(song) {
    const data = await getJson(`/songs/${encodeURIComponent(song.id)}/lyric`)
    return { lyric: data.lyric }
  },
})
