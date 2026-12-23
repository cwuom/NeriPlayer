# 心情相册 · Mood album

带图片的页面。媒体库右上角多一个按钮，点开是四张图；点一张进去，把正在听的歌放进这种心情里，以后从这里接着放。

A page with pictures. A button at the top right of Library opens four pictures. Tap one to put the current song with that mood, and play the songs from there later.

| 文件 File | 做什么 What it does |
| --- | --- |
| `mod.js` | 清单，两个页面和一个按钮 · The header, two pages and a button |
| `lib/pages.js` | 页面上从上到下有什么 · What the pages show from top to bottom |
| `lib/diary.js` | 读写存在手机上的记录 · Reads and writes what is kept on the phone |
| `data/moods.json` | 有哪几种心情，各用哪张图 · The moods and their pictures |
| `assets/` | 四张 WebP 图片，一共不到 20 KB · Four WebP pictures, less than 20 KB together |
| `i18n/` | 中文、英文和日文 · Chinese, English and Japanese |

换成自己的图片：放进 `assets`，再改 `data/moods.json` 里的路径。

To use your own pictures put them into `assets` and change the paths in `data/moods.json`.
