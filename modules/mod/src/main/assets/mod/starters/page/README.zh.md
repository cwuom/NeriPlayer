| 文件 | 做什么 |
| --- | --- |
| `mod.js` | 清单和登记：一个页面，一个打开它的按钮 |
| `lib/blocks.js` | 页面上从上到下有什么 |
| `lib/notes.js` | 读写存在手机上的记录 |
| `i18n/` | 显示给用户的文字，每种语言一个文件 |

想放自己的图片，建一个 `assets` 文件夹把它放进去，内容块里写 `{ type: 'image', url: 'assets/picture.png' }`。
