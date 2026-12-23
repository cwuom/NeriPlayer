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

const trim = (address) => address.replace(/\/+$/, '')

//zh session 由应用加密保存，没有登录时是 null
//en The app stores the session encrypted. It is null when nobody is signed in
async function call(path) {
  const account = await neri.account.session()
  if (!account) throw new Error('{{请先登录|Please sign in first}}')
  const response = await neri.http.fetch(account.server + path, { headers: { Authorization: `Bearer ${account.token}` } })
  //zh token 失效时抛出 expired()，应用会请用户重新登录。登录里写了 refresh 的，会先自动续期再重试
  //en Throw expired() when the token is no longer valid, and the app asks the user to sign in again. With refresh in login, it renews first and tries again
  if (response.status === 401) throw neri.account.expired()
  if (!response.ok) throw new Error(`{{服务器返回|The server answered}} ${response.status}`)
  return response.json()
}

neri.source({
  name: neri.mod.name,
  login: {
    hint: '{{填写服务器的完整地址|Enter the full address of the server}}',
    fields: [
      { key: 'server', title: '{{地址|Address}}', type: 'server', placeholder: 'https://music.example.com' },
      { key: 'user', title: '{{用户名|User name}}', type: 'text' },
      { key: 'password', title: '{{密码|Password}}', type: 'password' },
    ],
    //zh 返回的 name 显示在界面上，session 以后用 neri.account.session() 取回。不要保存密码，保存 token
    //en name is shown to the user, session comes back from neri.account.session(). Keep the token, not the password
    async submit({ server, user, password }) {
      //zh http 不加密，同一个网络里的人都能看到密码。确实只有 http 时删掉这一行，并在 hint 里告诉用户
      //en http is not encrypted, so anyone on the same network can read the password. If there is only http, delete this line and say so in the hint
      if (!server.startsWith('https://')) throw new Error('{{地址要以 https:// 开头|The address has to start with https://}}')
      //zh TODO: 换成你的服务器的登录接口
      //en TODO: use the sign-in call of your server
      const response = await neri.http.fetch(`${trim(server)}/login`, { method: 'POST', body: { user, password } })
      if (!response.ok) throw new Error('{{用户名或密码不正确|Wrong user name or password}}')
      return { name: user, session: { server: trim(server), token: response.json().token } }
    },
    //zh 服务器能换新 token 的，在这里加上 refresh: async (session) => ({ session: 新的 session })，换不了时返回 null
    //en If the server can renew tokens, add refresh: async (session) => ({ session: the new one }) here. Return null when it cannot be renewed
  },

  //zh TODO: 换成你的服务器的搜索和播放接口
  //en TODO: use the search and stream calls of your server
  async search(query) {
    const songs = await call(`/search?q=${encodeURIComponent(query)}`)
    return songs.map((item) => ({ id: item.id, title: item.title, artist: item.artist }))
  },

  async url(song) {
    const account = await neri.account.session()
    return { url: `${account.server}/stream/${song.id}`, headers: { Authorization: `Bearer ${account.token}` } }
  },
})
