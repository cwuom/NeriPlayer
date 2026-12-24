/**
 * @neri 1
 * @id com.example.quick-notes
 * @name 随手记
 * @version 1.0.0
 * @author NeriPlayer
 * @description 给歌曲、歌单、专辑和歌手写一句话，打开它们时就能看到
 * @color #6F7FD6
 * @icon M5 4H19V15L14 20H5ZM8 8V10H16V8ZM8 12V14H13V12Z
 * @permission storage
 * @permission ui.menu
 * @permission ui.dialog
 * @permission ui.page
 * @permission ui.bar
 */

// 应用告诉模组用户正在看哪一个，写了什么由模组自己存着。
// 没有写过的不显示卡片，所以 load 返回空的列表就好，不占地方。

const KINDS = ['song', 'playlist', 'album', 'artist']

// 正开着的卡片和页面，写完以后一起换上新的内容
const watching = new Set()

const readNotes = async () => (await neri.storage.get('notes')) ?? {}
const keyOf = (kind, about) => [kind, about.platform ?? about.source, about.id, about.partId].filter(Boolean).join(':')

async function write(about, kind) {
  const key = keyOf(kind, about)
  const before = (await readNotes())[key]?.text ?? ''
  const answer = await neri.ui.dialog({
    title: about.title,
    icon: 'mod',
    fields: [{ key: 'text', type: 'text', title: '写点什么', default: before }],
    confirm: '保存',
  })
  if (!answer) return
  // 弹窗可能开了很久，存之前重新读一次
  const { [key]: old, ...rest } = await readNotes()
  const text = answer.text.trim()
  await neri.storage.set('notes', text ? { ...rest, [key]: { kind, title: about.title, text, at: Date.now() } } : rest)
  await Promise.all([...watching].map((page) => page.refresh()))
}

const watch = (page) => {
  watching.add(page)
  page.cleanup(() => watching.delete(page))
}

neri.ui.page({
  id: 'note',
  title: '写过的一句话',
  load: async (params, page) => {
    watch(page)
    // 应用把说的是哪一个放在参数里，名字就是它的种类。从模组详情里打开时没有
    const kind = KINDS.find((name) => params[name])
    if (!kind) return []
    const about = params[kind]
    const note = (await readNotes())[keyOf(kind, about)]
    return [note && { type: 'note', text: note.text, button: { title: '改一改', onClick: () => write(about, kind) } }]
  },
})

neri.ui.page({
  id: 'all',
  title: '随手记',
  load: async (params, page) => {
    watch(page)
    const notes = Object.values(await readNotes()).sort((one, other) => other.at - one.at)
    if (!notes.length) return [{ type: 'empty', icon: 'Edit', title: '还没有写过', detail: '在歌曲的菜单里，或者长按歌单、专辑和歌手，选“写一句话”' }]
    return [{ type: 'list', items: notes.map(({ title, text }) => ({ title, detail: text })) }]
  },
})

// 歌单、专辑和歌手的详情页，还有播放页的更多菜单
for (const place of ['player', 'playlist', 'album', 'artist']) neri.ui.card({ place, page: 'note' })

// 一个函数管四种菜单，第二个参数是点的哪一种
neri.menu({ id: 'write', title: '写一句话', icon: 'Edit', targets: KINDS, onClick: write })

neri.ui.button({ id: 'player', place: 'player.top', title: '写一句话', icon: 'Edit', onClick: (song) => song && write(song, 'song') })
