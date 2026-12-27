[English](./server_EN.md) | [中文](./server.md)

# Opening a port

A mod can open a port on the phone. When a browser, a shortcut, a script on a computer or a smart home device uses the port, the request goes to a function you wrote. Typical uses:

- Control playback from the browser of a computer or tablet
- Let shortcuts and automation tools skip songs or ask what is playing
- Send the current lyrics and titles to a stream overlay or a desktop widget

A complete example that works as it is: [remote-control.js](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/remote-control.js).

## The shortest version

```js
/**
 * @neri 1
 * @id com.example.now
 * @name What is playing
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

Allow "Open a port" during installation, then copy the address from the page of the mod and open it in a browser on this phone. On a command line:

```bash
curl -H "Authorization: Bearer KEY" http://PHONE:8790/now
```

## Who can use it

| Written as | Who can use it | Permissions |
|---|---|---|
| The default | Apps and browsers on this phone, with the key | `server` |
| `lan: true` | Devices in the same Wi-Fi or hotspot as well, with the key | `server`, `server.lan` |
| `open: true` | Everyone who can reach it, without a key | The same, depending on `lan` |

- Both permissions are high risk and never ticked in advance. With `lan: true` but without `server.lan`, the port still opens, for this phone only.
- Devices on mobile data or a VPN can never connect, whatever was allowed.
- `open: true` is only for public content. The page of the mod keeps warning the user that the port has no key.

## The key

The app creates and checks the key. There is one per mod, stored encrypted and deleted on uninstall. Your script does not deal with it, and it is removed from a request before the script sees it. The other side can send it in three ways:

| How | Good for |
|---|---|
| `?key=KEY` after the address | Opening it in a browser. The app moves the browser to an address that starts with `/~KEY/`, so requests of the page need no key |
| The header `Authorization: Bearer KEY` | Command lines, shortcuts, other programs |
| An address that starts with `/~KEY/` | Automatic, nothing to do. The `path` your script gets does not contain this part |

On the page of the mod the user can copy the address with the key, show it as a QR code and renew the key. After that the old address stops working at once and open connections are closed.

Images, scripts and `fetch` in a page may use `api/next` or `/api/next`. The app can tell which page a request came from. The key is part of the address, so do not pass the address on. The browser tells it to the same port only, never to other websites.

When the mod needs the address itself, for example to show it in a dialog, call `await neri.server.address()`:

```js
{ port: 8790, open: false, local: 'http://127.0.0.1:8790/?key=…', lan: 'http://192.168.1.5:8790/?key=…', problem: null }
```

It is `null` without a port. A `problem` means the port did not open: `in-use` when something else has it, `reserved` when the app needs it, and for `failed` see the logs. The address contains the key, so show it to the user only.

## Routes

The keys of `routes` are a method and a path. `:name` in a path ends up in `request.params`, and paths without `:` come first. `HEAD` goes to the function of `GET` unless it has a route of its own. What no route takes goes to `onRequest`, or is answered with 404 without one.

```js
neri.server.listen({
  port: 8790,
  routes: {
    'GET /playlists/:id': ({ params, query }) => neri.library.songs(params.id)
      .then((songs) => ({ json: songs.slice(0, Number(query.limit ?? 50)) })),
    'POST /queue': async (request) => {
      const { id, title } = request.json()
      if (!id) return { status: 400, text: 'id is missing' }
      await neri.player.enqueue({ source: 'netease', id, title })
    },
  },
  onRequest: ({ method, path }) => ({ status: 404, text: `there is no ${method} ${path}` }),
})
```

A request has:

| Name | Content |
|---|---|
| `method` `path` | The method and the decoded path |
| `params` `query` | Values from the path and after the question mark, all texts |
| `headers` | Headers, names in lowercase, without the key and cookies |
| `remote` | The IP address of the other side |
| `text()` `json()` `form()` `bytes()` | The body. When `json()` meets a malformed one, the other side gets a 400 |

You can return:

| Return | The other side gets |
|---|---|
| `{ json: value }` | JSON |
| `{ html: '…' }` | A page |
| `{ text: '…' }` or a string | Plain text |
| `{ bytes, type: 'image/png' }` | Binary content |
| `{ file: 'www/index.html' }` | A file of a ZIP mod, read by the app. The type follows the extension, and a missing file gives 404 |
| `{ stream: 'channel' }` | A connection that stays open, see the next section |
| Nothing | 204 |

All of them may carry `status` and `headers`. Objects have to be inside `json`. A plain `return song` is an error, so a slip shows at once.

When a function throws, the other side only gets a 500 that points to the logs. The reason and the line are in the logs of the mod. To tell the other side why, return `{ status: 400, text }` or throw an error with a `status` from 400 to 499.

## Pushing

A page does not have to ask again and again, it can listen. A connection answered with `{ stream }` stays open and receives every later `neri.server.push`:

```js
const now = (song) => ({ title: song?.title ?? '' })

neri.server.listen({
  port: 8790,
  routes: {
    // data is the first message, sent at once
    'GET /events': async () => ({ stream: 'now', data: now((await neri.player.current()).song) }),
  },
})

neri.on('player.track', ({ song }) => neri.server.push('now', now(song)))
```

In the page:

```js
new EventSource('/events').onmessage = (event) => {
  title.textContent = JSON.parse(event.data).title
}
```

`push` resolves to how many connections received it. One that does not keep up is disconnected, and the browser connects again by itself.

## Writing the page

- **Use `POST` for everything that changes something.** Browsers and chat apps open links in advance. With `GET /next`, songs would be skipped for no visible reason.
- **Put titles into the page with `textContent`.** They come from the internet. Building `innerHTML` from them lets others write code into your page.
- Pages of other websites cannot use the port by default. If you need that, name them: `origins: ['https://example.com']`. They send the key in the `Authorization` header. `*` is not supported.
- The app adds a few headers such as `Cache-Control: no-store`. You cannot set `Set-Cookie`, `Referrer-Policy`, `Access-Control-…` or `Content-Length` yourself.

## When it can be reached

The port lives in the process of NeriPlayer and **works only while the app is alive**. During playback it is. After a pause in the background, the system may freeze or close the app at any time and the port is out of reach until the app is opened again. Do not build anything on it that has to be online all the time.

- The port opens with the app, without waiting for the script. A script that was idle for 2 minutes is closed and starts again with the next request, so the first one takes a little longer. Keep what has to last in `neri.storage`.
- Turning the mod off, taking the permission away, uninstalling and updating close the port at once.
- Calling `listen` again replaces the settings, which lets users pick a port themselves. Changing only `routes` does not disconnect anyone. `neri.server.stop()` closes the port.
- A request does not count as the user tapping something. Dialogs, copying, sharing and taking songs out of platform playlists only work after a tap, so they are not available here.

## Limits

| What | Limit |
|---|---|
| Port | One per mod, from 1024 to 65535, not the one of the app's listening statistics service |
| Connections at a time | 12, of which 4 may stay open. Further ones get a 503 |
| Request | Headers 8 KB, body 2 MB, sent within 10 seconds, with a `Content-Length` |
| Answer | 5 MB, within 20 seconds, or the other side gets a 504 |
| One pushed message | 250,000 characters |
| Protocol | HTTP/1.1 only, no HTTPS and no WebSocket |

Nothing is encrypted. In a network you do not trust, others may see the content and the key, so let users turn `lan` off.

## Trying it out

The trial run of the editor and `mod_run` for AI tools hand a request straight to a route, without a port and without a key. The name is `server.` and the route, for example `server.GET /now`. `text` is the first parameter of the path, or the body when the path has none. Replace the rest with `input`:

```json
{ "id": "com.example.now", "part": "server.GET /playlists/:id", "text": "1", "input": { "query": "limit=5" } }
```
