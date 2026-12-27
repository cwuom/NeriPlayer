[English](./packages_EN.md) | [中文](./packages.md)

# Mods made of several files

A mod can be one `.js` file, or a ZIP package that holds several files that use each other, with pictures, data and translations. Both use the same API and install the same way. **We recommend starting with a package.** A single `.js` is meant for mods that do one small thing.

| What you write | Use | Why |
|---|---|---|
| One more menu item, another icon, one changed text | One `.js` | It takes a few dozen lines, and you can send it to somebody as plain text |
| A source, a page, a shader, several languages, or anything that will grow | ZIP package | You know where to look. Changing a translation or a color cannot break the code. Shaders and web pages get their own highlighting and checks |
| Anything that brings pictures or a set of data | ZIP package | A single `.js` has no room for files |
| A script for LX Music sources | One `.js` | LX scripts are single files and install as they are |

You can also begin with a `.js` and split it later. People who have installed it keep their settings and data, see [section 6](#6-split-one-file-into-several).

- [1. The first package](#1-the-first-package)
- [2. Where files go](#2-where-files-go)
- [3. Use other files](#3-use-other-files)
- [4. Texts and translations](#4-texts-and-translations)
- [5. Pictures, data and large files](#5-pictures-data-and-large-files)
- [6. Split one file into several](#6-split-one-file-into-several)
- [7. Write on a computer](#7-write-on-a-computer)
- [8. Publish and update](#8-publish-and-update)
- [9. Limits](#9-limits)
- [10. Safety](#10-safety)
- [11. When something goes wrong](#11-when-something-goes-wrong)

## 1. The first package

On the phone open **Settings → Mods → New mod**. Every starting point there makes a package, except the one for LX scripts. If you would like to put one together by hand to see how it works, make a folder `hello` on a computer with four files in it:

```
hello/
  mod.js
  lib/greeting.js
  i18n/zh.json
  i18n/en.json
```

`mod.js` is the entry. The manifest is the comment at its top, and the app starts running here. It only registers things and leaves the words to another file:

```js
/**
 * @neri 1
 * @id com.example.hello-pack
 * @name %name%
 * @version 1.0.0
 * @description %description%
 * @permission ui.menu
 * @permission ui.toast
 */

import { greeting } from './lib/greeting.js'

neri.menu({
  id: 'hello',
  title: neri.t('menu'),
  onClick: (song) => neri.ui.toast(greeting(song)),
})
```

`lib/greeting.js` does the work. Other files can only use what has `export` in front of it:

```js
const isMorning = () => new Date().getHours() < 12

export const greeting = (song) =>
  neri.t(isMorning() ? 'greeting.morning' : 'greeting.later', { title: song.title })
```

`i18n/en.json` holds the English texts and `i18n/zh.json` the Chinese ones. The keys are the same in both, the texts differ:

```json
{
  "name": "Say hello",
  "description": "Says hello from the menu of a song",
  "menu": "Say hello",
  "greeting": { "morning": "Good morning, this is “{title}”", "later": "This is “{title}”" }
}
```

Compress the folder to a ZIP: right-click and choose **Compress to ZIP file** on Windows or **Compress** on macOS, or use the [pack script](#7-write-on-a-computer), which checks everything first. Send it to the phone and choose it with **From a file**.

## 2. Where files go

Only `mod.js` has a fixed name and place, and `i18n` is the folder for translations. You can name all other folders as you like. The starting points and the examples follow this layout. If you do too, everybody who opens your package knows where to look:

| Path | What goes there |
|---|---|
| `mod.js` | Required. The manifest and the registration, best short enough to see at a glance |
| `lib/` | The work itself. One file does one thing: `lib/api.js` only sends requests, `lib/songs.js` only turns the answers into songs |
| `i18n/` | Translations, one `.json` for each language |
| `looks/` | `.agsl` shaders and their colors |
| `data/` | Data the code uses, such as a list of stations |
| `assets/` | Pictures, sounds, fonts |
| `README.md` | What the mod is for and which file does what. Users can read it in the app |

One more folder around everything does no harm. When you compress a folder with a right-click or download the source from GitHub you get paths such as `hello/mod.js`, and the app takes the outer folder off.

These files are known:

| Kind | Extensions |
|---|---|
| Code and texts that `import` can use | `js` `json` `agsl` `glsl` `svg` `html` `css` `txt` |
| Pictures | `png` `jpg` `jpeg` `webp` `gif` `avif` |
| Sounds and fonts | `mp3` `ogg` `opus` `m4a` `aac` `wav` `flac` `ttf` `otf` |
| Others, read with `neri.assets` | `md` `csv` `lrc` `xml` `bin` `dat` |

Other kinds are left out. The mod installs anyway, and the log says what was skipped. Files that start with a dot, `node_modules`, `package.json`, `jsconfig.json` and `.d.ts` files belong to the tools on your computer and are passed over silently.

Names are case-sensitive, but two names may not differ only in case: on Windows and macOS one would overwrite the other when the ZIP is unpacked. Paths of scripts use only English letters, digits, `_`, `.` and `-`, because they appear in `import` lines and in errors.

## 3. Use other files

Use the standard `import` and `export`. Paths start from the file that holds the line, as on web pages and in Node.js:

```js
// in lib/songs.js
import { getJson } from './api.js'          // the same folder
import { hosts } from '../data/hosts.js'    // one folder up
import { title } from '/lib/text.js'        // from the root of the package
```

Three rules:

- **Write the extension.** `./api` is an error, and the message asks whether you meant `./api.js`.
- **Only files of the package can be used.** Neither package names (`import axios from 'axios'`) nor addresses work. To use a library, bundle it into one file with a tool such as esbuild and put that into `lib`.
- **Files in `i18n` cannot be imported.** Read them with [`neri.t`](#4-texts-and-translations).

When you import a file that is not `.js` you get its content. Give it a name:

```js
import shader from './looks/wave.agsl'       // a text
import page from './web/index.html'          // a text
import stations from './data/stations.json'  // the parsed object or array

neri.ui.effect('wave', { slot: 'player.overlay', shader })
```

Once a shader has its own `.agsl` file, errors name the line in `looks/wave.agsl`. You no longer have to count lines inside a string.

Every `.js` in a package is a module, which differs from a single script in a few ways:

- Every file has its own scope. Other files do not see names without `export`.
- Everything runs in strict mode: assigning to a variable that was never declared is an error, and the outermost `this` is `undefined`.
- A file runs once, however often it is imported, and everybody gets the same one. That makes a variable in `lib/api.js` a good place for a cache.
- `await` works at the top level, but what you wait for has to be ready at once, as with `await import('./lib/big.js')`. Waiting for the network there stops the mod from installing.

Two files may import each other as long as their top-level code does not use something the other one has not prepared yet. Inside functions there is no problem. If you really need this, a part of the two usually belongs into a third file.

Parts that are not always needed can be loaded when they are:

```js
neri.menu({
  id: 'report',
  title: neri.t('menu.report'),
  async onClick() {
    const { buildReport } = await import('./lib/report.js')
    await neri.ui.dialog(buildReport())
  },
})
```

## 4. Texts and translations

Put the texts users see into `i18n`, one file for each language, named after its code: `zh.json`, `en.json`, `ja.json`, `zh-TW.json`.

```json
{
  "name": "My source",
  "login": { "title": "Sign in", "failed": "Could not sign in: {reason}" }
}
```

The code joins the levels with dots, and the names in braces are replaced by your values:

```js
neri.t('login.title')                                 // Sign in
neri.t('login.failed', { reason: 'wrong password' })  // Could not sign in: wrong password
```

In the manifest, `@name`, `@description` and the texts of settings take their words from the same place when you write `%key%`:

```js
/**
 * @name %name%
 * @setting {"key":"region","type":"text","title":"%login.title%"}
 */
```

The app looks for the full language first (`zh-TW`), then for the main language (`zh`), then for English, and after that uses any other language of the package. It does so **text by text**, so a file that is half translated works too and shows English for the rest. A key that exists nowhere is shown as it is, for example `login.titel`, so you notice the typo at once. The editor and `pack.py` point it out too.

When the user changes the language of the app, your mod runs again and its texts follow. You do not have to do anything.

The app comes in 15 languages. Chinese and English are enough for everybody to understand your mod. Somebody who would like to help with a translation only copies a JSON file and needs no knowledge of code. [share-words](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/share-words) is a complete example.

## 5. Pictures, data and large files

**Pictures.** Pages and dialogs show a picture of the package when you write its path. No network is needed:

```js
{ type: 'image', url: 'assets/cover.webp' }
{ type: 'covers', items: [{ title: neri.t('moods.calm'), coverUrl: 'assets/calm.webp', open: 'calm' }] }
```

Each picture shown this way may have up to 4 MB. Use WebP for photos and drawings. A width of 1080 pixels is sharp enough on a phone and usually takes 100 to 200 KB. Covers of songs and playlists still need an address: they are saved in the playlists of the user and have to work after the mod is gone. [mood-diary](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/mood-diary) is a complete example.

**Data.** Use `import` for small things you always need. What you import is read into memory when the mod starts, so read large things, or things you may not need, with `neri.assets` at the moment you use them:

```js
const lines = (await neri.assets.text('data/poems.txt')).split('\n')
const index = await neri.assets.json('data/index.json')
const bytes = await neri.assets.bytes('assets/table.bin')   // Uint8Array

neri.assets.list('data')              // ['data/index.json', 'data/poems.txt']
neri.assets.has('data/poems.txt')     // true
```

These paths start at the root of the package, whichever file you write them in. That is different from `import`. One read gives up to 4 MB, so split larger data into several files.

| | `import` | `neri.assets` |
|---|---|---|
| When it is read | When the mod starts | When you call it |
| Paths start at | The file with the line | The root of the package |
| What it reads | Code, texts and JSON up to 256 KB | Any file of the package up to 4 MB |
| Good for | Shaders, web pages, small data | Large data, bytes |

**Sounds.** A short sound plays by its path with the permission `ui.sound`, see [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/favorite-chime):

```js
await neri.ui.sound('assets/bell.ogg', { volume: 0.6 })
```

A long sound cannot be played as a song, the player only takes addresses.

**Web pages.** When you open a port with [`neri.server`](./server_EN.md), answer with `file` and the app sends that file of the package itself, so you need not read pictures and styles one by one:

```js
neri.server.listen({ port: 8790, onRequest: ({ path }) => ({ file: `www${path === '/' ? '/index.html' : path}` }) })
```

## 6. Split one file into several

If you have a `.js` that has grown long, split it in this order. You can install and try it after every step:

1. **Make a folder**, put the script into it and name it `mod.js`. Leave `@id` alone. As long as it stays the same, installing the new one is an update, and settings, data and permissions are kept.
2. **Install it once.** Packages run in strict mode, so a variable without `const` shows up as an error here. Add the missing word.
3. **Move the texts into `i18n`.** Begin with the ones that appear most often and write `neri.t('…')` in the code. `@name:en` and `"title:en"` in the manifest can become `%key%` or stay, both work side by side.
4. **Give shaders and web pages files of their own**, without the backticks around them, and `import` them back. This step is the easiest and helps the most.
5. **Move functions into `lib`.** Start with those that need no others, such as the ones that turn answers into songs. Put `export` in front of them and add an `import` line where they came from.
6. **Leave only the registration in `mod.js`.** Source, menus and pages are registered there, each function comes from `lib`.

[internet-archive.js](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/internet-archive.js) and [archive-shelves](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/archive-shelves) are the same kind of source written both ways. Compare them to see how to split.

The editor on the phone can do this too: when you add the first file to a single script it asks whether to turn it into a package, and checks for the problems of step 2 first.

How small should files be? One file that explains one thing is enough. Twenty files of three lines are no easier to find your way in than one of sixty.

## 7. Write on a computer

Open the folder of the mod in VS Code and add two files for completion and type checks. They are only for your computer and are passed over when the mod is installed:

- [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/assets/mod/neri-mod.d.ts), types and explanations for the whole API,
- [jsconfig.json](./tools/jsconfig.json), which tells VS Code how to read the files.

Then save [pack.py](./tools/pack.py) next to the folder. It needs Python 3.9 or later and nothing else:

```bash
python3 pack.py hello              # check, then write hello.zip
python3 pack.py hello --check      # only check
python3 pack.py hello --watch      # pack again after every save
python3 pack.py hello --watch --phone   # and send it to the Download folder of the phone with adb
python3 pack.py hello.zip --check  # check a package from somebody else
```

It names the file and the line when something is wrong: what is missing in the manifest, imported files that do not exist, keys missing in a translation, names that cannot be used, sizes over the limits. Otherwise it writes the ZIP and tells you its size. The last line is a fingerprint, made from the content of all files, however they were compressed. Anybody can run the script on your public source and `pack.py hello.zip --check` on the ZIP you published. If both fingerprints are the same, so are the files.

**Update on save.** If you do not want to tap Install after every change, the script can update the mod inside the app. Turn on the service as described in [connect with MCP](./editor_EN.md#5-connect-an-ai-tool-on-your-computer-with-mcp), then run:

```bash
python3 pack.py hello --live http://192.168.1.20:8765/mcp
```

It asks for the access token once, or reads it from the environment variable `NERI_TOKEN`. From then on every save on the computer sends the changed files to the phone, where they run at once, and errors come back to the computer with their file and line. It takes the same way as AI tools: the first installation, new permissions and new websites still need your approval on the phone.

**Add one comment to a function in another file that says what it returns**, and VS Code keeps completing and checking:

```js
/** @returns {Promise<Neri.PageContent>} */
export async function overviewPage() {
  return [{ type: 'heading', text: neri.t('name') }]
}
```

After `Neri.` you can write any type from [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/assets/mod/neri-mod.d.ts), such as `Neri.Song`, `Neri.Login` or `Neri.AudioNode[]`.

You can also continue on the computer with what you wrote on the phone: export a ZIP from the editor or from the details of the mod and unpack it. That is the source.

## 8. Publish and update

**Where to put it.** Any place with a direct https download works, and users choose **From a link**. On GitHub there are two ways:

| Way | What `@update` says | Good for |
|---|---|---|
| The repository is the source, with `mod.js` at the top | `https://github.com/you/hello/archive/refs/heads/main.zip` | Little work: users can update as soon as you push |
| Attach `hello.zip` to a release | `https://github.com/you/hello/releases/latest/download/hello.zip` | You decide when to publish, and the repository can hold other things |

**How updates work.** When the user taps **Check for updates** in the details of a mod, the app fetches the address in `@update` and compares it with the installed one. So raise `@version` with every release. If the new version asks for more permissions or hosts, the app marks them and it takes effect once the user agrees. If only the code changed, stored data, settings and permissions stay as they are.

`@update` may point to a `.zip` or to a `.js`. The app looks at the content, not at the name. If you started with a `.js`, you can put a ZIP at the same address and the update still works.

**Let GitHub pack it.** Put `pack.py` into the repository and add `.github/workflows/release.yml`. From then on pushing a tag such as `v1.2.0` checks, packs and publishes:

```yaml
on:
  push:
    tags: ['v*']
permissions:
  contents: write
jobs:
  pack:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - run: python3 pack.py . --output hello.zip
      - run: gh release create "$GITHUB_REF_NAME" hello.zip --generate-notes
        env:
          GH_TOKEN: ${{ github.token }}
```

Go through the [checklist](./security_EN.md#pre-release-checklist) before you publish. Write a `README.md` that says what the mod is for and which file does what. It helps people to trust the mod, and to help you with it.

## 9. Limits

| Item | Limit | Why |
|---|---|---|
| Number of files | 512 | Lists and checks stay fast |
| One file | 16 MB | |
| Everything unpacked | 32 MB | Dozens of mods still leave room on the phone. The app counts what really comes out of the ZIP, not what the ZIP says |
| All `.js` together | 6 MB | All of it goes to the engine at the start |
| Texts read with `import` | 256 KB each | They stay in memory. Use `neri.assets` for larger ones |
| One read with `neri.assets` | 4 MB | |
| One picture in a page or a dialog | 4 MB | |
| One sound | 1 MB, 10 seconds | |
| Paths | 160 characters, 8 folders deep | |

The other limits are the same as for single scripts, see [limits at a glance](./guide_EN.md#17-limits-at-a-glance). A larger package does not slow down the start of the app: it starts from a snapshot and reads no file of any mod.

## 10. Safety

Packages can hold more, and nothing that keeps bad ones out was given up:

- **Files are never written to the phone under their own paths.** A path is only a name, and a package with `../` in one is refused. The app saves a copy it has written itself, so nothing strange about the original ZIP comes along.
- **Sizes are what really comes out.** Unpacking stops at the limit, so a so-called zip bomb cannot fill the memory.
- **Every file has a fingerprint.** It is checked before each run, and a file that does not match does not run.
- **No code from outside the package.** `import` only knows the files of the package, and `eval` and `new Function` stay off. The code that runs is the code the user agreed to.
- **More files do not mean more permissions.** Only the manifest at the top of `mod.js` counts for permissions and hosts.
- **Users can see all of it.** Once a mod is installed, every file can be opened in its details.

Do not put passwords, tokens or your own account into a package. Everybody who installs it can read them.

## 11. When something goes wrong

| What you see | What it means |
|---|---|
| `there is no file './lib/api' to import … Did you mean 'lib/api.js'?` | The extension is required |
| `this mod is a single file. Pack it as a ZIP to import …` | A single `.js` was installed, and it cannot use `import` |
| `Only js, json … files can be imported, read others with neri.assets` | Use the path or `neri.assets` for files such as pictures |
| There is no `mod.js` in the package | Usually two folders were wrapped around it, or the entry has another name |
| A page shows words such as `login.title` | No translation has this key. Look for a typo |
| `x is not defined`, although the single file worked | Packages run in strict mode and a `const` is missing, or the name lives in another file and needs an `import` |
| `… is not initialized` at the top level | Two files import each other and one was not ready. Move the use into a function, or make a third file |

Errors and logs write places as `lib/api.js:12`. Tap one in the editor to go there.

## Complete examples

| Folder | What it shows |
|---|---|
| [archive-shelves](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/archive-shelves) | A source you can use as it is, with requests, items and formats in separate files and the shelves as data |
| [mood-diary](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/mood-diary) | Two pages, with pictures in the package and three languages |
| [wave-background](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/wave-background) | The shader and its colors in files of their own, switched by a setting |
| [share-words](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/share-words) | Four languages, without a single text for users in the code |
| [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/favorite-chime) | Three small sounds in the package, one rings when a song becomes a favorite |

All of them are packed, installed and run in the automatic tests. Download a folder and compress it, or pack it with `pack.py`, and it is ready to install.
