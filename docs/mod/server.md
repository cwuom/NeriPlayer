[English](./server_EN.md) | [中文](./server.md)

# 开放端口

模组可以在手机上开放一个端口。浏览器、快捷指令、电脑上的脚本或者家里的智能设备访问这个端口，请求就会交给你写的函数。常见的用法：

- 用电脑或平板的浏览器遥控播放
- 让快捷指令、自动化工具切歌，或者查询正在放什么
- 把当前的歌词、歌名推给直播画面或桌面小工具

能直接用的完整例子是 [remote-control.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/remote-control.js)。

## 最短的写法

```js
/**
 * @neri 1
 * @id com.example.now
 * @name 现在在放什么
 * @permission server
 * @permission player.read
 * @permission player.control
 */

neri.server.listen({
  port: 8790,
  routes: {
    'GET /now': async () => ({ json: (await neri.player.current()).song }),
    'POST /next': () => neri.player.next(),
  },
})
```

安装时同意“开放端口”，再到模组详情页复制地址，在这台手机的浏览器里打开就行。命令行里可以这样用：

```bash
curl -H "Authorization: Bearer 密钥" http://手机地址:8790/now
```

## 谁能访问

| 写法 | 谁能访问 | 需要的权限 |
|---|---|---|
| 默认 | 这台手机上的程序和浏览器，要带密钥 | `server` |
| `lan: true` | 再加上同一个 Wi-Fi 或热点里的设备，要带密钥 | `server`、`server.lan` |
| `open: true` | 不用密钥，能连上的都可以 | 同上，看有没有写 `lan` |

- 两项权限都是高风险，安装时不会替用户勾选。写了 `lan: true` 而用户没有同意 `server.lan` 时，端口照常开放，但只有这台手机能访问。
- 移动网络和 VPN 上的设备永远连不进来，同意了也不行。
- `open: true` 只适合放公开的内容。详情页会一直提醒用户这个端口没有密钥。

## 密钥

密钥由应用生成和核对，每个模组一个，加密保存，卸载时删除。脚本不需要处理它，请求里的密钥在交给脚本之前就拿掉了。对方有三种带法：

| 带法 | 适合 |
|---|---|
| 地址后面加 `?key=密钥` | 用浏览器打开。应用会把浏览器带到 `/~密钥/` 开头的网址，网页里的请求不用再带 |
| 请求头 `Authorization: Bearer 密钥` | 命令行、快捷指令、其他程序 |
| 网址以 `/~密钥/` 开头 | 自动的，不用管。脚本收到的 `path` 里没有这一段 |

用户在模组详情页可以复制带密钥的地址、显示二维码、更换密钥。更换以后旧地址马上失效，正在连着的也会断开。

网页里的图片、脚本和 `fetch` 写成 `api/next` 或 `/api/next` 都可以，应用认得出是哪个网页发来的。密钥在网址里，所以网址不要发给别人；浏览器只把它告诉同一个端口，不会告诉别的网站。

模组自己要用地址时（例如在弹窗里显示），调用 `await neri.server.address()`：

```js
{ port: 8790, open: false, local: 'http://127.0.0.1:8790/?key=…', lan: 'http://192.168.1.5:8790/?key=…', problem: null }
```

没有开放端口时是 `null`。`problem` 不是 `null` 表示没有开成：`in-use` 是被别的程序占着，`reserved` 是应用自己要用，`failed` 看日志。地址里带着密钥，只给用户自己看。

## 路由

`routes` 的键是方法加路径。路径里 `:名字` 的部分会放进 `request.params`；写明的路径先于带 `:` 的。没有单独写 `HEAD` 时，`HEAD` 请求交给 `GET` 的函数。没有匹配上的交给 `onRequest`，没写 `onRequest` 就回答 404。

```js
neri.server.listen({
  port: 8790,
  routes: {
    'GET /playlists/:id': ({ params, query }) => neri.library.songs(params.id)
      .then((songs) => ({ json: songs.slice(0, Number(query.limit ?? 50)) })),
    'POST /queue': async (request) => {
      const { id, title } = request.json()
      if (!id) return { status: 400, text: '要有 id' }
      await neri.player.enqueue({ source: 'netease', id, title })
    },
  },
  onRequest: ({ method, path }) => ({ status: 404, text: `没有 ${method} ${path}` }),
})
```

请求里有：

| 名字 | 内容 |
|---|---|
| `method` `path` | 方法，已经解码的路径 |
| `params` `query` | 路径和问号后面的参数，都是文字 |
| `headers` | 请求头，名字一律小写，没有密钥和 Cookie |
| `remote` | 对方的 IP 地址 |
| `text()` `json()` `form()` `bytes()` | 请求内容。`json()` 遇到写错的内容时，对方会得到 400 |

可以返回：

| 返回 | 对方得到 |
|---|---|
| `{ json: 值 }` | JSON |
| `{ html: '…' }` | 网页 |
| `{ text: '…' }` 或者一段字符串 | 纯文本 |
| `{ bytes, type: 'image/png' }` | 二进制内容 |
| `{ file: 'www/index.html' }` | ZIP 模组包里的文件，由应用直接读，类型看扩展名，没有这个文件时回答 404 |
| `{ stream: '频道' }` | 一直开着的连接，见下一节 |
| 什么都不返回 | 204 |

都可以加上 `status` 和 `headers`。对象必须放在 `json` 里，直接 `return song` 会报错，这样写漏了马上就能发现。

函数抛出错误时，对方只会得到 500 和一句“看日志”，原因和行号写在模组的日志里。想把原因告诉对方，就返回 `{ status: 400, text }`，或者抛出带 `status`（400 到 499）的错误。

## 推送

网页不用反复来问，让它听着就行。返回 `{ stream }` 的连接会一直开着，之后每次 `neri.server.push` 都会送到：

```js
const now = (song) => ({ title: song?.title ?? '' })

neri.server.listen({
  port: 8790,
  routes: {
    // data 是接上以后马上收到的第一条
    'GET /events': async () => ({ stream: 'now', data: now((await neri.player.current()).song) }),
  },
})

neri.on('player.track', ({ song }) => neri.server.push('now', now(song)))
```

网页里：

```js
new EventSource('/events').onmessage = (event) => {
  title.textContent = JSON.parse(event.data).title
}
```

`push` 返回发给了几个连接。对方收得太慢会被断开，浏览器会自己重新连上。

## 写网页时要注意

- **会改动东西的都用 `POST`。** 浏览器、聊天软件会自己预先打开链接，用 `GET /next` 切歌会莫名其妙地跳歌。
- **歌名用 `textContent` 放进网页。** 歌名来自网络，拼进 `innerHTML` 等于让别人在你的网页里写代码。
- 别的网站的网页默认访问不了这个端口。确实需要时写明是哪些：`origins: ['https://example.com']`，对方用 `Authorization` 头带密钥。不支持 `*`。
- 应用会加上 `Cache-Control: no-store` 等几个请求头，`Set-Cookie`、`Referrer-Policy`、`Access-Control-…`、`Content-Length` 不能自己写。

## 什么时候能访问

端口开在 NeriPlayer 的进程里，**只在应用活着的时候有效**。放着歌的时候应用一直活着；暂停以后切到后台，系统随时可能冻结或者关掉它，那时就连不上了，再打开应用就恢复。不要用它做必须一直在线的事。

- 应用启动后端口会自动开上，不用等脚本运行。脚本闲置 2 分钟会关闭，有请求来时再启动，第一个请求会慢一点。要保留的内容请存进 `neri.storage`。
- 关掉模组、收回权限、卸载、更新脚本时，端口马上关上。
- 再调用一次 `listen` 会换成新的设置，适合让用户自己选端口。只改 `routes` 不会断开正在连着的人。`neri.server.stop()` 关上端口。
- 请求不算用户的操作，所以弹窗、复制、分享和移出平台歌单里的歌这些“用户点了以后才能用”的接口，在这里不能用。

## 限制

| 项目 | 限制 |
|---|---|
| 端口 | 每个模组一个，1024 到 65535，不能是应用的听歌统计服务在用的 |
| 同时的连接 | 12 个，其中一直开着的最多 4 个，多出来的得到 503 |
| 请求 | 请求头 8 KB，内容 2 MB，10 秒内要发完，必须有 `Content-Length` |
| 回答 | 5 MB，20 秒内要有结果，不然对方得到 504 |
| 一条推送 | 25 万个字符 |
| 协议 | 只有 HTTP/1.1，没有 HTTPS 和 WebSocket |

内容没有加密。在不信任的网络里，别人有可能看到传输的内容和密钥，请让用户能关掉 `lan`。

## 试运行

编辑器的试运行和 AI 工具的 `mod_run` 可以直接把一个请求交给路由，不经过端口，也不需要密钥。名字是 `server.` 加上路由，例如 `server.GET /now`。`text` 是路径里的第一个参数，路径没有参数时是请求内容；其他部分用 `input` 替换：

```json
{ "id": "com.example.now", "part": "server.GET /playlists/:id", "text": "1", "input": { "query": "limit=5" } }
```
