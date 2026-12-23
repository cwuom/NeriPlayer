/**
 * @neri 1
 * @id com.example.playlist-sync
 * @name 歌单同步
 * @version 1.0.0
 * @author NeriPlayer
 * @description 让两个歌单保持一样，可以是手机里的歌单，也可以是你登录的平台账号里的
 * @color #4C7FD0
 * @icon M12 4V1L8 5l4 4V6c3.31 0 6 2.69 6 6 0 1.01 -0.25 1.97 -0.7 2.8l1.46 1.46C19.54 15.03 20 13.57 20 12c0 -4.42 -3.58 -8 -8 -8ZM12 18c-3.31 0 -6 -2.69 -6 -6 0 -1.01 0.25 -1.97 0.7 -2.8L5.24 7.74C4.46 8.97 4 10.43 4 12c0 4.42 3.58 8 8 8v3l4 -4 -4 -4v3Z
 * @permission library.read
 * @permission library.write
 * @permission platform.read
 * @permission platform.write
 * @permission storage
 * @permission ui.dialog
 * @permission ui.toast
 * @setting {"key":"choose","type":"button","title":"选择两个歌单"}
 * @setting {"key":"sync","type":"button","title":"现在同步","description":"先列出会改什么，你同意以后才动手"}
 * @setting {"key":"auto","type":"switch","title":"自动同步","description":"应用开着时每 12 小时一次，只添加，不移出","default":false}
 * @setting {"key":"removals","type":"switch","title":"移出也同步","description":"一边移出的歌，点“现在同步”时另一边也移出，每次都会先问你","default":false}
 */

// 往账号里写内容的模组，照着下面几条做就不容易出事：
//   先比较，只写有差别的部分。两边一样时什么都不写，所以不会自己触发自己
//   动手之前把会改什么列给用户看，移出歌曲只在用户点了按钮以后做
//   写完重新读一次，真的在里面了才算数。平台可能只收下一部分
//   一次只找一部分新歌，剩下的下次接着找，不会超过运行时间

/** 每一边每次最多找这么多首新歌 */
const MAX_SEARCHES = 100
const MAX_REMOVALS = 200

/** 弹窗里每一段最多列出几首 */
const SHOWN = 12

const nameOf = (song) => `${song.title} - ${song.artist}`
const keyOf = (song) => `${song.source}:${song.id}:${song.partId ?? ''}`
const textOf = (song) => nameOf(song).toLowerCase().replace(/\s+/g, '')

/** 歌名和歌手都一样还不够，现场版也叫这个名字，所以时长也要差不多 */
const isSame = (one, other) => textOf(one) === textOf(other) && Math.abs(one.durationMs - other.durationMs) < 3000

/** 手机里的歌单和账号里的歌单，换成同一套用法。find 找出每首歌在这一边对应的那首，找不准的是 null，这次没查成的是 undefined */
const placeOf = (place) => (place === 'local' ? {
  playlists: () => neri.library.playlists(),
  songs: (id) => neri.library.songs(id),
  find: async (songs) => songs,               // 手机里的歌单什么来源的歌都能放
  create: (title) => neri.library.create(title),
  add: (id, songs) => neri.library.add(id, songs),
  remove: (id, songs) => neri.library.remove(id, songs),
} : {
  playlists: () => neri.platform.playlists(place),
  songs: (id) => neri.platform.songs(place, id),
  find: async (songs) => (await neri.platform.match(place, songs)).map((match) => (match?.error ? undefined : match?.sure ? match.song : null)),
  create: (title) => neri.platform.create(place, title),
  add: (id, songs) => neri.platform.add(place, id, songs),
  remove: (id, songs) => neri.platform.remove(place, id, songs),
})

// ---------- 选择歌单 ----------

async function chooseSide(title) {
  const accounts = (await neri.platform.list()).filter((platform) => platform.signedIn)
  const place = await neri.ui.dialog({
    title,
    items: [{ title: '手机里的歌单', value: 'local' }, ...accounts.map(({ id, name }) => ({ title: name, value: id }))],
  })
  if (place === null) return null
  const playlists = (await placeOf(place).playlists()).slice(0, 400)
  const index = await neri.ui.dialog({
    title,
    items: [
      { title: '新建一个歌单', value: -1 },
      ...playlists.map((playlist, position) => ({ title: playlist.title, detail: `${playlist.songCount} 首`, value: position })),
    ],
  })
  if (index === null) return null
  if (index >= 0) return { place, id: playlists[index].id, title: playlists[index].title }
  const answer = await neri.ui.dialog({ title: '新建一个歌单', fields: [{ key: 'title', type: 'text', title: '歌单名' }] })
  const name = answer?.title?.trim()
  return name ? { place, id: await placeOf(place).create(name), title: name } : null
}

async function choose() {
  const first = await chooseSide('第一个歌单')
  const second = first && await chooseSide('第二个歌单')
  if (!second) return
  if (first.place === second.place && first.id === second.id) return neri.ui.toast('两次选的是同一个歌单')
  await neri.storage.set('pair', { sides: [first, second], links: [], missed: [] })
  await neri.ui.toast(`「${first.title}」和「${second.title}」会保持一样，点“现在同步”开始`)
}

// ---------- 比较 ----------

const read = async ({ place, id }) => new Map((await placeOf(place).songs(id)).map((song) => [keyOf(song), song]))

/**
 * 只算出该改什么，不动手
 *
 * links 记着两边哪两首是同一首。记过的歌现在只剩一边有，说明用户从另一边移出去了，不能当成新歌又加回去
 */
async function compare({ sides, links, missed }, again) {
  const songs = [await read(sides[0]), await read(sides[1])]
  // 平台偶尔会给出一个空的回答，照着它同步会以为用户把歌全移走了
  const empty = songs.findIndex((all) => all.size === 0)
  if (links.length && empty >= 0 && songs[1 - empty].size) {
    throw new Error(`「${sides[empty].title}」里一首歌都没有，先不同步。确实是你清空的，请重新选择歌单`)
  }
  const known = links.filter((link) => link.some((key, side) => songs[side].has(key)))
  const unknown = (side) => {
    const linked = new Set(known.map((link) => link[side]))
    return [...songs[side].values()].filter((song) => !linked.has(keyOf(song)))
  }

  // 两边本来就都有的先按文字对上，不用联网
  const twins = new Map(unknown(1).map((song) => [textOf(song), song]))
  for (const song of unknown(0)) {
    const twin = twins.get(textOf(song))
    if (twin && isSame(song, twin)) known.push([keyOf(song), keyOf(twin)])
  }

  const adds = [[], []]
  const failed = new Set(missed)
  let later = 0
  for (const from of [0, 1]) {
    const to = 1 - from
    // 上次没找到的排在后面。自动同步时干脆不再找，免得每次都去搜同样的歌
    const waiting = unknown(from).filter((song) => again || !failed.has(keyOf(song)))
      .sort((one, other) => failed.has(keyOf(one)) - failed.has(keyOf(other)))
    const batch = waiting.slice(0, MAX_SEARCHES)
    later += waiting.length - batch.length
    const found = await placeOf(sides[to].place).find(batch)
    batch.forEach((song, position) => {
      const same = found[position]
      // 断网之类的原因没查成，不算没找到，下次再查
      if (same === undefined) {
        later += 1
        return
      }
      const link = same && (from === 0 ? [keyOf(song), keyOf(same)] : [keyOf(same), keyOf(song)])
      failed.delete(keyOf(song))
      if (!same) failed.add(keyOf(song))
      else if (songs[to].has(keyOf(same))) known.push(link)
      else adds[to].push({ song: same, link })
    })
  }

  // 一首歌可能对着另一边的好几首，只要还有一首在，或者马上要加过去，就不算移出了。所以要等上面都对完了再看
  const removed = [0, 1].map((side) => {
    const other = new Set([...songs[1 - side].keys(), ...adds[1 - side].map(({ song }) => keyOf(song))])
    const alone = new Set(known.map((link) => link[side]))
    known.filter((link) => other.has(link[1 - side])).forEach((link) => alone.delete(link[side]))
    return [...alone].map((key) => songs[side].get(key))
  })
  const stillThere = [...failed].filter((key) => songs.some((all) => all.has(key)))
  return { links: known, adds, removed: removed.map((songs) => songs.slice(0, MAX_REMOVALS)), missed: stillThere.slice(-2000), later }
}

// ---------- 动手 ----------

const listOf = (what, songs) =>
  [`${what} ${songs.length} 首：`, ...songs.slice(0, SHOWN).map((song) => nameOf(song).slice(0, 70)), ...(songs.length > SHOWN ? ['……'] : [])].join('\n')

function describe({ sides }, { adds, missed, later }, removing) {
  const parts = []
  for (const side of [0, 1]) {
    const { title } = sides[side]
    if (adds[side].length) parts.push(listOf(`加到「${title}」`, adds[side].map(({ song }) => song)))
    if (removing[side].length) parts.push(listOf(`从「${title}」移出`, removing[side]))
  }
  if (parts.length && missed.length) parts.push(`有 ${missed.length} 首在另一边没找到，先跳过`)
  if (parts.length && later) parts.push(`还有 ${later} 首新歌，下次接着找`)
  return parts.join('\n\n')
}

/** 没有要写的内容时，说清楚两边是真的一样，还是有几首没有处理 */
function explain({ removed, missed, later }) {
  const left = removed[0].length + removed[1].length
  if (later) return `还有 ${later} 首这次没有查完，再同步一次接着查`
  if (left) return `没有要加的歌。有 ${left} 首只从一边移出了，打开“移出也同步”才会一起移出`
  return missed.length ? `没有要改的，有 ${missed.length} 首在另一边没找到` : '两边已经一样了'
}

async function sync(asking) {
  const pair = await neri.storage.get('pair')
  if (!pair) return asking ? neri.ui.toast('先选择要同步的两个歌单') : undefined
  const change = await compare(pair, asking)
  const removing = asking && neri.settings.get('removals') ? change.removed : [[], []]
  const plan = describe(pair, change, removing)
  if (asking && plan && !(await neri.ui.dialog({ title: '同步这些歌？', message: plan, confirm: '同步' }))) return

  const { sides } = pair
  const links = [...change.links]
  const save = () => neri.storage.set('pair', { sides, links, missed: change.missed })
  let undone = 0
  for (const side of [0, 1]) {
    const adding = change.adds[side]
    if (!adding.length) continue
    await placeOf(sides[side].place).add(sides[side].id, adding.map(({ song }) => song))
    const now = await read(sides[side])
    const added = adding.filter(({ song }) => now.has(keyOf(song)))
    links.push(...added.map(({ link }) => link))
    undone += adding.length - added.length
    await save()
  }
  await save()
  // 账号里的歌移出之前，应用会再列一次请用户确认。不同意时这里抛出错误，后面的就不做了
  for (const side of [0, 1]) {
    if (!removing[side].length) continue
    await placeOf(sides[side].place).remove(sides[side].id, removing[side])
    const now = await read(sides[side])
    undone += removing[side].filter((song) => now.has(keyOf(song))).length
  }
  const result = undone ? `还有 ${undone} 首没有改成，再同步一次接着做` : '同步好了'
  if (asking) await neri.ui.toast(plan ? result : explain(change))
  else if (plan) console.log(`${plan}\n\n${result}`)
}

/**
 * 按钮和定时任务可能碰到一起，同一时间只做一样
 *
 * 选歌单也要排队：同步到一半换了歌单，同步完存下来的还是旧的那两个
 */
let busy = false
async function alone(run, asking = true) {
  if (busy) return asking ? neri.ui.toast('正在同步，请等一下') : undefined
  busy = true
  try {
    await run()
  } finally {
    busy = false
  }
}

neri.settings.onClick('choose', () => alone(choose))
neri.settings.onClick('sync', () => alone(() => sync(true)))
neri.every({ id: 'sync', hours: 12, run: () => (neri.settings.get('auto') ? alone(() => sync(false), false) : undefined) })
