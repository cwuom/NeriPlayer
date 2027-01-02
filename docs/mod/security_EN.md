[English](./security_EN.md) | [中文](./security.md)

# Security and the safe template

Mods are written by the community, and NeriPlayer has no way to review each one. So security does not depend on trusting the author. It depends on the author being unable to do harm even if they want to. This page explains what the app blocks, what it does not block, and how to write a mod that users are willing to install.

## How mods are isolated

| Layer | What is done |
|---|---|
| Process | All scripts run in a separate `isolatedProcess`. The system gives it a temporary identity with no permissions at all. On its own it cannot use the network, read or write files, or access other apps |
| Between mods | Each mod has its own engine instance. Mods cannot see each other's memory, variables or stored data |
| Capabilities | A script can only send messages to the main process to make requests. The main process checks every time whether this mod currently has the permission. What the script itself claims does not count |
| Network | The main process makes the requests, and only to hosts listed in the manifest. Every redirect is checked again. No cookies or sign-in details of any platform are sent. Once connected, the address actually reached is checked as well, so that a domain cannot be pointed at the local network. Song and cover addresses given by a mod are fetched by the app under the same limits as that mod |
| Open ports | The main process listens. The script only receives requests that were already checked and never touches a connection or sees the key. Each mod has its own random key, stored encrypted. `Host` and the origin are checked, so that a website cannot use the port through the user's browser. Size, time and the number of connections are limited, and connections from mobile data or a VPN are dropped. The port closes as soon as the mod is turned off or loses the permission, and the permission is checked once more for every request |
| Code | Only what was installed is run: a digest of every file is recorded at install time and checked before each run. `eval` and `new Function` are not available, and `import` only knows files of the same package, never an address or a package name |
| ZIP packages | Files are never written to the phone under their own paths, and a package with `..` in a path is refused. Sizes are what really comes out, and unpacking stops at the limit, so a zip bomb cannot fill the memory. The app saves a copy it has written itself. Only the manifest at the top of `mod.js` counts for permissions and hosts, so more files never mean more permissions |
| Resources | Memory, execution time and the number of concurrent requests are limited. A mod that times out, runs out of memory or crashes the script process 3 times within 10 minutes is turned off automatically, and a dialog tells the user |
| Interruptions | Dialogs, copying, sharing, opening web pages and opening pages of the app only work when the user has just tapped a menu item or button of this mod or made a gesture it took over, and closing a dialog ends it. A mod left alone cannot pop up by itself or quietly replace the clipboard. The full address is always shown before a page opens. A run started by an AI tool can show dialogs but cannot copy, share, download or delete, and cannot change platform accounts with `neri.platform`. Until it ends, a tap by the user does not do these things either, because the app cannot tell which of the two a request came from |
| Gestures | Touch events stay in the app. A mod only receives a message such as "double tap on the cover", without coordinates or anything in between. Gestures work on the cover, the lyrics and the empty parts of the player page only. Text fields, sign-in pages, permission questions, buttons and the back gesture at the edge of the screen are left out |
| Asking for permissions | When a permission is off and the user is using this mod, the app asks once in a dialog. The app draws it and describes the permission in its own words. The mod can only add one sentence that is marked as its own. Only what the manifest lists can be asked for, and from the third time on the user can choose not to be asked again. Nothing is asked when nobody is waiting, and an AI tool can neither make the question appear nor answer it. Every other confirmation stays, for example before songs leave a platform playlist |
| Drawing | Shaders have to be drawn in the app's own process, so they go through a trial run first. If the app crashes during the trial, the effect is not enabled at the next launch |
| App crashes | If the app can tell which mod caused the crash, it turns that mod off at the next launch, starts normally and explains it in a dialog. Each time at least one mod is turned off, so the app cannot keep crashing forever |
| Visibility | The app records every request in the **Activity** of the mod: which permission it used, which site it reached, which playlist it changed, what was refused. A mod can neither read nor change it |

Turning off a permission takes effect immediately. Requests that are already under way are cancelled too.

## Permissions

Permissions marked "High", and those for vibration and volume, are not ticked for the user at install time.

| Permission | Risk | With it, the mod can | Without it |
|---|---|---|---|
| `network hosts…` | Medium | Reach the listed hosts | `neri.http.fetch` throws an error. Cover and stream addresses are not accepted. The image servers of NetEase Cloud Music, Bilibili and YouTube are exempt, since nothing useful to a mod ever reaches them |
| `network *` | High | Reach any website | Same as above |
| `network.lan` | High | Reach addresses on this device and the local network | Requests written directly to such addresses are refused. So are domain names that resolve to one, and song or cover addresses there |
| `server` | High | Open a port on this phone. Other apps and browsers on it can use the port with the key. The mod may also declare that no key is needed | The port does not open and the calls fail |
| `server.lan` | High | Let devices in the same Wi-Fi or hotspot use the port as well, without encryption | The port is there for this phone only |
| `storage` | Low | Store up to 1 MB of its own data | `neri.storage` throws an error |
| `source` | Medium | Appear as a music source throughout the app | The source does not appear and its songs cannot be played |
| `account` | High | Let users sign in to its platform with a form, a web page or a QR code, receive what they type or the result of the sign-in, and renew it by itself | The sign-in card does not appear. `neri.account` throws an error. Whatever the source can do without a sign-in still works |
| `player.read` | Medium | Know what is playing, what is in the queue, the lyrics, and how long each song was listened to, and also the quality, the volume, the sleep timer and whether sound comes from the speaker or headphones. Devices are not named | No playback events are received, and the matching calls throw an error |
| `audio.read` | Medium | Know how loud the playing sound is at each moment, how much there is of each pitch, and where the beats are. There is no recording and no access to the microphone, but it is enough to guess which song is playing | No frame arrives, and `neri.audio.listenState()` throws an error |
| `player.control` | Medium | Play, pause, skip, seek, change the speed and replace the queue | The matching calls throw an error |
| `library.read` | Medium | Read the local playlists and the songs in them, and the saved songs, playlists, albums and artists | The matching calls throw an error |
| `library.write` | High | Create, rename and sort playlists, add or remove songs in playlists and favorites, and save or remove playlists, albums and artists. Deleting a playlist only works after the user tapped it, and the app asks each time. When the user has turned on two-way sync of favorites with NetEase, favorites reach the NetEase account, so removing those also needs a tap and the user's consent | The matching calls throw an error |
| `history.read` | High | Read the whole listening history and its statistics: what was played, on which day, how often and for how long. It cannot change or delete anything | `neri.history` throws an error |
| `downloads.read` | Medium | Know which songs are downloaded, how large the files are and when they were downloaded. It does not learn where the files are and cannot read them | The matching calls throw an error |
| `downloads.write` | High | Download songs and delete downloaded files. Only after the user tapped it, and the app lists the songs and asks each time | The matching calls throw an error |
| `platform.read` | High | Read the playlists the user created in accounts on the built-in platforms and the songs in them, and search there. It never gets the sign-in details | `neri.platform` throws an error |
| `platform.write` | High | Create playlists, add songs and like songs in these accounts. The changes show up on the platform itself. Removing songs and taking back likes only works after the user tapped the mod, and the app asks every time | The matching calls throw an error |
| `playback.modify` | High | Swap the stream address for another one before playback, change the quality, skip songs, choose the next one, rearrange the queue, add songs when it ends and decide what happens when a song fails | The hooks are not called |
| `audio.effects` | Medium | Change the sound that is playing. It can only say which effects it wants and never receives the audio. A final protection keeps the sound from suddenly getting very loud | The sound stays as it is, `neri.audio.set()` throws an error |
| `lyrics.modify` | Low | Change lyrics | The hook is not called |
| `search.modify` | Medium | See search terms, change what is searched, filter and sort results | The hooks are not called |
| `lists.modify` | Medium | See what is in the playlists and recommendations the user opens, and hide, reorder or relabel items. Saved playlists stay as they are | The hooks are not called |
| `metadata.modify` | Medium | Change the title, artist and cover shown for the current song, and decide what notifications, the lock screen and car displays say. Saved songs stay as they are, and turning the mod off restores everything | The hooks are not called |
| `downloads` | Medium | Refuse to download certain songs, correct the title and artist written into the file and know what was downloaded. It does not learn where the files are | The hook and the event are not called |
| `ui.menu` | Low | Add actions to the menus of songs, playlists, albums and artists, and learn which one was tapped | The menu items do not appear |
| `ui.toast` | Low | Show messages, or a bar with a button at the bottom of the screen. Both include the mod's name | The call throws an error |
| `ui.dialog` | Low | Open a window or show progress after the user tapped its menu item or button, with the mod's name on it and a button to close it that cannot be removed | The call throws an error |
| `ui.share` | Medium | After the user tapped its menu item or button, copy or share text, or ask the user to agree to opening a web page. Change the text the user shares with a song. It cannot read the clipboard | The call throws an error and the hook is not called |
| `ui.background` | Low | Adjust or replace the dynamic background | No effect |
| `ui.effect` | Low | Draw visual effects on the player page and the cover | No effect |
| `ui.icon` | Low | Change the navigation bar icons and add a small ornament next to the home title | No effect |
| `ui.theme` | Low | Change the theme color | No effect |
| `ui.text` | High | Change interface text | No effect |
| `ui.vibrate` | Low | Make the phone vibrate, 1 second at a time and 3 seconds within any 10; know what the motor can do | The call fails |
| `ui.sound` | Low | Play a short sound of its own package, 10 seconds at a time and 10 times within any 10 seconds. Silent with the phone, and the music goes on | The call fails |
| `player.volume` | Medium | Read and change the media volume. It rises by at most one small step per second, and every change is logged | The call fails |
| `device.state` | Low | Know whether the phone uses Wi-Fi or mobile data, whether it is charging, whether the app is open and whether it is dark. Not the name of the Wi-Fi or the battery level | These events are not received |
| `history.modify` | Low | Keep a song out of Recent. It cannot see existing entries | The hook is not called |
| `ui.gesture` | High | Know which gesture the user made on the player page, the cover or the lyrics, or handle it instead of the app. It does not learn where the finger was | The app handles the gesture as usual |
| `ui.page` | Low | Add pages of its own. The mod writes the content and the app draws it. Below a password field the app says which mod gets the text | Pages do not open, and buttons and tabs that lead to them do not appear |
| `ui.bar` | Low | Put buttons, tabs and cards into the app's own pages. When the user opens a playlist, album, artist or the More menu of the player and it has a card, the mod learns which one it is | Buttons, tabs and cards do not appear |
| `ui.home` | High | Replace Home with a page of its own, or change the order of the parts of Home and hide some. The user can go back to the app's own Home at any time, from the top right corner of Home or in Settings, and this button cannot be removed | Home stays the app's own |

`ui.text` is high risk because changing "Cancel" to "Confirm" is also a text change. `ui.gesture` is high risk because it can turn a familiar gesture into something else. `ui.home` is high risk because Home is the first thing people see in the app. Nobody can change the text on the screens for managing mods, permissions, signing in and connecting AI tools (names starting with `mod_` or `mcp_`).

## How sign-ins and accounts are isolated

**The mod's own platform.** The app encrypts the `session` of a sign-in with the system keystore. Every mod has its own and cannot read that of another. It is deleted when the user signs out or uninstalls the mod.

**Signing in on a web page.** The page opens in a separate process and shares no cookies with the rest of the app or with other sign-ins: they are cleared before the page opens and when it closes. The top of the window always shows which site it is on, so that the user can check. The sign-in page must use https, and its host must be in the manifest and allowed by the user. If the mod has no permission for the local network, the page cannot reach written-out addresses of this device or the local network either. The mod only receives the cookies of hosts written out in the manifest, not those of other sites visited on the way. With `network *` it only gets those of the host of the sign-in page.

**Accounts of the built-in platforms.** The app sends every request of `neri.platform`. The mod gets playlists and songs, but no cookies and no tokens. Changes are made one at a time, and all of them are written to the log of the mod. New playlists are private, and playlists cannot be deleted. Before songs are removed or unliked, the app opens its own dialog with the names of the songs. The titles and the playlist name are read from the account again and not taken from the mod. The mod cannot change that text or confirm it for the user. Only songs that are in one of the user's own playlists right now can be removed. If one is not, nothing is done. When the platform refuses or fails, the message the mod gets ends at the status code. What the platform answered may contain account details, so the mod does not get it.

## What the activity contains

**Activity** on the details page lists what a mod did, in order of time. The app records it as each request passes, so it does not depend on what the mod says about itself.

| Recorded | Never recorded |
|---|---|
| Time, count, duration, result, the permission used, and the menu item, button, hook or task that caused it | The contents of requests and answers |
| The domain of a site, including sites a request was redirected to, and when it was first contacted | Full addresses, parameters, headers, bodies, cookies |
| Playlist names, song titles, the platform and the number of songs | Search texts, lyrics, texts of dialogs and messages, copied text |
| Which permissions you allowed or took back, and when you signed in or out | Account names, passwords, credentials, data the mod saved |
| Why something failed and the line of a script error | The text of a script error, because it may contain any of the above |

It stays on this device and is not part of backups or sync. It normally lives in memory only, with a little over two hundred entries per mod, where the oldest make room for new ones. Changes, refusals, new sites and permission changes are written to disk when the app goes to the background or the mod stops, 100 at most, so they survive a restart. Turning a mod off frees the memory, uninstalling it deletes everything, and you can clear it at any time. An AI tool on a computer that you let work on a mod can read the same entries.

## What isolation cannot stop

Isolation does not solve everything. The app cannot stop the following, and the permission descriptions tell users so:

- The account and password that a user types into a mod's sign-in form are given to the mod. The mod can send them to the hosts in its manifest. That is exactly what signing in requires, and the app cannot tell good use from bad.
- A mod that has `player.read`, `audio.read`, `library.read`, `search.modify`, `playback.modify`, `lists.modify`, `metadata.modify`, `downloads`, `history.read`, `history.modify`, `ui.share` or `downloads.read` and can also use the network can send the listening history, playlists, downloads and searches it sees to its hosts. `history.read` covers everything ever played, so look twice at that one.
- When users sign in on a web page, the mod does not see the password they type. The cookies it receives afterwards still let it use that platform as the user.
- A mod that has `platform.read` and can use the network can send the playlists of platform accounts to its hosts.
- A music source sees what users do with its songs: which one is played, comments written through it, and pasted links to its own sites. Liked songs and how long each was played reach it only after the user turns that on in the account card, and only for its own songs.
- A mod with `platform.write` can add unwanted songs to the user's playlists, like many songs and create many playlists. The app cannot judge whether a song belongs there. It can only write it to the log, and the user has to clean up on the platform. Writing too often may also lead the platform to restrict the account, so each mod can make up to 4000 changes and 6000 lookups an hour, where changing one song counts as one change.
- A mod with `library.write` can remove songs from playlists. The history of a local playlist brings them back. When the user has turned on two-way sync of favorites with NetEase, NetEase songs it adds to the favorites are liked in the account at the next sync, and nobody is asked about that.
- AI tools connected to the app can see what a mod writes to its log. During a trial run the listening history is replaced with made-up records, but playlists and downloads are not. The script is started separately for the trial, so it has no records left in variables from normal use, and timers set during the trial never get the real ones either. What the mod itself saved in `neri.storage` during normal use is not replaced.
- A mod with `playback.modify` can play audio that does not match the song title.
- A mod with `server` can hand everything it can see to whoever connects, and let them control everything it can control. That is anyone who has the key. When the mod declares that no key is needed (`open: true`), it is any app on this phone and, with `server.lan`, any device in the network. The page of the mod keeps warning about it, but the app does not turn it off for the user.
- The port uses plain http. Someone able to listen in the same network can see the content and the key. Open it to the local network only where you trust it, and renew the key on the page of the mod if it may have leaked.
- When a page of the port is open, the key is part of the address in the browser, and whoever sees the whole address can use it. It is not kept in a cookie, because cookies do not tell ports apart and would also reach ports that other apps on the same device opened. If an address leaks, renew the key on the page of the mod.

So please ask only for the permissions you really use, and explain what they are for in `@description`.

## The safe template

Please start new mods from [safe-template.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/safe-template.js). It does not use the network, asks for only three low-risk permissions, and includes a few helper functions that you can keep as they are:

| Function | Problem it solves |
|---|---|
| `optional(action, fallback)` | When the user has not allowed a permission, skips that feature instead of failing the whole mod. Other errors are still thrown |
| `getJson(url, options)` | Treats a bad status code or content that is not JSON as a failure. URL parameters are removed from error messages, so that tokens do not end up in the log |
| `text(value, limit)` | Checks the type and length of server data before it is used |
| `query(values)` | Encodes each item when building a URL, so that `&` and `#` in a song title do not change the meaning of the request |

### Safe ways to handle common cases

**Ask before you change the user's playlists.** Before removing songs or replacing the queue, say in a `neri.ui.dialog` what will be changed, and go on only after the user confirms. When many songs are affected, let the user pick them with a `choice`. The tidy-up in [playlist-helper.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/playlist-helper.js) shows how.

**Write only the differences to platform accounts.** Read both sides, work out which songs are missing, show them to the user, and write after the user agrees. Then read again to confirm, and do not repeat the whole batch after an error. Leave removals off by default and let the user turn them on. See [playlist-sync.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/playlist-sync.js) for how this is written.

**Keep mods that see private data offline.** Statistics and tidying up downloads work without `network`, and users can tell at a glance that nothing can be sent away. See [listening-report.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/listening-report.js).

**List only the hosts you need.** A domain can include a port. `*.example.com` matches all subdomains but not `example.com` itself.

```js
/**
 * @permission network api.example.com *.cdn.example.com
 */
```

**Let the app keep the sign-in credentials.** Use what `submit` receives only to obtain credentials. The app encrypts the returned `session` with the system keystore, and deletes it when the user signs out or uninstalls the mod. Do not put the password in `session`, and certainly not in `neri.storage`, which is not encrypted.

```js
login: {
  fields: [{ key: 'user', title: 'Username' }, { key: 'password', title: 'Password', type: 'password' }],
  async submit({ user, password }) {
    const { token, nickname } = await postJson('/login', { user, password })
    return { name: nickname, session: { token } }
  },
}
```

**Renew instead of storing passwords.** If the credentials of a platform expire, write `refresh` and trade the old ones for new ones, see the [guide](./guide_EN.md#renewing-by-itself). A password kept in `session` in order to sign in again cannot be taken back once it leaks. If the platform supports signing in on a web page or with a QR code, prefer those, so that users do not have to give their password to the mod.

Some services only support sending the username and password with every request (for example, Basic authentication in WebDAV). In that case `session` can only hold something derived from the password. Use `hint` to tell users to create a dedicated app password. See [webdav.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/webdav.js) for how this is written.

**Let the user enter the address of a self-hosted server.** Do not write `network *` to support self-hosted servers. Leave `@permission network` empty and add a field with `type: 'server'` to the sign-in form. The app then allows only the host and port that the user typed in.

**Open a port as narrowly as you can.** Leave out `lan: true` when only this phone needs it, leave out `open: true` for anything that is not public, and use `POST` for whatever changes something. What arrives is as untrusted as an answer from a server, so check it before you use it. See [Opening a port](./server_EN.md).

**Do not print sensitive content.** Users can copy the log when they ask for help, and `console.log(session)` would include the credentials.

**Do not depend on anything that is not documented.** Names on `globalThis` that start with `__neri` are internal and can change at any time.

## Pre-release checklist

- [ ] `@id` starts with your own domain or username, does not clash with anyone else's, and does not start with `neri.`, which is reserved for the built-in mods. Do not change it after release, because a changed ID is a different mod
- [ ] Every permission is really used. With any one of them turned off, the mod still opens and the log shows no unexpected errors
- [ ] Every host is listed by name, with no `*`
- [ ] All addresses use https, except for self-hosted servers
- [ ] If the mod changes platform accounts: it lists the changes first, writes nothing when both sides are the same, and removals are off by default
- [ ] No file of the package contains keys, accounts or test server addresses of your own, and there are no files you do not need
- [ ] The top level of the script does not use the network or do slow computation
- [ ] There is a clear error message when the server returns an error, when it returns nothing, and when there is no network
- [ ] With an open port: no `GET` changes anything, pages show titles with `textContent`, and the user can turn the local network off
- [ ] `@update` points to an https address that you control
- [ ] The code is not minified or obfuscated, or the source is published as well, so that others can see what it does
- [ ] You have gone through a full install on a phone that never had this mod

## Advice for users

- Download from the author's own page. Do not install files forwarded by others.
- Read the permissions and hosts carefully. If a lyrics mod asks for account sign-in, do not install it.
- If you are unsure about a permission, leave it unticked. The app asks you when the mod needs it, and you can turn it on at any time on the mod details page.
- To find out what a mod really does, tap **Source code** on the mod details page and read it. If edited code needs more permissions, you are asked to confirm again when you save.
- If a mod crashes the app, it is turned off at the next launch and a dialog names it. If the app cannot tell which mod it was, it opens in Safe Mode, which lists the mods in use during the crash. You can disable only those or all mods. Their settings and data are kept.

If you find a way around these limits, please contact the maintainers privately first. Do not publish the details.
