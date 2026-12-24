const SITE = 'https://archive.org'
const PAGE_SIZE = 30
const KEEP_MILLIS = 10 * 60 * 1000
const MAX_KEPT = 10

export const coverOf = (id) => `${SITE}/services/img/${encodeURIComponent(id)}`

export const fileAddress = (id, name) =>
  `${SITE}/download/${encodeURIComponent(id)}/${name.split('/').map(encodeURIComponent).join('/')}`

async function getJson(path) {
  const response = await neri.http.fetch(SITE + path, { timeout: 15000 })
  if (!response.ok) throw new Error(neri.t('error.status', { status: response.status }))
  return response.json()
}

/** 去掉有特殊含义的标点，免得被当成查询语法 */
const plain = (words) => words.replace(/[^\p{L}\p{N}\s]/gu, ' ').trim()

/** 不给 words 时，按下载次数列出整个架子 */
export async function findItems(query, { words = '', page = 1 } = {}) {
  const wanted = plain(words)
  if (words && !wanted) return { items: [], hasMore: false }
  const search = [query, 'mediatype:audio', wanted && `(${wanted})`].filter(Boolean).join(' AND ')
  const fields = ['identifier', 'title', 'creator'].map((name) => `fl%5B%5D=${name}`).join('&')
  const { response } = await getJson(
    `/advancedsearch.php?q=${encodeURIComponent(search)}&${fields}&sort%5B%5D=downloads%20desc&rows=${PAGE_SIZE}&page=${page}&output=json`,
  )
  return { items: response.docs, hasMore: response.start + response.docs.length < response.numFound }
}

/** 条目内容短时间内不会变，同一张专辑连续播放时不必每首都重新请求 */
const kept = new Map()

export async function openItem(id) {
  const known = kept.get(id)
  if (known && Date.now() - known.time < KEEP_MILLIS) return known.item
  const item = await getJson(`/metadata/${encodeURIComponent(id)}`)
  if (!Array.isArray(item.files)) throw new Error(neri.t('error.gone'))
  if (kept.size >= MAX_KEPT) kept.delete(kept.keys().next().value)
  kept.set(id, { item: { ...item, id }, time: Date.now() })
  return kept.get(id).item
}
