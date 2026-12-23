/**
 * @neri 1
 * @id com.example.play-counter
 * @name 听歌次数
 * @version 1.0.0
 * @author NeriPlayer
 * @description 数一数每首歌听过几次，在播放页的更多菜单里查看
 * @permission player.read
 * @permission storage
 * @permission ui.menu
 * @permission ui.toast
 */

// 事件只通知，不能改变播放。脚本闲置一段时间后会被关闭，下次有事件时重新启动，
// 所以要保留的内容必须放进 neri.storage，不能只放在变量里。

const MAX_SONGS = 2000
// 哔哩哔哩一个视频有好几个分 P 时编号相同，partId 不同
const keyOf = (song) => [song.source, song.id, song.partId].filter((part) => part !== undefined).join(':')

/** 快速切歌时上一次写入可能还没结束，排成一队避免互相覆盖 */
let queue = Promise.resolve()
const enqueue = (task) => (queue = queue.then(task, task))

neri.on('player.track', ({ song }) => {
  if (!song) return
  enqueue(async () => {
    const counts = new Map((await neri.storage.get('counts')) ?? [])
    const key = keyOf(song)
    const count = (counts.get(key) ?? 0) + 1
    // 重新插入让它排到最后，超出数量时先丢掉最久没听的
    counts.delete(key)
    counts.set(key, count)
    await neri.storage.set('counts', [...counts].slice(-MAX_SONGS))
  })
})

neri.menu({
  id: 'count',
  title: '听过几次',
  onClick: async (song) => {
    await queue
    const counts = new Map((await neri.storage.get('counts')) ?? [])
    await neri.ui.toast(`《${song.title}》听过 ${counts.get(keyOf(song)) ?? 0} 次`)
  },
})
