/**
 * @neri 1
 * @id starter.server
 * @name 网页遥控
 * @name:en Web remote
 * @description 开放一个端口，在浏览器里看正在放什么、切歌
 * @description:en Opens a port to see what is playing and skip songs from a browser
 * @color #5B7FD6
 * @icon M4 4H20V15H4ZM6 6V13H18V6ZM9 17H15V19H9Z
 * @permission server
 * @permission server.lan
 * @permission player.read
 * @permission player.control
 * @result 模组详情页里出现一个地址，在浏览器里打开就能看到正在放的歌，还能切歌
 * @result:en An address on the mod's page. Open it in a browser to see the song and skip
 */

//zh TODO: 换成你要的网页。网页里不用写密钥，应用认得出请求是哪个网页发来的
//en TODO: change the page. It needs no key, the app can tell which page a request came from
const page = `<!doctype html>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width">
<h1 id="title"></h1>
<button onclick="fetch('/next', { method: 'POST' })">{{下一首|Next}}</button>
<script>
  new EventSource('/events').onmessage = (event) => { title.textContent = JSON.parse(event.data).title }
</script>`

const describe = (song) => ({ title: song ? `${song.title} · ${song.artist}` : '{{没有在播放|Nothing is playing}}' })

neri.server.listen({
  //zh 被别的程序占用时换一个，1024 到 65535 都可以
  //en Pick another one if something else has it, from 1024 to 65535
  port: 8790,
  //zh 让同一网络里的设备也能打开。只想在这台手机上用就删掉这一行和 server.lan 权限
  //en Also for devices in the same network. Remove this line and server.lan to keep it on this phone
  lan: true,
  routes: {
    'GET /': () => ({ html: page }),
    'GET /events': async () => ({ stream: 'song', data: describe((await neri.player.current()).song) }),
    //zh TODO: 加上你要的操作。会改动东西的用 POST
    //en TODO: add what you need. Use POST for anything that changes something
    'POST /next': () => neri.player.next(),
  },
})

neri.on('player.track', ({ song }) => neri.server.push('song', describe(song)))
