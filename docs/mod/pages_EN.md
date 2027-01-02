[English](./pages_EN.md) | [中文](./pages.md)

# Pages, title bar buttons and tabs

A mod can have pages of its own, put buttons in the title bars of Home, Library and Explore, and show a page as a tab in Library or Explore.

The app draws the pages. You only write the content: headings, lists, songs, switches. Colours, spacing, motion, light and dark, tablets and both interface styles are taken care of and look like the app's own pages.

- [1. The smallest page](#1-the-smallest-page)
- [2. Blocks](#2-blocks)
  - [Rich text](#rich-text)
  - [Large headers, charts and grids](#large-headers-charts-and-grids)
  - [Tabs you can swipe](#tabs-you-can-swipe)
- [3. Taps and controls](#3-taps-and-controls)
- [4. Updating a page](#4-updating-a-page)
- [5. Long lists](#5-long-lists)
- [6. Opening other pages](#6-opening-other-pages)
- [7. Title bar buttons](#7-title-bar-buttons)
- [8. Tabs in Library and Explore](#8-tabs-in-library-and-explore)
- [9. Trying it out](#9-trying-it-out)
- [10. Limits](#10-limits)

## 1. The smallest page

```js
/**
 * @neri 1
 * @id com.example.hello-page
 * @name My page
 * @permission ui.page
 * @permission ui.bar
 */

neri.ui.page({
  id: 'main',
  title: 'My page',
  load: () => [
    { type: 'heading', text: 'Hello' },
    { type: 'text', text: 'The mod writes this page and the app draws it.' },
  ],
})

neri.ui.button({ id: 'main', place: 'library.top', title: 'My page', page: 'main' })
```

`load(params, page)` runs when the page opens, on pull to refresh and on retry. It may be async and has up to a minute. When it fails the page says why, and what was already shown stays.

Return an array of blocks, or the title bar along with it:

```js
load: async () => ({
  title: 'Another title',
  actions: [{ title: 'Reload', icon: ICON, onClick: (page) => page.refresh() }],   // right side of the title bar, more than three move into a menu
  blocks: [ /* … */ ],
})
```

The content keeps 16 from both sides of the screen, like the lists of the app. To line up with the app's own Home write `inset: 24` in `neri.ui.page`. It can be 8 to 64.

A page can be opened without a button: **Settings → Mods**, your mod, then **Pages** lists all of them. For a page that only serves a card, a tab or another page, write `hidden: true` to leave it out of the list. It can still be opened, and older versions of the app act as if it were not there.

[listening-page.js](https://github.com/cwuom/NeriPlayer-Core/blob/77f7e39593b46e907be76b43606bf61ab9ebddc0/mod/examples/listening-page.js) is a complete example. It remembers what was played and shows how long and whom you listened to.

## 2. Blocks

Each block is an object with a `type`. The array may also contain plain text, and `condition && block`, which leaves the block out when the condition is false.

**Content**

| `type` | Fields |
|---|---|
| `heading` | `text`, `detail`, `button` (on the right), a tap. With a tap the whole line can be tapped and an arrow follows the title |
| `text` | `text`, `style` (`body`, `title`, `caption`, `code`), `centered`, `selectable`, `lines` (at most this many), `size`, `weight`, `color`, `align`. For bold words, links and lists see [Rich text](#rich-text) |
| `note` | `title`, `text`, `tone` (`info`, `success`, `warning`, `error`), `button` |
| `image` | `url`, `ratio` (width divided by height, 16 / 9 by default), `caption`, a tap |
| `stats` | `items: [{ title, value, detail, icon }]`, a few figures |
| `bars` | `items: [{ title, value, label }]`, `max`, horizontal bars |
| `progress` | `title`, `detail`, `value` (0 to 1, keeps moving without it) |
| `empty` | `title`, `detail`, `icon`, `button`, shown when there is nothing |
| `divider` `space` | A line. Empty space, `size` is its height |
| `hero` | `title`, `detail`, `facts` (a few short words), `description` (can be expanded when long), `coverUrl`, `backdropUrl`, `icon`, `shape`, `buttons`. The large picture at the top of a page |
| `chart` | `kind` (`line`, `area`, `donut`), `series` or `items`, `labels`, `unit`, `height`, see [Large headers, charts and grids](#large-headers-charts-and-grids) |
| `icon` | `icon`, `size`, `color`, `title` (read by screen readers), a tap |
| `view` | A layout of your own, see [Free layout](./layout_EN.md) |

**Lists**

| `type` | Fields |
|---|---|
| `list` | `items: [{ id, title, detail, icon, coverUrl, value, danger, enabled, menu, buttons, swipe, a tap }]`, `more` |
| `songs` | `items`: songs the app gave you or songs of your own source, as they are. A tap plays the group from that song. Menu, favorites and downloads work as everywhere else. With `onClick` you handle the tap yourself and get `(song, page)`. `numbered: false` hides the numbers. `rows: 3` turns the list into columns of three songs that slide sideways. `paged: true` shows four songs per page with dots below, like the charts on Home and with the same menu as there, up to the first 28 songs. Where there is room, as on a tablet, two or three columns stand side by side. `more` only works in the usual list that runs down the page |
| `playlists` | `items`: playlists of your source, a tap opens them. `grid`, `rows`, `more` |
| `covers` | `items: [{ id, title, detail, coverUrl, icon, badge, overlay, a tap }]`, `shape` (`square`, `round`, `wide`), `grid`, `rows`, `more` |
| `grid` | `items`: any blocks, one per cell. `columns` sets how many stand side by side. Without it as many as fit at `minWidth` (160 by default). `gap` is the space between them |

`grid: true` spreads the covers over the page, as many per row as fit. Without it they are one row that slides sideways, or two rows with `rows: 2`.

An entry of a list can offer more than its tap. Each of these is written like a [button](#3-taps-and-controls):

```js
{
  title: 'Clear skies', detail: 'Jay Chou',
  menu: [{ title: 'Copy the title', onClick: () => neri.ui.copy('Clear skies') }], // the three dots on the right, up to 12 entries
  buttons: [{ title: 'Play', icon: 'PlayCircle', onClick: () => play() }],              // small buttons on the right, up to 3
  swipe: { title: 'Remove', style: 'danger', onClick: (page) => remove(page) },   // appears when the row is dragged left, runs on release
}
```

For both directions write `swipe: { start: { … }, end: { … } }`. `overlay` is a round button in the lower right corner of a cover. Tapping it does not open the cover, so it is a good place for playing at once.

**Controls**

| `type` | Fields |
|---|---|
| `button` | One button: `title`, `icon`, `style` (`primary`, `tonal`, `outline`, `text`, `danger`), `enabled`, a tap |
| `buttons` | `items`: several buttons that wrap when there is no room |
| `tabs` | `options: [{ value, title }]`, `value`, `sticky`, `onChange` |
| `chips` | A row of small round buttons: `options: [{ value, title, icon }]`, `multiple`, `wrap` (several lines, without it the row slides sideways), `value`, `sticky`, `onChange`. With `multiple` the value is an array |
| `pager` | Several pages the user can swipe through, see [Tabs you can swipe](#tabs-you-can-swipe) |
| `switch` | `title`, `detail`, `icon`, `value`, `enabled`, `onChange` |
| `select` | Like `switch`, plus `options` |
| `slider` | `title`, `detail`, `value`, `min`, `max`, `step`, `unit`, `enabled`, `onChange` |
| `input` | `title`, `value`, `placeholder`, `kind` (`text`, `number`, `password`, `multiline`), `onChange`, `onSubmit` |
| `search` | `value`, `placeholder`, `onChange`, `onSubmit` |

A `list` and controls that follow each other share one card. Put a `heading` or `space` between them to separate them.

A `heading`, `tabs`, `chips` or `pager` with `sticky: true` stops at the top while the content below scrolls on behind it. Inside a `pager` or `view` it does not stop.

Icons are SVG paths on a 24×24 canvas, see [section 10 of the manual](./guide_EN.md#10-icons). For icons of the app the name is enough, such as `'PlayCircle'`. The names are listed in the [manual](./guide_EN.md#other-looks). Hosts of pictures and covers belong in `@permission network`. [Paths in the package](./packages_EN.md#5-pictures-data-and-large-files) such as `assets/cover.webp` work too.

Later versions will have more kinds. An older app skips a `type` it does not know, writes a line to the log and shows the rest of the page. `hero`, `chips`, `pager`, `grid`, `chart`, `icon`, `view` and the rich text of this section came later. `neri.has('ui.blocks')` tells you that the app knows them.

### Rich text

With `markdown: true` the app understands headings, lists, quotes, code, bold, italic, crossed out words and links:

```js
{ type: 'text', markdown: true, text: `
## What is new
- **Search** is a lot faster
- Read [the whole story](https://example.com/news) or see [what I played](page:history)
` }
```

A link with `https://` shows its address first and needs the permission `ui.share`. `page:id` opens a page of your own. Marks that are never closed stay ordinary text. HTML and pictures are not understood.

Use `spans` to decide about each part yourself:

```js
{ type: 'text', spans: [
  { text: 'You listened for ' },
  { text: '3 hours', bold: true, color: 'primary', size: 22 },
  { text: ' See what it was', underline: true, onClick: (page) => page.open('history') },
] }
```

A part takes `bold`, `italic`, `underline`, `strike`, `code`, `color`, `size`, `url`, `onClick` and `open`.

### Large headers, charts and grids

```js
{
  type: 'hero', title: 'Good night radio', detail: 'New every day', coverUrl: COVER,
  facts: ['128 songs', '6 hours'], description: 'Songs for falling asleep…',
  buttons: [{ title: 'Play', icon: 'PlayCircle', style: 'primary', onClick: () => play() }],
}
```

Without `backdropUrl` the blurred cover fills the background. With neither of them it is the theme color.

```js
{ type: 'chart', kind: 'area', unit: ' min', labels: ['Mon', 'Tue', 'Wed'], series: [{ title: 'This week', values: [32, 48, 20] }] }
{ type: 'chart', kind: 'donut', center: '6 h', items: [{ title: 'Pop', value: 60 }, { title: 'Rock', value: 40, color: 'tertiary' }] }
```

A line or area chart holds up to 6 lines with 400 points each. Without `min` and `max` the values decide. A donut holds up to 24 parts, `center` is the text in the middle, and `legend: false` hides the legend.

### Tabs you can swipe

```js
{
  type: 'pager', id: 'kinds', sticky: true,
  pages: [
    { id: 'songs', title: 'Songs', blocks: [{ type: 'songs', items: songs }] },
    { id: 'albums', title: 'Albums', blocks: [{ type: 'covers', grid: true, items: albums }] },
  ],
}
```

A tap on a tab or a swipe changes the page, up to 20 pages. All pages are handed over at once, and even long lists only draw what can be seen. To fetch a page when the user gets there, start with a `progress` and fill in the content with `page.update` in `onChange(value, page)`.

## 3. Taps and controls

There are two ways to handle a tap:

- `onClick: async (page) => { … }` runs in the script. A ring turns after 0.3 seconds, and further taps do nothing until it is done. It has up to 5 minutes. When it throws, the user sees a message and the reason goes to the log with its line.
- `open: 'page id'` is done by the app without waiting for the script, see [section 6](#6-opening-other-pages).

A tap counts as an action of the user, so `onClick` and `onChange` may use `neri.ui.dialog`, `copy`, `share` and `open`, with the same rules as [menus](./guide_EN.md#only-after-a-tap).

`onChange(value, page)` runs after the user changed a control: when a slider is released, or 0.3 seconds after typing stops. The control shows the new value at once and does not wait for the script. When the script throws, it returns to the old one.

`value` may be left out. The app then remembers what the user chose, also when the page loads again, until the page closes. With `value`, yours counts:

```js
load: async (params, page) => {
  const quiet = (await neri.storage.get('quiet')) ?? false
  return [{
    type: 'switch', title: 'Quiet', value: quiet,
    onChange: (value) => neri.storage.set('quiet', value),
  }]
}
```

Without `value` a `switch` starts off, a `slider` at its lowest value, `tabs` and `pager` at the first one and `chips` with nothing chosen.

## 4. Updating a page

The second parameter of `load` is the page. Functions inside blocks get it too:

| Call | What it does |
|---|---|
| `page.refresh()` | Runs `load` again |
| `page.show(content)` | Replaces the whole page, written like the result of `load` |
| `page.update('id', { … })` | Changes a few fields of one block, which needs an `id`. Blocks inside other blocks work too. The cheapest way to move a progress bar or change a text |
| `page.state` | Room for your own values, gone when the page closes. A good place for the selected tab |
| `page.interval(milliseconds, run)` | Runs regularly while the page can be seen and stops when the user leaves or locks the screen. At least 250 milliseconds |
| `page.cleanup(run)` | Runs before the page loads again and when it closes |
| `page.back()` | Closes the page. In a [dialog](./guide_EN.md#blocks-inside-a-dialog) it can be `page.back(answer)` |
| `page.params`, `page.id`, `page.closed` | The params it was opened with, its id, whether it is closed |

```js
load: (params, page) => {
  page.interval(1000, async () => {
    const { positionMs, song } = await neri.player.current()
    await page.update('progress', { value: song ? positionMs / song.durationMs : 0 })
  })
  return [{ type: 'progress', id: 'progress', title: 'Position', value: 0 }]
}
```

When a page loads several times in a row, only the last load counts. If a load that was replaced is still running, its changes to the content are ignored, its timers do not start and its `cleanup` runs right away, so a script does not have to check for this. The `page` given to `load` belongs to that one load; a button that calls `refresh()` and then starts a timer uses the `page` passed to its own function.

Updates that come faster than the screen are merged and only the last state is drawn, so there is no need to slow down. Functions of a page expire when its content is replaced. There is nothing to clean up.

With `refreshOnShow: true` the page loads again whenever the user returns to it.

## 5. Long lists

`list`, `songs`, `playlists` and `covers` can load page by page. Near the end the app calls `more`, counting from 2. When that fails it offers a retry and keeps what is there.

```js
load: async () => {
  const first = await fetchPage(1)
  return [{
    type: 'songs',
    items: first.songs,
    more: first.hasMore && (async (number) => {
      const next = await fetchPage(number)
      return { items: next.songs, hasMore: next.hasMore }
    }),
  }]
}
```

Only what is on screen is drawn, so thousands of rows stay smooth. Give the entries of a changing list an `id`, then additions, removals and moves are animated.

## 6. Opening other pages

```js
{ title: 'About this artist', open: { page: 'artist', params: { artist } } }   // opened by the app
{ title: 'Open the playlist', open: { playlist } }                             // of your source, { album } or { artist } work too
await page.open('artist', { artist })                                          // inside a function
await neri.ui.openPage('artist', { artist })                                   // works in menus and buttons too
```

Pages stack up and Back returns to the one before. The `params` are part of the address of the page, which survives when the system closes the app. So they take texts, numbers, arrays and objects only, at most 8,000 characters. A mod can only open its own pages. `openPage` does not interrupt the user while the app is in the background or when the user did not just tap something.

For a small question there is no need to open a page. The same blocks can go [into a dialog](./guide_EN.md#blocks-inside-a-dialog).

## 7. Title bar buttons

Permission: `ui.bar`, and `ui.page` when it opens a page.

```js
neri.ui.button({
  id: 'report',              // another call with the same id replaces it
  place: 'library.top',      // home.top, library.top, explore.top
  title: 'Listening report', // shown in the menu and read by screen readers
  icon: ICON,
  badge: 3,                  // true is a dot, a number or a very short text works too
  page: 'report',            // a tap opens this page. Without page, onClick runs
})
```

With `page` the app handles the tap and does not have to start the script first. Use `onClick` only when something has to happen right there.

At most two buttons of mods are visible in one place. More go into a menu, so the app's own buttons are never pushed out. `neri.ui.button` returns a function that removes the button.

Playlist, album and artist pages and the player take buttons too, and a tap knows which one it is about. See [Inside the app's own pages](./places_EN.md#2-buttons-on-detail-pages-and-the-player).

Buttons are part of the stored state and appear at startup without running the mod. Each time the script starts again its outermost code runs once more, so set a badge from what you stored, not only in an event.

## 8. Tabs in Library and Explore

```js
neri.ui.tab({ place: 'library', page: 'notes' })                       // takes name and icon from the page
neri.ui.tab({ id: 'new', place: 'explore', page: 'feed', title: 'New', params: { kind: 'new' } })
```

Tabs line up with the music sources of mods. The user can drag them to another place and hide the whole section in Settings. A tab that is not selected does not load and costs nothing.

The TV and car interfaces do not draw pages of mods, so their library has no such tabs. When your source has `playlists`, its playlists are listed there all the same.

When your mod has a source, the app already draws a page for it. To draw it yourself, write `source: true`:

```js
neri.ui.tab({ place: 'library', page: 'mine', source: true })
```

It is still the same tab. The place the user gave it, the sign-in notice, the button for a new playlist and its group in "Add to playlist" all stay, and only the content is your page. The page loads again after a change of account, and when the user changes a playlist of this platform in the app. In Explore the results of your source show up as soon as the user types something.

A page can also take the place of Home with `neri.ui.home`, see [Taking over Home](./home_EN.md).

To put a block of content on Home, on a playlist and in similar places, use a [card](./places_EN.md#1-cards).

## 9. Trying it out

- In the **Run panel of the editor** every page has **Open page**. It is the real page: tap it, scroll it, and pages opened from it stay inside the editor. Tapping its name runs `load` once and lists what is shown as text.
- When a page is open while you save, it loads again with the new code at once.
- **AI tools** use `mod_run` with `page.<id>` and get the title, the content of each block and what can be tapped. `input` takes `{"params": {…}}`, and `{"tap": "label or id", "value": …}` taps something and shows what became of the page. A button without `page` is `bar.<id>`.

## 10. Limits

| Item | Limit |
|---|---|
| Blocks on a page | 200, and up to 1,000 more inside them, 8 levels deep |
| Lists inside a `view`, a `grid` or a card | The first 50 entries are drawn. Put long lists on the page itself |
| Entries handed over at once | 1,000, up to 10,000 with `more` |
| One text | 10,000 characters, titles and small text 512 |
| `load` and `more` | 60 seconds |
| A tap | 5 minutes |
| Updates | Drawn every 50 milliseconds, those in between are merged |
| Per mod and place | 4 buttons, 4 tabs |
| `params` | 8,000 characters |

The script stays while its page can be seen. After the page is closed or covered it ends as usual when idle for 2 minutes, and the page loads again when the user returns. When no mod has a page, none of this runs.

`inset`, `paged`, a `heading` with a tap, `scroll` and `blur` came later, and older versions of the app act as if they were not there. Where that matters, ask `neri.has('ui.page.look')`, and `neri.has('ui.tab.source')` for the `source` of a tab.
