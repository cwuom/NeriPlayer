/**
 * @neri 1
 * @id com.example.gentle-fade
 * @name 睡前慢慢变小声
 * @version 1.0.0
 * @author NeriPlayer
 * @description 点一下以后音量一点点变小，到时间就暂停，再把音量调回原来的样子
 * @color #5B6BB5
 * @icon M4 9H8L13 5V19L8 15H4ZM15 8H17V16H15ZM18.500 10H20.500V14H18.500Z
 * @permission player.volume
 * @permission player.control
 * @permission ui.vibrate
 * @setting {"key":"minutes","type":"slider","title":"用几分钟变小","min":1,"max":4,"step":1,"default":3}
 * @setting {"key":"vibrate","type":"switch","title":"暂停时轻轻震一下","default":false}
 * @setting {"key":"start","type":"button","title":"开始变小声"}
 * @setting {"key":"feel","type":"button","title":"试一下震动"}
 */

// 权限和选项关着时怎样请用户打开。点一次按钮最多运行 5 分钟，所以最长只用 4 分钟变小。

const STEPS = 12
const STEP_UP_MS = 1100   // 调高音量每秒只能加一小格
const wait = (ms) => new Promise((done) => setTimeout(done, ms))

/** 中途才问的话，用户可能已经睡着了，所以一开始就把要用的都问好 */
async function ready() {
  if (!await neri.permissions.request('player.volume', '把音量一点点调小，暂停以后再调回来')) {
    if (await neri.permissions.state('player.volume') === 'blocked') throw new Error('请先在这个模组的权限里打开“调整音量”')
    return false
  }
  return neri.permissions.request('player.control', '音量变小以后暂停播放')
}

/** 加到 target 为止。一直加不上去就算了，不要没完没了地试 */
async function restore(target) {
  for (let tries = 0; tries < 20 && await neri.player.setVolume(target) < target; tries++) await wait(STEP_UP_MS)
}

neri.settings.onClick('start', async () => {
  if (!await ready()) return
  const before = await neri.player.volume()
  const pause = neri.settings.get('minutes') * 60000 / STEPS
  let current = before
  for (let step = 1; step <= STEPS; step++) {
    await wait(pause)
    // 用户自己按了音量键，说明还想听，不跟他抢
    if (await neri.player.volume() !== current) return
    current = await neri.player.setVolume(before * (1 - step / STEPS))
  }
  try {
    await neri.player.pause()
    if (neri.settings.get('vibrate')) await neri.ui.vibrate('tick')
  } finally {
    // 中途哪一步没做成也要把音量还回去，不然下次放歌没有声音
    await restore(before)
  }
})

neri.settings.onClick('feel', async () => {
  if (await neri.settings.request('vibrate', '听完以后用震动告诉你')) await neri.ui.vibrate('confirm')
})
