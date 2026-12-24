# 海浪背景 · Wave background

用自己的着色器画播放页的背景。着色器、颜色和文字各放各的文件，改画面不用碰代码，换颜色不用碰着色器。

Draws the background of the player with a shader of its own. The shader, the colors and the texts are separate files: change the picture without touching the code, and the colors without touching the shader.

| 文件 File | 做什么 What it does |
| --- | --- |
| `mod.js` | 清单里的两个设置项，把颜色和浪高交给着色器 · Two settings in the header, hands colors and height to the shader |
| `looks/waves.agsl` | 每个像素是什么颜色 · The color of every pixel |
| `looks/palettes.json` | 三组颜色 · Three sets of colors |
| `i18n/` | 名字和设置项的文字 · The name and the texts of the settings |

需要 Android 13 或更高版本。编译出错时，日志会写 `at looks/waves.agsl:行号`。

Needs Android 13 or later. When it does not compile, the log says `at looks/waves.agsl:line`.
