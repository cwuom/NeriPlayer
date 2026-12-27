[English](./native-platform_EN.md) | [中文](./native-platform.md)

# Making a platform that feels built in

A source that can search and play is already useful. To make people forget it is a mod, many small things are still missing: a song that cannot play says why, an expired sign-in goes unnoticed, tapping an artist opens the artist page, Home has its recommendations, and a song liked in the app is also liked on the platform.

This tutorial goes through these things one by one: where each method shows up in the app, why it is written this way, what the app does for you when something goes wrong, and what is left to you. It ends with a checklist to go through before you publish.

All the code is in [native-platform.js](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/native-platform.js), so you can read it side by side. On the phone you can also open **Settings → Mods → New mod** and pick **Full music platform** as a starting point. The server in the example is made up, so it plays nothing until you put in your own. [Section 6 of the developer guide](./guide_EN.md#6-music-sources) explains every field in full.

- [Three things to remember](#three-things-to-remember)
- [Which method shows up where](#which-method-shows-up-where)
- [In which order to write it](#in-which-order-to-write-it)
- [Put all requests into one function](#put-all-requests-into-one-function)
- [What a song should carry](#what-a-song-should-carry)
- [Previews, memberships, regions and limits](#previews-memberships-regions-and-limits)
- [Quality levels of your own](#quality-levels-of-your-own)
- [Making it reliable](#making-it-reliable)
- [The account](#the-account)
- [Explore, Home, albums and artists](#explore-home-albums-and-artists)
- [Likes, saving, comments, links and radio](#likes-saving-comments-links-and-radio)
- [When to say something](#when-to-say-something)
- [Trying it out](#trying-it-out)
- [Checklist before publishing](#checklist-before-publishing)

## Three things to remember

**The app does not guess. You tell it.** The app does not know what a membership is, or why a song cannot play. It only does what you say: it shows the sentence you wrote, draws the button you gave it, and tries again or stops as you ask. The clearer you are, the more built in it feels.

**Each method you write adds one feature.** What you leave out does not appear, so there is never a button that does nothing. If your platform has no comments, leave out `comments`. There is no need for an empty one.

**Leave the app's work to the app.** Paging, caching, downloads, the queue, animation and waiting for the network are already done, with the same code the built-in platforms use. You hand over content and reasons, truthfully. Doing it again in the script usually works against the app. If you retry three times and the app retries five times, a song that cannot play keeps people waiting for a minute.

## Which method shows up where

| What you write | Where people see it | If you leave it out |
|---|---|---|
| `name`, `icon` | The tab in Explore and Library, the source mark next to songs, the account card | `name` is required. Without `icon` the app's own mod icon is used |
| `search`, `searchKinds` | Search results on the Explore page, and the kinds to switch between above them | No search, or songs only |
| `suggest` | Words below the search box, popular searches while it is empty | No suggestions |
| `explore`, `tags`, `exploreMore` | Your tab in Explore, the categories at its top, the full list behind a section | The tab can only search. Categories and "More" do not appear |
| `home` | The Home page of the app, can be moved and hidden | Nothing of yours on Home |
| `playlist`, `album` | An opened playlist or album, "View album" in the menu of a song | They cannot be opened |
| `artist`, `artistItems` | The artist page, "View artist" in the menu of a song and on the player page | The artist's name cannot be tapped |
| `url` | Playback, getting the next song ready, downloads, casting | Nothing plays |
| `qualities` | Quality settings, the quality sheet on the player page | The four common levels of the app |
| `lyric` | Lyrics on the player page, also saved with downloads | No lyrics |
| `login`, `neri.account` | Settings → Third-party Sign-in, and the window that opens when a sign-in is needed | No sign-in |
| One of `playlists`, `savedAlbums`, `savedArtists` or `radio` | Your tab in Library | Nothing of yours in Library |
| `create`, `add`, `remove`, `rename`, `delete` | The button for a new playlist, the group of this source in "Add to playlist", the menu of a playlist and selecting songs in it | Playlists can only be viewed |
| `like`, `liked`, `save` | The heart, and the save buttons of playlists, albums and artists | Saved in the app only, the platform is not told |
| `comments`, `comment`, `likeComment` | Comments on the player page | No comments, or reading only |
| `link`, `linkHosts`, `open` | The share menu, links pasted into the search box | Only the song's name is shared, links are not recognized |
| `similar`, `radio` | Similar songs in the menu of the player page, radio in Library, `neri.player.startRadio` | Neither appears |
| `played` | The "Report plays" switch on the account card | No such switch |

## In which order to write it

If you write every method in one go, it is hard to tell which one is wrong. Follow this order, and you can install and try it after every step:

1. `search`, `url` and `lyric`. With these three you already have a working source.
2. Sorting errors in `api()`, see [Put all requests into one function](#put-all-requests-into-one-function). All later methods rely on it, so the earlier the better.
3. `login`, `refresh`, `playlists` and `playlist`.
4. The reasons why a song cannot play, previews and quality levels.
5. `explore`, `home`, `album` and `artist`.
6. `like`, `save` and editing playlists. These change things in people's accounts. Write them once everything before is stable.
7. Comments, links, radio and reporting plays.

## Put all requests into one function

Only one place in the example sends requests, and that is `api()`. The methods deal with content, and what to do about errors is decided here. If you copy one part of the file, copy this one:

```js
async function api(path, { query = {}, body, signedIn = true } = {}) {
  const session = signedIn ? await neri.account.session().catch(() => null) : null
  const response = await neri.http.fetch(`${API}${path}?${new URLSearchParams(query)}`, {
    method: body ? 'POST' : 'GET',
    headers: session ? { Authorization: `Bearer ${session.token}` } : {},
    body,
    timeout: 10000,
  })
  if (response.status === 401) {
    if (!signedIn) throw new Error('Wrong account or password')
    throw session ? neri.account.expired() : refuse('login')
  }
  if (response.status === 429) throw refuse('busy')
  if (response.status >= 500) throw Object.assign(new Error('The server is busy, try again later'), { code: 'network' })
  if (!response.ok) throw new Error(`The server answered ${response.status}`)
  return response.json()
}
```

In every case nothing came back, but what the app should do next is completely different. That is why you keep them apart:

| Answer of the server | What you throw | What the app does next |
|---|---|---|
| No connection, or a timeout | Nothing to do, `neri.http.fetch` throws by itself | Tries again a few times. Without a network it stops and waits, and does not skip through the queue |
| 5xx | An error with `code: 'network'` | The same as no connection |
| 401 while signed in | `neri.account.expired()` | Renews the sign-in and runs the method again from the start |
| 401 while signed out | `neri.source.refused({ reason: 'login', … })` | Asks people to sign in, and adds the button itself |
| 429 | `neri.source.refused({ reason: 'limit', … })` | Shows your sentence and stops asking, so that the limit does not get longer and longer |
| Membership, region, taken down | `neri.source.refused({ … })` | Shows your sentence and your button, does not try again |
| Other 4xx | An ordinary `Error` | Treats it as an unclear error, tries once more, then shows your sentence |

Three things are easy to get wrong:

- **401 does not always mean expired.** Many servers also answer 401 to a wrong password. If you throw `expired()` then, the app tries to renew a sign-in that does not exist, and people read "sign-in expired" instead of "wrong password". The example keeps the sign-in request apart with `signedIn: false`.
- **Some platforms always answer 200** and put the error into the content, such as `{ "code": 301 }`. Check `code` instead of `response.status`. Everything else stays the same.
- **Your timeout has to be shorter than the app's.** The app gives a method 20 seconds. If one request waits for 15 seconds and a renewal comes in between, there is not enough time. About 10 seconds works well.

## What a song should carry

```js
const toSong = (song) => ({
  id: String(song.id),
  title: song.title,
  artists: song.artists.map(({ id, name }) => ({ id: String(id), name })),
  album: song.album && { id: String(song.album.id), title: song.album.title },
  coverUrl: song.cover,
  durationMs: song.seconds * 1000,
  badges: [song.need === 'plan' && 'Member', song.master && { text: 'Master', tone: 'tertiary' }].filter(Boolean),
  disabled: song.need === 'gone' ? 'This song was taken down' : undefined,
})
```

| Field | Why it deserves care |
|---|---|
| `id` | It is stored in people's playlists and comes back unchanged years later. Use the number that never changes on your platform, not the position in a list, and not an address that expires |
| `artists`, `album` | An artist can only be opened with an `id`. If you only have names, `artist: 'A, B'` works too, but there is no artist page |
| `durationMs` | The real length. For a song with a preview, write the length of the whole song, not of the clip |
| `coverUrl` | The host of the pictures has to be in `@permission network` too. If you forget it, only the covers are missing, and it looks as if the pictures were broken |
| `badges` | At most 3, and you choose the words. Only show what helps people decide, such as "Member" or "Purchase". A mark on every song says nothing |
| `disabled` | Only when it is certain that the song cannot play. It is drawn in gray, says the reason when tapped, and does not enter the queue, so playback does not stop when it gets there |

The difference between `disabled` and `badges`: when you only find out while asking for the address, a badge as a hint is enough, and `disabled` is wrong. People may have bought a membership a minute ago, while the list is ten minutes old.

## Previews, memberships, regions and limits

This is where a source most easily feels like an add-on. Someone taps a song, it plays for thirty seconds and stops, or jumps to the next one, without a word. The app cannot explain it for you, because only you know why the server answered that way.

First, translate what the server says into a few cases, all in one place. When you want to change a sentence later, you change it here:

```js
const PLANS = { title: 'About membership', url: 'https://www.example.com/plans' }
const REASONS = {
  login: { reason: 'login', message: 'Sign in to listen' },
  level: { reason: 'member', message: 'This quality needs a membership', action: PLANS, tryLower: true },
  plan: { reason: 'member', message: 'This song needs a membership', action: PLANS },
  buy: { reason: 'purchase', message: 'This album is sold separately', action: { title: 'See the album', url: 'https://www.example.com/store' } },
  region: { reason: 'region', message: 'This song is not available in your region yet' },
  gone: { reason: 'unavailable', message: 'This song was taken down' },
  busy: { reason: 'limit', message: 'Too many requests, try again later' },
}
const refuse = (need) => neri.source.refused(REASONS[need] ?? { message: 'This song cannot be played right now' })
```

Do not leave out `?? { message: … }`. When the server later answers with a case you have never seen, people get a sentence and not an empty dialog.

### How to answer

Once the server has answered, read this table from the top. The first row that matches is the one:

| What the server means | What you should do | How to write it |
|---|---|---|
| Here is the whole song | Play it | `return { url, quality }` |
| Here is only a part of it | Play that part and say that it is not the whole song | `return { url, preview, notice }` |
| This level needs a membership, a lower one plays | Refuse, and let the app try lower | `refused({ …, tryLower: true })` |
| The whole song needs a membership, and there is no clip | Refuse, with a button to find out more | `refused({ reason: 'member', message, action })` |
| It has to be bought | Refuse, with a button that opens the page of the album | `refused({ reason: 'purchase', message, action })` |
| Not signed in | Refuse, no button needed | `refused({ reason: 'login', message })` |
| The sign-in expired | Do not tell people | `throw neri.account.expired()` |
| Not available in this region, or taken down | Refuse without a button, because there is nothing people can do | `refused({ reason: 'region', message })` |
| Too many requests, or the limit for today is reached | Refuse, and say when it works again | `refused({ reason: 'limit', message })` |
| Something broke on the server | Treat it as a network problem | An error with `code: 'network'` |

`reason` is a word for programs. The app only knows `login`, but the others are passed on to other mods and to the playback events, so please use the common ones in this table. `message` is for people and is shown as it is.

### Only a clip

Of a song of 200 seconds the server gives the part from second 60 to second 90, and says that a membership is missing:

```js
return {
  url: file.url,
  quality: file.level,
  preview: { startMs: 60000, endMs: 90000 },
  notice: { text: 'This is a preview. The song needs a membership', action: PLANS },
}
```

With `preview` the app does four things. It shows `notice` when the song starts. It stores this part separately, so that the old clip is not played once the whole song is available. It does not save the clip as if it were the whole song when someone downloads it. And if people installed a mod that decides what plays, that mod knows it is a preview and can skip it. Without `preview` none of this works, and people end up with a "downloaded song" of 30 seconds.

If you do not know which part of the song it is, write `preview: true`. Getting it the wrong way round is worse than leaving it out: a whole song marked as a preview cannot be downloaded.

### Only buttons that people can use

`action` comes in three forms, and you pick one: `{ title, url }` opens a web page, `{ title, page, params }` opens a page of your own, and `{ title, login: true }` opens the sign-in. Before a web page opens, the app shows its address.

When there is nothing to do, leave out the button. An "OK" after "This song is not available in your region yet" is only one more tap. And do not advertise a membership with every song. One clear sentence is enough.

If the platform says that this person may not listen to a song, tell them so. Neither this tutorial nor the example contains a way around paying, and please do not write mods that do.

## Quality levels of your own

The app has four common levels: `standard`, `high`, `lossless` and `hires`. Where the levels of your platform match, write these names. People then see the words of the app, already translated. Only name the ones that do not match:

```js
qualities: [
  { id: 'compact', title: '省流量', 'title:en': 'Data saver', detail: '64 kbps Opus' },
  'standard', 'high', 'lossless',
  { id: 'master', title: '录音室母带', 'title:en': 'Studio master', detail: '192 kHz / 24 bit', like: 'hires' },
],
```

Write them from low to high. When the app tries lower, it follows this order.

`like` says which common level it corresponds to. Most people never choose a quality for your platform, and then the app goes by its general setting: with `hires` there, it picks the master level with `like: 'hires'`. A level without `like` counts as about the same as the one below it. `compact` above is the lowest and has no `like`, so it is only used when someone picks it, or when no higher level works and the app has tried all the way down.

The `id` is stored in people's settings, so do not change it after publishing. To rename a level, change its `title`.

Two things in the answer of `url` are about quality:

- `quality` is the level you really give. If people want the master and the server only has lossless, write `lossless`, and the player page shows it truthfully. Writing the level they asked for looks better, but it is not true.
- `available` lists the levels this song has. The quality sheet then shows only these, and nobody taps one that does not play.

### Let the app try a lower level

`tryLower: true` means: this level does not work, but the next lower one is worth asking for. The app immediately asks again with the `id` of the next lower level. It asks for at most 5 levels, the first one included, and goes no lower once 20 seconds have passed. Without `qualities` it does not know your levels, so it asks only once. If none works, it shows the **first** reason, because that is the level people wanted.

The example uses it twice. Once for a master that needs a membership, and once for something that has nothing to do with memberships, because the user decides it:

```js
if (network === 'cellular' && reason !== 'download' && file.bytes > LARGE_FILE && neri.settings.get('saveData')) {
  throw neri.source.refused({ reason: 'data', message: 'This file is too large for mobile data', tryLower: true })
}
```

Do not loop through the levels in your script. While the app steps down, it knows whether people have moved on to another song. You do not.

When the whole song cannot play, leave out `tryLower`. Otherwise the app asks four more times for nothing, and people wait a few seconds longer to read the same sentence.

## Making it reliable

Built-in platforms feel dependable because something cleans up when things go wrong. The app does the same for a mod, as long as you say clearly what happened:

| What happened | What the app does | What you do |
|---|---|---|
| The credential is about to expire | Renews it before the next use | Write `refresh` and `refreshHours`, a little shorter than the real lifetime |
| The credential has already expired | Renews it and runs the method again. When several requests fail together, it still renews only once | Throw `neri.account.expired()` |
| The network failed during the renewal | Keeps the old credential and tries again a little later | Throw an error in `refresh`, do not return `null` |
| The platform no longer accepts the account | Marks the sign-in as expired and asks people to sign in again | Return `null` in `refresh` |
| No connection, or a server error | Tries again a few times during playback, and waits while there is no network | Give the error `code: 'network'`, and do not retry yourself |
| The stream address expires | Gets a new one in time and continues from the same position | Write `expiresInMs` |
| The address is rejected | Tries the spare ones in `urls`, then asks once more with `rejected` | Pick another server, do not give the same address again |
| A download stops halfway | Continues from where it stopped | Write `fileId` or `md5`, so that the app knows whether the new address is the same file |
| This quality does not exist | Tries lower | Refuse with `tryLower: true` |
| You take too long to answer | Counts it as failed after 20 seconds | Give your requests a `timeout` |
| No answer or no memory left three times within ten minutes | Turns the mod off and writes the reason into the log | No endless loops, and do not read a whole catalog into a variable |

### One renewal from start to end

Ming signed in last night. This morning Ming opens the app and taps a song. The credential lasts 24 hours, and `refreshHours` is 20.

1. The app wants to call `url`, sees that the sign-in is 21 hours old, calls `refresh` first and stores the new `session`, encrypted.
2. `neri.account.session()` inside `url` already returns the new one, and the song plays. Ming notices nothing.
3. In the afternoon Ming signs out everywhere on another device, and the credential stops working early. `url` gets a 401 and throws `neri.account.expired()`.
4. The app calls `refresh` again. The server does not accept the credential for renewing either and answers 401, so `refresh` returns `null`.
5. The app marks the sign-in as expired. The player page says that a sign-in is needed, with a button next to it, and Library says the same.

If step 4 had been a lost connection, `refresh` would have thrown an error. The account stays, this one attempt fails, and the renewal is tried again a little later. Mix the two up, and people are signed out whenever the train enters a tunnel.

### Methods that change something are not repeated

When the sign-in expires during `create`, `add`, `remove`, `rename`, `delete`, `comment` or `played`, the app only renews it. It does not run the method again and asks people to tap once more. The app cannot know whether something was already written before the connection broke, and repeating it could create two equal playlists or post the same comment twice.

`like` and `save` are repeated, so write them in a way that doing them twice is the same as doing them once. Tell the server "this song is liked now", not "toggle the like".

### Another server for a new address

```js
async url(song, quality, { rejected }) {
  const query = { level: quality }
  if (rejected) query.avoid = new URL(rejected.url).host
```

Only send the host back, not the whole address, which often contains a signature. If your server has no such parameter, pick an address with a different host from the ones you have.

### Why the app asks

The third argument of `url` contains `reason`. Most platforms do not need it, but it helps in these cases:

| `reason` | What people are doing | How you can use it |
|---|---|---|
| `play` | They tapped a song and are waiting | Get an address as fast as you can |
| `next` | They are still listening to the previous song | It may take a little longer. Do not count it as a play if your platform counts them |
| `refresh` | They are listening, and the address expired or was rejected | A new address for the same song, in the same quality |
| `download` | They want to keep it | Give a whole file, not an `.m3u8`. The quality may differ from playback |
| `cast` | They play it on a speaker or a TV | This needs a whole file too. A song that only has an `.m3u8` cannot be cast |

## The account

`session` holds the credential you got in exchange, and the app stores it encrypted. Do not store the password in it to sign in automatically. `refresh` is the right way to do that.

Besides a form, people can sign in with a QR code or on a web page, and you can offer all three. If your platform has a QR code, please offer it: people do not type a password, which feels safest, and you do not have to deal with captchas. [Section 6 of the developer guide](./guide_EN.md#6-music-sources) shows how.

What sign-in and renewal return can also contain the content of the account card, which looks like the cards of the built-in platforms:

```js
const toCard = (user) => ({
  avatarUrl: user.photo,
  detail: `${user.followers} followers`,
  badge: user.plan?.name ?? null,
  expiresAt: user.plan?.until ?? null,
})
```

`badge` is the small mark next to the name, and you choose the words. With `expiresAt` the app removes it when the time comes, so an expired membership is not shown forever. Both milliseconds and a date such as `2027-01-02T00:00:00Z` work. When people renew their membership somewhere else, `neri.account.update()` puts in the new one. The example does this whenever Library is opened, because that request is sent anyway.

Without a sign-in, `playlists` returns an empty list and does not throw. The app can tell that a sign-in is needed and shows the button for it.

## Explore, Home, albums and artists

**The `id` of a section never changes.** People can move and hide the sections on Home, and the app remembers them by `id`. If it is `daily` today and `daily-1224` tomorrow, a section hidden yesterday comes back.

The pages below a chosen category are the exception. The sections of every page need an `id` of their own, for example with the page number. One that was there before counts as a repetition and is dropped, and the app stops asking because it sees nothing new.

**Home is not your page.** `home()` is called when people do not plan to use your platform at all: when they open the app or pull to refresh. So without a sign-in, return what is public or an empty array. Do not ask for a sign-in, do not open a dialog, and do not throw. Two or three sections are enough, because other platforms use this page as well.

**`more: true` belongs together with `exploreMore`.** The app asks for the next page with the `id` of the section. A section without an `id` cannot be opened.

**Lists do not need everything.** In a list, an album or playlist only needs an `id`, a title and a cover. Once it is opened, `album()` and `playlist()` can return the description, the date and the number of songs with the first page, and the app fills in the date and the number at the top and puts the description under Details in the menu. When an album is opened from a link, there is nothing but the `id`, so everything depends on this step:

```js
album: async (id, page) => {
  const result = await api(`/albums/${encode(id)}`, { query: { page } })
  return { ...toAlbum(result), ...toPage(result, 'songs') }
},
```

The `tabs` of an artist page are songs and albums unless you say otherwise. Add `{ id: 'similar', title: 'Similar artists', type: 'artists' }` and there is one more tab, filled by `artistItems(id, 'similar', page)`. `facts` are a few short phrases below the name, such as "1.2M followers". Shorten the numbers yourself instead of giving a long row of digits.

A wrong `hasMore` is the most common mistake. If it is always `true`, the end of the list keeps loading. If it is always `false`, people only see the first page. When the server does not say whether there is another page, use `items.length === pageSize`.

## Likes, saving, comments, links and radio

**Likes.** With `like` and `liked`, the account card gets a switch for syncing. It is off at first, and people decide. Once it is on, the heart in the app tells the platform, and likes from the platform come into the app. `liked` receives a number of songs, and you answer one by one in the same order, with the same number of answers:

```js
async liked(songs) {
  const result = await api('/me/likes/check', { body: { songs: songs.map((song) => song.id) } })
  const known = new Set(result.liked.map(String))
  return songs.map((song) => known.has(song.id))
},
```

Servers often send numbers, while the ids in the app are text, and `has(123)` does not find `'123'`. Turn them into the same type with `String` first.

**Saving.** Playlists, albums and artists can be saved without `save` too, but then they stay in the app. With `save`, the platform follows.

**Comments.** Without `comment` there is no text box, and reading only is fine too. If a comment has to be reviewed before it appears, say so. Otherwise people think it failed and post it again.

**Links.** `link` gives the address of a song, so that whoever receives it can open it. Put your website into `linkHosts`, and the app asks `open` when people paste a link into the search box. Return `null` for a link you do not recognize, and the app asks the next mod. You only see links to your own website.

**Radio.** `radio` gives some songs at a time, for example 20, and the app asks again before they run out. `recent` contains the songs that played last, so leave those out. If your platform has no radio of its own, `similar` alone is enough, and the app keeps going with it. If your source has a `login`, both appear only after the user signs in. For a button on a page of your own use `neri.player.startRadio()`. The app fetches more songs, drops repeated ones and knows when to stop, so do not add batches to the queue yourself.

## Drawing Library and Explore yourself

Usually there is no need to. The app lays out your playlists, albums and sections with the margins of the local playlists, and themes, tablets and offline mode are taken care of. When your platform has something of its own to show, such as a large picture for the daily mix, a membership card or a few shortcuts, use a [page](./pages_EN.md) instead:

```js
neri.ui.page({ id: 'mine', title: 'Library', load: loadLibrary })
neri.ui.tab({ place: 'library', page: 'mine', source: true })
```

With `source: true` the page stays inside the tab of your source. `playlists`, `create`, `add` and the like still belong in `neri.source`, because the group of your source in "Add to playlist" depends on them. While nobody is signed in, the app shows the sign-in notice above your page, so do not write one yourself.

## When to say something

`neri.ui.snackbar` shows a message at the bottom of the app and needs the permission `ui.toast`. It is the same kind the app uses, and it can have a button:

```js
neri.ui.snackbar({
  text: 'Your comment was sent. Others can see it after a review',
  icon: 'Info',
  action: { title: 'See the rules', url: 'https://www.example.com/rules' },
  duration: 'long',
}).catch((error) => console.warn(error))
```

Do not `await` it here. It only finishes when the message is gone, and the button for sending the comment would keep spinning until then.

When the button has a `url`, the mod also needs the permission `ui.share`. Without it a tap does nothing and only leaves a line in the log. The buttons of `refused` and `notice` do not need it, because the app opens those pages itself.

To decide whether to say something, ask yourself: would people do the wrong thing without it?

| Situation | Say it? |
|---|---|
| A comment has to be reviewed first | Yes. Otherwise they post it again |
| A preview is playing | Not you. Write it into `notice`, and the app shows it at the right time |
| A song cannot play | Not you. Write it into the `message` of `refused` |
| Something was saved | No. The heart has already changed |
| The sign-in was renewed | No. Nobody noticed that it had expired |
| The mod was installed or updated | No. Nobody asked |

When people have to choose or fill in something, use `neri.ui.dialog`. It needs the permission `ui.dialog` and can only open after people tapped something.

## Trying it out

While you write, **Try it** in the editor calls a single method and shows what it returned and how long it took. Once installed, two things on the details page of the mod help most: **Log** contains the output of `console.log` and errors nobody caught, and **Activity** shows when the app called which method, which requests it sent, and how often it renewed the sign-in.

You have to create the situations that do not happen every day. The easiest way is a temporary line in `api()`, such as `if (path.includes('/file')) throw refuse('plan')`, which you delete afterwards. Try at least these:

| How to create it | What you should see |
|---|---|
| Sign out and tap a song that needs a sign-in | It says that a sign-in is needed, the button opens the sign-in, and the song plays afterwards |
| Break the credential in `session` and play a song | It takes a little longer and plays as usual, without any message |
| Let `refresh` return `null` | The account is marked as expired, and Library has a button to sign in |
| Let `url` return a preview | An explanation when it plays, and a download that says there is only a preview |
| Let only the highest level refuse, with `tryLower` | The next lower level plays, and the player page shows the real one |
| Turn on airplane mode and play a song | It stops and waits, and continues when the network is back |
| Write 60000 for `expiresInMs`, play a song, pause for two minutes and continue | It continues from the same position |
| Hide your section on Home and open the app again | It is still hidden |
| Sign out and open Home | No error and no dialog |
| Paste a link to your website into the search box | It opens the song, the album or the artist |

If you know some programming, run a fake server on your computer that answers in the format written next to the code of the example. The example's own test, [NativePlatformExampleTest.kt](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/examples/NativePlatformExampleTest.kt), does exactly that and contains every kind of answer.

## Checklist before publishing

**Playing**

- [ ] Every case in which a song cannot play says why, and there is a sentence for unknown cases too
- [ ] Previews have `preview`, whole songs do not
- [ ] `quality` is the level you really give
- [ ] `tryLower` is only there when a lower level may really play
- [ ] Addresses that expire have `expiresInMs`, and `rejected` leads to a different address

**Reliable**

- [ ] An expired sign-in throws `neri.account.expired()`, a wrong password does not
- [ ] `refresh` returns `null` only when the platform clearly refuses, and throws when the connection fails
- [ ] Every request has a `timeout`, and there are no retries of your own
- [ ] 5xx has `code: 'network'`

**Content**

- [ ] The `id` of songs, playlists, albums and artists never changes and is text
- [ ] The `id` of sections and quality levels will not change later
- [ ] `hasMore` is `false` on the last page of every list
- [ ] Without a sign-in, `home` and `playlists` neither fail nor open a dialog
- [ ] The hosts of covers and audio are all in `@permission network`

**Account and privacy**

- [ ] No password in `session`, no credentials in the log, no signature in what you send to the server after `rejected`
- [ ] Running `like` and `save` twice is the same as running them once
- [ ] Playlists of other people have `editable: false`
- [ ] You only ask for permissions you use, see [Security](./security_EN.md#pre-release-checklist)

**Words**

- [ ] Every sentence says what happened and what people can do, without error codes
- [ ] No button when there is nothing to do, no message that nobody needs
- [ ] The name, quality levels, categories and settings have `title:en`, and section titles and messages follow `neri.app.language`
