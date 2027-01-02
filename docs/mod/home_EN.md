[English](./home_EN.md) | [中文](./home.md)

# Taking over Home

A mod can replace Home with a page of its own. It can also keep the app's own Home and only change the order of its parts and hide some of them.

The permission is `ui.home`. It is a permission of its own because Home is the first thing people see in the app. A page of your own also needs `ui.page`.

- [1. A page of your own](#1-a-page-of-your-own)
- [2. Only arranging the app's own Home](#2-only-arranging-the-apps-own-home)
- [3. The parts of Home](#3-the-parts-of-home)
- [4. How the user goes back](#4-how-the-user-goes-back)
- [5. Visible as soon as the app opens](#5-visible-as-soon-as-the-app-opens)
- [6. Limits](#6-limits)

## 1. A page of your own

```js
/**
 * @neri 1
 * @id com.example.front
 * @name My Home
 * @version 1.0.0
 * @permission ui.home
 * @permission ui.page
 * @permission history.read
 */
neri.ui.page({
  id: 'front',
  title: 'My Home',
  load: async () => {
    const { items } = await neri.history.songs({ sort: 'recent', limit: 20 })
    return [
      { type: 'heading', text: 'Pick up where you stopped' },
      { type: 'songs', items: items.map(({ song }) => song) },
    ]
  },
})

neri.ui.home({ page: 'front' })
```

The page is written like [any other page](./pages_EN.md) and can take `params`. To look as tidy as the app's own Home, give the page `inset: 24`, use a `heading` with a tap for the sections and `paged: true` for songs. The `id` of the page alone works too: `neri.ui.home('front')`.

The title bar, margins, pull to refresh, the width on tablets and both interface styles are the same as on the app's own Home, so you need not care about them:

- The title is the `title` of the page, and the `actions` of the page are on the right. Buttons that mods put into `home.top` are still there.
- Pulling down or choosing "Refresh" in the menu runs `load` again. Tapping the Home tab again goes back to the top.
- There is no page before Home, so `page.close()` does nothing here.
- The app's own Home does not load meanwhile and does not go online.

## 2. Only arranging the app's own Home

```js
neri.ui.home({
  order: ['continue', 'radar'],   // these come first, the rest follows in its usual order
  hidden: ['bilibili'],           // these are not shown
})
```

This does not need `ui.page`. The ids come from the [next section](#3-the-parts-of-home). Ids that the current Home does not have are ignored, so you can list the ids of both regions together.

- A part that the user turned off does not come back because it is in `order`.
- Home cannot be emptied. When `hidden` holds every part that the user has turned on, the app hides none of them and says so in the log of the mod.
- When the order changes, the parts slide to their new places.

`neri.ui.home(null)` gives Home back.

## 3. The parts of Home

```js
const sections = await neri.ui.homeSections()
// [{ id: 'continue', title: 'Continue', visible: true }, { id: 'radar', title: '…', visible: false }, …]
```

They come in the order the user chose. Parts that are turned off are in the list too, with `visible` set to `false`. `title` is the name shown in Settings, in the language of the app. Parts that source mods put on Home are in the list as well, their ids start with `mod:`.

| Id | What it is | On which Home |
|---|---|---|
| `continue` | Continue | Both |
| `radar` | Radar | Mainland China |
| `trending` | Trending and charts | Mainland China |
| `recommended` | Recommended playlists | Mainland China |
| `podcast` | NetEase podcasts | Mainland China |
| `bilibili` | Bilibili music | Mainland China |
| `spotlight` | Spotlight | Other regions |
| `feed` | Your recommendations | Other regions |

More ids may come later. Your code does not have to change for that.

## 4. How the user goes back

Home belongs to the user, and the app makes sure that they can always go back:

- While your page is Home, the icon of your mod stays in the top right corner. One tap shows which mod Home comes from, a second one goes back to the app's own Home. The app draws this button and it cannot be removed.
- **Settings → Home and library** says which mod has Home and also offers the way back. While your page is Home, the usual Home settings are greyed out and keep what is stored. Your `@setting` rows are listed below, so nobody has to look for them.
- When the page fails to load the first time, the app shows the reason, with "Retry" and "Use the app's own Home" below it.
- When the mod is turned off, uninstalled, stopped after an error or loses the permission, or a new version no longer has the page, the app's own Home comes back at once.

When several mods want Home, the one that was allowed first gets it, and the user can change that in Settings. After the user went back, calling `neri.ui.home` again does not get Home back. The user has to choose the mod in Settings.

## 5. Visible as soon as the app opens

The app remembers what your page looked like last. The next time the app opens it draws that first and changes to the new content once the script has started and `load` is done, so a mod does not make Home slower.

- The first 16 blocks are remembered. Very long content is not.
- Functions cannot be remembered. When a button is tapped before the script is ready, the app loads the page again first. `open` is not affected and works at once.
- Call `neri.ui.home` at the top level of the script and not after something asynchronous. Otherwise Home changes back for a moment every time the script starts.
- `load` also runs without a network. When a request fails, return what you have stored or a line that explains it, so that the page still opens.

## 6. Limits

| Item | Limit |
|---|---|
| Mods in charge of Home at a time | 1 |
| Content of the page | The same as on [other pages](./pages_EN.md#10-limits) |
| `homeSections` | Needs `ui.home` |
| Older versions of the app | Check with `neri.has('ui.home')` first |

Two complete examples: [my-home.js](https://github.com/cwuom/NeriPlayer-Core/blob/77f7e39593b46e907be76b43606bf61ab9ebddc0/mod/examples/my-home.js) replaces Home with a page of its own, and [home-order.js](https://github.com/cwuom/NeriPlayer-Core/blob/77f7e39593b46e907be76b43606bf61ab9ebddc0/mod/examples/home-order.js) arranges the app's own Home by the time of day.
