const trim = (address) => address.replace(/\/+$/, '')

//zh 登录卡片上的表单
//en The form on the sign-in card
/** @type {Neri.Login} */
export const login = {
  hint: neri.t('login.hint'),
  fields: [
    { key: 'server', title: neri.t('login.server'), type: 'server', placeholder: 'https://music.example.com' },
    { key: 'user', title: neri.t('login.user'), type: 'text' },
    { key: 'password', title: neri.t('login.password'), type: 'password' },
  ],
  //zh 返回的 name 显示在界面上，session 以后用 neri.account.session() 取回。不要保存密码，保存 token
  //en name is shown to the user, session comes back from neri.account.session(). Keep the token, not the password
  async submit({ server, user, password }) {
    //zh http 不加密，同一个网络里的人都能看到密码。确实只有 http 时删掉这一行，并在 hint 里告诉用户
    //en http is not encrypted, so anyone on the same network can read the password. If there is only http, delete this line and say so in the hint
    if (!server.startsWith('https://')) throw new Error(neri.t('login.insecure'))
    //zh TODO: 换成你的服务器的登录接口
    //en TODO: use the sign-in call of your server
    const response = await neri.http.fetch(`${trim(server)}/login`, { method: 'POST', body: { user, password } })
    if (!response.ok) throw new Error(neri.t('login.wrong'))
    return { name: user, session: { server: trim(server), token: response.json().token } }
  },
  //zh 服务器能换新 token 的，在这里加上 refresh: async (session) => ({ session: 新的 session })，换不了时返回 null
  //en If the server can renew tokens, add refresh: async (session) => ({ session: the new one }) here. Return null when it cannot be renewed
}
