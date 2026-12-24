# 档案馆书架 · Archive shelves

由几个文件组成的完整音源，可以直接使用：搜索、探索、专辑和播放，不需要登录。和它做同一件事的单文件写法是 [internet-archive.js](../internet-archive.js)，对照着看就知道该怎么拆。

A complete source made of several files that works as it is: search, explore, albums and playback, without signing in. [internet-archive.js](../internet-archive.js) does the same in one file, so you can compare them to see how to split a mod.

| 文件 File | 做什么 What it does |
| --- | --- |
| `mod.js` | 清单和登记 · The header and the registration |
| `lib/archive.js` | 向 archive.org 发请求，记住刚打开的条目 · Talks to archive.org and remembers items you just opened |
| `lib/items.js` | 把条目变成歌单和歌曲 · Turns items into playlists and songs |
| `lib/formats.js` | 按音质挑文件 · Picks the file for the wanted quality |
| `lib/names.js` | 几个只处理文字的小函数 · Small functions that only work with text |
| `data/shelves.json` | 有哪些架子。加一行就多一个，再到 `i18n` 里给它起名字 · The shelves. Add a line for another one and name it in `i18n` |
| `i18n/` | 名字、说明、设置和报错的文字 · Name, description, settings and errors |

每个条目的授权不一样，请在条目页面查看。

The license differs from item to item, see its page.
