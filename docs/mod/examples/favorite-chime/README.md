# 收藏铃声 · Favorite chime

收藏一首歌时轻轻响一声。声音是包里的三个小文件，从设置项里选。

Plays a soft sound whenever a song is added to the favorites. The sounds are three small files in the package, chosen in the settings.

| 文件 File | 做什么 What it does |
| --- | --- |
| `mod.js` | 听收藏的事件，响选中的那一个 · Listens for new favorites and plays the chosen sound |
| `assets/*.ogg` | 三个声音，每个几 KB · Three sounds of a few KB each |
| `i18n/` | 名字和设置项的文字 · The name and the texts of the settings |

想换成自己的声音：放进 `assets/`，在清单的 `options` 里加一项。用 ffmpeg 转成 ogg：

To use a sound of your own, put it into `assets/` and add it to `options` in the header. With ffmpeg:

```
ffmpeg -i 我的声音.wav -ac 1 -c:a libopus -b:a 48k assets/mine.ogg
```
