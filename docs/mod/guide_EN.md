[English](./guide_EN.md) | [中文](./guide.md)

# Mod developer guide

This page describes all of API level 1, feature by feature. If this is your first mod, read the [README](./README_EN.md#your-first-mod) first. For permissions and safe coding, see [Security](./security_EN.md). [Mods made of several files](./packages_EN.md) explains how to split a mod and how its files use each other.

- [1. Manifest](#1-manifest)
- [2. How scripts run](#2-how-scripts-run)
- [3. Settings](#3-settings)
- [4. Network access](#4-network-access)
- [5. Storing data](#5-storing-data)
- [6. Music sources](#6-music-sources)
- [7. Events, the player and playlists](#7-events-the-player-and-playlists)
- [8. Hooks: stepping in before the app acts](#8-hooks-stepping-in-before-the-app-acts)
- [9. Menus, dialogs, messages and sharing](#9-menus-dialogs-messages-and-sharing)
- [10. Icons](#10-icons)
- [11. Dynamic background](#11-dynamic-background)
- [12. Visual effects](#12-visual-effects)
- [13. Interface text and theme color](#13-interface-text-and-theme-color)
- [14. Date-based appearance](#14-date-based-appearance)
- [15. Encryption, encoding and compression](#15-encryption-encoding-and-compression)
- [16. Debugging](#16-debugging)
- [17. Limits at a glance](#17-limits-at-a-glance)

## 1. Manifest

The comment block at the very top of the file is the manifest. In a mod of several files it belongs into `mod.js`. From this comment alone the app knows the mod's name and the permissions it needs. It does not have to run the code first.

```js
/**
 * @neri 1
 * @id com.example.my-mod
 * @name My mod
 * @name:zh 我的模组
 * @version 1.0.0
 * @author Your name
 * @description What it does, in one sentence
 * @description:zh 一句话说清楚它做什么
 * @homepage https://example.com/my-mod
 * @update https://example.com/my-mod.zip
 * @color #4FA3D9
 * @icon M12 2L22 20H2Z
 * @permission network api.example.com *.cdn.example.com
 * @permission storage
 * @setting {"key":"enabled","type":"switch","title":"Enabled","title:zh":"启用","default":true}
 */
```

| Tag | Required | Description |
|---|---|---|
| `@neri` | Yes | API level, currently `1`. A script without this line is treated as an LX Music (洛雪) source |
| `@id` | Yes | Segments of lowercase letters, digits, `-` and `_`, joined by dots. At least two segments, at most 64 characters. With exactly two segments, the second one must not be `json` or `txt`. Do not change it after release, because a changed ID is a different mod. IDs starting with `neri.` are reserved for the mods that come with the app |
| `@name` | Yes | The displayed name |
| `@version` `@author` `@description` `@homepage` | No | Shown in the list and on the details page. At most 256 characters each |
| `@update` | No | The https address of new versions, a `.zip` or a `.js`, used when the user taps **Check for updates** |
| `@permission` | No | One per line, see the [permission table](./security_EN.md#permissions). `network` is followed by host names |
| `@setting` | No | One setting per line, see [section 3](#3-settings) |
| `@icon` | No | The icon shown in the list: an SVG path on a 24×24 canvas. Overlapping parts are cut out. With `stroke=1.8 ` in front, only the lines are drawn. Without it, the first character of the name is shown |
| `@color` | No | The icon color, written as `#RRGGBB`. Only the hue is used. The app picks the lightness to suit the light or dark theme |

**Multiple languages.** Add `:language` to `@name`, `@description`, `@author` or `@homepage` and it is used when the interface is in that language, for example `@name:en` or `@description:zh-TW`. All other tags are the same in every language, so permissions and hosts never change with it. The app looks for the full tag first (`zh-TW`), then the main language (`zh`), then `:en` when the interface is not in Chinese, and falls back to the one without a language. The app has 15 interface languages; Chinese and English texts are enough for everyone to understand a mod. `title` and `description` in a setting's JSON can be written as `"title:en"` in the same way. Mods of several files can write `%key%` and keep the texts in the [`i18n` folder](./packages_EN.md#4-texts-and-translations).

**How to write hosts.**

| Written as | Matches |
|---|---|
| `api.example.com` | This host only |
| `*.example.com` | All subdomains, but not `example.com` itself |
| `api.example.com:8443` | Port 8443 on this host. Without a port, only the default port is allowed |
| `*` | Any host. Shown as high risk |
| Nothing | Only the server that the user types into the sign-in form. `account` must be requested as well |

## 2. How scripts run

Understanding this section avoids most "sometimes it works, sometimes it doesn't" problems.

1. **It runs once at install time.** The app runs the whole script and records what it registers (source, menus, hooks, effects, text and so on) as a snapshot.
2. **It does not run when the app starts.** The interface is shown straight from the snapshot, so startup stays fast no matter how many mods are installed.
3. **It runs only when needed.** When the user opens your source, taps a menu item or triggers a hook, the app starts the script and then calls the matching function.
4. **It is shut down when idle.** A script is closed after 2 minutes with nothing to do, or 10 minutes if it subscribes to events (`neri.settings.onChange` counts as one). The next time it is needed, it runs again from the beginning.

Four rules follow from this:

- Register things at the top level of the script, not after some asynchronous operation. The snapshot records what has been registered up to that point. Registering later also works, but every new run has to wait for it again.
- Do not use the network or do slow computation at the top level. That code runs at install time and every time the script starts, and is interrupted after 8 seconds.
- Variables last only for the current run. Store anything you want to keep in `neri.storage`.
- Synchronous code in a callback must not take more than 4 seconds, or it is interrupted. After 3 timeouts, out-of-memory failures or crashes of the script process within 10 minutes, the mod is turned off automatically. Time spent waiting for the network does not count.

The runtime is QuickJS. It supports ES2023 syntax and the standard library, but has no `Intl`. There is no DOM and there are no built-in Node.js modules. `eval` and `new Function` are not available, and `import` only reads [files of the same package](./packages_EN.md#3-use-other-files). `console`, `setTimeout`, `setInterval` (250 ms at the shortest) and the matching clear functions can be used directly.

Use `neri.has('feature name')` to check whether the app has a feature. Examples are `'ui.icon'` and `'source.explore'`. All names are listed under `Feature` in [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/neri-mod.d.ts).

```js
if (neri.has('ui.icon')) neri.ui.icon('nav.home', 'M3 11L12 3L21 11V21H3Z')
```

## 3. Settings

Declare settings in the manifest and the app draws them with its own controls, so they look like all other settings. No permission is needed.

```js
/**
 * @setting {"key":"region","type":"select","title":"Content region","default":"cn","options":[{"value":"cn","title":"Mainland China"},{"value":"global","title":"Global"}]}
 * @setting {"key":"speed","type":"slider","title":"Speed","description":"1 is the original speed","min":0,"max":3,"step":0.1,"default":1}
 * @setting {"key":"notify","type":"switch","title":"Tell me when it is done","default":true}
 * @setting {"key":"server","type":"text","title":"Backup address","default":""}
 */
```

| `type` | Value type | Extra fields |
|---|---|---|
| `switch` | Boolean | |
| `select` | String | `options`: an array of `{ value, title }`. With more than 4 options they are laid out as rows of buttons |
| `slider` | Number | `min`, `max`, `step` |
| `text` | String | |
| `button` | no value | runs your function when tapped, see [Buttons](#buttons) below |

`key` starts with a letter and can contain only letters, digits and underscores. Each setting takes one line, and the JSON cannot contain line breaks.

```js
neri.settings.get('region')   // 'cn'
neri.settings.all()           // { region: 'cn', speed: 1, notify: true, server: '' }
neri.settings.onChange((all) => apply(all))
```

If a setting affects the appearance, always use `onChange`. When you subscribe to it and the user changes a setting, the app starts the script so that it can register again. Without a subscription, the change takes effect only the next time the script runs.

```js
function apply() {
  neri.ui.background({ speed: neri.settings.get('speed') })
}
apply()
neri.settings.onChange(apply)
```

### Buttons

For actions that are not about one song, such as clearing a history, exporting or testing a connection. No permission is needed.

```js
/**
 * @setting {"key":"clear","type":"button","title":"Clear the history","description":"This cannot be undone"}
 */
neri.settings.onClick('clear', async () => {
  await neri.storage.remove('history')
})
```

Once the user has tapped the button, the function can use [dialogs and sharing](#dialogs), or [ask them to turn on a switch](#asking-for-a-permission-or-an-option).

## 4. Network access

Permission: `network hosts…`. Reaching a router or NAS at home also needs `network.lan`.

```js
const response = await neri.http.fetch('https://api.example.com/songs', {
  method: 'POST',
  headers: { 'X-Client': 'my-mod' },
  body: { page: 1 },      // objects are turned into JSON, and Content-Type is added
  timeout: 10000,
})
if (!response.ok) throw new Error(`The server returned ${response.status}`)
const data = response.json()
```

| Option | Default | Description |
|---|---|---|
| `method` | `GET` | |
| `headers` | None | |
| `body` | none | A string, `Uint8Array`, `ArrayBuffer`, `URLSearchParams` (sent as a form), or an object that can be turned into JSON |
| `timeout` | 15000 | Milliseconds, at most 60000 |
| `binary` | `false` | When `true`, the response is read as binary. Get it with `response.bytes()` |
| `redirect` | `'follow'` | With `'manual'`, redirects are not followed. Read `response.headers.location` yourself |

The result has `ok`, `status`, `headers` (names are always lowercase), `url` (the final address after redirects), `text()`, `json()` and `bytes()`. Unlike in a browser, `text()` and `json()` return the result directly, not a Promise. Adding `await` does no harm.

The app makes the request on the mod's behalf, so a few rules apply:

- The host is checked again on every redirect, and there can be at most 5 redirects.
- No cookies of any platform are sent, and cookies set by the server are not saved. If you need them, read `response.headers['set-cookie']` and send them yourself.
- A request can be at most 2 MB, a response at most 8 MB, and at most 32 requests can run at the same time.
- Plain http is allowed, but the address must not point to this device or the local network unless the mod has `network.lan`.

For the other direction, where browsers, computers or shortcuts use your mod, see [Opening a port](./server_EN.md).

## 5. Storing data

Permission: `storage`.

```js
await neri.storage.set('history', [{ id: '1', at: Date.now() }])
const history = (await neri.storage.get('history')) ?? []
await neri.storage.remove('history')
const keys = await neri.storage.keys()
```

You can store anything that can be turned into JSON, up to 1 MB in total. A key that was never stored returns `null`. The data is not encrypted, is not synced to other devices, and is deleted when the mod is uninstalled. For credentials, use [sign-in](#sign-in), where they are encrypted.

## 6. Music sources

Permission: `source`, and usually `network` too. For a complete example see [platform-source.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/platform-source.js). For a real one that works right away see [internet-archive.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/internet-archive.js).

This section says how to write each field. For the reasons behind it, and for how to make a platform feel built in, read [Making a platform that feels built in](./native-platform_EN.md). Its example is [native-platform.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/native-platform.js).

```js
neri.source({
  name: 'Example Platform',
  search, url, lyric, playlists, playlist, explore,
})
```

Each mod can have at most one source. Everything except `name` can be left out. For each function you write, the matching entry appears in the interface:

| Function | Appears in | Returns |
|---|---|---|
| `search(query, page, kind)`, `suggest(text)` | Search on the Explore page | See [Search](#search) |
| `explore({ tag, page })`, `exploreMore(section, page)` | The Explore page | See [Explore and Home](#explore-and-home) |
| `home()` | Home | See [Explore and Home](#explore-and-home) |
| `playlists()` | Its own tab in Library | A list of playlists |
| `playlist(id, page)`, `album(id, page)` | An opened playlist or album | A list of songs, with a fuller header if you like |
| `artist(id)`, `artistItems(id, tab, page)` | An opened artist | See [Artist and album pages](#artist-and-album-pages) |
| `url(song, quality, request)` | Playback, downloads, preloading | A stream address |
| `lyric(song)` | The player page | Lyrics |
| `create(title)`, `add(id, songs)`, `remove(id, songs)` | Library, the menu of a song, the playlist page | See [Letting the user edit playlists](#letting-the-user-edit-playlists) |
| `like(song, liked)`, `liked(songs)` | The heart of a song | See [Syncing liked songs](#syncing-liked-songs) |
| `save(target, saved)`, `savedAlbums(page)`, `savedArtists(page)` | Saving playlists, albums and artists, and Library | See [Saving playlists, albums and artists](#saving-playlists-albums-and-artists) |
| `comments`, `comment`, `likeComment` | Comments on the player page | See [Comments](#comments) |
| `link(target)`, `linkHosts`, `open(url)` | The share menu, the search box on the Explore page | See [Links](#links) |
| `similar(song)`, `radio({ song, recent })` | The More menu of the player page, Library | See [Endless playback](#endless-playback) |
| `played({ song, playedMs, completed })` | A switch in the account card | See [Reporting plays](#reporting-plays) |
| `login` | Settings → Accounts | See [Sign-in](#sign-in) |

Pages start at 1. Returning an array means there is only one page. If there is a next page, return `{ items, hasMore: true }`.

Each source has its own tab in Explore and Library, with its `name` and `icon`. `icon` is an icon path, written as described in [Icons](#10-icons). The songs of this source also carry it on the player page and in lists to show where they come from. Without it, the app uses its own icon for mods.

The user decides the order of the tabs by long-pressing and dragging them in Explore or Library. A mod cannot change its own position. The tab disappears when the mod is turned off and returns to its old place when the mod is turned on again.

### Songs and playlists

```js
const toSong = (track) => ({
  id: String(track.id),            // required. Saved in the user's playlists and passed back unchanged years later
  title: track.title,              // required
  artists: [{ id: 'a1', name: 'Artist One' }, { id: 'a2', name: 'Artist Two' }],
  album: { id: 'b1', title: 'Album' },
  durationMs: 215000,
  coverUrl: 'https://cdn.example.com/1.jpg',
  badges: ['Preview', { text: 'Exclusive', tone: 'tertiary' }],
  disabled: track.playable ? null : 'Not available in this region',
})
const toPlaylist = (list) => ({ id: list.id, title: list.name, description: '', coverUrl: list.cover, songCount: 30 })
```

`id` matters most. Use the platform's own permanent ID. Do not use the position in a list, and do not put an address that expires in it. The host of the cover must be in the list of allowed hosts. Covers from other hosts are not shown.

Everything except `id` and `title` can be left out:

| Field | Meaning |
|---|---|
| `artists` | Artists with an ID. When you also write `artist()`, the menu of the song and the player page can open the artist page. Without an ID use `artist`, a string or an array |
| `album` | As `{ id, title }`, and with `album()`, the menu of the song can open the album page. Without an ID write a string |
| `badges` | Small labels next to the title. You decide what they say. At most 3, each with at most 16 characters. `tone` can be `primary`, `secondary`, `tertiary` or `error`, and the colors follow the theme of the user |
| `disabled` | The reason why this song cannot be played. The song is dimmed, a tap shows this text, and the song never enters the play queue |

These fields are saved with the song in the play queue and in playlists, so they are still there after the app is opened again.

### Search

```js
searchKinds: ['songs', 'albums', 'artists', 'playlists', { id: 'live', title: 'Live', type: 'songs' }],

async search(query, page, kind) {
  const result = await api('/search', { q: query, page, type: kind })
  return { items: result.items.map(CONVERT[kind]), hasMore: result.hasMore }
},

suggest: async (text) => (text ? api('/suggest', { q: text }) : api('/hot')),
```

`searchKinds` are the kinds the user can switch between above the results. The four ready-made names use the titles of the app. For your own, write `{ id, title, type }`. `type` says what the list holds, and without it the list holds songs. `kind` is the `id` the user chose, and each kind has its own pages. Without `searchKinds`, only songs are searched.

`suggest` returns the words below the search field, at most 20. Before the user types anything, `text` is empty, and you can return popular searches.

An album is `{ id, title, artist, artists, coverUrl, description, songCount, date, badges }`, and an artist is `{ id, name, coverUrl, detail }`. `detail` is the small line below the name.

### Artist and album pages

```js
async artist(id) {
  const info = await api(`/artists/${id}`)
  return {
    name: info.name,
    coverUrl: info.avatar,
    backdropUrl: info.banner,                  // the large picture of the header, the portrait by default
    description: info.bio,
    facts: ['1.2M followers', '86 songs'],     // at most 6
    tabs: ['songs', 'albums', { id: 'live', title: 'Live', type: 'songs' }],
  }
},
artistItems: async (id, tab, page) => toPage(await api(`/artists/${id}/${tab}`, { page }), CONVERT[tab]),

async album(id, page) {
  const info = await api(`/albums/${id}`, { page })
  return { items: info.tracks.map(toSong), hasMore: info.hasMore, description: info.about, date: info.released }
},
```

Both pages open from search results, from the menu of a song and from the player page, and look like the built-in ones. When a song has several artists, the app lets the user choose one first. `tabs` holds at most 8 entries, written like `searchKinds`. Without it, the tabs are songs and albums.

Besides the songs, `album()` and `playlist()` can fill in the header on the first page. Whatever you leave out stays as it was in the list. An album takes `title`, `artist`, `artists`, `coverUrl`, `description`, `songCount`, `date` and `badges`. A playlist takes `title`, `description`, `coverUrl`, `songCount`, `creator`, `playCount`, `saved` and `editable`. The `description` takes no room in the list. Users open it with Details in the menu at the top right, and without one the item is not there. Older versions of the app show it above the songs, `neri.has('source.about.sheet')` tells them apart.

Your own pages can open them too, see [Opening other pages](./pages_EN.md#6-opening-other-pages).

### Explore and Home

```js
tags: ['Pop', 'Folk', { id: 'jp', title: 'Japanese' }],

async explore({ tag, page }) {
  if (tag) return { items: await sectionsOf(tag, page), hasMore: page < 5 }
  return [
    { id: 'daily', title: 'Recommended playlists', type: 'playlists', more: true, items: lists.map(toPlaylist) },
    { title: 'New songs', type: 'songs', items: tracks.map(toSong) },
    { title: 'Popular artists', type: 'artists', items: singers.map(toArtist) },
  ]
},
exploreMore: async (section, page) => toPage(await api(`/more/${section}`, { page }), section === 'daily' ? toPlaylist : toSong),
```

`explore()` returns a number of sections, at most 20 at a time. Each section is a row of playlists, albums or artists, or a group of songs. Without `type` it holds playlists. `tags` are the choices at the top, and `tag` is `null` while the user has chosen none.

When a chosen tag returns only one section, it fills the page as a list. Return the same `id` or title for the following pages, and what is new is added below. With several sections each one is a row, and a section that is already there does not grow, so give new sections when the user reaches the end.

The `name` of the source, tags, search kinds, the tabs of an artist and the `title` of a section can be written per language, such as `'title:en': 'Daily'`, which is used while the app is in English.

With an `id` and `more: true`, the title of a section opens the whole list. `exploreMore` returns its content, which has the same type as the section.

```js
home: async () => [
  { id: 'today', title: 'Daily songs', type: 'songs', more: true, items: (await api('/daily')).map(toSong) },
],
```

`home()` is written like the sections of `explore()`, and its content appears on the Home page of the app. Each section is listed in **Settings → Home and library → Home sections**, where the user can move and hide it. New sections come after "Continue". The app remembers the place by `id`, so write an `id` and never change it.

The content of Home is saved. When the app opens, it shows the last content first and asks again after 30 minutes. When the user pulls Home down, it asks right away. The user may not be using your mod at that moment, so `home()` cannot open dialogs. If the user is not signed in, return an empty array and do not throw an error.

### Stream addresses

```js
async url(song, quality) {
  const result = await api(`/stream/${encodeURIComponent(song.id)}`, { quality })
  if (!result.url) throw new Error('This song cannot be played right now')   // this text is shown to the user
  return { url: result.url, quality: 'high', headers: { Referer: 'https://example.com/' } }
}
```

`quality` is the level set by the user: `standard`, `high`, `lossless` or `hires`. If you support only some of them, declare them with `qualities: ['standard', 'high']`. The app then switches to the closest level that is not higher than the user's setting.

You can return the address as a string, or return an object:

| Field | Description |
|---|---|
| `url` | The stream address. Its host must be in the list of allowed hosts |
| `urls` | Backup addresses, tried in order when the previous one cannot be opened. At most 16 together with `url` |
| `headers` | Extra request headers for the player to send when it requests the audio |
| `mimeType` | For example `audio/flac`. Set it if you can, as it saves one round of detection |
| `quality` | The quality actually provided. Always set it when it differs from what the user asked for. The interface shows the value you give |
| `durationMs` | The actual duration |
| `preview`, `notice` | Only a clip, and what to tell the user. See [Clips, memberships and songs that cannot be played](#clips-memberships-and-songs-that-cannot-be-played) |
| `available` | The qualities this song has, for example `['standard', 'high']`. The quality panel on the player page then lists only these |
| `expiresInMs` | How long the address works, in milliseconds. The app asks for a new one in time, so playback does not break off |
| `fileId` | An id of the file. When the address changes and the id does not, the cache and a half finished download can still be used |
| `size`, `md5` | Size of the file in bytes and its MD5, checked after a download. Leave them out when unsure, as a wrong value makes the download fail |
| `codec`, `bitrateKbps`, `sampleRateHz`, `bitDepth` | Codec, bit rate, sample rate and bit depth, only shown |

The stream address may expire. The app asks again every time the song is played. The third parameter says why it asks this time:

```js
async url(song, quality, { reason, network, rejected }) {
  // reason: play now, next (the next song in advance), refresh (a new address), download, cast
  // network: wifi, cellular, offline, or null when unknown
  // rejected: the address that did not work, { url, status }, or null
  const skip = rejected && new URL(rejected.url).hostname
  return pickServer(await serversOf(song, quality), skip)
}
```

When a server refuses an address, the app first tries the ones in `urls` and then asks once more with `rejected`. If the new one fails too, the song counts as unplayable and the app stops asking, so give another address and do not repeat the old one. When the connection fails or the server drops it, the app tries several times by itself, as it does for the built-in platforms. Your script needs no retries of its own.

Casting and listening together on the local network need the address of a whole file. For a song that only has `.m3u8` addresses the user is told that it cannot be played there.

`.m3u8` playlists can be played too. The hosts of the segments and keys inside the playlist must also be in the list of allowed hosts. Others are refused, and the log names the host. `headers` are sent only for the address of the playlist itself. Downloads can only join plain audio segments (AAC, MP3) without encryption. If you have the address of a whole file, add it to `urls`: downloads prefer it.

### Clips, memberships and songs that cannot be played

The app knows nothing about the rules of your platform. Whether a song may be played, why not, and where to sort it out is for you to say. The app shows what you write.

When there is only a clip, add `preview`:

```js
return {
  url: clip.url,
  preview: { startMs: 60000, endMs: 90000 },     // true when you do not know which part of the song it is
  notice: { text: 'A 30 second clip. Members hear the whole song', action: { title: 'Become a member', page: 'member' } },
}
```

`notice` is shown when it starts. It can be a plain text, and without it the app uses its own words. A clip is cached on its own, so it is not played once the whole song is available, and it is never downloaded as the song.

When a song cannot be played, throw `neri.source.refused` and do not return an empty address:

```js
throw neri.source.refused({
  reason: 'member',                               // login, member, purchase, region, unavailable, limit, or a word of your own
  message: 'This song is for members',            // shown to the user as it is
  action: { title: 'Become a member', page: 'member', params: { from: song.id } },
  tryLower: true,                                 // ask for the next lower quality, and show the message only when none works
})
```

`action` is the button in the message. Use one of three forms: `{ title, page, params }` opens a [page](./pages_EN.md) of yours (needs the permission for pages), `{ title, url }` opens a web page after the user has seen its address, `{ title, login: true }` opens your sign-in. `login` is the only `reason` the app knows: without a button of your own it adds the one for signing in. When a sign-in has expired, throw `neri.account.expired()` as before. If it cannot be renewed, the app asks the user to sign in.

Throwing a plain error still works. Its text is shown to the user, and the app tries once more. Songs with a reason are not tried again.

### Quality levels of your own

When the levels of your platform do not match the four common ones, name your own, lowest first:

```js
qualities: [
  'standard',
  { id: 'hq', title: 'High quality', 'title:zh': '高品质', detail: '320 kbps', like: 'high' },
  { id: 'master', title: 'Master', 'title:zh': '母带', detail: '192 kHz / 24 bit', like: 'hires' },
]
```

The user finds your source in the quality settings, with separate choices for streaming, mobile data and downloads, and sees the same names in the quality panel on the player page. The chosen `id` is handed to `url` as it is. Until the user picks one, the app follows the common setting and uses `like` to find the closest level. An `id` may only have letters, digits, dots, dashes and underscores. It is stored in the user's settings, so never change it. At most 16 levels.

In the `quality` returned by `url`, write the `id` of the level you really give. Sources with only the four common levels do not add these choices.

### Lyrics

Return LRC text, or `{ lyric, translated, romanized }`. The last two are the translation and the pronunciation, and their times must match `lyric`. Return `null` if there are no lyrics.

### Sign-in

Permission: `account`.

```js
login: {
  hint: 'The password is only used to obtain credentials. It is not saved.',
  fields: [
    { key: 'user', title: 'Username' },
    { key: 'password', title: 'Password', type: 'password' },
  ],
  async submit({ user, password }) {
    const { nickname, token } = await postJson('/login', { user, password })
    return { name: nickname, session: { token } }   // name is shown on the sign-in card
  },
  logout: () => {},                                  // optional
}
```

The app encrypts and stores the `session` returned by `submit`. Get it back later with `await neri.account.session()`, which is `null` when the user is not signed in. If sign-in fails, throw an error. The text of the error is shown to the user. `submit` receives every field. One the user left empty is an empty string `''`, so check the required ones yourself.

A field with `type: 'server'` is for the address of a self-hosted server. That host and port are added to the list of allowed hosts only after the user has typed them in. An address without `http://` or `https://` is treated as `https://`. See [webdav.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/webdav.js) for how this is written.

With all three ways to sign in, `name` must not be empty or hold only spaces. Otherwise you get the error `… must return { name } with the name of the account` and the user is not signed in. A name longer than 80 characters is cut. As text, `session` holds up to 65536 characters, at the first sign-in and at every renewal, and a longer one makes the sign-in fail. Each sign-in function may run for 20 seconds.

Besides a form, users can sign in on a web page or with a QR code. A mod can offer all three and the user picks one. At least one is required.

#### Signing in on a web page

```js
login: {
  web: {
    url: 'https://www.example.com/login',   // must be https, and its host must be listed in @permission network
    done: ['sid'],                          // signed in once all of these cookies exist, and the page closes by itself
    async finish({ cookies, url, userAgent }) {
      const { nickname, token } = await postJson('/login/web', { sid: cookies.sid })
      return { name: nickname, session: { token } }
    },
  },
}
```

The app opens the page in a window of its own and the user signs in there. The mod does not see the password that is typed. It only receives the result at the end:

- `cookies` holds the cookies of the sign-in page and of the hosts written out in `@permission network`, including those that scripts on the page cannot read. Plain http addresses are opened over https instead. The page may lead to other https sites, for example to sign in with another account, but you do not get the cookies of those sites. A cookie limited to a path can only be read if a page under that path was opened while signing in. If it has the same name as one for the whole site, you get the one for the whole site. With `network *` you only get the cookies of the host of the sign-in page.
- `url` is the address the page ended on, and `userAgent` is the browser identity it used. Some platforms expect later requests to carry the same one.
- Without `done`, the user taps **Done** at the top right after signing in.

`neri.http.fetch` never sends cookies by itself. If later requests need them, put them in `session` and write `headers: { Cookie: … }` yourself.

#### Signing in with a QR code

```js
login: {
  qr: {
    async create() {
      const { key, url } = await postJson('/login/qr', {})
      return { text: url, ticket: key, hint: 'Scan it with the phone app' }   // text becomes the QR code
    },
    async check(ticket) {                                                   // asked every 2 seconds
      const result = await getJson(`/login/qr/${ticket}`)
      return result.token ? { name: result.nickname, session: { token: result.token } } : result.state
    },
  },
}
```

`check` answers `'waiting'` (not scanned yet), `'scanned'` (waiting for the user to confirm), `'expired'`, or the account once signed in. After 3 failures in a row the app stops and shows the error. A code that has not led to a sign-in within 5 minutes also counts as expired, and tapping **New code** calls `create` again. `text` holds up to 1000 bytes. You can also return just the text, which then serves as the `ticket` too.

#### The account card

Besides `name` and `session`, all three ways to sign in and `refresh` may return the following. It is shown on the card in **Accounts**:

```js
return {
  name: nickname, session: { token },
  avatarUrl: 'https://cdn.example.com/me.jpg',   // its host must be allowed
  detail: '12 followers',                         // a line below the name, at most 80 characters
  badge: 'Plus',                                 // a mark next to the name, at most 16 characters
  expiresAt: Date.now() + 30 * 86400000,         // when the badge ends. It is hidden afterwards
}
```

When something changes later, call `neri.account.update({ detail: '13 followers' })`. What you leave out stays, and `null` takes it away.

#### Renewing by itself

Credentials stop working after a while. With `refresh`, the app replaces them before the user notices:

```js
login: {
  // …
  refreshHours: 20,                        // optional. Renew before the next use once 20 hours have passed since signing in or renewing
  async refresh(session) {                 // receives the old session
    const response = await neri.http.fetch(`${BASE}/refresh`, { method: 'POST', body: { refreshToken: session.refreshToken } })
    if (response.status === 401) return null                                   // no longer accepted, the user has to sign in again
    if (!response.ok) throw new Error(`The server answered ${response.status}`)  // only a hiccup, the old session is kept
    return { session: response.json() }                                        // add name if the account name changed
  },
}
```

When a request shows that the credentials are no longer valid, throw `neri.account.expired()`:

```js
if (response.status === 401) throw neri.account.expired()
```

The app then calls `refresh`, stores the new `session` and runs your function once more from the start. The user only notices a short delay. When several requests find out at the same time, there is still only one renewal. If it cannot be renewed (`null`, or no `refresh` at all), the account is marked "Sign-in expired", and Explore, Library and the sign-in page ask the user to sign in again. Any other error thrown by `refresh` does not count as expired. This one call fails and the next one tries again.

`refresh` may also `throw neri.account.expired('This account was signed out elsewhere')`. That counts as expired like `null`, but gives a reason. The pages of the source show your reason if there is one, and "Your sign-in has expired. Please sign in again" if there is none. The `error.code` of such an error is `account-expired`.

The functions of a source that write to the account are different: `create`, `add`, `remove`, `rename`, `delete`, `comment` and `played`. The call that broke off may already have written a part, and running it again would write it twice. So the app renews but does not run them again. This one call fails with "the sign-in was renewed, please try again" and the `error.code` `account-renewed`. The new `session` is kept, and the user only has to tap once more.

All other functions run a second time, so find out about the expired sign-in before you do anything that has consequences.

| Call | Meaning |
|---|---|
| `neri.account.session()` | The current `session`, or `null` when not signed in |
| `neri.account.state()` | `{ name, at, expired, avatarUrl, detail, badge, expiresAt }` or `null`. `at` is when the user signed in or the session was last renewed, in milliseconds |
| `neri.account.update({ … })` | Change what [the account card](#the-account-card) shows |
| `neri.account.use((session) => …)` | Do something with the `session`, renew it and try once more when it has expired, including anything it writes. The functions of a source already work this way. Use it in menu items, buttons, events and scheduled tasks |
| `neri.account.renew()` | Renew now and return the new `session` |

Renewal only happens when the account is used. If credentials die after a few days without use, call `neri.account.renew()` in a [scheduled task](#scheduled-tasks). If the user signs out or switches accounts during a renewal, its result is dropped.

Store credentials that can be renewed. Do not store the password in order to sign in again.

### Letting the user edit playlists

With these functions in your source, users can edit their own playlists on your platform from the app:

```js
create: async (title) => (await postJson('/playlists', { title })).id,   // returns the ID of the new playlist
add: (id, songs) => postJson(`/playlists/${id}/add`, { ids: songs.map((song) => song.id) }),
remove: (id, songs) => postJson(`/playlists/${id}/remove`, { ids: songs.map((song) => song.id) }),
rename: (id, { title, description }) => postJson(`/playlists/${id}/edit`, { title, description }),
delete: (id) => postJson(`/playlists/${id}/delete`, {}),
```

| With | The app offers |
|---|---|
| `create` | A button for a new playlist on the page of this source in Library |
| `add` (`playlists` is needed as well) | A group for this source in the "Add to playlist" window, for songs from anywhere. With several songs selected it is in the menu |
| `remove` | Removing selected songs in a playlist. The app asks the user first |
| `rename` | Renaming in the menu of a playlist, title and description together |
| `delete` | Deleting in the menu of a playlist. The app asks the user first |

- `songs` are always songs of your source. For songs from elsewhere, the app looks them up with your `search` first, adds only those it is sure about and tells the user which were not found. So write `search` too if you want to accept them.
- A playlist with `editable: false` offers no adding, removing, renaming or deleting. Use it for playlists of other people that the user follows.
- Playlists with the same `group: 'Name of the folder'` stand together in Library, under that name.
- Throw an error when something did not work instead of returning quietly. The app does not try again for you. When the sign-in has expired, it [renews](#renewing-by-itself) but does not repeat the call.
- If the source has a sign-in, the menu item for adding appears once the user is signed in.

### Syncing liked songs

```js
like: (song, liked) => postJson('/me/likes', { id: song.id, liked }),
liked: async (songs) => {
  const { ids } = await postJson('/me/likes/check', { ids: songs.map((song) => song.id) })
  return songs.map((song) => ids.includes(song.id))      // answered in the order received
},
```

With `like`, the account card of the user gets a switch **Sync liked songs**, which is off at first. Once the user turns it on, the app calls `like` whenever one of your songs is added to or removed from the favorites. With `liked` as well, songs liked on the platform join the favorites in the app, and those no longer liked there leave them.

- `liked` receives at most 100 songs at once. Answer `true` or `false` in the same order, or `null` when you cannot tell. If the number of answers differs, the whole batch is ignored.
- The app only checks favorites and the song that is playing. It never asks for all liked songs of the account.
- Throw an error when it did not work. The app tells the user, keeps the favorite and tries again after the next start.

### Saving playlists, albums and artists

Your playlists, albums and artists can be saved next to those of the built-in platforms without any work on your side. With `save`, the app tells you after something was saved or taken back. If that fails the user sees it, and what was saved in the app stays.

```js
save: (target, saved) => postJson('/me/saved', { type: target.type, id: target.id, saved }),
savedAlbums: async (page) => ({ items: (await getJson(`/me/albums?page=${page}`)).map(toAlbum), hasMore: true }),
savedArtists: async (page) => ({ items: (await getJson(`/me/artists?page=${page}`)).map(toArtist), hasMore: true }),
```

`target` is `{ type, id, title }`. `type` is `playlist`, `album` or `artist`, and `id` is the one you gave. The `target` of comments and links looks the same, and its `type` can also be `song`.

`savedAlbums` and `savedArtists` are the albums saved and the artists followed in the account. Library shows them next to the playlists, and a source without `playlists` can offer only these. An album is `{ id, title, artist, coverUrl, songCount }`, an artist `{ id, name, coverUrl, detail }`.

### Comments

```js
async comments(target, { page, sort, parent }) {   // sort is 'hot' or 'new'
  const result = await getJson(`/songs/${target.id}/comments?page=${page}&sort=${sort}&parent=${parent ?? ''}`)
  return { items: result.items.map(toComment), total: result.total, hasMore: result.more }
},
comment: (target, text, replyTo) => postJson(`/songs/${target.id}/comments`, { text, replyTo }),
likeComment: (target, id, liked) => postJson(`/comments/${id}/like`, { liked }),
```

They appear in the comments of the player page. For now only songs have comments, so `target.type` is `song`. Without `comment` there is no text field, and without `likeComment` nothing can be liked.

A comment is `{ id, author, text, time, likes, liked, replyCount, replies, quote, images }`. `author` is a name or `{ id, name, avatarUrl }`, `time` is in milliseconds, and `replies` are a few replies to show below, at most 3. When `replyCount` is above 0 the user can open the replies, and the app asks you again with `parent`. The text is shown as it is, HTML is not understood.

### Links

```js
link: (target) => `https://www.example.com/${target.type}/${target.id}`,
linkHosts: ['www.example.com'],
async open(url) {
  const id = /\/song\/(\d+)/.exec(url)?.[1]
  return id ? { song: toSong(await getJson(`/songs/${id}`)) } : null
},
```

`link` gives the address used when the user shares a song, playlist, album or artist. Return `null` if there is none, and only the name is shared.

When the user pastes a link into the search box on the Explore page, the app first checks the built-in platforms and then asks the mods that list the site in `linkHosts`. `open` returns `{ song }`, `{ playlist }`, `{ album }` or `{ artist }`, or `null` if you do not know the link.

- `linkHosts` holds host names, and `*.example.com` matches all subdomains. `*` does not count, and the sites of built-in platforms cannot be claimed.
- You only receive links to these sites and see nothing else that the user pastes. Addresses with a user name and password are never handed over.

### Endless playback

```js
similar: async (song) => (await getJson(`/songs/${song.id}/similar`)).map(toSong),
radio: async ({ song, recent }) => (await postJson('/radio', { seed: song?.id, played: recent.map((one) => one.id) })).map(toSong),
```

With either of them, the More menu offers **Play similar songs** while one of your songs is playing. With `radio`, the page of this source in Library also has **Start radio**. When it starts there, `song` is `null` and you choose the songs.

The app asks for more shortly before the songs run out, until the user plays something else. `recent` holds what was played in this round, oldest first, at most 20 songs. At most 100 songs are taken at once, and those already played are dropped.

### Reporting plays

```js
played: ({ song, playedMs, completed }) => postJson('/me/history', { id: song.id, seconds: Math.round(playedMs / 1000), completed }),
```

With `played`, the account card gets a switch **Report what you play**. It is off at first, and nothing is called until the user turns it on. `playedMs` is the time really listened, and `completed` tells whether the song reached its end. You only receive your own songs. A failure is only written to the log and never sent again.

## 7. Events, the player and playlists

```js
// permission: player.read
neri.on('player.track', ({ song, playing, positionMs }) => console.log(song?.title))   // another song
neri.on('player.state', ({ playing }) => {})                                           // played or paused
neri.on('player.finished', ({ song, playedMs, completed }) => {})                      // played to the end, or left early
neri.on('player.completed', ({ song }) => {})                                          // reached its end by itself
neri.on('queue.changed', ({ size, index }) => {})                                      // the queue changed
neri.on('lyrics.line', ({ text, translation, startMs, endMs, words }) => {})           // another line began
neri.on('lyrics.word', ({ text, index, line }) => {})                                  // another word is being sung
neri.on('audio.analysis', ({ bpm, moods, climaxes, tags }) => {})                      // tempo, mood and climaxes
neri.on('player.error', ({ song, reason, message }) => {})                             // cannot be played. reason is login, unavailable or playback, or a word of a mod source
neri.on('player.seeked', ({ song, positionMs }) => {})                                 // jumped to another position
const { song, playing, positionMs, durationMs, repeat, shuffle, speed, preview } = await neri.player.current()
const { items, index } = await neri.player.queue()                                     // the queue and the position in it
const lyrics = await neri.player.lyrics()                                              // { lyric, translated, romanized }, all LRC text

// permission: player.control
await neri.player.play()            // also pause, toggle, next and previous
await neri.player.seek(60000)
await neri.player.setRepeat('one')  // off, all or one
await neri.player.setShuffle(true)
await neri.player.setSpeed(1.25)    // 0.25 to 4
await neri.player.playSongs(songs, 0)              // replace the queue and start at this song
await neri.player.enqueue(song, { next: true })    // right after the current song. Without next, at the end
await neri.player.skipTo(3)
await neri.player.startRadio()                     // the endless radio of your source, the same one as in Library. Needs radio and a signed-in user
await neri.player.startRadio(song)                 // similar songs from this one on
await neri.player.radio()                          // 'off', 'starting' or 'playing'. stopRadio() ends it

// Permission: player.volume
const volume = await neri.player.volume()          // the media volume, 0 to 1
await neri.player.setVolume(volume / 2)            // returns the volume now
```

Events are only notifications. They cannot change the outcome, and playback does not wait for you. `neri.on` returns a function that cancels the subscription when called. `playedMs` is the time really played, without pauses and seeking, so it suits statistics.

The times in `lyrics.line` and `lyrics.word` are positions in the song and include the lyric offset set by the user. Between lines you receive an empty `text` once. The times of the words are sent once per line and the script counts by itself, following seeks and speed changes, so this costs little power. Without times for words in the lyrics there is no `lyrics.word`. While a mod listens, the app loads lyrics for every song, so unsubscribe when you do not need them.

`audio.analysis` comes from the app's own analysis and from what the platforms publish. Each mood has its `share`, `energy` (0 is quiet, 1 is wild) and `brightness` (0 is gloomy, 1 is bright). Parts the user turned off in the settings are empty, and a new song may have to play for a while before there is a result. It describes the whole song. To follow the sound of the moment use `neri.audio.listen`, see [Moving with the sound](./audio-live_EN.md).

`song.source` tells you where a song comes from: `netease`, `bilibili`, `youtube`, `local` (a file on the phone), `server` (the user's own music server), or the ID of the mod that provides it. For `local` and `server`, `id` is only a digest, so it does not reveal file paths or server addresses.

This is the volume the volume keys change. Phones change it in steps, so the result may differ a little from what you passed. Lowering always works. Raising adds at most a tenth, once per second for all mods together, and a change that comes too soon has no effect and returns the volume as it was. To go up a lot, add a step every second or so. Every change goes to the log. While the music plays on another device the call fails.

### The state of the player and the phone

```js
// permission: player.read
neri.on('player.mode', ({ repeat, shuffle, speed }) => {})                                       // repeat, shuffle and speed
neri.on('player.quality', ({ song, quality, codec, bitrateKbps, sampleRateHz, bitDepth }) => {}) // the quality really playing
neri.on('output.changed', ({ output }) => {})                                                    // speaker, wired, bluetooth, usb or other
neri.on('volume.changed', ({ volume }) => {})                                                    // media volume, 0 to 100
neri.on('timer.changed', ({ mode, totalMs }) => {})                                              // sleep timer: countdown, countdownThenSong, song, queue or null

// permission: device.state
neri.on('network.changed', ({ network, metered }) => {})                                         // wifi, cellular or offline
neri.on('power.changed', ({ charging, saver }) => {})                                            // plugged in, battery saver
neri.on('app.visible', ({ visible }) => {})                                                      // the app came to the screen or left it
neri.on('app.theme', ({ dark }) => {})                                                           // the interface turned dark or light
neri.on('app.started', ({ startedAt }) => {})                                                    // the app was opened anew
```

These events send the current state first and then every change, so there is no need to ask for it separately. When mods are added or removed, those that were already listening receive the state once more, so react to what it says and do not count events. While the app is neither open nor playing, nothing is sent until it is used again.

They tell you the kind, never which one: no device names, no Wi-Fi name and no battery level. `quality` only exists on platforms with quality levels, and the other values are `null` when unknown. `level` is a quality a mod source made up. While only a clip is playing, `preview` in `player.quality` and `neri.player.current()` is `{ startMs, endMs }`, and `reason` and `message` are what the source says. Otherwise all three are `null`. The app does not listen to the system for events that no mod subscribes to.

`app.started` is not a state. It says that the process of the app was started anew: once for each start, as soon as the app is on screen or playing. Coming back from the background does not count. Mods installed or turned on later do not receive it for this start.

An idle script is closed and runs again when it is needed, so a script that starts from the top does not mean that the app was opened again, and there is no need to guess from a heartbeat in `neri.storage`. `neri.app.startedAt` is when the app was started this time. Store it and compare it next time:

```js
// permissions: ui.page, storage
neri.ui.page({
  id: 'today', title: 'Today',
  load: async () => {
    const fresh = (await neri.storage.get('startedAt')) !== neri.app.startedAt
    if (fresh) await neri.storage.set('startedAt', neri.app.startedAt)
    return [fresh ? 'The app was just opened, counting again' : 'Going on from last time']
  }
})
```

In older versions of the app `neri.app.startedAt` is `undefined`. Ask `neri.has('app.started')` for the event.

### The user's playlists

```js
// permission: library.read
const playlists = await neri.library.playlists()        // [{ id, title, songCount, favorites }]
const songs = await neri.library.songs(playlists[0].id)
const liked = await neri.library.isFavorite(song)

// permission: library.write
await neri.library.setFavorite(song, true)
const id = await neri.library.create('Heard today', songs)  // returns the ID of the new playlist
const added = await neri.library.add(id, songs)             // returns how many were really added. Songs already there are not repeated
await neri.library.remove(id, song)

neri.on('library.changed', () => {})                        // permission: library.read. Only says that something changed
```

These are the local playlists only. For those in accounts on other platforms see [Accounts of the built-in platforms](#accounts-of-the-built-in-platforms). The one with `favorites: true` holds the favorite songs. For renaming, sorting and deleting see [below](#changing-a-whole-playlist-saving-playlists-albums-and-artists).

```js
neri.on('library.favorite', ({ song, favorite }) => {})     // permission: library.read. A song was added to or removed from the favorites
```

**Take care when the user has turned on two-way sync of favorites with NetEase.** Changes to NetEase songs in the favorites then reach the user's NetEase account at the next sync: adding one likes it there, and removing one takes the like back. So `setFavorite(song, false)`, and `remove` of these songs from the favorites, only work right after the user tapped a menu item or a button. The app also lists the songs and asks the user. If they do not agree, the call throws an error whose `error.code` is `declined`. Without two-way sync, or for songs that have nothing to do with the NetEase account, no tap is needed and nobody is asked.

`library.favorite` arrives about a second after the changes stop, once per song. Changes your own mod makes with `setFavorite` are reported too, so first check whether things already are the way you want them, or two sides keep triggering each other. When more than 20 songs change at once (syncing from another device, restoring a backup), they are not reported one by one and you only get `library.changed`. To be sure that nothing is missed, compare both sides from time to time.

### Accounts of the built-in platforms

On platforms the user has signed in to in the app, a mod can read the playlists and add songs to them. This is what syncing across platforms is built on. The app sends every request and the mod never gets the credentials. For a complete example see [playlist-sync.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/playlist-sync.js).

```js
// permission: platform.read
const platforms = await neri.platform.list()                        // [{ id, name, signedIn }]
const lists = await neri.platform.playlists('netease')              // [{ id, title, songCount, liked, coverUrl }]
const songs = await neri.platform.songs('netease', lists[0].id)
const results = await neri.platform.search('netease', '晴天 周杰伦')
const match = await neri.platform.match('netease', song)            // the same song on that platform: { song, score, sure } or null
const matches = await neri.platform.match('netease', songs)         // up to 200 songs, in the same order. null where nothing was found, with error where the lookup failed

// permission: platform.write
const id = await neri.platform.create('netease', 'Running')         // new playlists are private
const added = await neri.platform.add('netease', id, [match.song])  // returns how many were really added
await neri.platform.setLiked('netease', match.song, true)
await neri.platform.remove('netease', id, [match.song])             // the app asks the user every time. Returns how many were removed

// no permission and no network: find the closest song in a list
const best = await neri.songs.closest(song, candidates)             // { index, score, sure } or null
```

The platforms are `netease`, `bilibili` and `youtube`. `list()` only names those available right now. Every other call requires the user to be signed in to that platform, so look at `signedIn` first.

**Reading.** You see the playlists the user created, not those of other people they follow. On `youtube` a playlist is also listed when the app cannot tell who created it, and the platform refuses changes to those of other people. The one with `liked: true` is the platform's own list of liked songs. The `id` of a playlist belongs to the account that was signed in at the time. Take it from `playlists` instead of writing it yourself. After the user switches accounts an `id` you stored throws an error, so ask the user to choose again. On `bilibili`, playlists are favorite folders and there is nothing to like, so `setLiked` throws an error. You get a complete playlist or an error, never a shortened one, so it is safe to compare them.

**Finding the same song.** `match` compares title, artist, album and length and gives up to 100 points. Only a result with `sure: true` is safe to use as it is. Otherwise let the user choose, or skip the song. When you look up a list and one song cannot be looked up, for example because the platform does not answer, its place holds `{ song: null, score: 0, sure: false, error }`. Look up only those again a little later. `null` means only that the lookup worked and found nothing. If no song at all could be looked up, the whole call throws an error.

**Writing.** Keep these points in mind and your mod will not do damage:

- Only songs of that platform can be added. Turn others into songs of that platform with `match` first, or the whole call fails.
- A change is sent once and never repeated automatically, because no answer does not mean that nothing was changed. After an error, read the playlist again with `songs` and then decide what is still missing.
- Songs that are already in the playlist are skipped. The app sends many songs in several steps and stops when the platform refuses one of them. `add` and `remove` then return how many were done, which may be fewer than you gave. So look at the number returned and do not assume that all of them made it. They throw an error only if not a single song was done.
- `remove` works only on one of the user's own playlists, and every song has to be in it. If one is not, the whole call fails and nothing is changed.
- `remove` and taking back a like cannot be undone. They only work right after the user tapped a menu item or a button, and each time the app lists the songs and asks the user. The titles and the playlist name come from the account, not from you. If the user does not agree, the call throws an error whose `error.code` is `declined`. Events and scheduled tasks cannot do this.
- Every change is written to the log of the mod, where the user can see it. So is a change that was not finished.

You can add or remove up to 1000 songs at a time, and a playlist name holds up to 40 characters. Each mod can make up to 6000 lookups and 4000 changes an hour. What you used comes back little by little:

| What you do | Counts as |
|---|---|
| `search`, or `match` for one song | 1 lookup |
| `playlists`, or `songs` for one playlist | 10 lookups |
| Adding, removing, liking or unliking one song | 1 change |
| `create` | 50 changes |

Before a removal or an unlike the app checks the playlist and the songs in it, which counts as another 20 lookups. When nothing is left, the call throws an error that says how many minutes to wait: `too many lookups within an hour, try again in 12 min`.

When the user is not signed in to the platform, `error.code` is `signed-out:` followed by the platform. When the platform refuses or fails, the message of the error ends at the status code. It leaves out what the platform answered, because that may contain account details.

### Scheduled tasks

```js
neri.every({
  id: 'sync',
  hours: 12,             // 0.5 to 720
  run: async () => { /* once every 12 hours */ },
})
```

Register tasks at the top level. No permission is needed. A mod can have up to 10, told apart by their `id`, and any beyond that do not run. `hours` outside the range is set to the nearest allowed value. Both cases are written to the log of the mod.

- Tasks run only while the app is open. They never wake the phone at night. A task that was missed while the app was closed runs once after the app is opened, no matter how many times it was missed.
- The first run comes after one full interval. If something should happen right away, add a button to the settings.
- A run may take up to 5 minutes. Split larger work over several runs and keep your place in `neri.storage`.
- The tasks of one mod run one after another, so they never change the same data at once. If the last run of a task has not finished or is still waiting when the next one is due, the next one is skipped. Different mods do not wait for each other.
- No user is involved, so a task cannot open dialogs, copy, share, remove songs from platform accounts or take back likes. Use `neri.ui.toast` to tell the user something.
- After a failure the task waits for the next interval. Do not rely on it for anything where timing matters.

### Handing songs back to the app

Wherever a song is needed you can pass one of three things:

- A song the app gave you, exactly as it was. This is the only way for local files.
- A song from your own source, written like the results of `search`.
- A song whose platform ID you know: `{ source: 'netease', id: '186016', title: '晴天', artist: '周杰伦' }`. `source` can be `netease`, `bilibili` (`id` is the av number, and the part goes into `partId`) or `youtube`.

Songs that are not recognized are skipped, and the call fails when none is. At most 5000 songs at a time.

### Changing a whole playlist, saving playlists, albums and artists

```js
// permission: library.write
const name = await neri.library.rename(id, 'For driving')  // returns the name in use. Long names are cut, repeated ones get a number
await neri.library.reorder(id, songs)                      // these songs come first, the others follow and none gets lost
await neri.library.delete(id)                              // the app asks the user each time

// permission: library.read. What is saved in the library, kept on the phone
const saved = await neri.library.saved('artist')           // everything without an argument, or playlist or album
const known = await neri.library.isSaved(item)
const kept = await neri.library.savedSongs(item)           // the songs kept when it was saved, without going online

// permission: library.write. Saving playlists and albums also needs platform.read
await neri.library.save(item)
await neri.library.unsave(item)
```

A saved item is `{ platform, kind, id, title, creator, songCount, coverUrl, editable: false }`, where `kind` is `playlist`, `album` or `artist`. Hand back what the app gave you, or write your own with `platform`, `kind`, `id` and `title`. This only changes the library on the phone, never what is saved in a platform account.

The favorites and the local files playlist belong to the app and can neither be renamed nor deleted. Deleting only works after the user tapped a menu item or a button, and the call throws when the user says no. The app itself cannot change the cover or the description of a playlist, so there is no function for it.

### What else a platform account can show

```js
// permission: platform.read
const offers = await neri.platform.offers('netease')                  // what this platform can list
const lists = await neri.platform.collections('netease', 'playlists') // saved playlists of other people
const songs = await neri.platform.songsOf(lists[0])
const today = await neri.platform.tracks('netease', 'daily')          // a ready-made list of songs
const one = await neri.platform.song('netease', '186016')             // null when there is none
const words = await neri.platform.lyrics(one)                         // { lyric, translated, romanized } or null
```

| What you can read | `netease` | `bilibili` | `youtube` |
|---|---|---|---|
| `collections` with `playlists` | Saved playlists | Followed folders and collections | Part of `neri.platform.playlists`, not told apart |
| `collections` with `albums` | Saved albums | None | The app cannot read them |
| `collections` with `artists` | Followed artists | The app cannot read followed uploaders | Followed artists |
| `collections` with `recommended` | Recommended playlists | None | Playlists on Home |
| `tracks` | `daily` picks, `cloud` files | `later`, the watch-later list | None |
| `lyrics` | Yes | No | Yes |

Asking for something a platform does not have throws and names what it can list. You get a complete list or an error, never a shortened one, so it is safe to compare lists. The app has no way to read what was recently played on the platforms themselves, so look at the listening history below. Results never contain user ids, phone numbers or sign-in details.

### Listening history

Permission: `history.read`. Read only, nothing can be changed or deleted. For a complete example see [listening-report.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/listening-report.js).

```js
const total = await neri.history.summary({ days: 30 })
// { songs, artists, albums, plays, listenMs, activeDays, firstAt, weekdays, hours, undated }

const page = await neri.history.records({ from: '2026-01-01', to: '2026-01-31' })
// { items: [{ day, song, plays, listenMs, firstAt, lastAt }], next }

const top = await neri.history.songs({ days: 365, sort: 'plays', limit: 20 })    // sort: plays, time, recent, first
const artists = await neri.history.artists({ days: 365, sort: 'time' })          // { items: [{ name, songs, plays, listenMs, coverUrl }], next }
const albums = await neri.history.albums()
const days = await neri.collect((after) => neri.history.days({ days: 365, after }))
const plays = await neri.history.of(song)                                        // null when never played. A list gives a list
```

- Name a period with `days` (the last few days, including today) or with `from` and `to`, both included. Without them you get everything.
- Except for `summary` and `of`, you get one page at a time, 100 entries unless you say otherwise and 500 at most. Pass `next` on as `after`. `null` means there is no more. `neri.collect` reads every page for you and also works with `neri.downloads.list`.
- A song has one entry per day, there is no finer log. Some very old records have no day. `undated` is `true` then, and numbers by day add up to less.
- The database does the sums, so do not read every record to add them up. Each mod can read 1200 times an hour.
- A trial run in the editor or by an AI tool gets made-up sample records. If the mod asks for `history.read`, the script is started separately for the trial. Variables and timers begin from scratch and never mix with normal use, and the app goes back to a normal start a little later or on the next use. Only `neri.storage` is shared by both. AI tools can see what you write to the log, so do not print real records.

### Downloaded songs

```js
// permission: downloads.read
const page = await neri.downloads.list({ query: 'Jay Chou' })  // latest first, also one page at a time
// { items: [{ song, sizeBytes, format, downloadedAt }], next, songs, sizeBytes }, the last two count everything that matches
const there = await neri.downloads.has(song)
await neri.player.playSongs(page.items.map((it) => it.song))   // the app uses the downloaded files by itself

// permission: downloads.write. The app lists the songs and asks the user each time
const started = await neri.downloads.start(songs)              // up to 200, songs you already have are skipped
const deleted = await neri.downloads.delete(songs)             // up to 500, the files are gone for good
```

A mod does not know where the files are and cannot read them. Downloading and deleting only work after the user tapped a menu item or a button, and the call throws when the user says no. The user picks the download quality in the settings.

## 8. Hooks: stepping in before the app acts

With a hook, the app waits for your answer. Return new content to replace the original, or `undefined` or `null` to leave it as it is. Each mod can register a given hook only once.

| Hook | When you are asked | What you return | Permission | Longest wait |
|---|---|---|---|---|
| `playback.resolve` | While looking for a stream address | A stream address | `playback.modify` | 15 seconds |
| `player.beforePlay` | Before every song | `false` to skip it | `playback.modify` | 3 seconds |
| `player.beforeNext` | About a second after a song started | The song to play next | `playback.modify` | 15 seconds |
| `queue.transform` | After the user started a playlist | The whole queue | `playback.modify` | 10 seconds |
| `lyrics.load` | Before lyrics are shown | LRC text | `lyrics.modify` | 15 seconds |
| `search.query` | Before a search | The words to search for | `search.modify` | 3 seconds |
| `search.results` | When results arrived | The list of results | `search.modify` | 5 seconds |
| `playlist.load` | When a playlist or an album is opened | The list of songs | `lists.modify` | 10 seconds |
| `recommend.results` | When Home has new recommendations, once per group | The list of that group | `lists.modify` | 5 seconds |
| `metadata.load` | When a song starts, and ahead of time for the next one | `{ title, artist, coverUrl }` | `metadata.modify` | 15 seconds |
| `cover.load` | Together with `metadata.load` | A cover address | `metadata.modify` | 15 seconds |
| `download.before` | When the user downloads, song by song | `false` to refuse | `downloads` | 5 seconds |
| `queue.ending` | When the last song of the queue starts | The songs to add | `playback.modify` | 15 seconds |
| `player.recover` | When a song cannot be played | `'retry'`, `'skip'` or `'stop'` | `playback.modify` | 5 seconds |
| `playback.quality` | Before the address of a song is looked up | A quality | `playback.modify` | 2 seconds |
| `playback.limited` | When a song is only a clip or its source refuses it | `'play'`, `'skip'` or `'stop'` | `playback.modify` | 3 seconds |
| `history.record` | Before a song goes into Recent | `false` to leave it out, the position in a long track is then not kept either | `history.modify` | 5 seconds |
| `notification.text` | When the song, the line or the output device changes | `{ title, subtitle }` | `metadata.modify` | 2 seconds |
| `share.text` | When the user shares a song | The text to share | `ui.share` | 3 seconds |
| `download.tags` | Before the title is written into a downloaded file | `{ title, artist }` | `downloads` | 10 seconds |

No answer in time, or an error, counts as no change. When several mods register the same hook, each one sees what the one before it returned. Some hooks can only have one answer, and the first one wins: `playback.resolve`, `player.beforePlay`, `player.beforeNext`, `queue.ending`, `player.recover`, `playback.quality`, `playback.limited`, `notification.text`, `history.record` and `download.before`. When a song is skipped or not downloaded, the app tells the user which mod did it. A hook that no mod registers costs no time at all.

### playback.resolve

Permission: `playback.modify`. Works for songs from NetEase, Bilibili and YouTube.

```js
neri.hook('playback.resolve', async ({ song, quality, reason }) => {
  if (reason !== 'unavailable') return            // stay out of the way when the original platform can play it
  const found = await findInMyServer(song.title, song.artist)
  return found && { url: found.url, quality: found.quality }
})
```

A `reason` of `'play'` means the app is asking you before normal playback. `'unavailable'` means the original platform cannot play the song. The hook is called in both cases, so be sure to check `reason`. Otherwise users wait for you on every single song. For downloads the app only asks about NetEase Cloud Music songs. The answer has the same format as for [stream addresses](#stream-addresses), and the app waits at most 15 seconds. If several mods register this hook, they are asked in order, and the first usable address is taken.

### lyrics.load

Permission: `lyrics.modify`. Called before lyrics are shown, once each for the original, the translation and the pronunciation, with `kind` set to `original`, `translation` or `romanization`. Return the changed LRC text.

```js
neri.hook('lyrics.load', ({ lyric, kind }) => {
  if (kind !== 'original') return
  return lyric.split('\n').filter((line) => !/作词|作曲|编曲/.test(line)).join('\n')
})
```

Do not call `neri.player.lyrics()` inside this hook. The lyrics it returns go through the same hook again, and after some rounds the call fails.

You are also asked when no lyrics were found. `lyric` is empty then, and you can supply them.

### search.results

Permission: `search.modify`. Return the array after filtering or reordering it. You can also change the title and artist shown for a song. You can only pick from the songs you were given. New ones cannot be added.

```js
neri.hook('search.results', ({ query, items }) => items.filter((song) => !/伴奏|DJ/.test(song.title)))
```

The app waits at most 5 seconds. After that it shows the original results.

### What plays, what comes next and the whole queue

Permission: `playback.modify`.

```js
neri.hook('player.beforePlay', ({ song }) => !/karaoke/i.test(song.title))   // false skips the song

neri.hook('player.beforeNext', async ({ song, next }) => pickSimilar(song))  // return nothing to keep the order. next is what would play

neri.hook('queue.transform', ({ songs, index }) => [songs[index], ...arrange(songs)])
```

- The song the user tapped starts right away. The queue from `queue.transform` takes over a moment later without interrupting it. If you leave out the song that is playing, the app puts it back in front.
- `queue.transform` is only asked when the user starts a playlist. Queues that a mod starts with `neri.player.playSongs` are not asked about, so there is no endless loop.
- When every song in the queue is refused, playback stops and the user is told.
- In a shared room the queue belongs to everyone, so the last two hooks are not called. `player.beforeNext` is not asked while one song repeats.
- `player.beforePlay` is also asked while casting. When a mod wants to be asked, the app does not hand the next song to the speaker ahead of time, so there is a slightly longer pause between songs.

`player.beforeNext` and `queue.transform` may return songs the app never gave you. See [Handing songs back to the app](#handing-songs-back-to-the-app).

### The end of the queue, failures and quality

Permission: `playback.modify`.

```js
neri.hook('queue.ending', async ({ song, size }) => pickSimilar(song))          // return the songs to add, at most 200

neri.hook('player.recover', ({ song, reason, attempt }) => {
  if (reason === 'playback' && attempt === 1) return 'retry'                    // retry, skip or stop. Return nothing to let the app decide
})

neri.hook('playback.quality', ({ song, quality, network }) => network === 'cellular' ? 'standard' : quality)

neri.hook('playback.limited', ({ song, kind, reason, message, preview }) => kind === 'preview' ? 'skip' : undefined)   // play, skip or stop
```

- `queue.ending` is asked about two seconds after the last song starts. The songs you return are added to the end, and songs already in the queue are left out. It is not asked while repeating, while controlling another device, or when the sleep timer ends with the queue.
- `player.recover` is asked before the app skips the song or stops. A song is retried at most 3 times, and `attempt` counts how often you were asked.
- `playback.quality` applies to this playback only and changes no setting. `quality` is what the settings would give. You can return `standard`, `high`, `lossless` or `hires`, and without that level the closest one is used. A quality the user picks on the player page wins. It is not asked for local files, songs of self-hosted servers and while casting. It is asked for every song, so do not use the network in it.
- `playback.limited` is asked when a song is only a clip (`kind` is `preview`) or its source will not play it (`refused`), on the built-in platforms too. `play` goes on, and a song that cannot be played is handled as usual. `skip` moves on without a message. `stop` stops and shows the message. It is not asked while casting.
- None of the four is called in a shared room.

`queue.ending` may return songs the app never gave you. See [Handing songs back to the app](#handing-songs-back-to-the-app).

### Playlists and Home

Permission: `lists.modify`. You can only pick and reorder what you were given. The app shows the original first and replaces it when you answer, so a slow answer does not hold the user up.

```js
neri.hook('playlist.load', ({ source, id, title, items }) => items.filter((song) => song.durationMs > 60000))

neri.hook('recommend.results', ({ source, section, type, items }) => section === 'private_fm' ? [] : undefined)
```

`source` is `local` for local playlists. The `id` of a NetEase album starts with `album-`. Local playlists and video folders can only be filtered and reordered. In all others you can change titles and artists too. When you return an empty array for a group on Home, its title disappears with it. When `type` is `playlists`, each item only has `id`, `title` and `subtitle`.

### Titles, artists and covers

Permission: `metadata.modify`.

```js
neri.hook('metadata.load', ({ song }) => ({ title: song.title.replace(/\s*\(Official.*?\)/i, '') }))
neri.hook('cover.load', ({ song }) => `https://covers.example.com/${song.id}.jpg`)
```

This changes what the queue shows. Notifications, floating lyrics, car displays and lyric searches all use the new names, which helps to find the right lyrics. Songs saved in playlists stay as they are, and turning the mod off restores everything. Names and covers the user edited in the app come first. The album cannot be changed. The host of the cover has to be listed after the `network` permission. The app remembers your answer for each song and does not ask again until the settings or the code change.

### Notifications, the lock screen and car displays

Permission: `metadata.modify`.

```js
neri.hook('notification.text', ({ song, line, translation, output }) => {
  if (output !== 'bluetooth' || !line) return
  return { title: line, subtitle: `${song.title} - ${song.artist}` }            // leave one out to keep it. A plain text only changes the first line
})
```

Asked when the song, the line being sung or the output device changes. The original is shown while the app waits. Between lines `line` is `null`. While you use this hook, the app loads lyrics for every song.

### Recent

Permission: `history.modify`.

```js
neri.hook('history.record', ({ song }) => !/white noise/i.test(song.title))     // false leaves it out
```

Asked when a song has played for a moment and is about to go into Recent. Playback is not affected. Existing entries can be neither seen nor changed.

### Shared text

Permission: `ui.share`.

```js
neri.hook('share.text', ({ song, text, url }) => url ? `${song.title} / ${song.artist}\n${url}` : text)
```

Asked when the user shares a song or a picture of its lyrics. The user picks the recipient in the system sheet, and the mod does not learn it. Not asked when a local file is shared.

### Downloads

Permission: `downloads`.

```js
neri.hook('download.before', ({ song }) => song.durationMs < 20 * 60 * 1000)
neri.hook('download.tags', ({ song }) => ({ title: song.title.replace(/\s*\(.*?\)/g, '') }))
neri.on('download.finished', ({ song }) => console.log(song.title))
```

A batch is asked about song by song. Retries and resumed downloads are not asked about again. `download.tags` only changes the title and artist inside the file, not its name or the download list.

## 9. Menus, dialogs, messages and sharing

```js
// permission: ui.menu
neri.menu({
  id: 'add',
  title: 'Add to a playlist…',
  icon: 'M4 6H14V8H4ZM4 11H14V13H4ZM4 16H10V18H4ZM16 11V14H13V16H16V19H18V16H21V14H18V11Z',   // optional
  sources: ['netease', 'local'],                                                            // optional. Every song by default
  onClick: async (song) => { /* … */ },
})

// permission: ui.toast
await neri.ui.toast('Done')
```

Menu items appear in the More menu on the player page, and in the menu of each song in playlists, Recent, Home, Explore, albums of a music server and playlists of a mod's source. With `targets` they also go into the menus of playlists, albums, artists and several selected songs, see [Inside the app's own pages](./places_EN.md#3-menus-of-playlists-albums-artists-and-several-songs). A message can be at most 200 characters long. The mod's name is put in front of it, so users know where it came from.

If `onClick` fails for a reason the app knows, it tells the user in the language of the interface: which permission is missing, which platform they are not signed in to, that the mod is not running, that it did not respond in time, that the sign-in has expired, or that it was just renewed and they should try again. For any other error it shows 'Mod "name" could not complete this action'. Nothing is shown when `error.code` is `declined`, because the user knows that they said no. The reason is always written to the log of the mod. [Buttons in the settings](#buttons) work the same way.

### Snackbars

Permission: `ui.toast`. For a chance to undo something or to have a look. When there is nothing to tap, `neri.ui.toast` is enough.

```js
const end = await neri.ui.snackbar({
  text: `Removed ${songs.length} songs`,
  icon: 'QueueMusic',                      // optional, written like the icon of a dialog
  tone: 'success',                         // normal, success, warning or error. Sets the color of the icon
  action: { title: 'Undo', onClick: () => neri.library.add(id, songs) },
  duration: 'long',                        // short is 4 seconds, long is 8, or 1500 to 15000 milliseconds
})
```

It appears at the bottom of the screen above the mini player, also over an open page, the player page, sheets and dialogs, and does not block anything else. The mod's name is put in front of the text. It stays longer when the user has asked Android for more time to read.

- **Result**: `end` is `'action'` (the button was tapped), `'dismissed'` (it was swiped away, or the app is not on screen) or `'timeout'` (the time was up). While the app is in the background nothing is shown, and you get `'dismissed'` at once.
- **Button**: only one, with at most 20 characters. Give it `onClick`, `page` (one of your own pages, with `params` if you like) or `url` (a web page, which needs `ui.share` and shows the address first). Tapping it counts as an action of the user, so `onClick` may open a dialog.
- **Queue**: only one is on screen for all mods together. They come in order, the next one when the last one is gone. At most 4 of one mod can wait, and a mod can show 120 an hour. More than that throws an error. While the user answers a permission question, snackbars wait.
- It works in playback events and timers too, but do not use it to announce every song.

### Gestures on the player page

Permission: `ui.gesture`.

```js
neri.gesture({
  area: 'lyrics',            // cover, lyrics or player
  kind: 'doubleTap',
  replace: true,             // take it over. Without this you only listen and the app carries on
  onGesture: () => neri.player.toggle(),
})

neri.gesture({
  area: 'cover',
  kind: 'drag',              // the cover follows the finger, and you learn the direction on release
  onGesture: ({ direction }) => direction === 'next' ? neri.player.next() : neri.player.previous(),
})
```

| Gesture | Cover, `cover` | Lyrics, `lyrics` | The rest, `player` |
|---|---|---|---|
| `tap` | Yes | No | No |
| `doubleTap`, `longPress` | Yes | Yes | Yes |
| `drag` | Yes | No | No |
| `swipeLeft`, `swipeRight` | Yes | Yes | Yes |
| `twoFingerTap`, `twoFingerSwipeLeft`, `twoFingerSwipeRight`, `twoFingerSwipeUp`, `twoFingerSwipeDown` | Yes | Yes | Yes |

- Declare them at the top level. The app then knows whose gesture it is when a finger lands and need not wait for the script, so nothing gets slower. Without a mod that wants gestures, nothing extra is attached to the player page.
- Listening does not affect what the app does. With `replace`, the app no longer reacts to that gesture there. For example, after taking over `longPress` on the cover, a long press no longer opens the cover in full screen. When several mods want to take over the same gesture, the first one in the list of mods gets it.
- For `drag` the app draws everything: following the finger, keeping its speed on release and springing back when the drag was too short or there is no song on that side. The covers of the songs on both sides are prepared in advance. Whether to change the song is up to you, and if you do not, the cover comes back. When no mod takes the drag, the app changes the song itself. After you take over `swipeLeft` or `swipeRight` on the cover, it can no longer be dragged and swipes in both directions are yours. To make it move differently, see [How the cover moves when the song changes](#how-the-cover-moves-when-the-song-changes).
- When somebody wants double taps on the cover or the lyrics, a single tap there has to wait until it cannot become a double tap, about 0.3 seconds.
- You only learn which gesture was made and where, without coordinates or anything in between. Buttons, sliders, text fields, dialogs and the back gesture at the edge of the screen are left out. Scrolling the lyrics and swiping down to close the player are not affected.

### Dialogs

Permission: `ui.dialog`. Every dialog says which mod it comes from and has a button to close it. The app adds both, and a mod cannot remove them. You always get `null` when the user closes a dialog.

```js
// A question: gives true
if (!await neri.ui.dialog({ title: 'Clear the history?', message: 'This cannot be undone', confirm: 'Clear' })) return

// A list: gives the value that was picked, or the title if there is no value
const id = await neri.ui.dialog({
  title: 'Add to which playlist?',
  items: playlists.map((it) => ({ title: it.title, detail: `${it.songCount} songs`, value: it.id })),
})

// A form: gives { title: '…', count: 20 }. Fields are written like @setting
const form = await neri.ui.dialog({
  title: 'New playlist',
  fields: [
    { key: 'title', type: 'text', title: 'Name' },
    { key: 'count', type: 'slider', title: 'At most', min: 10, max: 100, step: 10, default: 20 },
  ],
})
```

A dialog holds up to 500 items and options together, and up to 20 fields.

#### Other looks

```js
const answer = await neri.ui.dialog({
  style: 'sheet',                          // rises from the bottom. Left out, it is a dialog in the middle
  icon: 'QueueMusic',                      // the name of a built-in icon. 'mod' is the mod's own icon
  title: 'Remove repeated songs',
  message: 'Only this playlist changes. The songs stay in the others',
  fields: [
    { type: 'heading', title: 'Commute' }, // the heading of a group
    {
      key: 'songs', type: 'choice', title: 'Selected songs are removed', multiple: true, min: 1,
      options: songs.map((song) => ({ title: song.title, detail: song.artist, value: song.id })),
      default: songs.map((song) => song.id),
    },
  ],
  buttons: [
    { title: 'Remove', value: 'remove', tone: 'danger' },   // the first one is the main button
    { title: 'Save as playlist', value: 'save' },
  ],
})
if (answer?.button === 'remove') await remove(answer.values.songs)
```

- **Choices**: without `multiple`, a `choice` lets the user pick one option and gives its `value`. With `multiple: true` they can pick several and you get a list. `min` and `max` are the fewest and most options to pick, and the buttons stay off until enough are picked. The app adds a search field to long lists by itself. Every entry of `items` and `options` can have an `icon`, and `type: 'heading'` makes it the heading of a group.
- **Buttons**: `buttons` replace the confirm button. There can be two, and you get the `value` of the one that was tapped. Together with a form you get `{ button, values }`. `tone: 'danger'` uses the warning color, keep it for things that cannot be undone. Use `items` for more than two choices.
- **Pictures**: `image: 'https://…'` is a 16:9 banner, `image: { url, shape: 'square', description: 'Album cover' }` is a square. The host has to be listed after `@permission network`, except for the covers of songs from the three platforms. The app decides the size and crops the picture to fill it. A dialog with a picture has no icon.
- **Icons**: besides a name you can write a path or `{ layers: […] }`, like in `neri.ui.icon`. The built-in names are `MusicNote`, `Album`, `Headphones`, `GraphicEq`, `Mic`, `Radio`, `Speaker`, `Piano`, `Nightlife`, `LibraryMusic`, `QueueMusic`, `Lyrics`, `PlayCircle`, `Equalizer`, `Podcasts`, `Home`, `Cottage`, `Explore`, `Search`, `Public`, `Settings`, `Tune`, `Extension`, `Code`, `Terminal`, `Storage`, `Cloud`, `Download`, `Link`, `Translate`, `Subtitles`, `FilterAlt`, `SwapHoriz`, `History`, `Timer`, `Person`, `Folder`, `Bookmark`, `Build`, `Info`, `Warning`, `CheckCircle`, `Add`, `Delete`, `Edit`, `Share`, `Sync`, `Palette`, `Brush`, `Wallpaper`, `Image`, `Favorite`, `Star`, `WbSunny`, `DarkMode`, `AcUnit`, `WaterDrop`, `Air`, `Bolt`, `LocalFireDepartment`, `Eco`, `LocalFlorist`, `Park`, `Landscape`, `Waves`, `Celebration`, `Cake`, `CardGiftcard`, `EmojiEvents`, `SportsEsports`, `Casino`, `Coffee`, `Icecream`, `Pets`, `RocketLaunch`, `Flight`, `Sailing`, `Anchor`, `Diamond`, `Lightbulb`, `Mood`. The icon library of the editor shows what they look like.

A mistake throws an error that says what is wrong. You never get half a dialog.

#### Blocks inside a dialog

Permissions: `ui.dialog` and `ui.page`. `blocks` puts the blocks of a [page](./pages_EN.md) into a dialog or a sheet. They can change while the user taps, and a list can keep loading.

```js
const answer = await neri.ui.dialog({
  style: 'sheet',
  title: 'Add to which playlist?',
  confirm: 'Add',
  blocks: (page) => [
    {
      type: 'select', id: 'playlist', title: 'Playlist',
      options: playlists.map((it) => ({ title: it.title, value: it.id })),
      onChange: async (id) => page.update('about', { text: `It has ${(await neri.library.songs(id)).length} songs` }),
    },
    { type: 'text', id: 'about', text: 'Pick a playlist first' },
  ],
})
if (answer?.playlist) await neri.library.add(answer.playlist, song)
```

- `blocks` is an array or a function. The function gets the same `page` as a page does, with `update`, `refresh`, `interval` and `state`. It may be async: until the content is there a ring turns and the confirm button stays off, and when loading fails the user can try again.
- **Answer**: switches, sliders, inputs, tabs and selects with an `id` of their own become `{ id: value }`, together with the values of `fields`. With `buttons` it is `{ button, values }`. Without such controls you get `true`.
- **Closing it yourself**: `page.back(answer)` closes the dialog and hands over the answer, or `null` when you give none. This does not count as the user saying no, so another dialog may follow.
- `onClick` of a button may ask something with an ordinary dialog, which appears on top. A mod can have one dialog with `blocks` open at a time.
- When the user opens one of your pages or plays a song from inside, the dialog closes first and you get `null`.

`title`, `message`, `fields`, `items` and `buttons` work together with it as usual. The blocks come below the message and above the form.

### Progress

Permission: `ui.dialog`. Use a progress dialog for work that takes a while. The user sees how far it is and can stop it at any time.

```js
const progress = neri.ui.progress({ title: 'Tidying up', value: 0 })
for (const [index, playlist] of playlists.entries()) {
  if (!progress.update(index / playlists.length, playlist.title)) return   // the user tapped cancel
  await tidy(playlist)
}
progress.close()
```

The first argument of `update` goes from 0 to 1. `null` means it is not known how long it will take, `undefined` keeps the bar as it is. However often you update it, only the newest step is drawn, so there is no need to slow down yourself. After the user taps cancel, `update` returns `false`, `progress.cancelled` is `true`, and `onCancel` runs. The mod has to stop by itself then, the app does not interrupt it half-way. Like closing a dialog, cancelling ends this tap.

A mod has one progress dialog at a time, and opening another one replaces it. It closes by itself when the function started by the tap is done, when the mod stops, or after a minute without an update, so always `await` the work. You can ask something with `neri.ui.dialog` in between, the progress steps aside while you do.

### Copying, sharing and opening pages

Permission: `ui.share`.

```js
await neri.ui.copy(`${song.title} - ${song.artist}`)
await neri.ui.share('Some text')
const opened = await neri.ui.open('https://example.com/')   // the user sees the address first and has to agree
```

A mod cannot read the clipboard.

### Opening pages of the app

No permission is needed.

```js
await neri.ui.show('cover')   // player, cover in full screen, lyrics or queue
```

Nothing happens when no song is loaded.

### Only after a tap

Dialogs, progress, copying, sharing, opening web pages and `neri.ui.show` need the user to have just tapped a menu item or a [button in the settings](#buttons) of this mod, or made a [gesture](#gestures-on-the-player-page) it took over. Gestures you only listen to do not count. They work while the function started by that tap runs, and for one minute after it ends. Closing a dialog ends it at once, so a second dialog cannot follow. This means they do not work in playback events, in timers or at the top level of the script. Use `neri.ui.toast` to tell the user something there.

One tap can run for at most 5 minutes, including the time spent waiting for the user.

### Asking for a permission or an option

The user can turn off any permission. When they tapped your menu item or button and it needs one that is off, the app asks them once and goes on after a yes. You write no code for this.

To explain why first, or when you need several, ask ahead:

```js
if (!await neri.permissions.request('player.volume', 'To turn the volume down slowly')) return
await neri.player.setVolume(0.2)
```

You can ask for a switch of your own in the same way. It only works for settings whose `type` is `switch`:

```js
if (await neri.settings.request('notify', 'To tell you when it is done')) await neri.ui.toast('Done')
```

Both resolve to whether the item is on now, and show nothing when it already is. The app draws the dialog and describes the permission in its own words. Your reason is shown apart from that, up to 120 characters.

- You can only ask for permissions listed in the manifest. Others fail at once.
- The first two times the user can allow or refuse. From the third time on they can also choose not to be asked again, and then only they can turn it on, from the details page of the mod.
- The question appears only while the user waits for you: after a tap on a menu item or button, or on a page of your source (search, playlists, Explore, sign-in). In the latter case each item is asked for once until the app is closed.
- Events, hooks, scheduled tasks, stream addresses and lyrics never ask. The call fails when the permission is off, and `request` resolves to `false`.
- After a refusal nothing else is asked for the same tap, and no dialog can open either. The same goes when the user closes one of your dialogs. To explain something, use `neri.ui.toast`. No answer within a minute counts as a refusal.
- `network.lan` is never asked for automatically, so request it yourself.

`neri.permissions.state('player.volume')` only looks: `granted` is on, `denied` is off, and `blocked` is off with the user having chosen not to be asked again.

### Vibration

Permission: `ui.vibrate`. Resolves to whether the phone vibrated.

```js
await neri.ui.vibrate()              // click, like a button
await neri.ui.vibrate('heartbeat')   // a ready-made feel
await neri.ui.vibrate([              // your own, one after another
  { feel: 'tick', strength: 0.4 },
  { feel: 'click', strength: 0.7, after: 80 },   // waits 80 ms after the one before
  'heavy',
])
await neri.ui.vibrate({ curve: [     // drawn by you, from rest to each point in turn
  { strength: 1, sharpness: 0.2, ms: 300 },
  { strength: 0, sharpness: 0.9, ms: 200 },
] })
await neri.ui.vibrate([60, 80, 60])  // on, off, on in ms. A single number is how long it vibrates
```

| A single one | Feels like | Made of several | Feels like |
|---|---|---|---|
| `tick` | Light and crisp, like one notch | `confirm` | Light, then strong. Something worked |
| `soft` | Light and dull | `double` | Twice the same |
| `click` | Pressing a button | `reject` | Three quick ones. It did not work |
| `heavy` | Strong | `heartbeat` | A heartbeat |
| `thud` | Low, like something landing on a table | `bounce` | A ball that bounces quicker and lighter |
| `spin` | A few turns | `ripple` | A row of dots that fade away |
| `rise`, `swell` | Quickly stronger, slowly stronger | `charge` | Builds up and ends with a strike |
| `fall` | Quickly gone | `knock` | Three knocks on a door |

`strength` goes from 0 to 1 and is 1 by default, `after` is 0 by default, and `sharpness` is how crisp it feels, 0.5 by default. The ready-made ones take a `strength` too and can be mixed with others.

You write the same for every phone, and the app does what the phone is capable of:

1. Phones that can join feels get the whole sequence at once, and the motor keeps the timing.
2. Phones that cannot, but come with tuned clicks and heavy clicks, play them one by one. A low `strength` picks a lighter one.
3. Everything else is imitated with strength that rises and falls. A curve only changes in sharpness on Android 16 with a motor that supports it.

`await neri.ui.haptics()` tells you which it is and needs no permission: `on` is whether it vibrates now, `strength` whether it can tell strengths apart, `curve` whether it can follow a curve, and `tuned` the feels this phone was tuned for. In the API reference of the app, tap a name to feel it. [haptic-lab.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/haptic-lab.js) puts all of them on one page, and [beat-haptics.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/beat-haptics.js) follows the drums.

At most 16 parts and 1 second of vibration at a time, 2 seconds with the pauses, and 3 seconds of vibration within any 10. Beyond that it resolves to `false`. A new one takes over from one that has not finished. Nothing happens when the user turned vibration off in the app, or touch vibration off in the system.

### Sounds

Permission: `ui.sound`. Feature name: `ui.sound`. A sound is a file of the package, so only ZIP mods can use it. Resolves to whether it played.

```js
await neri.ui.sound('assets/bell.ogg')
await neri.ui.sound('assets/bell.ogg', { volume: 0.4 })   // 0 to 1, 1 by default
```

It follows the volume of the system sounds and neither pauses nor lowers the music. With the phone on silent nothing plays and the result is `false`.

`ogg` `opus` `mp3` `m4a` `aac` `wav` and `flac` work, up to 10 seconds and 1 MB each. ogg is the smallest, a bell takes a few KB. One sound plays at a time, a new one takes over. At most 10 play within 10 seconds, after that the result is `false`. A complete example is [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/favorite-chime).

For more content, switches or a list of songs, make a page of your own: [Pages, title bar buttons and tabs](./pages_EN.md).

## 10. Icons

Permission: `ui.icon`. Feature name: `ui.icon`.

```js
neri.ui.icon('nav.home', 'M3 11L12 3L21 11V21H3Z')                  // one path, colored by the theme
neri.ui.icon('home.title', { path: 'M12 2L22 20H2Z', color: '#F4B63C' })   // one layer with its own color
neri.ui.icon('nav.explore', {
  layers: [{ path: outline, stroke: 1.6 }, { path: dot, color: '#E4402F' }],
  selected: [{ path: solid }, { path: dot, color: '#E4402F' }],     // used instead when selected
})
neri.ui.icon('nav.home', null)                                       // back to the original
```

| Position | Description |
|---|---|
| `nav.home` `nav.explore` `nav.library` `nav.settings` | The bottom navigation bar, or the side bar on tablets |
| `home.title` | A small ornament next to the home title. Empty by default |

The canvas is 24×24 with the origin at the top left. Each layer has these fields:

| Field | Default | Description |
|---|---|---|
| `path` | Required | An SVG path |
| `color` | From the theme | `#RRGGBB` or `#AARRGGBB` |
| `stroke` | Filled | Line width. When set, only the outline is drawn, with round caps and joins |
| `alpha` | 1 | |
| `x` `y` `scale` `rotate` | 0, 0, 1, 0 | Scaled and rotated (in degrees) first, then moved |
| `evenOdd` | `false` | Overlapping parts are cut out |

We suggest leaving `color` out for the main outline and coloring only the decorative parts. The icon then stays readable in light and dark themes, selected or not. The app's own icons use a line width of about 1.6.

If an icon is wrong (an invalid path, an unknown color, more than 64 layers), the app keeps using the original and writes the reason to the log.

## 11. Dynamic background

Permission: `ui.background`.

To adjust only the built-in background:

```js
neri.ui.background({ speed: 0.6, reactivity: 1.5, saturation: 0.1, colors: ['#2193B0', '#6DD5ED', '#1B4F72'] })
```

| Field | Range | Default |
|---|---|---|
| `speed` | 0 to 3 | 1 |
| `reactivity` How strongly it follows the rhythm | 0 to 3 | 1 |
| `saturation` `brightness` | -0.5 to 0.5 | 0 |
| `colors` | Up to 5. Taken from the cover when left out | |

To replace it completely with your own picture, which needs Android 13:

```js
neri.ui.background({
  shader: `
    uniform float2 resolution;
    uniform float time;
    uniform float beat;
    uniform half4 accent;
    uniform float glow;

    half4 main(float2 position) {
      float2 uv = position / resolution;
      float wave = sin(uv.x * 6.0 + time) * 0.5 + 0.5;
      half3 color = mix(half3(0.02), accent.rgb * 0.5, half(wave * uv.y * (glow + beat * 0.3)));
      return half4(color, 1.0);
    }`,
  uniforms: { glow: 0.8 },
})
```

Shaders are written in [AGSL](https://developer.android.com/develop/ui/views/graphics/agsl), which is very similar to GLSL. A background with its own shader is shown whether or not the user has turned on the built-in dynamic background.

The app provides these variables. You get the ones you declare:

| Variable | Meaning |
|---|---|
| `uniform float2 resolution;` | Canvas size |
| `uniform float time;` | Seconds since the picture was opened |
| `uniform float level;` | Current volume, 0 to 1, already smoothed |
| `uniform float beat;` | The beat. Jumps to 1 on a drum hit, then falls slowly |
| `uniform shader spectrum;` | The spectrum of what is playing, see [Moving with the sound](./audio-live_EN.md#drawing-it-in-a-shader) |
| `uniform shader waveform;` | The waveform of what is playing, same page |
| `uniform half4 accent;` | The theme color |
| `uniform float dark;` | 1 on dark screens, 0 on light ones. Always 1 on the player page |

Put your own variables in `uniforms`. They can be numbers, booleans, arrays of numbers, or `#RRGGBB` colors (declared as `half4` in the shader). Names and sizes must match the declarations in the shader. Those that do not match are ignored.

## 12. Visual effects

Permission: `ui.effect`. Needs Android 13.

```js
neri.ui.effect('snow', { slot: 'player.overlay', shader, uniforms: { amount: 0.5 }, alpha: 0.8 })
neri.ui.effect('snow', null)   // turn it off
```

| `slot` | Where it is drawn | What the shader returns |
|---|---|---|
| `player.overlay` | On top of everything on the player page. Does not block touches | A color with premultiplied alpha. Most of the area should be transparent |
| `player.backdrop` | Above the background, below the cover and buttons | Same as above |
| `player.cover` | The cover itself | Read the cover with `uniform shader image;` and `image.eval(position)`, and return the changed color |

"Premultiplied" means the color has already been multiplied by the alpha. Half-transparent white is `half4(0.5)`, not `half4(1, 1, 1, 0.5)`. If the returned color is greater than the alpha, the result is too bright.

To keep an effect from getting in the way of the lyrics, prefer `player.backdrop`. The first two positions hold at most three layers in total across all mods.

### How to avoid dropped frames

A shader is computed once per frame for every pixel on the canvas, so the way it is written has a very large effect on performance.

- The app already makes the canvas smaller: the short side is at most 540 pixels for backgrounds and at most 900 pixels for effects. So do not draw lines thinner than 1.5 pixels.
- Use a fixed number of loop iterations, and as few as possible. Snowfall draws hundreds of flakes with 4 layers of grid, not with hundreds of iterations.
- Check before you compute: return 0 right away for pixels far from any flake.
- `sin`, `pow` and `length` cost much more than addition, subtraction, multiplication and division. Keep anything that can be computed outside a loop out of it.

When frames keep dropping, the app first lowers the canvas resolution, then halves the frame rate, and if that is not enough it stops the effect and writes `it kept dropping frames` to the log. Effects do not run while the picture is paused, the app is in the background, or the player page is closed.

The first time a shader runs, the app records that it is on trial. It passes only after running stably for a few seconds. If the app crashes during this time, the effect is not enabled at the next launch. Changing the shader code starts a new trial.

### How the cover moves when the song changes

Permission: `ui.effect`. Feature name: `ui.coverMotion`. It needs no shader and works on every version of Android.

```js
neri.ui.coverMotion('cube')                                  // a built-in style
neri.ui.coverMotion({ style: 'stack', always: true })        // also for the buttons and songs changing on their own
neri.ui.coverMotion(null)                                    // back to the look of the app
```

| `style` | What it looks like |
|---|---|
| `slide` | Side by side. This is the default |
| `cards` | Like flicking a card, with a slight arc |
| `stack` | Takes one off the pile and shows the one below |
| `cube` | Two sides of a cube |
| `flip` | Turns over, with the other song on the back |
| `flow` | The songs on both sides stand beside it, also at rest |
| `zoom` | From far to near |
| `fade` | Fades in place |

The app itself lets people drag the cover to change songs, and dragging uses this motion as soon as you set it. The app's own tilt, cover side and light are not drawn then. To decide yourself what a drag does, also take over `drag` on the cover with [`neri.gesture`](#gestures-on-the-player-page). Older versions of the app need that before the cover can be dragged at all. Without `always` this only covers dragging, and the buttons keep the usual fade of the app.

**Writing one of your own.** Write a table that says what a cover looks like at some distance from the middle. The app joins these places with a smooth curve:

```js
neri.ui.coverMotion({
  always: true,
  damping: 0.8,                                              // below 1 it bounces a little
  poses: {
    0.6: { x: 0.7, y: -0.05, rotate: 6 },
    1: { x: 1.2, y: 0.1, rotate: 14, scale: 0.9, alpha: 0 },
  },
})
```

- The keys say how many covers away from the middle: `1` is the next song, `-1` the previous one, `0.6` is sixty percent of the way. They go from -2 to 2, at most 16. `0` is the cover at rest and cannot be changed.
- A place takes `x` and `y` (1 is one side of the cover), `scale`, `rotate`, `rotateX` and `rotateY` (degrees), `alpha`, and `pivotX` and `pivotY` (where it turns, 0 to 1). Whatever you leave out stays as it is at rest.
- With one side only, the other is its mirror. Write both when they differ, for example in a pile, where one card leaves and the other waits below.
- When `alpha` at `1` is not 0, the songs on both sides are visible at rest as well. `flow` does this.
- `top` says which cover lies on top: `near` is the one nearest to the middle, `previous` the earlier song and `next` the later one.
- `stiffness` is the strength of the spring, from 40 to 2000, 380 unless you say otherwise. More is faster. `damping` goes from 0.3 to 2, 0.88 unless you say otherwise.

The script does not have to run while covers move. The app draws every frame from the table, as fast as the screen refreshes. On release the cover carries on with the speed of the finger, and when the song changes on the way the cover neither stops nor flashes. When animations are turned off in the system, it goes straight to its place.

## 13. Interface text and theme color

Permission: `ui.text`. High risk, so it is not ticked for the user at install time.

```js
neri.ui.text('zh', { home_greeting_evening: '晚上好呀' })
neri.ui.text('*', { home_greeting_evening: 'Good evening' })
```

The first argument is the language: a tag such as `zh` or `zh-TW`, or `*` for all languages. The more specific one takes priority. A language that is not covered uses `*` first and then `en`.

The keys in the second argument are the names of text resources, which you can look up in [`modules/common/src/main/res/values`](../../modules/common/src/main/res/values). The rules:

- Placeholders must match the original. If the original is `%1$d songs`, the replacement must also contain exactly one `%1$d`, or this entry has no effect.
- At most 500 characters.
- Names starting with `mod_` or `mcp_` cannot be changed. They are used on the screens for managing mods, permissions, signing in and connecting AI tools.

### Theme color

Permission: `ui.theme`. Feature name: `ui.theme`.

```js
neri.ui.theme('#2E7D6B')                                   // the colors of the whole app are derived from it
neri.ui.theme({ color: '#2E7D6B', followCover: true })     // while playing, the cover still decides if the user turned that on
neri.ui.theme(null)                                        // back to the color the user chose
```

One color is enough. The app works out the shades for the light and the dark theme. When the mod is turned off or loses this permission, the user's own color is back at once.

## 14. Date-based appearance

Feature name: `ui.schedule`. The permissions depend on what is used: `ui.icon` for icons, `ui.text` for text, and so on.

```js
neri.ui.schedule([
  {
    dates: ['12-25', ['2027-02-05', '2027-02-13']],
    icons: { 'home.title': treeIcon },
    texts: { '*': { home_greeting_evening: 'Merry Christmas' }, zh: { home_greeting_evening: '圣诞快乐' } },
    effects: { snow: { slot: 'player.backdrop', shader } },
    background: { colors: ['#0B3D2E', '#8C1C13'] },
    theme: '#B23A3A',
  },
])
```

`'12-25'` applies every year. `'2027-02-06'` applies only in that year. An array of two dates is a period that includes both the first and the last day, and it can cross into the next year (`['12-31', '01-01']`). Festivals in the lunar calendar fall on a different date each year, so work out the dates for a number of years ahead and list them.

Why not check `Date` yourself? Because the script is normally not running. Once something is in `schedule`, the app picks it by the current date. It is applied on the day and removed afterwards, and the script does not have to start even once.

What applies on the day is placed on top of this mod's usual appearance. Calling it again replaces the whole previous schedule, and an empty array cancels it. The built-in [neri.festival.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/bundled/neri.festival.js) is a complete example.

## 15. Encryption, encoding and compression

No permission is needed. All of these are synchronous functions that the app computes in native code.

```js
neri.crypto.md5('abc')                                   // a hexadecimal string. Also sha1, sha256 and sha512
neri.crypto.hmacSha256(key, data)
neri.crypto.hmac('sha1', key, data)                      // md5, sha1, sha256, sha512
neri.crypto.aesEncrypt('aes-128-cbc', data, key, iv)     // returns a Uint8Array. Also aesDecrypt. cbc, ecb, ctr, gcm
neri.crypto.rsaEncrypt(publicKey, data, 'oaep')          // the key can be a whole PEM block. pkcs1 by default, also oaep and none
neri.crypto.randomBytes(16)
neri.bytes.from('aGk=', 'base64')                        // string to Uint8Array
neri.bytes.toString(bytes, 'hex')                        // utf8, hex, base64, latin1
neri.zlib.inflate(bytes)                                 // also deflate
```

String arguments are treated as UTF-8. For `gcm`, the 16-byte tag follows the encrypted data, as in WebCrypto.

The standard `URL`, `URLSearchParams`, `TextEncoder`, `TextDecoder`, `atob` and `btoa` are there for addresses and forms.

## 16. Debugging

**Edit on the phone.** Open **Source code** on the mod details page to edit it with completion, checks and trial runs, as described in [Writing mods on the phone](./editor_EN.md). Tap **Save** to run the new code immediately. If it fails, the reason is shown at the top of the editor. Tap it to jump to the line with the error. The user is asked again only when the code needs new permissions or hosts.

**Read the log.** **Log** on the details page contains the output of `console.log`, `console.warn` and `console.error`, along with uncaught errors and their line numbers. It keeps the last 300 lines, each up to 4096 characters, and is cleared when the app exits.

**Read the activity.** **Activity** on the details page is recorded by the app, without any code of yours: when your mod was asked to do something, which requests it made meanwhile, which site it reached, which permission it used, how long it took, what was refused and why. Look here first when something is slow or does not react. Needless requests stand out at once. Repeated events share one entry with a count and an average time. The **Log** panel of the editor opens it too.

Users see the same page, so do only what your `@description` says. It holds no contents, address parameters, form values or sign-in data, and no error text of your script, only the line number. A script can neither read nor change it.

**Write on a computer.** Put [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/neri-mod.d.ts) and this `jsconfig.json` into the folder of your mod. VS Code then offers completion and type checking. [pack.py](./packages_EN.md#7-write-on-a-computer) checks the mod, packs it and sends it to the phone:

```json
{ "compilerOptions": { "checkJs": true, "strict": false, "lib": ["ES2023"], "module": "esnext", "moduleResolution": "bundler", "types": [] }, "include": ["**/*.js", "neri-mod.d.ts"] }
```

**When a permission is not allowed.** After a tap on a menu item or button the app [asks the user once](#asking-for-a-permission-or-an-option). When they refuse, or nobody is waiting, the matching call throws an error whose `error.code` is `denied:` followed by the permission name.

**Telling other errors apart.** Look at `error.code` and do not compare the text of the error, which may change:

| `error.code` | When |
|---|---|
| `denied:<permission>` | The permission is off, also when the user was just asked and did not turn it on |
| `signed-out:<platform>` | You read or change playlists, search or look up a song with `neri.platform`, and the user is not signed in to that platform |
| `declined` | The app asked and the user did not agree: to remove or unlike songs in a platform account, to delete a playlist, or to download songs or delete downloads |
| `account-expired` | The sign-in to your own platform has expired and cannot be renewed |
| `account-renewed` | The sign-in was renewed during a function that writes to the account, such as `create`, `add` or `comment`, which did not run again. Let the user try once more |
| `aborted` | The request was cancelled |

In menu items and buttons you can leave these errors alone. The app tells the user the reason.

```js
try {
  await neri.ui.toast('Hello')
} catch (error) {
  if (error.code !== 'denied:ui.toast') throw error
}
```

## 17. Limits at a glance

| Item | Limit |
|---|---|
| Script size | 2 million characters |
| Mods made of several files | 512 files, 32 MB together when unpacked, see [limits of packages](./packages_EN.md#9-limits) |
| Memory | 48 MB per mod |
| Handed to the app at once | What a handler returns and what a call is given, 8 MB as JSON. Past that, only this one call fails |
| One stretch of synchronous code | 8 seconds at startup, then 4 seconds per callback |
| One call | 20 seconds. 5 minutes for menu items, buttons, gestures you took over and scheduled tasks. For hooks see the table in [section 8](#8-hooks-stepping-in-before-the-app-acts) |
| Idle time before shutdown | 2 minutes, or 10 minutes with a subscription to events and for LX scripts that are preferred. A mod is kept while its song is playing or comes next |
| Turned off automatically | After 3 timeouts, out-of-memory failures or crashes of the script process within 10 minutes. A mod that crashes the app is turned off at the next launch |
| Network | 32 at the same time, 2 MB per request, 8 MB per response, 5 redirects, timeout of at most 60 seconds |
| Open port | 1 per mod, 12 connections at a time, 2 MB per request, 5 MB per answer within 20 seconds. See [Opening a port](./server_EN.md#limits) |
| Stored data | 1 MB |
| Settings | 64 |
| Quality levels | 16, names 40 characters, small text 80 |
| Message for a song that cannot be played | 300 characters, button 40 |
| Songs or playlists on one page | 1000 |
| Sections on the Explore page | 20 |
| Titles, artists and other text | 512 characters |
| Visual effects | At most 3 layers on the player page, 1 on the cover |
| Cover motion | 16 places, and only one motion applies at a time |
| Icons | At most 64 layers each |
| The sound that is playing | At most 30 frames a second, 128 bands and 256 waveform points, see [Moving with the sound](./audio-live_EN.md) |
| Messages | 200 characters |
| Dialogs | 500 items, or 20 fields |
| Reason for asking for a permission | 120 characters |
| Vibration | 16 parts and 1 second at a time, 2 seconds with the pauses, 3 seconds of vibration within 10 |
| Volume | Raised by at most a tenth, once per second. 10 changes per second in total |
| Songs handed to the app at a time | 5000 |
| Accounts of the built-in platforms | 200 songs to look up, 1000 songs to add or remove at a time, 40 characters for a playlist name, 6000 lookups and 4000 changes an hour for each mod, see [how they are counted](#accounts-of-the-built-in-platforms) |
| Scheduled tasks | 10, every 0.5 to 720 hours |
| Sign-in | 80 characters for the account name, 65536 for `session`, 1000 bytes in a QR code, which is valid for 5 minutes |
| [Sound effects](./audio-effects_EN.md) | 16 nodes per mod, 2 of them reverbs, and 32 nodes for all mods together |
| Listening history and downloads | 500 entries per page; 500 songs per lookup; `neri.collect` reads up to 100,000 entries |
| Reads per hour | 1200 for the listening history; 600 for `collections`, `tracks`, `songsOf`, `song` and `lyrics` together |
| Downloading and deleting | 200 songs per download, 500 per deletion |
| Text to copy or share | 100,000 characters, 4,000 for `share.text` |
| Songs added by `queue.ending` | 200 |
| Log | 300 lines of 4096 characters each |
| Activity | The latest 200 entries, plus up to 60 changes, refusals, new sites and permission changes. At most 100 are written to disk |

When several mods change the same part of the appearance, the one turned on last takes effect.
