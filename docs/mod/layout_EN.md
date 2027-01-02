[English](./layout_EN.md) | [中文](./layout.md)

# Free layout

The blocks of a [page](./pages_EN.md) come with a finished look. To decide yourself where things go, how large they are and which color they have, use `view`. It holds any block, other `view` blocks included.

- [1. Four ways to arrange](#1-four-ways-to-arrange)
- [2. Style](#2-style)
- [3. Colors](#3-colors)
- [4. Taps](#4-taps)
- [5. Motion](#5-motion)
- [6. Where to use it](#6-where-to-use-it)

## 1. Four ways to arrange

```js
{
  type: 'view', layout: 'row',
  style: { padding: 16, gap: 12, align: 'center', corner: 24, color: 'primaryContainer' },
  items: [
    { type: 'icon', icon: 'PlayCircle', size: 32 },
    { type: 'view', style: { weight: 1 }, items: [
      { type: 'text', text: 'For today', style: 'title' },
      { type: 'text', text: 'Based on what you heard yesterday', style: 'caption', lines: 1 },
    ] },
    { type: 'button', title: 'Play', onClick: () => play() },
  ],
}
```

| `layout` | How the items stand |
|---|---|
| `column` | From top to bottom, the default |
| `row` | From left to right |
| `stack` | On top of each other, the last one in front |
| `flow` | From left to right, on a new line when there is no room |

A `row` with `scroll: true` slides sideways when its items do not fit:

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

Together with `bleed` the items slide out right to the edge of the screen, and `padding` is the space before the first and after the last. Only the items on screen are drawn, so a long row stays fast. Give every item a width: a number, or `'80%'` of what is visible. `weight` means nothing here.

`items` may contain plain text and `condition && block`. Lists and controls that follow each other still share one card.

## 2. Style

`view`, `text`, `image` and `icon` take a `style`. The unit is the one of the app, a phone screen is about 400 wide.

| Field | What it does |
|---|---|
| `padding` | Space inside. One number for all sides, `[vertical, horizontal]`, `[top, right, bottom, left]`, or `{ left, top, right, bottom, horizontal, vertical }` |
| `gap` | Space between the items |
| `align` | `start`, `center`, `end`, `stretch`. Left and right in a `column`, up and down in a `row`, left and right in a `stack` |
| `justify` | `start`, `center`, `end`, `between`, `around`, `evenly`, how the other direction is shared out. Up and down in a `stack` |
| `width` `height` | A number, `'fill'` for all of it, `'50%'` for half. Without it the content decides |
| `weight` | In a `row`, shares the width that is left among the items that have one. A `column` needs a `height` before anything is left |
| `ratio` | Width divided by height |
| `color` | Background color |
| `gradient` | `['primary', 'tertiary']`, or `{ colors, angle }`, 0 degrees is left to right, 90 is top to bottom |
| `border` | Its width, or `{ width, color }` |
| `corner` | Round corners: one number, four numbers clockwise from the upper left, or `'full'` |
| `shadow` | How deep the shadow is, 0 to 32 |
| `alpha` | Opacity, 0 to 1 |
| `rotate` `scale` | Degrees to turn, times to enlarge |
| `offset` | `[right, down]`, how far to move it |
| `blur` | 0 to 64. Blurs the item with everything inside, mostly for a picture in the background. Drawn as it is before Android 12 |

`rotate`, `scale`, `offset` and `blur` only change what is drawn. They do not push other items away. Blur costs more power than the rest, so use it once or twice on a page and not in every row of a long list.

The `style` of a `text` is usually a name such as `'title'`. To give it a size and a background, write an object and put the name into `text`: `style: { text: 'title', padding: 8, color: 'surfaceContainer' }`.

A long text in a `row` pushes the others out. Give it `style: { weight: 1 }`, or cut it with `lines: 1`.

A `view` on the page itself lines up with the other content at both sides. With `bleed: true` it reaches the edges of the screen. On a tablet, where the content sits in the middle, it is as wide as the other cards and has round corners.

## 3. Colors

Use the names of theme colors, then they follow the theme, light and dark: `primary`, `onPrimary`, `primaryContainer`, `onPrimaryContainer`, the same four for `secondary` and `tertiary`, and also `error`, `errorContainer`, `background`, `surface`, `onSurface`, `onSurfaceVariant`, `surfaceContainerLow`, `surfaceContainer`, `surfaceContainerHigh`, `outline`, `outlineVariant`, `transparent`, `black` and `white`.

Add an opacity after a slash: `'primary/0.4'`. A fixed color works too: `'#4F6BED'`. With eight digits the first two are the opacity, `'#804F6BED'`.

Inside a `view` with a background, text and icons change to a color that can be read on it. You do not have to pick one.

## 4. Taps

A `view` takes `onClick`, `open` and `onLongClick`, and all of it can be tapped. A button inside keeps its own tap. With a `title`, screen readers read the whole view as that name:

```js
{ type: 'view', title: 'Open the songs for today', open: 'daily', items: [ /* … */ ] }
```

## 5. Motion

When a `view` has `animate: true`, changes of size, color, opacity, angle and position move smoothly, with the springs of the app:

```js
load: (params, page) => [{
  type: 'view', id: 'card', animate: true, style: { padding: 20, corner: 16, color: 'surfaceContainer' },
  onClick: () => page.update('card', { style: { corner: 40, color: 'primaryContainer', scale: 1.03 } }),
  items: ['Tap me'],
}]
```

`page.update` only replaces the parts of `style` you mention. The rest stays, and `null` removes one again.

The app draws the motion. Do not send an update for every frame with `page.interval`.

## 6. Where to use it

Blocks are written the same way in pages and tabs, on [Home](./home_EN.md), in [cards on the pages of the app](./places_EN.md) and in [dialogs](./guide_EN.md#blocks-inside-a-dialog). [block-gallery.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/block-gallery.js) is a complete example with free layouts, rich text, charts, cards and swiping, ready to copy from.
