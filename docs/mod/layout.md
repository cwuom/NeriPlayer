[English](./layout_EN.md) | [中文](./layout.md)

# 自由排版

[页面](./pages.md)里的内容块已经排好了样子。想自己决定东西放在哪、多大、什么颜色，用 `view`。它可以装任何内容块，也可以装别的 `view`。

- [1. 四种排法](#1-四种排法)
- [2. 样子](#2-样子)
- [3. 颜色](#3-颜色)
- [4. 点击](#4-点击)
- [5. 动起来](#5-动起来)
- [6. 用在哪里](#6-用在哪里)

## 1. 四种排法

```js
{
  type: 'view', layout: 'row',
  style: { padding: 16, gap: 12, align: 'center', corner: 24, color: 'primaryContainer' },
  items: [
    { type: 'icon', icon: 'PlayCircle', size: 32 },
    { type: 'view', style: { weight: 1 }, items: [
      { type: 'text', text: '今日推荐', style: 'title' },
      { type: 'text', text: '根据昨天听的歌挑的', style: 'caption', lines: 1 },
    ] },
    { type: 'button', title: '播放', onClick: () => play() },
  ],
}
```

| `layout` | 怎样排 |
|---|---|
| `column` | 从上往下，默认 |
| `row` | 从左往右 |
| `stack` | 叠在一起，后写的在上面 |
| `flow` | 从左往右，排不下就换行 |

`row` 写上 `scroll: true`，放不下时就能左右滑：

```js
{
  type: 'view', layout: 'row', scroll: true, bleed: true,
  style: { gap: 12, padding: [0, 16] },
  items: albums.map(({ title, coverUrl }) => ({
    type: 'view', style: { width: 120, gap: 6 }, items: [
      { type: 'image', url: coverUrl, ratio: 1, style: { corner: 16 } },
      { type: 'text', text: title, lines: 1 },
    ],
  })),
}
```

和 `bleed` 一起用时，滑过去的内容会一直到屏幕边上，`padding` 是头尾留的空。只画看得见的几项，所以多一点也不慢。给每一项写上宽度：数字，或者 `'80%'` 这样按看得见的宽度算。`weight` 在这里没有意义。

`items` 里可以直接写文字，也可以写 `条件 && 内容块`。连着的列表和控件照样合成一张卡片。

## 2. 样子

`view`、`text`、`image` 和 `icon` 都能写 `style`，单位和应用一样，手机屏幕大约宽 400。

| 写法 | 作用 |
|---|---|
| `padding` | 里面留白。一个数是四边，`[上下, 左右]`，`[上, 右, 下, 左]`，或者 `{ left, top, right, bottom, horizontal, vertical }` |
| `gap` | 每一项之间的距离 |
| `align` | `start`、`center`、`end`、`stretch`。`column` 里管左右，`row` 里管上下，`stack` 里管左右 |
| `justify` | `start`、`center`、`end`、`between`、`around`、`evenly`，另一个方向上怎样分。`stack` 里管上下 |
| `width` `height` | 数字，`'fill'` 占满，`'50%'` 占一半，不写就由内容决定 |
| `weight` | 在 `row` 里把剩下的宽度按比例分给写了它的几项。`column` 要先有 `height` 才有剩下的 |
| `ratio` | 宽除以高 |
| `color` | 底色 |
| `gradient` | `['primary', 'tertiary']`，或者 `{ colors, angle }`，0 度从左到右，90 度从上到下 |
| `border` | 粗细，或者 `{ width, color }` |
| `corner` | 圆角：一个数，四个数从左上起顺时针，`'full'` 圆到底 |
| `shadow` | 阴影有多深，0 到 32 |
| `alpha` | 透明度，0 到 1 |
| `rotate` `scale` | 转多少度，放大几倍 |
| `offset` | `[往右, 往下]` 挪多少 |
| `blur` | 虚化，0 到 64。连同里面的内容一起糊，一般用在当背景的图上。Android 12 以前照原样画 |

`rotate`、`scale`、`offset` 和 `blur` 只改画出来的样子，不会挤开旁边的内容。虚化比别的都费电，一页里用一两处就好，不要放进长列表的每一行。

`text` 的 `style` 平时是 `'title'` 这样的名字。要写大小和底色时改成对象，名字放进 `text`：`style: { text: 'title', padding: 8, color: 'surfaceContainer' }`。

`row` 里的长文字会把旁边的挤掉，给它写 `style: { weight: 1 }`，或者用 `lines: 1` 截短。

写在页面最外层的 `view` 两边和别的内容对齐，写 `bleed: true` 就一直画到屏幕两边。平板上内容排在中间，这时它和别的卡片一样宽，带圆角。

## 3. 颜色

颜色写主题色的名字，换主题和深浅色时自动跟着变：`primary`、`onPrimary`、`primaryContainer`、`onPrimaryContainer`，`secondary` 和 `tertiary` 也各有这四种，另外有 `error`、`errorContainer`、`background`、`surface`、`onSurface`、`onSurfaceVariant`、`surfaceContainerLow`、`surfaceContainer`、`surfaceContainerHigh`、`outline`、`outlineVariant`、`transparent`、`black` 和 `white`。

后面加上透明度：`'primary/0.4'`。也可以写死：`'#4F6BED'`，八位时前两位是透明度，`'#804F6BED'`。

有底色的 `view` 里，文字和图标会自动换成看得清的颜色，不用自己配。

## 4. 点击

`view` 可以写 `onClick`、`open` 和 `onLongClick`，整块都能点。里面有按钮时，点按钮不会算成点了整块。写一个 `title`，读屏时会把整块念成这个名字：

```js
{ type: 'view', title: '打开今日推荐', open: 'daily', items: [ /* … */ ] }
```

## 5. 动起来

写了 `animate: true` 的 `view`，大小、颜色、透明度、角度和位置改变时会平滑地过去，用的是应用自己的弹簧：

```js
load: (params, page) => [{
  type: 'view', id: 'card', animate: true, style: { padding: 20, corner: 16, color: 'surfaceContainer' },
  onClick: () => page.update('card', { style: { corner: 40, color: 'primaryContainer', scale: 1.03 } }),
  items: ['点我一下'],
}]
```

`page.update` 只换 `style` 里写了的几项，没写的保持原样，写 `null` 恢复成没写过。

动画由应用来画，不要用 `page.interval` 每一帧更新一次。

## 6. 用在哪里

内容块在页面、标签、[首页](./home.md)、[应用页面里的卡片](./places.md)和[弹窗](./guide.md#在弹窗里放内容块)里都是同一套写法。完整的例子见 [block-gallery.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/block-gallery.js)，自由排版、图文混排、图表、卡片和左右滑动都在里面，挑一段照着改就能用。
