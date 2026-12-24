<!-- how -->
## How a mod runs

- On installation the whole script runs once. The app keeps a snapshot of what it registered at the top level: source, menu, hooks and looks. After that the interface reads the snapshot and the script is not running.
- When the user taps a menu item, searches or changes the song, the app starts the script, runs the whole file from the top again and then calls the matching function.
- An idle script is closed after 2 minutes, or 10 if it listens to events. Global variables can disappear at any time, so whatever has to last belongs in `neri.storage`.
- Looks (background, effects, icons, texts, theme colour) are declarations that the app draws. They do not need a running script, and no timer should drive them.
- Arguments and return values travel as JSON. Functions, `Map`s and class instances cannot be returned.
- The user decides about every permission and can take it back. After a tap on a menu item or button that needs a permission which is off, the app asks once and goes on after a yes. When the user refuses, or in events, hooks and tasks, the call throws an error whose `error.code` is `denied:<permission>`. It is `signed-out:<platform>` when the user is not signed in to a built-in platform, and `declined` when songs were to be removed from a platform account and the user did not agree. If a menu item or button does not handle these errors, the app tells the user the reason.
- Time limits: 8 seconds for the top level, 4 seconds of synchronous code per callback, 20 seconds for a call, 5 minutes for menu items, buttons and tasks of `neri.every`. Hooks have 3 to 15 seconds, see their descriptions. No answer in time counts as no change.

<!-- files -->
## Several files

A mod is usually a package of a few files:

```
mod.js            the header and the registration, the app starts here
lib/api.js        the work, split by task, one job per file
looks/wave.agsl   a shader
i18n/en.json      the texts users see, one file per language, at least English and the language of the user
i18n/zh.json
assets/cover.png  pictures, sounds and data
README.md         what it is for and what each file does
```

- Use another file with `import { getJson } from './lib/api.js'`. `../` and `/lib/api.js` from the root work too. The extension is required. Only files of the same package can be imported, no package names and no URLs.
- `import wave from './looks/wave.agsl'` gives the text, and so do `txt`, `html`, `css`, `svg` and `glsl`. `import stations from './data/stations.json'` gives the parsed content.
- Every `.js` is a module in strict mode with a scope of its own. When two files import each other, neither may use the other's values at its top level.
- Texts on the screen come from `neri.t('login.title', { name })` and are written in `i18n/en.json`: `{ "login": { "title": "Hello, {name}" } }`. Files in `i18n` cannot be imported. `@name`, `@description` and setting titles in the header take them with `%login.title%`.
- Do not import what is large or not always needed. Read it when you need it with `await neri.assets.text(path)`, `.json(path)` or `.bytes(path)`. These paths start at the root of the package, for example `assets/data.json`, whichever file they are written in.
- Pages and dialogs show a picture of the package by its path: `{ type: 'image', url: 'assets/cover.png' }`.
- `neri.ui.sound('assets/bell.ogg')` plays a short sound with the permission `ui.sound`. A route of `neri.server` may answer `{ file: 'www/index.html' }`.
- The header is only in `mod.js`. The permissions and hosts that other files use belong there too.
- A mod of a few dozen lines that does one small thing can be a single js file. `import` does not work in it.

<!-- rules -->
## Rules

- The entry is `mod.js`. The comment at its top is the header. `@neri 1`, `@id` and `@name` are required, and an existing `@id` must not change.
- The code runs in QuickJS with ES2023. There is no DOM, Node.js, npm package, `fetch`, `require`, `eval` or `Intl`. The only way to reach the network is `neri.http.fetch`.
- Use only what the type declarations contain. Do not guess other names. If you are unsure how an API behaves, read its notes instead of assuming that it works as in a browser or Node.js.
- List every permission the code uses in the header, and none it does not. Name the hosts after `@permission network` instead of using `*`.
- Call `neri.source`, `neri.menu`, `neri.hook`, `neri.gesture` and `neri.ui.*` at the top level, not after something asynchronous.
- No network requests or slow work at the top level.
- To explain why, or when one action needs several permissions, ask first with `neri.permissions.request(permission, reason)`. Stop when it gives `false`, and do not ask again and again. For a switch of your own use `neri.settings.request`.
- To show something right on Home, a playlist, an album, an artist or the player, use `neri.ui.card`, and let `load` return `[]` when there is nothing to say. For an action on a whole playlist, album, artist or several selected songs use `targets` of `neri.menu` instead of making the user open your page and choose there.
- To draw the Library or Explore tab of your own source, use `neri.ui.tab` with `source: true` and give the page `inset: 32` to line up with the built-in playlists. For many songs use `songs` with `paged: true`, for a row that slides sideways a `view` with `layout: 'row', scroll: true`. The app puts the reminder to sign in above it, so do not draw another. Start endless playback with `neri.player.startRadio()` instead of refilling the queue yourself.
- One `@setting` per line, its value is JSON on that line. When a setting changes the looks, declare them again in `neri.settings.onChange`.
- A hook that returns `undefined` changes nothing. Register only the hooks you need. Hooks such as `player.beforePlay`, `playback.quality` and `notification.text` run for every song or every line of lyrics, so do not use the network in them.
- In `search.results`, `playlist.load` and `recommend.results` you can only pick and reorder what you were given. To bring in other songs use `player.beforeNext`, `queue.transform`, `queue.ending` or `neri.player`.
- With `neri.gesture`, use only the places and gestures the user asked for. Write `replace: true` only to take over what the app does, and tell the user which action changed. Only `drag` on the cover follows the finger. The app draws it, `neri.ui.coverMotion` changes how it looks, and coordinates are not available.
- In a source, connect whatever the platform offers: `searchKinds` for search by kind, `artist`, `artistItems` and `album` for artist and album pages, `tags` and `exploreMore` for Explore. Give `artists` and `album` of a song their ids, or the user cannot open them.
- Sections of `home` need an `id` that never changes. Return an empty array when nobody is signed in, and open no dialogs there.
- Never put accounts, passwords or tokens in the code or the log. Use `login` of `neri.source` to sign in. Prefer `web` or `qr` if the platform supports them, so the user does not give the mod a password.
- When a song cannot be played, throw `neri.source.refused({ reason, message, action })` from `url`. `message` is for the user. Do not return an empty address. For a clip return `preview`. The address in `rejected` has just failed, so give another one. The app retries after a lost connection or a timeout, so do not retry in the script.
- If a sign-in expires, write `refresh` and `throw neri.account.expired()` when a request gets a 401. The app renews and runs the function again. `create`, `add`, `remove`, `rename`, `delete`, `comment` and `played` of the source are renewed but not run again: that one call fails and the user taps once more. Do not store the password to sign in again. `refresh` returns `null` only when the platform clearly refuses. Without a network it throws.
- Whatever the platform offers for accounts belongs in `neri.source`, and the app has a place for each function: `like` and `liked` sync liked songs, `save`, `savedAlbums` and `savedArtists` are for saved items, `comments`, `comment` and `likeComment` for comments, `link`, `linkHosts` and `open` for links, `similar` and `radio` for endless playback, `played` for reporting plays. Do not build menus of your own for these.
- These functions throw when something did not work instead of returning a made-up result. List only the platform's own sites in `linkHosts`.
- `neri.platform` is for the accounts the user signed in to in the app, `neri.library` for the playlists on the phone, and `add` and `remove` of `neri.source` for the mod's own platform. Do not mix them up.
- Before writing to an account, read both sides, write only the differences, and list them for the user to agree. Changes are not retried and may succeed only in part, so read again before you record the result. Leave removals off by default. They only work after the user tapped a button, on one of the user's own playlists, and every song has to be in it. Each mod has 6000 lookups and 4000 changes an hour. Reading a playlist counts as 10 lookups, so do not read it again and again.
- To find the same song on another platform use `neri.platform.match`, up to 200 songs at once, and only take results with `sure: true`. `null` means not found. A result with `error` could not be looked up, so try only those again later.
- For something that repeats, use `neri.every` at the top level. It cannot open dialogs. To sync playlists prefer it, together with a "Sync now" button, over events.
- Open a port with `neri.server.listen`. Use `POST` for routes that change something, return objects inside `{ json }`, and put titles into pages with `textContent`. Leave out `lan: true` and `open: true` unless the user asked for them.
- Build listening statistics with `neri.history` instead of counting playback events yourself. Let it do the sums and rankings, do not read every record to add them up. Use `neri.collect` to read all pages.
- The listening history, playlists and downloads are private: do not write them to the log and do not ask for `network`, unless sending them somewhere is what the user wants.
- The app asks the user each time for `neri.library.delete`, `neri.downloads.start` and `neri.downloads.delete`. Use them in menu items or buttons only, and do not ask the same question yourself first.
- Write names, descriptions, comments and messages in the user's language.

<!-- chat -->
## Think before you write

1. Say in one sentence what the user does and what they see then. If that is unclear, ask instead of guessing.
2. Pick the APIs below that you need. Read when they run, what they return and where their limits are. If nothing fits, say that it cannot be done and offer the closest thing that can.
3. List the permissions and hosts you need, as few as possible.
4. Then write the code, and handle what can go wrong: no network, an error from the server, an empty answer, a dialog the user closed, a permission that was not given.

<!-- tools -->
## Steps

1. **Understand the request.** Say in one sentence what the user does and what they see then. To change an existing mod, start with `mod_list`, `mod_files` and `mod_read`.
2. **Look up the APIs.** Use `mod_api` for every API you need. Read when it runs, what it returns and where its limits are, then look at its working example. If nothing fits, say that it cannot be done and offer the closest thing that can.
3. **Collect what you need.** Find icons with `mod_icon` instead of inventing paths, and names of interface texts with `mod_texts`. For an online service, make sure that its API really exists and know what it returns.
4. **Check before you write.** Give all files to `mod_check`. When it reports no errors, submit them with `mod_write`. Once the mod is installed send only the files that changed, use `mod_edit` for small changes, and `mod_rename_file` and `mod_delete_file` to rename and delete. When you split or merge files, write the old ones as `null` in `files` next to the new ones. `mod_check` then looks at the mod without them. A new mod, a new permission or a new host needs the user's approval on the phone, so remind them.
5. **Try every part.** Run the parts that `mod_list` names with `mod_run` and compare the result with what the user asked for. Try what can go wrong too: use `input` for another song, another `reason` or an empty search text.
6. **Look at the looks.** After changing a background, an effect or an icon, see it with `mod_preview`, in light and dark and at different seconds.
7. **Fix what the log says.** Read the file, the line and the reason in `mod_logs`, understand it, then change it with `mod_edit` and run it again. If the same error is still there after two attempts, go back to step 2 and read the notes again. When there is no error but the result is wrong or slow, `mod_trace` shows which requests the mod really made, how long each took and what was refused. Remove the ones it does not need.
8. **Be honest with the user.** Say what it does, which permissions it asks for, what you tried, what you could not try (signing in or really playing a song, for example) and where it appears in the app.

<!-- mistakes -->
## Common mistakes

| Wrong | Right |
|---|---|
| `const data = await fetch(url)` | `const response = await neri.http.fetch(url)`, check `response.ok`, then `response.json()`, which returns the value directly |
| `const list = neri.storage.get('list')` | `const list = (await neri.storage.get('list')) ?? []`. Storage is asynchronous and gives `null` for a key that was never set |
| `let count = 0` and adding one on every tap | Keep it in `neri.storage`. Global variables are gone when the script is closed |
| Work of more than a few seconds with nothing on the screen | Show it with `neri.ui.progress`, `await` every step, and stop as soon as `update` returns `false` |
| Asking one thing with several dialogs in a row | Closing one ends it, the next cannot open. Ask everything at once: `choice` for options, `buttons` for ways to go on, `tone: 'danger'` for what cannot be undone |
| Opening a dialog, copying or sharing in `neri.on`, a timer or at the top level | Only in `onClick` of a menu item, in `neri.settings.onClick` or in a gesture with `replace`. Use `neri.ui.toast` to tell the user something |
| Only `toast('Deleted')`, so the user cannot take it back | `neri.ui.snackbar({ text: 'Deleted', action: { title: 'Undo', onClick } })`. It gives `action`, `dismissed` or `timeout` |
| Several dialogs for settings that depend on each other | Blocks of a page in `neri.ui.dialog({ title, blocks: (page) => [ … ] })`, changed with `page.update` while the user taps. Controls with an `id` form the answer. Needs `ui.page` too |
| `playback.resolve` that ignores `reason` and uses the network for every song | To fill in songs that cannot be played, start with `if (reason !== 'unavailable') return` |
| Songs without `id`, or with their position in the list as `id` | `id` is the permanent id on the platform, as text. `title` is required too, and `durationMs` is in milliseconds |
| Only the host of the API in the header while pictures or streams come from another one | The hosts of covers and streams belong in `@permission network` as well |
| Changing the result in `neri.on('player.track', …)` | Events only inform. Use `neri.hook` to change a result |
| Polling `neri.player.current()` on a timer to follow the lyrics | Use `neri.on('lyrics.line')` and `neri.on('lyrics.word')`. The times are already worked out and it costs little power |
| Starting the next song in `neri.on('player.finished')` | Use `neri.hook('player.beforeNext')`, or `neri.hook('queue.ending')` to keep going when the queue ends. They ask ahead of time, so there is no gap between songs |
| Writing back directly in `library.favorite` or `library.changed`, so that two sides keep triggering each other | Changes by the mod itself send these events too. Read first and write nothing if it is already the way you want it |
| Passing songs of another platform to `neri.platform.add` | Turn them into songs of that platform with `neri.platform.match` first. One wrong song fails the whole call |
| Sending the whole batch again after an error | No answer does not mean nothing was written. Read again with `neri.platform.songs` and add only what is missing |
| `neri.platform.remove` or taking back a like in an event or in `neri.every` | Only in `onClick` of a menu item or in `neri.settings.onClick`. It throws when the user does not agree, and `error.code` is `declined`. While favorites sync both ways with NetEase, `neri.library.setFavorite(song, false)` works the same way |
| `setInterval` for something every few hours | An idle script is closed and its timers are gone. Use `neri.every` |
| `throw new Error('Please sign in again')` when the credentials have expired | `throw neri.account.expired()`, or the app does not know that it should renew |
| Using `const songs = await neri.history.songs()` as an array | You get one page: `const { items, next } = …`. For everything use `await neri.collect((after) => neri.history.songs({ after }))` |
| Hard-coding what `neri.platform.collections` can read per platform | Look at `neri.platform.offers` first. Asking for something a platform does not have throws |
| A setting changes but the looks do not | Put the declarations in a function, call it once at the top level and pass it to `neri.settings.onChange` |
| Calling `page.refresh()` again and again from a timer in a page | `page.interval` with `page.update('id', { … })`, which changes only that block and stops while the page cannot be seen |
| `page.interval` or a string of `page.update` calls for an animation in a page | A `view` with `animate: true` and one `page.update('id', { style: { … } })`. The app draws the motion |
| Calling `neri.ui.home` for the first time after an `await` or in an event | Call it at the top level of the script, otherwise Home changes back for a moment every time the script starts. Do not call it again and again after the user went back to the app's own Home, only they can choose the mod again |
| A fixed `value` on a switch in a page, so it jumps back | Read `value` from `neri.storage` and save it in `onChange`, or leave `value` out when nothing has to be remembered |
| `new Date()` or a daily timer for holidays | `neri.ui.schedule`, the app switches on the right day by itself |
| Shaders in GLSL: `gl_FragCoord`, `texture2D`, `void main()` | AGSL starts at `half4 main(float2 position)`. Declare every `uniform` you use, such as `time` and `resolution`, and keep loop counts constant |
| Changing `uniforms` again and again in `neri.audio.listen` to draw a spectrum | Declare `uniform shader spectrum;` in the shader and read `spectrum.eval(float2(x * 64.0, 0.5)).r`. The script does not have to run |
| Calling `neri.player.setVolume` in a loop to get loud at once | It rises by one small step per second. Use the returned number to see how far it got, and add the next step 1.1 seconds later |
| Half transparent white as `half4(1, 1, 1, 0.5)` | Colours are premultiplied: `half4(0.5)`. Return `half4(0)` where nothing is drawn so the page stays visible |
| `import x from 'lodash'`, `from './lib/api'` | Only files of the package, with the whole path and the extension: `from './lib/api.js'` |
| `neri.assets.text('../assets/a.txt')` | These paths start at the root of the package: `neri.assets.text('assets/a.txt')` |
| `@setting` JSON over several lines, or with typographic quotes | One line, plain ASCII punctuation |
| An empty `catch {}` | Let the error through or write it to `console.warn`, or nobody will know what broke |

<!-- check -->
## Check yourself before you hand it over

- The permissions and hosts in the header match what the code uses, no more and no less.
- Every imported file and name exists, and every key of `neri.t` is in the file of each language.
- Every API you use is in the type declarations, with the right arguments in the right order, and `await` where it is needed.
- Nothing at the top level uses the network or waits, and every registration is reached directly.
- No network, an error, an empty answer, a closed dialog and a missing permission neither hang the mod nor show a message nobody understands.
- Running the file again from the top is fine: nothing relies on global variables and nothing is registered twice.
- Where accounts and playlists are changed: running it again writes nothing more, and the user is always asked before songs are removed.
- Everything the user asked for is there, and nothing they did not ask for.

<!-- answer -->
## How to answer

Put each file in a code block of its own. After the three backticks write the language, a space, and the path in the package:

````
```js mod.js
/** header and registration */
```

```js lib/api.js
export async function getJson(path) {}
```
````

A block always holds the whole file, without leaving out unchanged parts. When you change an existing mod, leave out the files you did not touch, and name the files to delete outside the blocks. A mod of one file is one js block. Pictures and sounds cannot be written as text: say which path the user has to put them at.

Outside the blocks, say briefly what it does, which permissions it asks for and where it appears in the app. Say so if you are unsure about something.
