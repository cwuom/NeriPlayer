/**
 * @neri 1
 * @id starter.login
 * @name 自己的服务器
 * @name:en Your own server
 * @description 用户填写服务器地址和账号，登录以后搜索和播放
 * @description:en The user enters a server and an account, then searches and plays from it
 * @color #3F9C82
 * @icon M4 4H20V10H4ZM4 14H20V20H4ZM7 6.200H9V7.800H7ZM7 16.200H9V17.800H7Z
 * @permission source
 * @permission account
 * @permission network
 * @permission network.lan
 * @result “第三方平台登录”里多一张登录卡片，登录以后可以搜索和播放服务器上的歌
 * @result:en A sign-in card under Third-party Sign-in. Once signed in, you can search and play songs on the server
 * @needs 服务器的登录、搜索和播放接口的说明
 * @needs:en The documentation of the server's sign-in, search and stream calls
 * @needs 一个能登录的账号，用来测试
 * @needs:en An account to test with
 */

//zh 地址只有用户知道，所以 @permission network 后面不写主机。
//en Only the user knows the address, so no host follows @permission network.
//zh 表单里 type 为 server 的一栏填了什么，就只允许访问那个主机。
//en The host entered in the field of type server is the only one that becomes reachable.

import { login } from './lib/login.js'
import { call, stream } from './lib/server.js'

neri.source({
  name: neri.mod.name,
  login,

  //zh TODO: 换成你的服务器的搜索和播放接口
  //en TODO: use the search and stream calls of your server
  async search(query) {
    const songs = await call(`/search?q=${encodeURIComponent(query)}`)
    return songs.map((item) => ({ id: item.id, title: item.title, artist: item.artist }))
  },

  url: (song) => stream(`/stream/${encodeURIComponent(song.id)}`),
})
