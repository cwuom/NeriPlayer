/**
 * @neri 1
 * @id com.example.night-listening
 * @name 夜间聆听
 * @version 1.0.0
 * @author NeriPlayer
 * @description 小声听也能听清：响的地方压下来，轻的地方提上去，低音收一点，不打扰别人
 * @color #3A4A7A
 * @icon M20 14.500A8.500 8.500 0 0 1 9.500 4A8.500 8.500 0 1 0 20 14.500Z
 * @permission audio.effects
 * @permission ui.menu
 * @permission ui.toast
 * @setting {"key":"strength","type":"slider","title":"强度","min":0,"max":1,"step":0.1,"default":0.6}
 * @setting {"key":"bass","type":"slider","title":"低音","min":-12,"max":0,"step":1,"default":-5}
 * @setting {"key":"headphones","type":"switch","title":"戴着耳机","description":"让左右声音稍微融合，更像在听音箱","default":true}
 * @setting {"key":"room","type":"select","title":"空间","default":"none","options":[{"value":"none","title":"不加"},{"value":"small","title":"小房间"},{"value":"hall","title":"音乐厅"}]}
 */

// 声音按顺序经过每一环。这里只写想要什么，计算由应用在底层完成，脚本不会一直运行。
const ROOMS = {
  none: { mix: 0 },
  small: { decay: 0.6, size: 0.2, damping: 0.6, mix: 0.12 },
  hall: { decay: 2.4, size: 0.8, damping: 0.4, predelay: 25, mix: 0.18 },
}

function apply() {
  const strength = neri.settings.get('strength')
  neri.audio.chain([
    { type: 'lowshelf', id: 'bass', frequency: 120, gain: neri.settings.get('bass') },
    // 门限越低、压缩比越大，响和轻的差别越小；makeup 把整体音量补回来
    {
      type: 'compressor', id: 'even', threshold: -18 - 18 * strength, ratio: 1 + 3 * strength,
      attack: 15, release: 250, knee: 12, makeup: 8 * strength,
    },
    // 种类和顺序不变时，改参数是平滑过渡的，所以不用时把 mix 或 enabled 关掉，而不是从数组里拿走
    { type: 'reverb', id: 'room', ...ROOMS[neri.settings.get('room')] },
    { type: 'crossfeed', id: 'speakers', amount: 0.35, enabled: neri.settings.get('headphones') },
  ])
}

apply()
neri.settings.onChange(apply)

// 听听有没有区别：按一下恢复原声，再按一下加回来。只改正在响的，不会存下来。
neri.menu({
  id: 'compare',
  title: '夜间聆听：对比原声',
  onClick: async () => {
    const { active, reason, nodes } = await neri.audio.state()
    if (!active) return neri.ui.toast(`现在没有起作用：${reason}`)
    const plain = nodes[0].enabled
    const wanted = { bass: true, even: true, room: true, speakers: neri.settings.get('headphones') }
    await Promise.all(Object.entries(wanted).map(([id, on]) => neri.audio.set(id, { enabled: !plain && on })))
    neri.ui.toast(plain ? '正在听原声' : '正在听夜间效果')
  },
})
