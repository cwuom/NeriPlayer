# 分享时带一句话 · Words for sharing

一个模组，四种语言。界面是哪种语言，设置项、名字和分享出去的话就是哪种语言；没有翻译的语言用英文。

One mod in four languages. The settings, the name and the shared words follow the language of the app. Languages without a translation use English.

| 文件 File | 做什么 What it does |
| --- | --- |
| `mod.js` | 清单，接管分享的文字 · The header, takes over the shared text |
| `lib/sentence.js` | 选哪一句 · Picks the sentence |
| `i18n/` | 中文、英文、日文、西班牙文 · Chinese, English, Japanese and Spanish |

加一种语言：把 `i18n/en.json` 复制成 `i18n/fr.json` 这样的名字，翻译冒号后面的部分，`{song}` 这些留着不动。只翻译了一半也能用，剩下的显示英文。

To add a language copy `i18n/en.json` to a name such as `i18n/fr.json` and translate what stands after the colons. Keep `{song}` and the others. A file that is only half done works too, the rest is shown in English.
