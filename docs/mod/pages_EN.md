[English](./pages_EN.md) | [中文](./pages.md)

# Pages, title bar buttons and tabs

A mod can have pages of its own, put buttons in the title bars of Home, Library and Explore, and show a page as a tab in Library or Explore.

The app draws the pages. You only write the content: headings, lists, songs, switches. Colours, spacing, motion, light and dark, tablets and both interface styles are taken care of and look like the app's own pages.

- [1. The smallest page](#1-the-smallest-page)
- [2. Blocks](#2-blocks)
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

A page can be opened without a button: **Settings → Mods**, your mod, then **Pages** lists all of them.

[listening-page.js](./examples/listening-page.js) is a complete example. It remembers what was played and shows how long and whom you listened to.

## 2. Blocks

Each block is an object with a `type`. The array may also contain plain text, and `condition && block`, which leaves the block out when the condition is false.

**Content**

| `type` | Fields |
|---|---|
| `heading` | `text`, `detail`, `button` (on the right) |
| `text` | `text`, `style` (`body`, `title`, `caption`, `code`), `centered`, `selectable` |
| `note` | `title`, `text`, `tone` (`info`, `success`, `warning`, `error`), `button` |
| `image` | `url`, `ratio` (width divided by height, 16 / 9 by default), `caption`, a tap |
| `stats` | `items: [{ title, value, detail, icon }]`, a few figures |
| `bars` | `items: [{ title, value, label }]`, `max`, horizontal bars |
| `progress` | `title`, `detail`, `value` (0 to 1, keeps moving without it) |
| `empty` | `title`, `detail`, `icon`, `button`, shown when there is nothing |
| `divider` `space` | A line. Empty space, `size` is its height |

**Lists**

| `type` | Fields |
|---|---|
| `list` | `items: [{ id, title, detail, icon, coverUrl, value, danger, enabled, a tap }]`, `more` |
| `songs` | `items`: songs the app gave you or songs of your own source, as they are. A tap plays the group from that song. Menu, favorites and downloads work as everywhere else. With `onClick` you handle the tap yourself and get `(song, page)`. `numbered: false` hides the numbers. `more` |
| `playlists` | `items`: playlists of your source, a tap opens them. `grid`, `more` |
| `covers` | `items: [{ id, title, detail, coverUrl, icon, a tap }]`, `shape` (`square`, `round`, `wide`), `grid`, `more` |

`grid: true` spreads the covers over the page, as many per row as fit. Without it they are one row that slides sideways.

**Controls**

| `type` | Fields |
|---|---|
| `button` | One button: `title`, `icon`, `style` (`primary`, `tonal`, `outline`, `text`, `danger`), `enabled`, a tap |
| `buttons` | `items`: several buttons that wrap when there is no room |
| `tabs` | `options: [{ value, title }]`, `value`, `onChange` |
| `switch` | `title`, `detail`, `icon`, `value`, `enabled`, `onChange` |
| `select` | Like `switch`, plus `options` |
| `slider` | `title`, `detail`, `value`, `min`, `max`, `step`, `unit`, `enabled`, `onChange` |
| `input` | `title`, `value`, `placeholder`, `kind` (`text`, `number`, `password`, `multiline`), `onChange`, `onSubmit` |
| `search` | `value`, `placeholder`, `onChange`, `onSubmit` |

A `list` and controls that follow each other share one card. Put a `heading` or `space` between them to separate them.

Icons are SVG paths on a 24×24 canvas, see [section 10 of the manual](./guide_EN.md#10-icons). Hosts of pictures and covers belong in `@permission network`. `data:` pictures work too.

Later versions will have more kinds. An older app skips a `type` it does not know, writes a line to the log and shows the rest of the page.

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

Without `value` a `switch` starts off, a `slider` at its lowest value and `tabs` at the first one.

## 4. Updating a page

The second parameter of `load` is the page. Functions inside blocks get it too:

| Call | What it does |
|---|---|
| `page.refresh()` | Runs `load` again |
| `page.show(content)` | Replaces the whole page, written like the result of `load` |
| `page.update('id', { … })` | Changes a few fields of one block, which needs an `id`. The cheapest way to move a progress bar or change a text |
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

A page can also take the place of Home with `neri.ui.home`, see [Taking over Home](./home_EN.md).

To put a block of content on Home, on a playlist and in similar places, use a [card](./places_EN.md#1-cards).

## 9. Trying it out

- In the **Run panel of the editor** every page has **Open page**. It is the real page: tap it, scroll it, and pages opened from it stay inside the editor. Tapping its name runs `load` once and lists what is shown as text.
- When a page is open while you save, it loads again with the new code at once.
- **AI tools** use `mod_run` with `page.<id>` and get the title, the content of each block and what can be tapped. `input` takes `{"params": {…}}`, and `{"tap": "label or id", "value": …}` taps something and shows what became of the page. A button without `page` is `bar.<id>`.

## 10. Limits

| Item | Limit |
|---|---|
| Blocks on a page | 200 |
| Entries handed over at once | 1,000, up to 10,000 with `more` |
| One text | 10,000 characters, titles and small text 512 |
| `load` and `more` | 60 seconds |
| A tap | 5 minutes |
| Updates | Drawn every 50 milliseconds, those in between are merged |
| Per mod and place | 4 buttons, 4 tabs |
| `params` | 8,000 characters |

The script stays while its page can be seen. After the page is closed or covered it ends as usual when idle for 2 minutes, and the page loads again when the user returns. When no mod has a page, none of this runs.
