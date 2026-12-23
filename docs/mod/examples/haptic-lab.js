/**
 * @neri 1
 * @id com.example.haptic-lab
 * @name 触感实验室
 * @name:en Haptics lab
 * @version 1.0.0
 * @author NeriPlayer
 * @description 把手机能震出的触感放在一页上，调轻重和间隔，拼一段自己的
 * @description:en Every feel your phone can make on one page. Set strength and pauses and put your own together
 * @color #7A6BD8
 * @icon stroke=1.8 M9 4H15V20H9ZM5.500 8V16M2.500 10.500V13.500M18.500 8V16M21.500 10.500V13.500
 * @permission ui.page
 * @permission ui.vibrate
 */

// 名字对所有手机都一样，应用会挑这台手机做得到的里面最接近的，所以不用自己分辨机型。

const SINGLE = [
  ['tick', '轻脆', '像拨过一格'], ['soft', '轻闷', '很轻的一下'], ['click', '点击', '像按下按钮'], ['heavy', '重击', '重重的一下'],
  ['thud', '落下', '像东西落在桌上'], ['spin', '旋转', '转了几圈'], ['rise', '骤起', '很快变强'], ['swell', '渐强', '慢慢变强'], ['fall', '骤落', '很快消失'],
]
const JOINED = [
  ['confirm', '完成', '先轻后重'], ['double', '双击', '一样重的两下'], ['reject', '不行', '急促的三下'], ['heartbeat', '心跳', '咚，咚'],
  ['bounce', '弹跳', '越弹越快越轻'], ['ripple', '涟漪', '一串越来越轻的点'], ['charge', '蓄力', '慢慢变强，最后一击'], ['knock', '敲门', '笃笃笃'],
]
const MOST = 8
const titles = new Map([...SINGLE, ...JOINED].map(([feel, title]) => [feel, title]))

async function play(pattern) {
  if (await neri.ui.vibrate(pattern)) return
  // 没有震，说清楚为什么
  const { on } = await neri.ui.haptics()
  throw new Error(on ? '震得太多了，歇几秒再试' : '手机不会震，或者在应用的设置里关掉了震动')
}

neri.ui.page({
  id: 'lab',
  title: '触感实验室',
  description: '点一下就能感受',
  load: async (params, page) => {
    const phone = await neri.ui.haptics()
    const strength = page.state.strength ?? 1
    const after = page.state.after ?? 80
    const mine = page.state.mine ?? []
    const rows = (feels) => feels.map(([feel, title, detail]) => ({
      id: feel, title, detail: `${detail} · ${feel}${phone.tuned.includes(feel) ? ' · 厂家调过' : ''}`,
      onClick: () => play({ feel, strength }),
    }))
    const change = (key) => (value) => { page.state[key] = value; return page.refresh() }
    return [
      !phone.on && { type: 'note', tone: 'warning', text: '现在不会震。请看看应用设置里的震动反馈有没有打开' },
      { type: 'slider', title: '轻重', value: strength, min: 0.1, max: 1, step: 0.1, onChange: change('strength') },
      { type: 'heading', text: '单独一下' },
      { type: 'list', items: rows(SINGLE) },
      { type: 'heading', text: '拼好的' },
      { type: 'list', items: rows(JOINED) },
      { type: 'heading', text: '画一条曲线' },
      {
        type: 'buttons',
        items: [
          ['呼吸', [[0.7, 0.2, 450], [0, 0.2, 450]]], ['拉弓', [[0.5, 0.1, 500], [1, 1, 40], [0, 1, 60]]], ['引擎', [[1, 0, 200], [0.4, 0.3, 150], [1, 0.6, 200], [0, 0.6, 250]]],
        ].map(([title, points]) => ({
          title, style: 'tonal', onClick: () => play({ curve: points.map(([own, sharpness, ms]) => ({ strength: own * strength, sharpness, ms })) }),
        })),
      },
      { type: 'heading', text: '自己拼一段' },
      { type: 'slider', title: '间隔', value: after, min: 0, max: 150, step: 10, unit: ' 毫秒', onChange: change('after') },
      { type: 'text', text: mine.length ? mine.map(({ feel }) => titles.get(feel)).join('、') : `从下面挑几个，最多 ${MOST} 个` },
      {
        type: 'buttons',
        items: ['tick', 'soft', 'click', 'heavy', 'thud'].map((feel) => ({
          title: titles.get(feel), style: 'outline', enabled: mine.length < MOST,
          onClick: () => {
            // 连着点两个时页面还没有重画，要接在现在的后面，不能接在画的时候那一份后面
            const now = page.state.mine ?? []
            if (now.length < MOST) return change('mine')([...now, { feel, strength, after: now.length ? after : 0 }])
          },
        })),
      },
      {
        type: 'buttons',
        items: [
          { title: '震给我看', style: 'primary', enabled: mine.length > 0, onClick: () => play(mine) },
          { title: '清空', style: 'text', enabled: mine.length > 0, onClick: () => change('mine')([]) },
        ],
      },
    ]
  },
})
