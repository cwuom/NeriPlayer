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
| Code | Only what was installed is run: a digest of the script is recorded at install time and checked before each run. `eval`, `new Function` and `import()` are not available |
| Resources | Memory, execution time and the number of concurrent requests are limited. A mod that times out or runs out of memory 3 times within 10 minutes is turned off automatically |
| Interruptions | Dialogs, copying, sharing and opening pages only work when the user has just tapped a menu item or button of this mod, and closing a dialog ends it. A mod left alone cannot pop up by itself or quietly replace the clipboard. The full address is always shown before a page opens. A run started by an AI tool can show dialogs but cannot copy or share |
| Drawing | Shaders have to be drawn in the app's own process, so they go through a trial run first. If the app crashes during the trial, the effect is not enabled at the next launch |

Turning off a permission takes effect immediately. Requests that are already under way are cancelled too.

## Permissions

Permissions marked "High" are not ticked for the user at install time.

| Permission | Risk | With it, the mod can | Without it |
|---|---|---|---|
| `network hosts…` | Medium | Reach the listed hosts | `neri.http.fetch` throws an error. Cover and stream addresses are not accepted. The image servers of NetEase Cloud Music, Bilibili and YouTube are exempt, since nothing useful to a mod ever reaches them |
| `network *` | High | Reach any website | Same as above |
| `network.lan` | High | Reach addresses on this device and the local network | Requests written directly to such addresses are refused. So are domain names that resolve to one, and song or cover addresses there |
| `storage` | Low | Store up to 1 MB of its own data | `neri.storage` throws an error |
| `source` | Medium | Appear as a music source throughout the app | The source does not appear and its songs cannot be played |
| `account` | High | Show a sign-in form and receive what the user types | The sign-in card does not appear. `neri.account.session()` throws an error |
| `player.read` | Medium | Know what is playing, what is in the queue, the lyrics, and how long each song was listened to | No playback events are received, and the matching calls throw an error |
| `player.control` | Medium | Play, pause, skip, seek, change the speed and replace the queue | The matching calls throw an error |
| `library.read` | Medium | Read the local playlists, the favorites and the songs in them | The matching calls throw an error |
| `library.write` | High | Create playlists, and add or remove songs in playlists and favorites. It cannot delete or rename a playlist | The matching calls throw an error |
| `playback.modify` | High | Swap the stream address for another one before playback, skip songs, choose the next one and rearrange the queue | The hooks are not called |
| `lyrics.modify` | Low | Change lyrics | The hook is not called |
| `search.modify` | Medium | See search terms, change what is searched, filter and sort results | The hooks are not called |
| `lists.modify` | Medium | See what is in the playlists and recommendations the user opens, and hide, reorder or relabel items. Saved playlists stay as they are | The hooks are not called |
| `metadata.modify` | Medium | Change the title, artist and cover shown for the current song. Saved songs stay as they are, and turning the mod off restores everything | The hooks are not called |
| `downloads` | Medium | Refuse to download certain songs and know what was downloaded. It does not learn where the files are | The hook and the event are not called |
| `ui.menu` | Low | Add actions to the menu of a song | The menu items do not appear |
| `ui.toast` | Low | Show messages, which include the mod's name | The call throws an error |
| `ui.dialog` | Low | Open a window after the user tapped its menu item or button, with the mod's name on it | The call throws an error |
| `ui.share` | Medium | After the user tapped its menu item or button, copy or share text, or ask the user to agree to opening a web page. It cannot read the clipboard | The call throws an error |
| `ui.background` | Low | Adjust or replace the dynamic background | No effect |
| `ui.effect` | Low | Draw visual effects on the player page and the cover | No effect |
| `ui.icon` | Low | Change the navigation bar icons and add a small ornament next to the home title | No effect |
| `ui.theme` | Low | Change the theme color | No effect |
| `ui.text` | High | Change interface text | No effect |

`ui.text` is high risk because changing "Cancel" to "Confirm" is also a text change. Nobody can change the text on the screens for managing mods, permissions, signing in and connecting AI tools (names starting with `mod_` or `mcp_`).

## What isolation cannot stop

Isolation does not solve everything. The app cannot stop the following, and the permission descriptions tell users so:

- The account and password that a user types into a mod's sign-in form are given to the mod. The mod can send them to the hosts in its manifest. That is exactly what signing in requires, and the app cannot tell good use from bad.
- A mod that has `player.read`, `library.read`, `search.modify`, `playback.modify`, `lists.modify`, `metadata.modify` or `downloads` and can also use the network can send the listening history, playlists and searches it sees to its hosts.
- A mod with `library.write` can remove songs from playlists. The history of a local playlist brings them back.
- A mod with `playback.modify` can play audio that does not match the song title.

So please ask only for the permissions you really use, and explain what they are for in `@description`.

## The safe template

Please start new mods from [safe-template.js](./examples/safe-template.js). It does not use the network, asks for only three low-risk permissions, and includes a few helper functions that you can keep as they are:

| Function | Problem it solves |
|---|---|
| `optional(action, fallback)` | When the user has not allowed a permission, skips that feature instead of failing the whole mod. Other errors are still thrown |
| `getJson(url, options)` | Treats a bad status code or content that is not JSON as a failure. URL parameters are removed from error messages, so that tokens do not end up in the log |
| `text(value, limit)` | Checks the type and length of server data before it is used |
| `query(values)` | Encodes each item when building a URL, so that `&` and `#` in a song title do not change the meaning of the request |

### Safe ways to handle common cases

**Ask before you change the user's playlists.** Before removing songs or replacing the queue, say in a `neri.ui.dialog` what will be changed, and go on only when it gives `true`. The tidy-up in [playlist-helper.js](./examples/playlist-helper.js) shows how.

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

Some services only support sending the username and password with every request (for example, Basic authentication in WebDAV). In that case `session` can only hold something derived from the password. Use `hint` to tell users to create a dedicated app password. See [webdav.js](./examples/webdav.js) for how this is written.

**Let the user enter the address of a self-hosted server.** Do not write `network *` to support self-hosted servers. Leave `@permission network` empty and add a field with `type: 'server'` to the sign-in form. The app then allows only the host and port that the user typed in.

**Do not print sensitive content.** Users can copy the log when they ask for help, and `console.log(session)` would include the credentials.

**Do not depend on anything that is not documented.** Names on `globalThis` that start with `__neri` are internal and can change at any time.

## Pre-release checklist

- [ ] `@id` starts with your own domain or username, does not clash with anyone else's, and does not start with `neri.`, which is reserved for the built-in mods. Do not change it after release, because a changed ID is a different mod
- [ ] Every permission is really used. With any one of them turned off, the mod still opens and the log shows no unexpected errors
- [ ] Every host is listed by name, with no `*`
- [ ] All addresses use https, except for self-hosted servers
- [ ] The script contains no keys, accounts or test server addresses of your own
- [ ] The top level of the script does not use the network or do slow computation
- [ ] There is a clear error message when the server returns an error, when it returns nothing, and when there is no network
- [ ] `@update` points to an https address that you control
- [ ] The code is not minified or obfuscated, or the source is published as well, so that others can see what it does
- [ ] You have gone through a full install on a phone that never had this mod

## Advice for users

- Download from the author's own page. Do not install files forwarded by others.
- Read the permissions and hosts carefully. If a lyrics mod asks for account sign-in, do not install it.
- If you are unsure about a permission, leave it unticked. You can turn it on later on the mod details page when you need it.
- To find out what a mod really does, tap **Source code** on the mod details page and read it. If edited code needs more permissions, you are asked to confirm again when you save.
- If a mod crashes the app, the next launch opens in Safe Mode. There you can disable all mods at once. Their data is kept.

If you find a way around these limits, please contact the maintainers privately first. Do not publish the details.
