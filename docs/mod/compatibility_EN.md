[English](./compatibility_EN.md) | [中文](./compatibility.md)

# Compatibility

## Why app updates rarely break mods

In many players, plugins break with every update. The reason is that they rewrite classes and methods inside the app, and can no longer find them once the internals change. NeriPlayer mods cannot reach the internals. They only use a fixed API, and when the internals change, adapting to that is the app's job.

These are the rules:

1. **Things are added, never changed.** The names, parameters and return values in API level 1 are fixed. New ones may be added later. Existing ones will not be removed, renamed or given a different meaning.
2. **A change in behavior means a new level.** If behavior has to change, level 2 will be introduced. Mods with `@neri 1` in the manifest keep running with level 1 behavior, and their authors do not have to change anything.
3. **Unknown content is not an error.** The data the app passes to mods will gain new fields. Please ignore the ones you do not know. The app also ignores extra fields that a mod returns.
4. **An interface change affects only that one place.** Text is replaced by the name of the text, and icons by the name of the position. If a version of the app removes one of them, only that one place stops working.
5. **Shader variables are provided as declared.** A shader gets the variables it declares, so adding new variables later does not affect old shaders.
6. **Automated tests guard all this.** The [list of public names](../../modules/mod/src/test/resources/api-level-1.txt) and [all examples](https://github.com/cwuom/NeriPlayer-Core/tree/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples) run in the real engine on every code change. A change that breaks them cannot be merged.

### What authors can do

- Use `neri.has('feature name')` to check whether a feature exists. Do not compare app version numbers:

  ```js
  if (neri.has('ui.effect')) neri.ui.effect('snow', { shader })
  ```

- Use the platform's own permanent ID as the song `id`. It is saved in the user's playlists and is passed back unchanged years later.
- Publish a new version when the platform's API changes. With `@update` in the manifest, users can update with one tap.
- Use only the names and fields described in the [developer guide](./guide_EN.md).

### When a mod can still stop working

- The platform behind a music source changes its API. The app cannot help here. The mod has to be updated.
- An interface text that the mod replaces is removed or gets different placeholders. That text goes back to the app's original.
- The manifest asks for a higher API level than the app supports. The app says at install time that it needs to be updated.

## On iPhone and iPad

The `.js` and ZIP mods made for Android can also be installed on iPhone and iPad, with the same interface and permissions. A few things differ:

- Changing the system volume has no effect, and m3u8 live streams do not play.
- Shared words such as Cancel, OK, and Delete cannot be replaced.
- Mods do not run while the app is not running.
- There is no mod editor on the device.

The full list is in the [iOS notes](../../ios/README.md#和安卓不一样的地方) (in Chinese).

## LX Music sources

The app comes with a mod called **LX Music sources**, which is on by default. Go to **Settings → Mods → LX Music sources**, tap **Import from a file** or **Import from a link**, and choose a custom source script made for LX Music (洛雪). It works without changes. The app itself does not come with any script.

The check is easy: a script without `@neri` in its opening comment is treated as a custom source for the mobile version of LX (API version 2.0.0). So choosing it with **From a file** on the mods page does the same thing, and it is placed under LX Music sources automatically.

The comment with `@name` does not have to come first. Some scripts start with extra code for old systems, and the app then looks further down for the comment that has the name. A script without any name gets one that starts with `user_api_`, as in LX.

Imported scripts are managed together by the LX Music sources mod. Turn the mod off and all scripts stop. Turn off its internet access and no script can use the network. Each script can also be turned on and off separately, and has its own log and editable source code.

### What is supported

| Item | Status |
|---|---|
| `lx.on('request')`, `musicUrl` | Supported |
| `lx.send('inited')`, `lx.send('updateAlert')` | Supported. The update notice is shown on the mod details page. Nothing is downloaded automatically |
| `lx.request` | Supports `body`, `form`, `formData`, `binary`, `timeout` and cancelling. Responses have everything the mobile version gives, plus `raw` and `bytes` from the desktop version |
| `crypto`, `buffer` and `zlib` in `lx.utils` | Supported |
| `lx.currentScriptInfo`, `lx.env`, `lx.version` | Supported. `env` is `mobile` |
| Fields of `musicInfo` | The same as in the mobile version, including the separate `hash` of each quality and `strMediaMid` and `albumMid` for QQ Music |
| Globals that desktop scripts often use | `URL`, `URLSearchParams`, `TextEncoder`, `TextDecoder`, `atob`, `btoa`, `queueMicrotask` and timers |
| `window`, `document` | Not present. Some scripts take them as a sign that they run in a web page |
| The `local` source, the `lyric` and `pic` actions | Not used |

### Finding songs in Explore

An LX script only does one thing: it takes the ID of a song and returns a stream address. It has no search and no playlists of its own, so the app finds the songs. After you import a script, Explore gets a new tab. It has the name of the script, or "LX Music sources" if there are several. Inside, the platforms your scripts support are listed as QQ Music, Kugou and NetEase. Type a keyword in the search field to find songs.

You can play, download and favorite these songs and add them to playlists. They are not tied to one script. If you switch to another script that supports the same platform, the songs in your playlists still play.

### How it works with NetEase songs

When a NetEase song is played and the original platform cannot play it, the app also asks the installed LX scripts:

1. If the script supports NetEase (`wy`), the app asks with the song ID directly.
2. If it supports QQ Music (`tx`) or Kugou (`kg`), the app first finds the same song on that platform by title, artist and duration, then asks. The match is remembered.
3. There is currently no search for Kuwo (`kw`) and Migu (`mg`), so they are not used.

By default, scripts are used only when the original platform cannot play the song. Turn on **Prefer LX Music sources** in LX Music sources to ask the scripts first. Quality starts at the level set by the user and goes down from there: Standard, High, Lossless and Hi-Res correspond to `128k`, `320k`, `flac` and `flac24bit`.

The servers behind scripts can be fast or slow. When there is no answer for one quality after 1.5 seconds, the app also asks for the next one and takes whichever usable address comes first. A quality that stays silent twice in a row goes to the end of the list for 10 minutes. With **Prefer LX Music sources**, the app waits at most 5 seconds and then plays NetEase's own address, so playback does not hang.

The label on the cover in the player shows the name of the script that supplies the sound.

### Differences from LX

- The app makes network requests on the script's behalf. LX scripts have no permission declarations, so the install page states that the script can reach any website. It still cannot reach this device or the local network.
- `eval` and `new Function` are not available. Scripts that depend on them to decrypt their own code can be imported but fail to run, and the log says `dynamic code execution is disabled in mods`.
- LX scripts are single files of at most 2 MB. Install them as they are, without a ZIP.

If you plan to maintain a source for a long time, we suggest writing it in the NeriPlayer format. It can have its own search, playlists, sign-in and Explore page, and its permissions are easier for users to trust.
