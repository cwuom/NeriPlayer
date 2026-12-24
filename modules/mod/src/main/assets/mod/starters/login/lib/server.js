//zh session 由应用加密保存，没有登录时是 null
//en The app stores the session encrypted. It is null when nobody is signed in
async function signedIn() {
  const account = await neri.account.session()
  if (!account) throw new Error(neri.t('error.signin'))
  return { server: account.server, headers: { Authorization: `Bearer ${account.token}` } }
}

export async function call(path) {
  const { server, headers } = await signedIn()
  const response = await neri.http.fetch(server + path, { headers })
  //zh token 失效时抛出 expired()，应用会请用户重新登录。登录里写了 refresh 的，会先自动续期再重试
  //en Throw expired() when the token is no longer valid, and the app asks the user to sign in again. With refresh in login, it renews first and tries again
  if (response.status === 401) throw neri.account.expired()
  if (!response.ok) throw new Error(neri.t('error.status', { status: response.status }))
  return response.json()
}

//zh 播放器自己去取歌曲文件，这里只告诉它地址和要带的请求头
//en The player fetches the file itself. This only tells it the address and the headers to send
export async function stream(path) {
  const { server, headers } = await signedIn()
  return { url: server + path, headers }
}
