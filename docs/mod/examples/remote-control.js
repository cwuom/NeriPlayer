/**
 * @neri 1
 * @id com.example.remote-control
 * @name 网页遥控器
 * @version 1.0.0
 * @author NeriPlayer
 * @description 在电脑、平板或另一台手机的浏览器里看正在放什么、切歌、调进度，也能给快捷指令和脚本用
 * @color #5B7FD6
 * @icon M4 4H20V15H4ZM6 6V13H18V6ZM9 17H15V19H9Z
 * @permission server
 * @permission server.lan
 * @permission player.read
 * @permission player.control
 * @setting {"key":"lan","type":"switch","title":"让其他设备也能遥控","description":"关掉以后只有这台手机上的浏览器能打开","default":true}
 * @setting {"key":"port","type":"text","title":"端口","description":"被别的程序占用时换一个，1024 到 65535","default":"8790"}
 */

// 装好以后，在模组详情页复制地址，或者用另一台手机扫那里的二维码。
//
// 地址里的密钥由应用生成和核对，这里不用管。网页里的请求也不用写密钥，
// 应用认得出它们是哪个网页发来的。命令行里这样用：
//   curl -H "Authorization: Bearer 密钥" -X POST http://手机地址:8790/api/next

// 歌名来自网络，只能用 textContent 放进网页，不能拼进 innerHTML
const PAGE = `<!doctype html>
<html lang="zh">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width">
<title>NeriPlayer 遥控器</title>
<style>
  :root { color-scheme: light dark; font: 16px/1.5 system-ui, sans-serif }
  body { max-width: 22rem; margin: 8vh auto; padding: 0 1.5rem; text-align: center }
  img { width: 100%; aspect-ratio: 1; object-fit: cover; border-radius: 1rem; background: #8883 }
  h1 { font-size: 1.25rem; margin: 1.25rem 0 0 }
  p { margin: 0; opacity: .7 }
  input { width: 100%; margin: 1.25rem 0 }
  button { font: inherit; padding: .7rem 1.1rem; border: 0; border-radius: 999px; background: #5B7FD633; color: inherit }
</style>
<img id="cover" alt="">
<h1 id="title"></h1>
<p id="artist"></p>
<input id="position" type="range" min="0" aria-label="进度">
<div>
  <button data-action="previous">上一首</button>
  <button data-action="toggle" id="toggle"></button>
  <button data-action="next">下一首</button>
</div>
<script>
  const $ = (id) => document.getElementById(id)
  const send = (action, body) => fetch('/api/' + action, { method: 'POST', body: body && JSON.stringify(body) })
  let state = null, received = 0
  const position = () => Math.min(state.durationMs, state.positionMs + (state.playing ? (Date.now() - received) * state.speed : 0))
  const show = () => {
    document.title = state.title || 'NeriPlayer 遥控器'
    $('title').textContent = state.title || '没有在播放'
    $('artist').textContent = state.artist
    $('toggle').textContent = state.playing ? '暂停' : '播放'
    $('position').max = state.durationMs
    if ($('cover').getAttribute('src') !== state.cover) $('cover').src = state.cover
  }
  document.querySelectorAll('[data-action]').forEach((button) => { button.onclick = () => send(button.dataset.action) })
  $('position').onchange = (event) => send('seek', { positionMs: Number(event.target.value) })
  setInterval(() => { if (state && !$('position').matches(':active')) $('position').value = position() }, 500)
  new EventSource('/events').onmessage = (event) => { state = JSON.parse(event.data); received = Date.now(); show() }
</script>
</html>`

const describe = ({ song, playing, positionMs, durationMs, speed }) => ({
  title: song?.title ?? '', artist: song?.artist ?? '', cover: song?.coverUrl ?? '', playing, positionMs, durationMs, speed,
})

const now = async () => describe(await neri.player.current())

function open() {
  neri.server.listen({
    port: Number(neri.settings.get('port')),
    lan: neri.settings.get('lan'),
    routes: {
      'GET /': () => ({ html: PAGE }),
      'GET /events': async () => ({ stream: 'player', data: await now() }),
      'GET /api/now': async () => ({ json: await now() }),
      // 会改动东西的都用 POST：浏览器会自己预先打开 GET 的地址，那样会误切歌
      'POST /api/toggle': () => neri.player.toggle(),
      'POST /api/next': () => neri.player.next(),
      'POST /api/previous': () => neri.player.previous(),
      'POST /api/seek': async (request) => {
        const { positionMs } = request.json()
        if (!(positionMs >= 0)) return { status: 400, text: 'positionMs 要是不小于 0 的数字' }
        await neri.player.seek(positionMs)
        // 拖动进度没有事件，暂停时更不会有别的消息，自己告诉开着的网页
        neri.server.push('player', { ...(await now()), positionMs })
      },
    },
  })
}

open()
neri.settings.onChange(open)

// 换歌和暂停时推给开着的网页，网页不用反复来问
const push = (state) => neri.server.push('player', describe(state))
neri.on('player.track', push)
neri.on('player.state', push)
