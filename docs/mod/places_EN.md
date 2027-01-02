[English](./places_EN.md) | [中文](./places.md)

# Inside the app's own pages

Besides its own pages, a mod can put content, buttons and menu items into the pages the app already has: a block on Home, a button at the top of a playlist, an action when the user holds an album. Users do not have to look for your page, it is there when they need it.

All three know which playlist, album, artist or song the user is looking at.

- [1. Cards](#1-cards)
- [2. Buttons on detail pages and the player](#2-buttons-on-detail-pages-and-the-player)
- [3. Menus of playlists, albums, artists and several songs](#3-menus-of-playlists-albums-artists-and-several-songs)
- [4. Which one it is about](#4-which-one-it-is-about)
- [5. What the user sees](#5-what-the-user-sees)
- [6. Limits](#6-limits)

[quick-notes.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/quick-notes.js) is a complete example. It keeps a line of text for songs, playlists, albums and artists and shows it when they are opened.

## 1. Cards

Permissions: `ui.bar` and `ui.page`.

A card is a page of yours. The app takes the first few blocks of it and puts them into one of its own pages:

```js
neri.ui.page({
  id: 'today',
  title: 'Today',
  load: async () => {
    const { items } = await neri.history.songs({ sort: 'recent', limit: 5 })
    return [items.length > 0 && { type: 'songs', items: items.map(({ song }) => song), numbered: false }]
  },
})

neri.ui.card({ place: 'home', page: 'today', title: 'Played today' })
```

| `place` | Where it appears |
|---|---|
| `home` | At the top of Home |
| `library` | Below the tabs of Library. It scrolls away with the list |
| `explore` | In Explore. It makes room during a search |
| `player` | In the More menu of the player page. It never pushes the playback buttons |
| `playlist` `album` `artist` | On the page of a playlist, album or artist, before the songs. On tablets in the pane on the left |
| `settings` | At the top of Settings |

`title` is written above the card, next to the name of the mod, and a tap on it opens the whole page. Without it there is no such line. `params` go to the page. `id` is optional, another call with the same `id` replaces the card. `neri.ui.card` returns a function that removes the card.

`load` runs when the card is drawn and everything stops when it is out of sight. While it loads, when it fails and when it has nothing to show, a card takes no room and shows no spinner, so return an empty list when there is nothing to say. Keep `load` quick, or the user has already scrolled on.

Blocks and buttons work like on any other page, and `load` receives the same `page`: `page.show()`, `page.refresh()` and `page.update()` all work in a card. When the page only serves the card, write `hidden: true` in `neri.ui.page` to keep it out of the details of the mod.

## 2. Buttons on detail pages and the player

Permission: `ui.bar`.

The `place` of a [title bar button](./pages_EN.md#7-title-bar-buttons) can also be `playlist.top`, `album.top`, `artist.top` or `player.top`. `onClick` then learns which one it is about:

```js
neri.ui.button({
  id: 'length',
  place: 'playlist.top',
  title: 'How many songs',
  icon: 'Info',
  onClick: (playlist) => neri.ui.toast(`${playlist.title}: ${playlist.songCount ?? 0} songs`),
})
```

With `page` the script does not have to start, and the page gets it in its params, see [section 4](#4-which-one-it-is-about).

The title bar of a detail page has one place for mods. A single button shows its icon there. More of them move into "More actions" together with the menu items. `player.top` only appears when the title bar has room for one more button, which a narrow phone may not have, so offer important actions in the song menu too. When nothing is playing, `onClick` of `player.top` gets `undefined`.

## 3. Menus of playlists, albums, artists and several songs

Permission: `ui.menu`.

```js
neri.menu({
  id: 'keep',
  title: 'Save this playlist',
  targets: ['playlist', 'album'],      // only the menu of songs when left out
  sources: ['netease', 'youtube'],     // only on things from these platforms, optional
  onClick: (about, target) => neri.library.save(about),
})
```

| `targets` | Where it appears | First argument of `onClick` |
|---|---|---|
| `song` | The menu of every song. This is what you get without `targets` | One song |
| `songs` | "More actions" while several songs are selected | The selected songs, at most 1,000 |
| `playlist` `album` `artist` | Hold one of them on Home, in Library, Explore or the search results. "More actions" on its page. The three dots next to a saved playlist | The playlist, album or artist |

With `targets`, the second argument of `onClick` says which kind was tapped, so one function can serve several. While no mod adds anything here, holding an item does nothing, as before.

## 4. Which one it is about

Playlists, albums and artists all look like this and can go straight into `neri.library.save`:

| Field | Meaning |
|---|---|
| `kind` | `playlist`, `album` or `artist` |
| `platform` | `netease`, `bilibili`, `youtube`, `local` (on the phone), `server` (a music server of the user), or the id of a mod with a source |
| `id` | Its id on that platform, see below |
| `title` | Name |
| `coverUrl` `creator` `songCount` | Cover, author, number of songs. Missing when the app does not know |

- The `id` of a playlist on the phone works with `neri.library.songs`. Albums and artists on the phone and everything on a music server have no public id. Theirs only tells you whether it is the same one again.
- Covers of local files and music servers are not given to mods.
- Watch Later of Bilibili has no menu, because its id is the account of the user.

Cards, and buttons with `page`, put it into the params of the page under the name of its kind. On the player page that is `song`:

```js
neri.ui.page({
  id: 'about',
  title: 'About this album',
  load: ({ album }) => [album && { type: 'heading', text: album.title, detail: album.creator }],
})
neri.ui.card({ place: 'album', page: 'about' })
```

When the page is opened from the details of the mod this param is missing, so check for it first.

When [trying out](./pages_EN.md#9-trying-it-out) a menu item or a button, AI tools can say in `input` which one it is about, such as `{"album": {"id": "18905", "title": "Ye Hui Mei"}}`. Otherwise one is made up.

## 5. What the user sees

The details of a mod have a section "Where it shows up" with the buttons, tabs, cards and menu items it puts on each page. They are gone at once when the user turns the mod off or takes back the permission.

Playback never waits for a mod. However slow a card or button is, playing, skipping and scrolling go on as usual.

## 6. Limits

| Item | Limit |
|---|---|
| Per mod and place | 2 cards, 4 buttons |
| One card | The first 4 blocks. Lists and songs 5 rows, a grid of covers 6, rows that scroll sideways 20. At most 480 dp high, the rest is cut off at the bottom |
| `load` | 60 seconds, but users rarely wait that long |
| `onClick` | 5 minutes |

`neri.has('ui.card')` and `neri.has('menu.targets')` tell you that the app knows cards and `targets`. Older versions ignore places they do not know.
