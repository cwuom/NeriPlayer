[English](./mod-system_EN.md) | [中文](./mod-system.md)

# Design of the mod system

This page is for maintainers. It covers the parts of the mod system, why they are split this way, which rules a change must not break, and what the system costs in measurements. To write a mod, see [docs/mod](../mod/README_EN.md). For the directory layout, see the [README of `:mod`](../../modules/mod/README.md).

The [technical article](../research/mod-system_EN.md#4-requests-after-a-skip-and-retries-after-process-exit) follows cancellation after a skip and retries when the isolated process exits.

## 1. Goals and trade-offs

A mod can add audio sources, rewrite lyrics, and change backgrounds and icons, and the app cannot review every one of them. Three principles follow from that, and the rest of the design follows from the principles:

1. **Every script is treated as hostile.** Security does not depend on the author's good will, nor on the process that runs the script staying uncompromised.
2. **People who do not use a mod pay nothing.** With no mods installed, with a mod installed but unused, and with a mod that has gone idle, there must be no extra process, thread or timer.
3. **The app can change freely and mods must keep working.** A mod sees a fixed interface and never an internal class.

The main choices:

| Question | Choice | Alternatives and why not |
|---|---|---|
| Language | JavaScript | LX Music sources are JavaScript, most people in the community can write it, and nothing has to be compiled. Lua and WASM either have no existing sources or are harder to start with |
| Engine | QuickJS-ng with our own JNI layer | A WebView costs tens of megabytes per instance and brings full network and storage access that would have to be switched off piece by piece. V8 adds more than ten megabytes. QuickJS takes 0.5 MB in the APK, creates an engine and runs the built-in scripts in about 2 ms, and has no input or output of its own |
| Where it runs | A separate `isolatedProcess` | The main process would be simplest, but one memory error in the engine would hand over all of the app's permissions. The isolated process has an identity without network or file access. Even if the engine is compromised, all it can do is send messages to the main process |
| How the interface changes | The mod supplies data and shaders, and the app draws them | If scripts drove the interface directly, every frame would cross processes. It could not be smooth, and any redesign of the app would break it |
| How behaviour changes | A few fixed hooks | Replacing arbitrary methods, as Xposed does, gives the most freedom. It also breaks on every app update, and nobody could state what a given mod is able to do |

## 2. Parts

```
Main process                                       Isolated process (no system permissions)
┌───────────────────────────────────────┐          ┌──────────────────────────────┐
│ Playback, lyrics, search, interface   │          │ ModSandboxService            │
│    │ reads a bit mask and returns     │          │   one ModIsolate per mod:    │
│    ▼ when nobody subscribed           │  Binder  │   own thread, engine, heap   │
│ ModHooks / ModAudio / ModAppearance   │ ───────▶ │      core.js  promises,timers│
│    ▼                                  │          │      neri.js  the neri object│
│ ModRuntime  sessions, timeouts, idle  │          │      lx.js    the lx object  │
│    ▲                                  │ ◀─────── │      the user's script       │
│ ModBroker   checks every request      │ requests │                              │
│    │                                  │          │ TurnWatchdog  kills a stuck  │
│    ▼                                  │          │               process        │
│ ModHttp / private data / player       │          └──────────────────────────────┘
└───────────────────────────────────────┘
```

| Part | Does | Does not |
|---|---|---|
| `ModManager` | The only entry point for the rest of the app: installing, switching, granting, reading settings | Interpret scripts |
| `ModRuntime` | Starts sessions on demand, waits for answers, cleans up after timeouts, idling and process death | Decide permissions |
| `ModBroker` | Receives requests from scripts, checks the permission and performs them | Cache grants |
| `ModTraces` | Records every call and request: who, on what, with which permission, how long, with what result | Record contents, take part in decisions or change results |
| `ModHooks` | The app side of hooks. Without subscribers it reads one bit mask | Switch threads or build arguments early |
| `ModAppearance` | Merges backgrounds, effects, icons and texts from all mods into one immutable value | Run scripts |
| `ModIsolate` | Runs one script in the isolated process | Know that permissions exist |

## 3. Key decisions

### Permissions are decided in one place

When a script calls `neri.http.fetch()`, the isolated process only tells the main process "mod A wants `http.fetch` with these arguments". `ModBroker` finds the installation record of the sender, reads the grants **as they are now**, and then acts or refuses. The isolated process makes no permission decision, because one made there would be worthless: whoever can rewrite the engine's memory can rewrite the decision too.

Revoking a permission cancels outstanding requests in the affected sessions. The host checks the operation table and current grants on each new request. After a user grants permission at a prompt, the host reads the state again in case the mod was disabled while it waited.

The main process keeps track of who is asking. Each session is bound to one mod ID when it is created, so a script cannot claim to be another mod.

### The main process makes the requests

`ModHttp` uses its own OkHttp client without cookies or any platform sign-in. There are three checks:

1. **Host.** Every request and every redirect is compared with the rules in the manifest.
2. **Address.** If a domain resolves to this device or the local network and the mod lacks `network.lan`, the request is refused. This stops `evil.example.com` from pointing at `192.168.1.1`.
3. **Certificate.** While a VPN is on, a proxy app may resolve public domains to virtual addresses in any private range, and an address check alone would block all normal requests. In that case a completed https handshake counts as having reached the public site, and plain http is still judged by its address. Without a VPN the certificate makes no difference, because devices at home can have valid certificates too.

Songs and covers are fetched by the app's own player and image loader, not by `ModHttp`. `ModMedia` recognises the addresses that came from a mod, applies the same three checks to every connection and redirect, and removes any sign-in details the app itself would add.

### The activity

The activity shows users what a mod really did, so it cannot depend on every feature reporting itself. There are only two ways between a script and the app: the app asks the script (`ModRuntime.invoke`, `emit`), and the script asks the app (`Session.request`). `ModTraces` sits at these two points, so new hooks and APIs are covered without extra code and cannot be forgotten. Streams and covers are loaded by the app itself and are recorded in `ModMedia`.

**An allowlist keeps secrets out.** `TraceSubject` knows a handful of fields: `url` (the host only), `song.title`, the `title` and `id` of playlists, `platform`, the number of songs, and switches. Nothing else is looked at, whatever its name, so a new API with a new sensitive argument is safe by default. Error texts are not trusted either. Common ones become codes, errors thrown by a script keep only their line number, and whatever looks like an address or a key is cut from the rest.

**It has to be small.** Each mod has two short lists: the latest 200 entries, and 60 that should last longer (changes, refusals, new sites, permission changes). They are created when there is something to record and freed when the mod is turned off. The same event within a minute only adds to a count and a total time, so word-by-word lyrics take one entry for a whole evening. When the longer-lasting list is full, the most frequent kind makes room first, so a mod cannot wash away a playlist change by running into refusals or by contacting many sites.

**Nothing is written during playback.** The file is written when the app goes to the background, a session ends or the mod is turned off, only if there is something new, and with 100 entries at most. While the page is open it compares two numbers every second and does nothing if they are unchanged. Once it is closed, nothing is listening.

Which call caused a request is told by the call number the script sends. Without a number, a request is attributed only if exactly one call is running. Otherwise the cause is left empty rather than guessed.

### Limits on the engine

| Limit | Value | How |
|---|---|---|
| Memory | 48 MiB per mod | A counting allocator makes allocations fail past the limit |
| Stack | 512 KiB | The thread has 1 MiB and the engine may use half, so overflow throws an exception instead of crashing |
| Each script evaluation at startup and the `started` dispatch | 8 seconds each | The engine's interrupt callback checks the time |
| Each regular message | 4 seconds | Same |
| Stuck inside one built-in function | 12 seconds | The interrupt callback only fires between bytecodes, and a few built-ins can run for a long time without returning. `TurnWatchdog` then ends the whole isolated process |

The first four only affect the mod itself. The last one takes other running mods with it, and they start again the next time they are needed. Three faults such as timeouts or memory exhaustion in ten minutes disable a mod. Ordinary script exceptions do not count. A dialog says so, and its page shows why.

When the isolated process itself crashes, because of a bug in the engine or a script that exploits one, it cannot say who did it. So the two processes share a small piece of memory with one byte per mod: 1 while it runs code, 0 when it stops (`TurnBoard`). The main process can still read it after the other one is gone, and records the failure when exactly one mod was running; with several, nobody is blamed this time. When the process is ended on purpose because a mod got stuck, that mod has already been reported, so the memory is cleared first. This costs two extra bytes written per turn.

`eval` and `new Function` are removed when the engine is created, and `import` only finds files of the same package, so what a user sees at installation is all the code that will ever run.

### Mods made of several files

[Mods made of several files](../mod/packages_EN.md) describes how they are written, the code is in `pack`. The idea is that checks, memory and start time must not get worse because more can be installed:

- **Nothing is unpacked to the disk.** The ZIP from the user is read once in memory. When all paths, kinds and sizes are fine, the app writes a new ZIP and keeps that one. A path is never more than a name, so nothing can be "unpacked somewhere else", and nothing odd about the original archive is kept.
- **Digests come in two layers.** Every file has a SHA-256 in the `.index` of the package, and the digest of that table is in the installation record. A start only checks the table and the files it needs, without reading every picture. Names that begin with a dot are skipped at installation, so a mod cannot bring an `.index` of its own.
- **Only code and short texts go to the isolated process.** They travel with the start message, and `import` takes them from memory there without asking back. Pictures and large data stay in the main process until `neri.assets` asks for them, within its limits.
- **Pictures on screen do not pass through the script.** A page says `assets/cover.webp`, the app turns it into an address that only means something inside the app, and `ModMedia` reads the file from the package when the picture is loaded. The address holds the digest of the content, so an update never shows the old picture.
- **The engine uses standard ES modules.** When a file is not found, the error says whether an extension is missing or the case is wrong. Single scripts still run as plain scripts and behave exactly as before.

### Trial runs for shaders

Shaders for backgrounds and effects can only be drawn in the main process, outside the reach of the sandbox. A broken shader can crash the graphics driver and the app with it. Before an effect is shown for the first time, `EffectLedger` writes "on trial" to disk and crosses it out once the effect has run steadily for a while. If the app disappears in between, the note is still there at the next launch and that effect stays off. Everything else in the mod keeps working.

Shaders are drawn on an off-screen canvas of reduced size and scaled up: at most 540 pixels on the long side for backgrounds and 900 for effects. The canvas size decides the work for the graphics chip, so a sharper screen does not make it slower. When frames keep dropping, the app lowers the detail, then the frame rate, and finally stops the effect.

### Finding the mod behind a crash

A failing script cannot reach the app. Only three things of a mod live in the app's own process: shaders, the sound chain and the content of mod pages. `ModCrashWatch` remembers which mods are using them, and does nothing without mods.

| What the crash looks like | Verdict |
|---|---|
| An exception while measuring or drawing the content of one mod | It is that mod. `Modifier.modContent` wraps every piece of content, notes the name when an exception passes and throws it on unchanged |
| A native crash whose report says the sound chain was at work | It is that mod if only one has used sound effects since the app was opened. With several, all of them are suspects, because nothing here knows when a replaced chain really stops. The crash handler writes this line, based on the thread the chain runs on |
| A native crash on the system's render thread while a shader is on trial | It is that mod if no other mod has a shader in use. Otherwise all of them are suspects |
| A native crash on the threads that compile shaders | Only suspects. A lot of other work runs there |
| Any other crash on the main thread while mod content is there | Only suspects. Running out of memory counts here too: whoever failed to get memory last is not necessarily the one using it |

At the next launch, `ModCrashRecovery` reads these notes before the mod system starts. If the mod is known, it is marked `ModHalt.Crashed`, the app starts normally and a dialog explains it. If there are only suspects, the app opens in safe mode, names them and lets the user decide. A mod that only happened to be at work stays a suspect however often that happens, because mods must not answer for the app's own faults. Freezes (ANR) are not blamed on mods, because the notes of that moment do not show the cause.

If the crash log could not be written, there is no report and no safe mode. The notes that `ModCrashWatch` wrote at the moment of the crash still name the mod. Once the mod is known, its name is saved before it is turned off, so safe mode can still list it when a full disk prevented that, even when the name could not be written either.

The app only starts normally if at least one running mod was turned off. The number of mods is finite, so the app cannot crash and restart forever. If it still crashes afterwards, it opens in safe mode.

All of this is inference. Safe mode, the dialog and the page of the mod say "most likely", and the user can turn the mod on again at any time.

Notes about shaders and sound are written to disk while the app runs, because nothing can be written during a native crash. They only change when an effect is switched on or off. Records above 64 KB are not read, so a broken one cannot slow down the start. What is on screen changes with every scroll, so it stays in memory and the exception handler writes it at the moment of the crash.

### Icons and text

`neri.ui.icon` takes SVG paths, not images. Nothing has to be decoded, no image memory is used, scaling does not blur, and there is no image decoder to exploit. Places have fixed names such as `nav.home` that do not depend on how the interface is built.

`neri.ui.text` replaces string resources. The texts of the mod management and permission pages (names starting with `mod_`) are excluded. Otherwise a mod could turn "can reach any website" into "safe".

### Appearance by date

If a festival mod decided the date itself, its script would have to run on every launch of the app. `neri.ui.schedule` lets a mod hand over all dates and their looks at once. The app stores them in its index and afterwards only compares dates. With the festival mod switched on, an ordinary launch does not start the isolated process.

### Taking over Home

Home is the first thing people see in the app. A mod may only replace it when the user can always come back, and a broken mod must not break Home:

- **Who has Home depends on the list of mods alone.** `ModHomes.owner` works it out from the start every time. Once a mod is off, uninstalled, stopped or without the permission it no longer owns Home, and there is no state to undo. When the user goes back, that is stored as `homeTurn = -1`, and no further call of the mod gets it back in line.
- **The app's own Home does not run behind it.** `HomeStage` only composes the one whose turn it is, and `HomeStageState.pause` stops the feeds of a `HomeViewModel` that is still in memory, as if there were no network.
- **Draw first, wait later.** `openHome` keeps the last picture of the page next to the data of the mod. The next time the app opens it draws that first, the script and the network come after it. While the list of mods is not read yet, Home stays empty for at most 0.8 seconds instead of drawing one Home and then the other.
- **No flash when a new version is saved.** Between saving new source and the script declaring itself again the snapshot is empty. Only in this case does `homeOwners` wait for a second. Turning a mod off or taking the permission away works at once.
- **The app draws the way back.** The icon of the mod in the title bar, the buttons after a failed load and the text in Settings use the app's own words. A mod can neither change nor remove them.
- **Arranging cannot empty Home either.** `ModHomes.arrange` picks from the parts that the user has turned on. When a mod would hide all of them, none is hidden.

### Handing songs out and taking them back

A mod can read the queue and the playlists, and hand songs back to be played or put into a playlist. `ModSongBook` remembers every song it hands out, and gives only a digest for local files and the user's own servers. When a song comes back, the original is looked up by that ID. A mod therefore never sees a file path, and changing the fields of a returned song cannot make the app open another file. Songs known only by a platform ID are put together again by the app, and their cover is accepted only from the image servers of that platform or from hosts the mod may already reach. Otherwise the address of a cover would be enough to leak what is played.

### Clips, refusals and retries

Songs of a mod source rely on the same mechanisms as the built-in platforms. There is no second copy:

- **Three kinds of failure**. When the mod gives a reason (`ModSongRefusedException`) nothing is tried again. A failed or dropped connection (`ModNetworkException`) gets as many tries as a built-in platform. A timeout or an error in the script gets one more try, so that no song hangs for long.
- **The app knows nothing about memberships**. The reason is a word of the mod that is passed on as it is. Only `login` leads the user to the sign-in. The mod writes the text and the button, and the button only leads where the mod may go anyway.
- **A clip is another file**. It has a cache key of its own, ending in `~preview`, so it is never cached, downloaded or shared on the local network as the song.
- **Own quality levels have own keys**. They consist of `mod:` and the id the mod chose and never mix with the levels of a platform. Sources without names of their own follow the app's setting as before, and no choices are added to the interface.
- **A bad address only goes back to the mod that gave it**. `GivenUrls` remembers the latest ones, so a mod never sees an address from elsewhere. When a server refuses an address, one playback asks for a new one only once, and the count starts again when sound has really come out.
- **A mod is not closed for being idle while its song is playing or comes next**. Otherwise it would have to start again to renew an address.

### Dialogs wait for the user

`ModAttention` keeps track of which mod the user has just tapped. Dialogs, writing to the clipboard, sharing and opening pages all ask it first and are refused without a tap. Done in the background, these are interruptions or tricks. After a tap on a menu item, they are ordinary features. Closing a dialog counts as not wanting to go on and ends it at once.

### Inside the app's own pages

Cards, buttons and menu items must not slow down the pages of the app, and people without mods must not pay for them:

- **Without a mod that needs it there is nothing.** `LocalModMenu` is null then, every row of a list is a plain `clickable`, nothing listens to the list of mods and no layout is added.
- **What to show comes from the snapshot alone**, no script starts. The script runs once a card is drawn. `ModCardDesk` keeps its page, so scrolling away and back does not ask again, and only 4 cards out of sight are kept.
- **A card is 0 high until it is ready**, and also when it fails or has nothing to show. Its content is shortened and at most 480 dp high, the rest is on the whole page.
- **The space of the player belongs to the app.** Cards are in the More menu, and `player.top` is drawn only when there is one more slot, worked out from the size of the buttons, not by clipping.
- **`ModSubjects` alone writes which one it is about.** Albums and artists on the phone and everything on a music server become a digest. Cover addresses with sign-in data and the id of Bilibili's Watch Later are never handed out.

### Sign-ins of mods and their renewal

`ModAccounts` keeps the `session` of every mod, encrypted with the system keystore. The screens and the snapshots only hold the account name and its state. When a script meets credentials that are no longer valid, it throws `neri.account.expired()`. The renewal itself is arranged by `neri.js` in the isolated process: only one runs at a time, and afterwards the interrupted function runs again. `create`, `add` and `remove` of a source do not run again. The call that broke off may already have written a part, so it fails with `account-renewed` and the user taps once more. When the main process stores the new `session`, it checks which sign-in it was renewed from. If the user has signed out or switched accounts in the meantime, it is dropped, so an old account cannot come back.

Signing in on a web page uses `ModWebLoginActivity`, which runs in its own process, `:mod_web_login`. The cookies of a `WebView` are shared by the whole process. Next to the platform sign-ins of the app they would see each other, and only a separate process can be cleared without side effects. The cookies returned to the mod are picked by the hosts written out in the manifest.

### Accounts of the built-in platforms

`AccountLibrary` in `:platform` gives the playlists, the search and the changes of the three platforms one common shape. In front of it, `PlatformOperations` checks permissions, amounts and which platform a song belongs to. The rules live on the app's side, so a script cannot get around them:

- Changes are made one at a time and never sent again. Without an answer nobody knows whether the platform made the change, and sending it again could add a song twice. The script should read again and then decide.
- Removing songs and taking back likes cannot be undone. So `ModAttention` is asked first whether the user has just tapped the mod, and then the app opens its own dialog. The playlist has to be the user's own and every song has to be in it. The titles and the playlist name in the dialog are read from the account again, not taken from the script.
- A run started by an AI tool cannot write. `ModAttention.requirePerson` refuses before anything is done, also for writes in scheduled tasks and hooks.
- Each mod can make up to 6000 lookups and 4000 changes an hour. `ModAllowance` counts them, and what was used comes back over time. A script that does not stop cannot slow down other mods, and the platform is less likely to take the user's account for a robot.
- The clients put what the platform answered into their error messages, and that may contain account details. So `accountRequest` keeps only the part up to the status code.
- Every change is written to the log of the mod, also one that was not finished.

When the local favorites sync both ways with NetEase, removing a favorite takes back the like in the account. So `SongOperations` first uses `ModLibrary.syncedRemoval` to find the songs this affects and then shows the same dialog.

Adding songs to a playlist of a mod's source takes another path: `ModPlaylistEdits` first looks for the same song with the search of that source, and hands only sure matches to `add` of the script.

What users do with the content of a mod platform, such as saving, comments, links, radio and reporting plays, lives in the package `mod.source`, and the interface reaches it through `AppMods.sources`. All of it goes through `SourceCalls`: without the source permission, the method or a sign-in, the script is not even woken up. `ModTarget` says which song, playlist, album or artist is meant.

- `ModLikes` syncs liked songs in both directions. As with NetEase favorites, only a song that both sides have seen can be taken back. Until the user turns on the `ModSync` switch of a source, it neither reads the favorites nor follows playback.
- Saving changes the app first, then `ModCollections` tells the platform. Nothing is lost when the platform refuses.
- `ModLinks` hands a mod only links to the sites in `linkHosts`. Sites of built-in platforms, `*` and addresses with a password are out.
- Methods that write to the account are called once. `ONCE` in `source.js` lists those that must not run again even after a renewal.

### Scheduled tasks

`ModTasks` keeps time only while the app is open. It asks for no background permission and never wakes the device. When no mod registers a task, it does nothing. The time of the last run is kept in a file and written before a run starts, so closing the app halfway does not make the task start over on every launch. The tasks of one mod run one after another, so they never change the same data at once, and one that is still running or waiting when it is due again is not queued twice. Different mods do not wait for each other, and a slow one does not hold up the rest.

### Asked for when needed

When a permission is off, `ModBroker` asks `ModQuestions` whether the user may be asked, and only then lets the call through or refuses it. The answer depends on `ModCaller`, a coroutine context element that exists only when the user tapped a menu item or button or opened a page of the source, and that follows the requests of that call. Hooks, events, scheduled tasks, stream addresses and runs started by AI tools have none. Playback therefore never waits for a dialog, and a mod left alone cannot make one appear. If the user agrees only after that call has timed out or was given up, the permission is turned on but the request itself is no longer carried out. How often the user was asked and whether they want no more questions is kept with the installation, so an update does not reset it.

`ModDialogReader` checks every part of a dialog before the screen gets it. Counts, text lengths, icon paths and image addresses are limited, and anything it does not know is an error. The screen only draws what was checked, and the app always adds the mod's name and a button to close. Progress dialogs take the same way. `ProgressOperations` answers an update only after 80 milliseconds and the script merges what comes in between, so thousands of updates in a loop do not slow the app down. The dialog closes by itself when the tapped action ends, when the mod stops, or after a minute without an update.

`ModAskDesk` decides whose turn it is: one question at a time, in the order they came. A dialog with blocks has buttons, and tapping one may lead to another question. It could never be asked if it had to wait for the dialog to close, so further questions of the same mod appear on top of it.

The user has to recognise a permission question at a glance. A mod can copy its title, its buttons and its content, but three things only the app can draw. The line "from the mod" below the title of every dialog does not scroll with the content, and no name is long enough to push it away. The permission question says "NeriPlayer is asking you this, not the mod". And no snackbar is shown while it is open, so the words of the app never mix with those of a mod.

### How the editor stays smooth

Tokens, completion, checks and the outline are worked out on a background thread and carry a revision number. The screen only accepts results that match the current text. Colors are applied only to the few dozen lines on screen, so each keystroke costs the same in a file of six thousand lines as in one of sixty. Icons, starting points and the API reference ship with the app and are read when they are first needed.

### Working with an AI on a computer

The `mod_*` tools are part of the MCP service the app already has and are off by default. They use the same entry points as the screens: installing needs the user's consent on the phone, a code update cannot widen the permissions, and they reach only mods written by the AI or handed to it by the user.

## 4. One call from start to end

Example: a NetEase song cannot be played and an LX script supplies the address.

1. The player ends up without an address and calls `ModAudio.replace`. If there is no usable script and no mod has registered `playback.resolve`, it stops here. This step only reads memory.
2. `LxAudio` lists every way to ask (script × platform × quality), with the song's own platform and the wanted quality first. When the first one is silent for 1.5 seconds, the next one is asked as well. Once there is an answer, the rest are cancelled. A second request for a song that is already being looked up waits for the same result.
3. `ModRuntime` looks for a running session of the script. If there is none, it reads the script, verifies its SHA-256, binds the isolated process and sends the start message.
4. The isolated process creates an engine and runs `core.js`, `web.js`, `lx.js` and the user's script in that order. For regular mods the engine loads `core.js`, `web.js`, `pages.js`, `surfaces.js`, `source.js` and `neri.js` before running the user’s script.
5. The main process sends `lx.request` with the song. When the script needs the network, the request goes back to the main process, passes `ModBroker` and is sent by `ModHttp`.
6. The script returns an address. The main process checks that its host is within the granted range and passes it to the player.
7. When the script has not been used for a while, its session closes: normally after 2 minutes, and after 10 minutes when LX sources are preferred, so that it does not restart between songs. When no session is left, the isolated process ends as well.

A failure at any step means "this mod has no answer". The player asks the next source, so a broken mod does not add a new way for playback to fail.

## 5. What protects mods from updates

- Public names are listed in [`api-level-1.txt`](../../modules/mod/src/test/resources/api-level-1.txt). `ModApiSurfaceTest` compares the list with what the engine actually offers and fails if any name is missing.
- [The example mods](https://github.com/cwuom/NeriPlayer-Core/tree/main/mod/examples) and all bundled mods run on the real engine in the tests of `:mod`. The tests compile the same C code for the computer. They do not simulate it.
- A change in behaviour needs API level 2. `@neri` in the manifest decides which level a mod gets.

## 6. Measured cost

Measured on 22 December 2026. The app figures come from the benchmark build with code shrinking (arm64) on an Android 15 emulator with a 1344×2992 screen at 60 Hz. The engine figures come from the same C code compiled for the computer and run on the development Mac. Neither is a phone. Use these numbers to compare "with mods" and "without mods", not as absolute values for a device.

**Package size and memory**

| Item | Result |
|---|---|
| Native library `libneri_mod.so` | 1.2 MB unpacked, 0.54 MB inside the APK |
| Processes with default settings | The main process only. The isolated process is not started until a mod is needed |
| Isolated process while Festivals, Snowfall and Aurora all run | 16 MB (PSS) |
| Isolated process when idle | Exits by itself about 2 minutes 20 seconds after the last use (the limit is 2 minutes, or 10 minutes for mods that subscribe to events and preferred LX scripts) |

**Startup**

14 pairs of cold starts on the same emulator, alternating between eight mods on and all of them off. The median main-thread CPU time was 2.96 s with mods and 3.06 s without. The median paired difference was −0.23 s, with quartiles at −0.39 s and +0.12 s, so no slowdown could be measured. This comparison used the debug build, the only one where the mod index can be swapped before every start, while the computer was compiling other projects. The absolute values are therefore high, and differences below 0.1 s cannot be resolved. On an idle computer, the benchmark build with three mods on started in 0.48–0.59 s (5 runs).

**Animation on the player page**

Each case stayed on the player page for 8 seconds, three times:

| Background and effects | Frames in 8 s | Janky frames | CPU use of the whole app |
|---|---|---|---|
| The app's own fluid background | 392–457 | 1.8%–10.2% | 27%–45% |
| Aurora | 464–479 | 1.3%–1.9% | 33%–45% |
| Aurora and Snowfall | 435–483 | 0%–4.4% | 18%–44% |

One core counts as 100%. The differences between the rows are smaller than the spread within each row, so these two mods are no heavier than the built-in background. They have not been measured on low-end or mid-range phones. There the app relies on the reduced canvas size, the lower frame rate and the automatic stop described in section 3.

**Scripts**

| Item | Result |
|---|---|
| Checking a hook that no mod subscribed to | 2.4 nanoseconds |
| One call that rewrites lyrics (60 lines, mod already running) | Median 0.09 ms, 90% within 0.20 ms |
| The same call when the engine has to be created and all built-in scripts run first | Median 2.2 ms, 90% within 4.0 ms |

The last two were measured within one process. They do not include starting the isolated process or sending messages between processes.

**The activity**

| Item | Result |
|---|---|
| A repeated event, such as word-by-word lyrics, that only adds to a count | 0.14 microseconds each |
| One network request, including reading the host from its address | About 4 microseconds each |
| One mod with both lists full | About 27 KB |
| No mod running | 0 |

Measured on 23 December by `TraceCostTest` on the Java virtual machine of a Windows desktop PC. A phone is several times slower, so read these as an order of magnitude: next to a call between processes, the cost does not matter.

## 7. Checklist for changes

- New permission: `ModPermission`, `ModPermissionText`, the permission table in the [security notes](../mod/security_EN.md), `neri-mod.d.ts`.
- New script function: `neri.js`, `FEATURES`, `api-level-1.txt`, `neri-mod.d.ts`, the [developer guide](../mod/guide_EN.md), and an example that uses it.
- New argument that names what is being acted on: if it should appear in the activity, add it to the allowlist in `TraceSubject`, and make sure that it can never be something the user typed.
- New hook: register it in `ModHook` first. The call site must ask `isActive` before it builds any arguments.
- Parse everything that comes from the isolated process as untrusted data, with upper limits on length, count and type.
- Do not add permission checks to the isolated process, and do not pass the user's sign-in details to it.
