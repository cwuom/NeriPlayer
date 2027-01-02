[English](./README_EN.md) | [中文](./README.md)

# Writing mods for NeriPlayer

A mod is a ZIP package with code, translations and pictures. One that does a small thing can also be a single `.js` file. The user installs it on the phone and checks the permissions it asks for. It can then add music sources, settings, menu actions, dynamic backgrounds and visual effects to NeriPlayer, or change lyrics, search results and interface text.

You need no computer and nothing to compile. **Settings → Mods → New mod** on the phone takes you from an empty page to a finished mod, with completion, checks and trial runs, and an AI can write it for you too. If you prefer a computer, write it in any text editor, copy it to the phone and install it.

| Document | Contents |
|---|---|
| This page | Your first mod in five minutes, a list of examples, how to publish |
| [Writing mods on the phone, or with an AI](./editor_EN.md) | The New mod pages, the editor, the prompt for an AI, connecting an AI tool on your computer with MCP |
| [Mods made of several files](./packages_EN.md) | **The recommended way**: where files go, how they use each other, translations, pictures, and how to write, pack and publish on a computer |
| [Developer guide](./guide_EN.md) | How to use every part of the API, with parameters, limits and examples |
| [Inside the app's own pages](./places_EN.md) | Cards and buttons on Home, playlists and the player, menus of playlists, albums, artists and several songs |
| [A platform that feels built in](./native-platform_EN.md) | Where every method shows up, how to explain previews, memberships, regions and limits, how to make it reliable, a checklist before publishing |
| [Opening a port](./server_EN.md) | Let browsers, shortcuts and other devices use your mod |
| [Sound effects](./audio-effects_EN.md) | Every node and parameter of the effect chain, their order, limits, and when it does not work |
| [Moving with the sound](./audio-live_EN.md) | Spectrum, waveform, loudness and beats, drawn in a shader or used in the script |
| [Taking over Home](./home_EN.md) | Replace Home with a page of your own or only arrange its parts, and how the user goes back |
| [Security and the safe template](./security_EN.md) | How permissions are isolated, how to write a mod that users are comfortable installing, a pre-release checklist |
| [Compatibility](./compatibility_EN.md) | Why app updates rarely break mods, and which parts of LX Music (洛雪) sources are supported |
| [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/neri-mod.d.ts) | Type declarations for editor completion |

## Your first mod

Try it with one file first. Once it grows, or needs translations or pictures, split it as described in [Mods made of several files](./packages_EN.md).

Create `hello.js` with this content:

```js
/**
 * @neri 1
 * @id com.example.hello
 * @name Hello
 * @version 1.0.0
 * @author Your name
 * @description Adds an action to the player's More menu
 * @permission ui.menu
 * @permission ui.toast
 */

neri.menu({
  id: 'hello',
  title: 'Say hello',
  onClick: (song) => neri.ui.toast(`Listening to "${song.title}"`),
})
```

Then:

1. Copy the file to the phone, open **Settings → Mods → From a file** and select it. You can also tap **New mod** and write it directly on the phone.
2. The confirmation page lists two permissions, "Add menu items" and "Show messages". Tap **Install**.
3. Play any song and open the More menu on the player page. "Say hello" is at the bottom.

There are two ways to change the code. Tap **Source code** on the mod's details page and edit it there; changes apply as soon as you save. Or install the same file again to overwrite the old one. Stored data, settings and permission choices are kept either way. When something goes wrong, the editor shows which line it is, and **Log** on the details page contains the output of `console.log`.

The comment at the top is the manifest. The app reads it to learn the mod's name and the permissions it needs. `@neri 1` means the mod uses API level 1. [Section 1 of the developer guide](./guide_EN.md#1-manifest) covers everything the manifest can contain.

## Examples

All of these files can be installed as they are. Each one also runs in the automated tests, so an app change that would break any of them cannot be merged. The easiest way to write a new mod is to start from the closest example.

The mods that come with the app are written with the same API, and [their source](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/bundled) can serve as more advanced examples: Snowfall, Falling petals, Drizzle, Fireflies, Fireworks, Sky lanterns, Aurora, Starry sky, Cover ripple and Festivals. Open **Source code** for any of them on the phone to read it. If you break one while editing, you can restore the original.

**Made of several files.** We recommend these as a start for sources, pages and shaders. Download the folder and compress it to a ZIP, and it is ready to install:

| Folder | What it shows | Permissions |
|---|---|---|
| [archive-shelves](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/archive-shelves) | A complete source you can use as it is, with requests, items and formats in files of their own. No sign-in needed | Provide music, Internet access |
| [mood-diary](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/mood-diary) | Two pages with pictures in the package, in three languages | Pages, title bars and tabs, playback info, storage |
| [wave-background](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/wave-background) | A shader in its own `.agsl` file, with the colors in JSON | Change the dynamic background |
| [share-words](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/share-words) | Four languages. One more takes only a copied file | Copy, share and open pages |
| [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/favorite-chime) | Rings when a song becomes a favorite, with three small sounds in the package | See your playlists, Play short sounds, Add menu items |

**Made of one file:**

| File | What it shows | Permissions |
|---|---|---|
| [safe-template.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/safe-template.js) | **The safe template**. Start new mods from here | Add menu items, Show messages, Store data |
| [platform-source.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/platform-source.js) | A complete music source: sign-in by web page, form or QR code, automatic renewal, search by kind, Explore, Home, artists and albums, Library, editing playlists, saving, comments, links, radio, playback, clips and messages for songs that cannot be played, quality levels of its own, lyrics, settings | Provide music, Internet access, Account sign-in |
| [native-platform.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/native-platform.js) | A source that feels built in: its own quality levels, previews and the reason a song cannot play, renewal, albums and artists, tags, Home, likes, comments, shared links, radio, an account card | Provide music, Account sign-in, Internet access, Show messages |
| [internet-archive.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/internet-archive.js) | A real source that works right away, no sign-in needed | Provide music, Internet access |
| [webdav.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/webdav.js) | A self-hosted server, the local network, stream addresses with request headers, a local index, and filling in when other platforms cannot play a song | Provide music, Account sign-in, Internet access, Local network access, Store data, Decide what plays |
| [lx-source.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/lx-source.js) | How an LX custom source is written | According to LX rules |
| [lyrics-cleaner.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/lyrics-cleaner.js) | Changing lyrics | Change lyrics |
| [search-filter.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/search-filter.js) | Filtering and sorting search results | Adjust search results |
| [smart-queue.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/smart-queue.js) | Deciding whether a song may play, skipping clips, rearranging the queue | Decide what plays |
| [endless-queue.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/endless-queue.js) | More songs of the same artist when the queue ends, lower quality on mobile data | Decide what plays, See your platform accounts |
| [car-lyrics.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/car-lyrics.js) | The line being sung on car displays and the lock screen over Bluetooth | Correct song details |
| [cover-gestures.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/cover-gestures.js) | Drag the cover to change songs with a choice of eight movements, long-press it for the full screen, double-tap the lyrics to pause | Take over gestures on the player page, Control playback, Add visual effects |
| [clean-names.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/clean-names.js) | Correcting titles and artists, relabelling the songs of a playlist | Correct song details, Arrange playlists and recommendations |
| [background-tuner.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/background-tuner.js) | Adjusting the built-in dynamic background with settings | Change the dynamic background |
| [aurora-background.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/aurora-background.js) | Drawing the background with your own shader | Change the dynamic background |
| [snow-effect.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/snow-effect.js) | Falling snow on the player page | Add visual effects |
| [cover-ripple.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/cover-ripple.js) | A cover that changes shape with the beat | Add visual effects |
| [spectrum-bars.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/spectrum-bars.js) | A spectrum that moves with the sound without running the script | Add visual effects |
| [custom-text.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/custom-text.js) | Replacing interface text | Replace interface text |
| [birthday.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/birthday.js) | Changing icons, and an appearance that applies on certain dates | Change icons, Replace interface text |
| [playlist-helper.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/playlist-helper.js) | Sheets, choices, forms, progress, buttons in the settings, reading and changing the queue and playlists | Add menu items, Show dialogs, Copy, share and open pages, See and control playback, See and change playlists |
| [add-with-undo.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/add-with-undo.js) | Blocks of a page inside a dialog that change while you choose, and a snackbar with a chance to undo | Add menu items, Show dialogs, Pages, Show messages, See and change playlists |
| [playlist-sync.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/playlist-sync.js) | Keeping a local playlist and one in a platform account the same: finding the same song, listing the changes first, a scheduled task | See and change playlists, See your platform accounts, Change your platform accounts, Store data, Show dialogs, Show messages |
| [listening-report.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/listening-report.js) | A listening report: statistics from the listening history, a playlist of the most played songs, and downloads you never played | Read your listening history, See and delete downloads, Change playlists, Show dialogs, Show messages |
| [listening-page.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/listening-page.js) | A page of its own and a title bar button, a record shown with figures, bars and songs | Pages, title bars and tabs, playback info, storage |
| [block-gallery.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/block-gallery.js) | Free layouts, rich text, charts, cards and swiping on one page | Pages |
| [home-order.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/home-order.js) | Changes the order of the parts of Home in the evening, puts the recommendations away and lists the parts Home has | Take over Home, dialogs |
| [quick-notes.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/quick-notes.js) | A line of text for songs, playlists, albums and artists: cards on their pages, their menus, a button in the player | Pages, title bars and tabs, menus, dialogs, storage |
| [my-home.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/my-home.js) | Takes over Home: a large picture, choices, songs, figures, a line chart and playlists, plus a playlist page of its own | Take over Home, Pages, Read your listening history, See playlists, Control playback, Store data |
| [theme-by-time.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/theme-by-time.js) | A theme color that follows the time of day | Change the theme color |
| [gentle-fade.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/gentle-fade.js) | Turns the volume down slowly at bedtime and pauses, asks for permissions and an option, vibrates | Change the volume, Control playback, Vibrate |
| [haptic-lab.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/haptic-lab.js) | Every feel on one page: set the strength, draw a curve, put your own together | Pages, Vibrate |
| [beat-haptics.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/beat-haptics.js) | Vibrates with the drums, a short script that uses the playing sound and haptics | Follow the playing sound, Vibrate |
| [play-counter.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/play-counter.js) | Playback events, stored data, menus | See what is playing, Store data, Add menu items, Show messages |
| [remote-control.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/remote-control.js) | Opening a port, controlling playback from a web page, an interface for shortcuts | Open a port, Port for the local network, See and control playback |
| [night-listening.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/night-listening.js) | Sound effects: clear at low volume, with bass, compression, reverb and crossfeed, and a comparison with the original | Shape the sound, Add menu items, Show messages |

## What a mod can do

| Goal | Use | Permission |
|---|---|---|
| Add a platform that appears in Explore, Library, search and "Accounts" | `neri.source` | `source`, plus `account` if it needs sign-in |
| Search for songs, albums, artists and playlists, browse by tag, open artist and album pages | `searchKinds`, `suggest`, `tags`, `explore`, `artist` and `album` of `neri.source` | `source` |
| Put recommendations of that platform on Home, where users can move and hide them | `home` of `neri.source` | `source` |
| Let users sign in to that platform with a form, a web page or a QR code, and renew it when due | `login` of `neri.source`, `neri.account` | `account` |
| Say that there is only a clip or why a song cannot be played, with a button, and use quality levels of your own | `url` and `qualities` of `neri.source`, `neri.source.refused` | `source` |
| Let users create, edit, rename and delete playlists on that platform from the app | `create`, `add`, `remove`, `rename` and `delete` of `neri.source` | `source` |
| Like songs on that platform along with the favorites in the app and the other way round, and tell it about saved playlists, albums and artists | `like`, `liked`, `save`, `savedAlbums` and `savedArtists` of `neri.source` | `source` |
| Show, write and like comments | `comments`, `comment` and `likeComment` of `neri.source` | `source` |
| Share links to that platform and recognize links the user pastes | `link`, `linkHosts` and `open` of `neri.source` | `source` |
| Keep playing similar songs, add what was played to the history of the platform | `similar`, `radio` and `played` of `neri.source` | `source` |
| Show a picture, a line of text and a badge on the account card | `login` of `neri.source`, `neri.account.update` | `account` |
| Use another source when a song cannot be played | `neri.hook('playback.resolve')` | `playback.modify` |
| Change lyrics or add translations | `neri.hook('lyrics.load')` | `lyrics.modify` |
| Filter and sort search results, change what is searched | `neri.hook('search.results')`, `neri.hook('search.query')` | `search.modify` |
| Decide whether a song plays and what comes next, rearrange the queue | `neri.hook('player.beforePlay')`, `neri.hook('player.beforeNext')`, `neri.hook('queue.transform')` | `playback.modify` |
| Keep playing when the queue ends, decide what happens to failed songs and clips, choose the quality of each song | `neri.hook('queue.ending')`, `neri.hook('player.recover')`, `neri.hook('playback.limited')`, `neri.hook('playback.quality')` | `playback.modify` |
| Arrange playlists and the recommendations on Home | `neri.hook('playlist.load')`, `neri.hook('recommend.results')` | `lists.modify` |
| Correct titles, artists and covers | `neri.hook('metadata.load')`, `neri.hook('cover.load')` | `metadata.modify` |
| Decide what notifications, the lock screen and car displays say | `neri.hook('notification.text')` | `metadata.modify` |
| Decide which songs go into Recent | `neri.hook('history.record')` | `history.modify` |
| Change the text shared with a song | `neri.hook('share.text')` | `ui.share` |
| Decide what may be downloaded, correct the title in the file and know what was downloaded | `neri.hook('download.before')`, `neri.hook('download.tags')`, `neri.on('download.finished')` | `downloads` |
| Follow the lyrics line by line or word by word | `neri.on('lyrics.line')`, `neri.on('lyrics.word')` | `player.read` |
| Know the tempo, mood and climaxes of a song | `neri.on('audio.analysis')` | `player.read` |
| Move with the sound that is playing: spectrum, loudness and beats | `neri.audio.listen`, or `spectrum` in a shader if you only want to draw it | `audio.read`, not needed for drawing |
| Do something when the song changes, pauses or ends | `neri.on('player.track')`, `neri.on('player.state')`, `neri.on('player.finished')` | `player.read` |
| Do something on failures, seeks, and changes of quality, headphones, volume or sleep timer | `neri.on('player.error')`, `neri.on('player.seeked')`, `neri.on('player.mode')`, `neri.on('player.quality')`, `neri.on('output.changed')`, `neri.on('volume.changed')`, `neri.on('timer.changed')` | `player.read` |
| Do something when the network, charging or dark mode changes, or the app is opened | `neri.on('network.changed')`, `neri.on('power.changed')`, `neri.on('app.visible')`, `neri.on('app.theme')`, `neri.on('app.started')` | `device.state` |
| Read the queue and the lyrics | `neri.player.queue()`, `neri.player.lyrics()` | `player.read` |
| Control playback and change the queue | `neri.player` | `player.control` |
| Read and change the media volume | `neri.player.volume()`, `neri.player.setVolume()` | `player.volume` |
| Open a port for browsers, shortcuts and other devices | [`neri.server.listen`](./server_EN.md) | `server`, plus `server.lan` for the local network |
| Change the sound: bass, reverb, compression, stereo width, echoes | [`neri.audio`](./audio-effects_EN.md) | `audio.effects` |
| Read and tidy local playlists and favorites, including saved playlists, albums and artists | `neri.library` | `library.read`, `library.write` |
| Build listening statistics and reports | `neri.history` | `history.read` |
| See downloaded songs, download and delete | `neri.downloads` | `downloads.read`, `downloads.write` |
| Read saved playlists, albums, artists and daily picks of a platform account | `neri.platform.collections`, `neri.platform.tracks` | `platform.read` |
| Read the user's playlists on the built-in platforms, search there, find the same song | `neri.platform` | `platform.read` |
| Create playlists, add songs and like songs in those accounts, sync between platforms | `neri.platform` | `platform.write` |
| Do something every few hours | `neri.every` | None |
| Add settings and buttons | `@setting` in the manifest | None |
| Add actions to the menus of songs, several songs, playlists, albums and artists | `neri.menu` | `ui.menu` |
| Double taps, long presses and swipes on the player page and the lyrics, dragging the cover | `neri.gesture` | `ui.gesture` |
| Open the player, the cover in full screen, the lyrics or the queue after a tap | `neri.ui.show` | None |
| Ask a question, or show a list, choices or a form after a tap, with a picture or an icon, in the middle or from the bottom | `neri.ui.dialog` | `ui.dialog` |
| Switches, lists, charts and other blocks inside a dialog that change while the user taps | `blocks` of `neri.ui.dialog`, see the [guide](./guide_EN.md#blocks-inside-a-dialog) | `ui.dialog`, `ui.page` |
| Show a bar with a button at the bottom of the screen, for example "Undo" | `neri.ui.snackbar`, see the [guide](./guide_EN.md#snackbars) | `ui.toast` |
| Show the progress of longer work, which the user can cancel at any time | `neri.ui.progress` | `ui.dialog` |
| Add pages of its own | `neri.ui.page`, see [Pages, title bar buttons and tabs](./pages_EN.md), for a look of your own see [Free layout](./layout_EN.md) | `ui.page` |
| Put buttons in the title bars of Home, Library and Explore, and tabs in Library and Explore | `neri.ui.button`, `neri.ui.tab` | `ui.bar` |
| Replace Home with a page of your own, or change the order of its parts and hide some | `neri.ui.home`, `neri.ui.homeSections`, see [Taking over Home](./home_EN.md) | `ui.home` |
| Put a block of your own on Home, in Library, on a playlist or in the player, and buttons in the title bars of detail pages and the player | `neri.ui.card`, `neri.ui.button`, see [Inside the app's own pages](./places_EN.md) | `ui.bar`, cards also `ui.page` |
| Copy, share, open a web page | `neri.ui.copy`, `neri.ui.share`, `neri.ui.open` | `ui.share` |
| Make the phone vibrate: clicks, a heartbeat, a build-up, your own sequence or a curve | `neri.ui.vibrate`, see the [guide](./guide_EN.md#vibration) | `ui.vibrate` |
| Play a short sound of the package | `neri.ui.sound`, see the [guide](./guide_EN.md#sounds) | `ui.sound` |
| Ask the user for a permission or an option | `neri.permissions.request`, `neri.settings.request` | None |
| Adjust or replace the dynamic background | `neri.ui.background` | `ui.background` |
| Add visual effects or animate the cover | `neri.ui.effect` | `ui.effect` |
| Change how the cover moves when the song changes: a cube, a flip, a pile of cards, or one of your own | `neri.ui.coverMotion`, see the [guide](./guide_EN.md#how-the-cover-moves-when-the-song-changes) | `ui.effect` |
| Change the navigation bar icons and add a small ornament next to the home title | `neri.ui.icon` | `ui.icon` |
| Change the theme color | `neri.ui.theme` | `ui.theme` |
| Change interface text | `neri.ui.text` | `ui.text` |
| Change the appearance on certain dates only | `neri.ui.schedule` | Depends on what it changes |

When several mods change the same thing, the one turned on last wins.

A mod **cannot** do the following, and there is no permission to ask for: read the user's sign-in details for NetEase, Bilibili, YouTube or a music server, read or write files on the phone, read another mod's data, read the clipboard, change or delete the listening history, download songs or delete downloads or playlists without the user confirming it, remove songs from a platform account without the user's consent, open a dialog when the user has not tapped it, download new code and run it, or change the mod management and permission screens.

## Publishing

- Put the ZIP (or the `.js` file) anywhere that can be reached directly over https. Users can then install it with **From a link**. GitHub repositories, releases and Raw addresses all work, see [Publish and update](./packages_EN.md#8-publish-and-update).
- Add `@update https://…` to the manifest. When the user taps **Check for updates**, the new version is fetched from there. If the new version asks for more permissions or hosts, the app marks them, and they take effect only after the user confirms again.
- Go through the [checklist](./security_EN.md#pre-release-checklist) before you publish.
- Please provide only content that you have the right to provide. NeriPlayer does not include, recommend or review any music source.

## FAQ

**It installed, but nothing happens.** First check the mod's details page for a red message, then check the log. If a permission is not allowed, the matching feature does not appear, and the log says which one is missing.

**No visual effects on the player page.** Shaders need Android 13 or later. If frames keep dropping, the app turns the effect off by itself and writes `it kept dropping frames` to the log. Turn the mod off and on again in the mod list to retry.

**Values in my variables disappear after a while.** A script is shut down after 2 minutes of inactivity (10 minutes if it subscribes to events) and runs again the next time it is needed. Put anything you want to keep in `neri.storage`.

**Can I use npm packages?** Yes. Bundle them into one ES module with a tool such as esbuild, put it into the `lib` folder of your mod and `import` it. The runtime is QuickJS. It has no browser DOM and none of the built-in Node.js modules.
