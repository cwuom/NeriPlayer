//zh TODO: 换成你的接口地址，mod.js 里 @permission network 后面的主机也要一起改
//en TODO: use the address of your API, and change the host after @permission network in mod.js as well
const BASE = 'https://api.example.com'

//zh 所有请求都从这里走，状态码不对就报错，用户会看到这句话
//en Every request goes through here. A bad status becomes an error the user can read
export async function getJson(path, query = {}) {
  const words = Object.entries(query).map(([key, value]) => `${key}=${encodeURIComponent(value)}`).join('&')
  const response = await neri.http.fetch(BASE + path + (words && `?${words}`), { timeout: 10000 })
  if (!response.ok) throw new Error(neri.t('error.status', { status: response.status }))
  return response.json()
}
