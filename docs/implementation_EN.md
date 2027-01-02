# Implementation Notes

This document continues from [README_EN.md](../README_EN.md) and covers build versions, module boundaries and key implementation paths.

- Installation, capability boundaries and privacy: see the README.
- Extension paths, tests and submission rules: see [CONTRIBUTING_EN.md](../CONTRIBUTING_EN.md).

## Build and versions

| Item | Version |
| :--- | :--- |
| `compileSdk` / `targetSdk` / `minSdk` | `37.1` / `36` / `28` |
| Java / Kotlin JVM | 17 |
| Kotlin / KSP | `2.5.0` / `2.3.16` |
| AGP / Gradle | `9.5.3` / `9.9.4` |
| NDK | `27.0.12077973` |
| CMake | `3.22.1`, set by the Android build script |

- Version name format: `<git_short_hash>.<MMddHHmm>`.
- Release APK filename: `NeriPlayer-<versionName>[-abi].apk`.
- The default Release APK contains `arm64-v8a` only. Add `-PbuildAllReleaseAbis=true` for multi-ABI output.

`.github/workflows/android_native_ci.yml` runs on native changes:

- Three host CTest profiles: Release + `-Werror`, ASan + UBSan, and TSan.
- Separate compilation for four Android ABIs: `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`.

## Module layout

The project owns 16 Android libraries, organized by business domain and registered in [gradle/owned-modules.txt](../gradle/owned-modules.txt).

- Top-level domains live under `modules/<domain>`.
- Playback and downloads are each split into a rules build (`logic`) and a runtime build (`runtime`).
- Remote music, lyric and metadata sources live in `:platform`, where `api` holds the internal request-protocol layer.
- Public capability contracts are expressed through models and host interfaces.

| Module | Responsibility |
| --- | --- |
| [`:common`](../modules/common/README.md) | Utilities, logging, shared text/icons, locale support, and test fixtures. |
| [`:network`](../modules/network/README.md) | HTTP, Range handling, network parsing, and Web login infrastructure. |
| [`:model`](../modules/model/README.md) | Business models, enums, and cross-module state contracts, with no project implementation dependencies. |
| [`:database`](../modules/database/README.md) | Room database, entities, DAOs, historical schemas, and upgrades. |
| [`:native`](../modules/native/README.md) | Native crash handling, DSP effects, USB protocols and PCM calculations, exclusive transport, and third-party libusb; builds and packages `lib_neri.so`. |
| [`:playback:logic`](../modules/playback/logic/README.md) | Policy decisions, runtime coordinators, PCM/audio processing, and queue rules, with package-level isolation. |
| [`:playback:runtime`](../modules/playback/runtime/README.md) | Media3 engine, service, source resolution, USB output, DLNA / UPnP casting, effects, floating/Bluetooth lyrics, and host integration. |
| [`:download:logic`](../modules/download/logic/README.md) | Admission, state transitions, retries, scheduling, permits, ownership, commit rules, and metadata codecs. |
| [`:download:runtime`](../modules/download/runtime/README.md) | Execution, Room queues, managed files, migration/recovery, Workers, and JobService. |
| [`:lyrics`](../modules/lyrics/README.md) | LRC/YRC/TTML parsing, transforms, timelines, translation alignment, time offsets, and Lyricon/SuperLyric output coordination. |
| [`:platform`](../modules/platform/README.md) | Protocols, accounts, caches and business services for Bilibili, NetEase, YouTube and Subsonic music server (preview; not sufficiently tested), plus comments, lyric sources, metadata search, matching, and fallback. |
| [`:local`](../modules/local/README.md) | Settings, local media/playlists, history/statistics, backups, traffic, storage accounting, scans, cleanup, and Android sync host adapters. |
| [`:ltwlan`](../modules/ltwlan/README.md) | LAN rooms, BeatSync timing, discovery, permissions, and device media volume. |
| [`:mod`](../modules/mod/README.md) | Mods: manifests and permissions, the script engine in an isolated process, request and data broker, LX source support, bundled mods. |
| [`:sync`](../modules/sync/README.md) | GitHub/WebDAV transport, encrypted credential state, sessions, compatible codecs, merges, concurrency protection, and Worker policies. |
| [`:listentogether`](../modules/listentogether/README.md) | Protocol, HTTP/WebSocket transport, identity rules, sessions, reconnects, controls, and playback synchronization. |

These build units are not counted among the 16 owned libraries:

- `:app`: Android entry points, Compose screens and cross-domain assembly.
- `:ksp-annotations` / `:ksp-processor`: settings metadata generation.
- `:accompanist-lyrics-core` / `:accompanist-lyrics-ui`: upstream lyric modules.
- `:hidden-api`: compile-only API stubs for the playback runtime, not packaged in the app.
- `build-logic`: build tooling.
- `np-submodule/NeriPlayer-Core`: the C++ code, mod scripts, protocol and test vectors shared with iOS and the desktop app, see [NeriPlayer-Core](https://github.com/cwuom/NeriPlayer-Core).
- `np-submodule/NeriPlayer-LTW`: the Listen Together Cloudflare Workers server.
- `np-submodule/miuix`: vendored upstream source and docs, outside the app build graph.

### Dependency rules

Dependencies follow responsibilities, not directory categories.

- `:model` has no project implementation dependencies, and `:common` has no business-domain dependencies.
- Database, storage calculations, lyric parsing, and playback/download rules do not depend on repositories or Android runtime implementations.
- Repositories inside `:platform` consume their own protocols. APIs do not read account repositories, Room, or player state, and each platform keeps its package dependency boundary.
- `:local` consumes the database and domain services. Account, credential-refresh, and storage capabilities are injected through narrow interfaces.
- No library depends on app, and the dependency graph is acyclic.

Playback policy and lyrics boundaries:

- Policy has nine leaf packages: `audio`, `command`, `offload`, `pending`, `progress`, `service`, `skip`, `storage` and `wake`. It does not reference runtime, audio or queue implementations.
- USB policy lives in `:playback:runtime`.
- `:platform` depends on and exports the parsing capabilities of `:lyrics`. `:lyrics` does not depend on platform.
- Lyric source repositories, matching and fallback live in platform.
- The lyrics library owns the Lyricon SDK, position feeds and asynchronous request generations.
- Playback supplies lyrics, preference snapshots and lifecycle inputs through a narrow loading port.

### Contracts and directory ownership

- Shared contracts live in `modules/model`, using packages such as `data.model.<business>`.
- Screen-local state stays with the UI, Room entities with the database, and private algorithm records with their implementation.
- Module directories and Kotlin packages express different scopes. Packages match their internal source directories.
- When renaming classes, check the actual save and read paths.
- Persisted Worker tasks, JNI exports and Android component entry points keep compatible names.
- Fields, storage keys and historical schemas do not change with directory reorganization.

Resource ownership:

- Each module owns its tests, resources and consumer R8 rules. Host integration tests stay in app.
- `:local` owns Room business mappings and local repository orchestration. Platform cache adapters belong to `:platform`.
- Historical schemas live in `modules/database/schemas`.
- Settings KSP runs in `:local`. Compose settings rendering lives in [app settings screens](../app/src/main/java/moe/ouom/neriplayer/ui/screen/tab/settings/).
- App has no production `data` directory. Download upgrades and dependency assembly live in `core/startup/legacy` and `core/integration`.

### Quality gates

`./gradlew verifyModularization` covers module structure, budgets, maintainability scores, JVM tests, combined CRAP, domain dependencies, lint and build logic tests.

PR checks also look for weaker gates or tests and run tests against both versions when suitable unit tests are available. See [Quality gates and NeriGuard](./research/test-integrity_EN.md#2-structure) for triggers, worked examples and reports.

`:native` participates in registration, structural checks and lint. This pure-native module produces no JaCoCo data. Native host tests and the four-ABI build run through the independent CI and module tasks described in the [:native README](../modules/native/README.md).

Each module README lists focused tasks, for example:

```bash
./gradlew :platform:verifyCrap :platform:verifyDomainDependencies :platform:lintDebug
./gradlew :lyrics:verifyCrap :lyrics:lintDebug
./gradlew :playback:logic:verifyCrap :playback:runtime:verifyCrap
./gradlew :sync:verifyCrap :sync:verifyDomainDependencies :sync:lintDebug
./gradlew :listentogether:verifyCrap :listentogether:verifyDomainDependencies :listentogether:lintDebug
python3 -B tools_pub/quality/module_boundaries.py
```

- Independent and aggregate gates share the same scope and threshold. A checked method with a CRAP score above 9 fails.
- Library source files stay below 2000 lines, with at most 16 direct Kotlin/Java files per production directory.
- App packages the FFmpeg AAR. `lib_neri.so` comes from the `:native` AAR and is packaged with app.
- [`tools_pub/ffmpeg-android`](../tools_pub/ffmpeg-android/README_EN.md) rebuilds the native library inside the FFmpeg AAR.
- `:playback:runtime` owns the playback service and Kotlin implementation. App assembles them through `core/di/player`, `core/di/ltw` and similar interfaces.

For extension rules, see the [contribution guide](../CONTRIBUTING_EN.md#project-layout) and the [quality guide](../tools_pub/quality/README_EN.md).

## Entry point and navigation

### App entry points

- `MainActivity` is the main UI entry point; the manifest registers its subclass `AppHostActivity`. Launcher icons come from a set of activity-aliases, one per icon, with only one enabled at a time.
- It handles startup, notification permission, external audio imports, USB attach events and `neriplayer://listen-together/join` links.
- Web sign-in uses separate Activities.
- The Bluetooth validation entry covers car capability validation, and `CarMediaBrowserService` covers library browsing.
- `LauncherShortcuts` maps app-icon shortcuts to continue playback, Explore, Library and shuffle favorites.
- Shortcuts go only to a main tab or the playback service entry, using normal navigation state recovery.

### Safe Mode

If the previous launch ended with a JVM/native crash or system ANR, the app enters `Safe Mode` first. It offers:

- Log preview and export
- Configuration export
- Sign-in reset
- Settings reset
- Return to normal startup

### Main navigation

- The main UI is **Compose NavHost + dynamic bottom bar**. The primary tabs are `Home / Explore / Library / Settings`.
- `Home` appears according to Home card availability. `Debug` appears only after developer mode is enabled.
- Turning off Bilibili music in Home and library hides music charts and popular videos on Home and stops loading both sections. The setting persists across restarts.
- `MainTabLayerHost` keeps outgoing and incoming main-tab scenes. Each scene owns its saved state and advanced-glass owner, and a reversed switch continues from the current progress.
- Tab transitions: tablets use centered scale plus fade, phones use horizontal translation.
- Detail pages open with the background slightly recessed and the foreground rising from below. With Coherent feedback on, background and detail move together.
- `Library` uses paged navigation for Local, Favorites, Music Server (preview), NetEase, YouTube Music and Bilibili, with Recent Plays and Playback Stats entries.
- The YouTube Music entry can be disabled in Settings.
- Local Library and Favorites have secondary categories:

| Page | Categories |
| :--- | :--- |
| Local Library | Playlists / Artists / Albums / Folders |
| Favorites | Playlists / Artists / Hot |
| NetEase | Playlists / Albums (cloud entry when signed in) |

- `LocalArtistDetailScreen` serves local artist pages with play-all, multi-select, playlist export and batch downloads for online songs.
- `NeteaseArtistDetailScreen` serves NetEase artist pages with song/album paging and follow state.

### Now Playing

- `Now Playing` is a full-screen layer above main navigation, not a regular route.
- A `Mini Player` stays at the bottom and supports horizontal swipe to change tracks.
- Artwork stays square.
- Dragging the cover left or right changes songs. Both styles and mods share `CoverDeck`, and `CoverSongSwitch` decides which song comes next. In the cover style the buttons still fade the cover in place, in the classic vinyl style every change slides. Swiping left outside the cover opens the lyrics page.
- The depth of a song change comes from three places: `TurntableMotion` and `VinylMotion` are the tables for position, scale and angle; `CoverDepth` draws the side of the cover, its shading, the sheen and the parallax inside the picture; `CoverGrip` tilts the cover under the finger and moves the row back while it is dragged. They are only read in layers and while drawing, so dragging composes nothing again, and nothing extra is drawn at rest. None of them takes part when a mod sets `coverMotion`.
- A mod that takes the cover drag or defines its own song change motion wins. When a mod takes the left or right swipe on the cover, the app stops dragging it. The cover cannot be dragged in a room that does not allow changing songs.
- Sideways drags on the cover and on the page both use `detectSidewaysDrag`. It compares the two directions first; a gesture that goes further up or down than sideways is left alone, so pulling down to close and scrolling keep working. A finger that stood still before it was lifted is not a throw.
- `CoverDeck` goes by the place in the queue (`CoverQueue`), not only by the song, so the same song queued twice in a row is two covers. The queue decides which song comes next, and a drag is dropped when the song changes from elsewhere meanwhile.
- `NowPlayingCoverShelf` prepares the covers on both sides, and the one that moves to the middle is used as it is. Phones with little memory keep only a 512 px copy of them at rest and load the sharp ones when a finger comes down. The label takes up 64 % of a record, so its cover is decoded at the size of the label.
- Opening Now Playing dismisses underlying input focus and the text selection menu.
- The classic vinyl style (`nowplaying_style` set to `vinyl`) lives in `ui/screen/nowplaying/vinyl`. The cover panel and both cover transitions are the usual ones: the cover is drawn on the round label of the record and turns upright on its way out.
- The record turns 18 degrees a second. It stands still while paused, dragged or in a transition, behind the full-screen cover, with system animations off and in Battery Saver. The record and its grooves are not redrawn when the label turns.
- Song and lyrics editing sheets arrange inputs and actions by available height. When a keyboard or large text reduces space, all actions stay reachable by scrolling.

### Tablet adaptation

- Now Playing, Lyrics, artist detail and Settings limit content width on tablets and adjust the bottom action area.
- Landscape uses a left navigation rail, and portrait uses bottom navigation.
- The rail shows a label only for the selected item, and its option group is vertically centered.
- The system navigation bar stays visible by default. The main window and dialogs hide it only in landscape when the user enables “Hide system navigation bar in landscape” on this device, the smallest width is at least 600 dp, and safe mode is off. Car mode and devices that declare the automotive feature always keep the bar visible. Settings backups omit this preference.
- The tablet mini player adds previous and next buttons. Narrow windows keep only play/pause and swipe.
- Portrait Now Playing limits artwork and control widths to leave room for lyrics.
- The portrait Lyrics page uses a centered reading pane and compact controls.
- The player overlay covers the rail during transitions, keeping the underlying page width and blurred background stable.
- Without manual settings, controls sit at the bottom with a progress bar. Lyrics and translations default to 125% and 115% of phone sizes.
- Tablets follow system rotation.
- Landscape Now Playing uses spacious two-pane layouts and always shows the full lyrics pane, without swipe switching of lyric styles.
- Quality, playback speed, codec, and audio spec (bit depth, sample rate, bitrate) share one row below the progress bar, each following its own setting.

### Three interfaces

- `rememberAppInterface()` decides which one is drawn: phone and tablet (`ui/screen`), TV (`ui/tv`), or car (`ui/car`). `ui/AppBigScreenHost.kt` connects TV and car to the root of the app. "Interface" in the settings can fix one of them. The choice describes this device only and is left out of sync and backups.
- Auto first looks at the TV mode, Leanback, and automotive features reported by the system. Many boxes and aftermarket head units report an ordinary tablet, so the hardware decides next: no touchscreen means a TV; a touchscreen mounted sideways without a battery means a car. Computers and ChromeOS are neither.
- The code lives in three folders, so a change to one interface cannot reach the other:

  | Folder | Contents |
  | --- | --- |
  | `ui/bigscreen` | Pages and controls shared by TV and car: Home, Library, Search, Settings, mods, lyrics, seek bar, panels, focus, and keyboard |
  | `ui/tv` | TV only: canvas size, top bar, backdrop, the large block on Home, and the player page |
  | `ui/car` | Car only: canvas size, the fixed player, the tab bar, and driving mode (`ui/car/drive`) |

- `ui/tv` and `ui/car` never refer to each other, and `ui/bigscreen` refers to neither. The frames pass in what differs: `LocalBigSpace` gives the margins and the card size, and `homeHeader` of `BigPageContent` gives the block at the top of Home. `module_boundaries.py` checks this, so CI rejects a wrong reference.
- Both share nothing with the touch interface except the playback, account, download, and mod layers.

### TV interface

- The window is always laid out as 540dp high, whatever density the system reports, so 720p, 1080p, and 4K show the same amount of content. 4:3 and upright screens follow a minimum width instead. The interface is always dark and keeps clear of the edges a TV may cut off.
- Focus rules: moving Left or Right in the top bar switches the page. The row that takes the focus moves to the top as a whole (`BigSectionSpec`). While a panel is open, the arrow keys stay inside it, and closing it returns to the previous item (`BigFocusTrail`). When the focused control of a page disappears by itself, focus returns to that page (`BigPageEntry`).
- Back closes a panel, leaves a detail page, moves to the top bar, returns to Home, then exits.

### Car interface

- On a landscape screen the player always stays on the left. On square and upright screens it stays at the bottom. No button of the player is smaller than 56dp.
- `carDensity()` derives the size from the pixels of the screen and ignores the reported density. Aftermarket units report almost anything there, and buttons could end up twice as large on screens of the same size. The size depends on width and height alone, so one more pixel changes a button only a little.
- An aspect ratio of 1.2 decides whether the player goes to the left or to the bottom. `CarLayoutMemory` remembers the current layout and changes it only below 1.15 or above 1.25, so dragging a split screen does not make it flip back and forth. The player on the left is never narrower than its three playback buttons together.
- Driving mode (`CarDriveShell`) keeps a player with large buttons, up to 12 lists that start with one tap, and song requests by voice. Lyrics, the progress bar, settings, sign-in, mods, and anything that needs typing are left out. Long titles wrap or are cut short instead of scrolling. The lists keep their places during one drive (`CarTileOrder`) and new ones go to the end, so tapping one does not move the rest. A list that comes in pages is loaded to the end before it plays; if a later page fails, or the rest takes more than 8 seconds after the first page, the songs that are there start. If something else is chosen while a list is still loading or speech is still being looked up, only the later choice plays (`BigEnvironment.requestPlay`). `CarDriveMode` holds the state: the user turns it on in the tab bar, and the choice stays on the device, outside sync and backups.
- On Android Automotive (API 30 and later), `CarUxRestrictionsManager` reports whether interaction has to be reduced, without any permission. While it does, driving mode turns on by itself and the exit button is hidden. After the car stops, driving mode stays until the user leaves it, so the screen does not change twice at every red light. If the app is not on the screen at that moment, for example because the system covers it, it goes straight back to what the user had chosen. Most aftermarket units have no such signal, and the user turns driving mode on by hand.
- The main activity does not declare `distractionOptimized`. Android Automotive covers apps without that declaration while the car is moving. This limit stays in place, and the media center of the car is the way to play music on the road.
- Everything works by touch and by keys. The focus shows while arrow keys or a knob are used and hides on the first touch.
- The media center of the car reads the library through `CarMediaBrowserService`. The root holds playlists, recent plays, local files, and the queue, which goes last while it is empty. The settings button there opens the settings of the app.

### Keyboard on TV and in the car

- A text field is an ordinary button until it is pressed. Then `BigTextInput` takes its place and opens the keyboard. Done, Up, Down, Back, and closing the keyboard all finish the input, and the focus returns to that button.
- The window neither resizes nor pans for the keyboard (`BigKeyboardHost`), and the input method is asked not to cover the whole screen. Only the column under the keyboard gives up height (`bigKeyboardPadding`).
- Some cars hide the system bar while the keyboard is open, which changes the insets several times. `BigSteadyFrame` holds the interface at its previous place and size while typing.

### Keys in the touch interface

- A screen mounted sideways is not locked to portrait. `isLandscapeDevice()` looks at the shape of the unrotated screen.
- `focusRing()` draws the focus frame while keys are used and hides it on the first touch. Up and Down leave a single-line field for the control next to it (`singleLineFieldFocus`).
- Other tabs stay in memory but take no part in the focus search (`rememberPageInputMode`). The player takes the focus when it opens and hands it back when it closes (`focusOverlay`, `focusUnderlay`).

### Foldables

- The fully unfolded inner screen uses the tablet layout and the cover screen uses the phone layout. The current tab and an open Now Playing page survive folding and unfolding.
- Playback control position and lyric sizes that were never set by hand follow the screen in use. Saved choices are kept.
- In tabletop posture (half folded with a horizontal hinge), Now Playing keeps the cover above the hinge and places the title, progress, transport keys and toolbar right below it, at the width of the cover. Progress through toolbar takes at most 30% of the page height. Lyrics run the full height of a right-hand column; without lyrics, the cover column is centered. On narrow screens such as flip phones, the lyrics sit between the title and the progress bar. Immersive mode keeps the lyrics and enlarges the cover; on wide screens the cover may extend past the fold, unless a physical hinge covers part of the screen.
- If either half is too short for its content, the player keeps the full-screen layout.

### Phone landscape

- Phones allow landscape only in Now Playing. Returning to portrait stays portrait until Now Playing is reopened.
- Artwork, lyrics and controls adapt to the available height, using compact two-pane layouts.
- The compact layout hides the auxiliary toolbar and shrinks playback buttons.
- Playback controls and progress sit at the bottom right, and track actions at the top right.
- Tablets and portrait use the playback control position preference.
- The cover page and lyrics page share one layout, each keeping its own font and button-size settings. Horizontal swipes switch between them.
- The lyrics pane is transparent and the artwork has vertical spacing. Phone landscape keeps only the audio spec: “Show audio spec below progress bar” shows bit depth, sample rate, and bitrate below the slider. Turning it off removes the row.
- In short landscape windows, the song edit sheet uses a compact cover and a separately scrolling form. Scrolling the form does not drag the sheet.

### Onboarding and tablet detail pages

- Tablet onboarding and disclaimer screens use a guidance/settings two-pane layout in both orientations, with scrollable content and fixed actions.
- Tablet NetEase artist detail uses a profile/works two-pane layout, with the follow button above the biography.
- Playback statistics use separate overview cards and rankings, adapting to narrow windows.
- The statistics overview includes a Music moods card: the spectrum allots width by listening time and shares its outlines with the chorus swell in the progress bar. Selecting a mood lists its songs, and ranking rows show each song's moods and tags.
- Tablet comment sheets leave space at the top. Landscape headers and composers are compact to keep more of the comment list visible.

## Playback, cache, and service

### Playback core

- Playback is based on Media3 ExoPlayer and managed by `PlayerManager`.
- `PlaybackExtractorsFactory` adds Monkey's Audio to the formats Media3 can read (.ape, version 3.81 and later, mono or stereo, 8, 16 or 24 bit). `ApeExtractor` turns it into PCM with the bundled FFmpeg while reading. One APE frame can be more than 20 seconds long, and the player's own decoding stage would queue whole frames, which takes over a hundred MB of memory. Seeking decodes from the start of the frame and drops what lies before the target. A damaged frame becomes silence.
- `AudioPlayerService` provides foreground playback, media notifications, MediaSession and basic transport controls.
- Player code is split by responsibility across `playback/`, `url/`, `resolver/`, `service/`, `effects/`, `lifecycle/`, `watchdog/`, `usb/` and `dlna/`.
- Shared song and playback state contracts are maintained in `:model`.
- Playback state is persisted periodically, restoring the queue and state after a process restart.
- The player layer handles the sleep timer, fade-in/fade-out, crossfade-next and playback mode recovery.
- Preemptive audio focus, mixed playback, pause on Bluetooth disconnect and USB exclusive playback take effect early in player startup through playback preference snapshots.
- With mixed playback off, both the system output and the USB exclusive output pause when another app starts playing. After a short interruption such as a call or a voice message, playback continues, unless the user has pressed pause or play or changed the song in the meantime. Moving the position only changes where it continues.
- With mixed playback on, the player requests no audio focus. One Huawei phone (Android 10) stayed silent with mixed playback on after the app was reopened, and not with it off (#1413). The system may keep apps without focus silent; this is not confirmed. On Huawei and Honor phones `MixedPlaybackFocusLease` therefore requests focus before playback starts and ignores focus changes, so music keeps playing while other apps play sound. It requests nothing when another app is already playing, which would stop that app. When another app starts while the focus is held, a dialog says so once per app start, as soon as the user is back in the app.
- When "play sound from multiple apps" is on in ColorOS, the system no longer tells media apps that they lost focus. `SystemMixedPlaybackGuard` then watches the system's list of active playback: media sound from another app that lasts about a second pauses the music, and it does not continue by itself. Before our own playback starts, one focus request without a stated usage asks other apps to stop. An app that keeps playing anyway is not asked again and does not pause the music over and over. This covers both the system output and the USB exclusive output.

### Cache for online playback

- A cache key is made of the song, the platform and the quality the user chose. It does not tell which quality was stored; the cache descriptor does. The source switch, the way a stream was obtained and the network type all change the key, so `CompletePlaybackCache` looks for a complete copy of the song under its other keys before going online. A copy below the current quality is used only when there is no network, when no stream can be obtained, or when the platform offers nothing better.
- Without a login or after a membership ended, the stored audio is a downgraded one. While such a copy plays, `CachedQualityRecheck` asks NetEase or Bilibili at most once a day; once a better quality is confirmed, the next playback fetches it. Prefetching never removes a song that is cached in full.
- `OtherQualityCacheCleanup` remembers per platform since when the quality has not changed, and after 14 days removes that platform's audio in other qualities. The default quality and a separately chosen mobile data quality both count as in use, and changing the quality starts the count again. It works in the background, at most three songs a minute and one song every five minutes during playback. The song being played and downloaded songs are never touched, and nothing is removed while the cache size is set to 0.
- Audio in an old cache directory moves to the current one song by song, and the original is deleted only after the copy is complete. Songs that do not fit, are better than the copy already there, or were interrupted stay where they are until the next start.

### Highlights and music moods

- `TrackInsightOwner` fills in missing records after a song has played for 2.5 seconds without a break and cancels as soon as the song changes; a restored queue, a paused song, or a failed load does not count as listening. The platform lookup and on-device analysis run side by side without waiting for each other, once per song. A part the user turned off is neither requested nor computed.
- The NetEase source uses `/api/song/chorus` and the song encyclopedia. A song from another source that was matched to a NetEase track has its length checked first; a gap over 1.5 seconds means a different version, so the platform timestamps are not used.
- Chorus and mood requests succeed or fail on their own: a failure is not stored and only that part is retried, while a confirmed "not listed" is asked again after 14 days. A refusal by the platform's risk control counts as a failure too. Each record keeps the platform track ID, so the playback page withdraws the old answer as soon as a match is changed or cleared.
- Each record also keeps the length of its recording. When another source plays a version of a different length, the platform timestamps are not shown on the progress bar and only the analysis of the audio actually playing is used; replacing the recording halfway through a song starts a new analysis.
- `InsightFusion` combines both results when they are read. Platform labels come in two kinds. Labels with millisecond precision are trusted: they stay the main chorus and on-device analysis adds the other marks. Labels whose start and end both fall on half seconds are rough estimates; among the 95 songs compared, over half of them sit in the first 15% of the song, against 2% of the precise ones. A rough label is used only when it is not at the very beginning and matches an on-device mark of similar strength. Otherwise the on-device main chorus wins and the rough label becomes a secondary mark; until there is an on-device result, it is drawn as a secondary mark only. Moods start from the platform, on-device analysis adds nearby ones, and contradicting ones are dropped.
- On-device analysis reads local files or complete audio from the playback cache, skipping cache entries playback has given up on. Its data source has no upstream, so it cannot cause network requests. Lyrics already on the device are read first; only with NetEase as the source are missing ones read the same way as on the playback page. Plain lyrics carry invented timestamps spread evenly until the very end of the song, so they only inform the moods, and section boundaries come from the audio. Entering power saving mode stops decoding and analysis, which start over afterwards. Analysis is dropped when the decoded length does not match playback or exceeds 15 minutes.
- Demuxing drives the media3 extractors directly and decoding prefers the bundled FFmpeg, the same code the player uses. The platform `MediaExtractor` cannot read 96 kHz FLAC inside MP4 (the sample rate does not fit its field and is written as 0), so high-resolution downloads used to never get a result. `MediaCodec` is used only for formats the bundled decoder lacks.
- `DownloadedInsightWorker` analyses downloaded songs that have no result yet while the device is charging and the battery is not low, reading only local files and lyrics. Each run lasts up to eight minutes and continues later; unplugging stops it at once. When the downloaded file is a different recording from the one that was played, the result for the audio actually played is kept.
- `audio/analysis` in `:playback:logic` extracts loudness, bands, pitch classes, and onsets in cells of about 0.37 seconds. High points are found in three steps. Every candidate section is scored on the rise at its opening, brightness, section boundaries, length, and repeated lyrics; when lyrics exist, boundaries fall only on lyric lines. Melody recurrence then locates each repeat, and evidence is weighed against position to pick the main one. Finally, other sections with nearly as much evidence are added, up to 4 marks including the main one.
- Local mood analysis first checks for musical variation. Onset density and speed contribute to arousal. For evenly spaced onsets without alternating accents, autocorrelation checks whether a single onset can represent one beat. Valence draws on attack strength, beat regularity, spectral bands and major versus minor triads. Bright, dense passages lean toward tension when accents, a steady beat and major chords provide little support for a positive mood. Nearby negation suppresses a match, repeated lines count at most twice, and the combined shift in valence is bounded before individual moods get a boost. When lyrics are missing, the title without bracketed notes counts at half the weight of a lyric line. Neither titles nor lyrics can give silence or steady tones a mood.
- Local revision 6 recomputes old moods and retains chorus results from revisions 3 through 5 for the same recording. NetEase tags match as whole entries and synonyms count once. With NetEase moods enabled, playback refreshes the encyclopedia if a tag in a revision 1 record matches the expanded vocabulary. When blending results, the platform keeps the share of conflicting local labels so weak matches retain their original influence.
- The chorus weights were fitted on 95 songs with platform labels. In ten-fold cross-validation on the 65 songs labelled to the millisecond, the labelled chorus is found for 83% of songs with lyrics (intersection over union of at least 0.3), and the main chorus is the labelled pass for 54%; without lyrics the figures are 72% and 42%. Marking sections with similar evidence raises the share of songs with at least one hit on the same set from 85% to 92%, and from 77% to 85% without lyrics (this step was not cross-validated), at about 3 marks per song.
- Results are stored in `track_insight`, one row per song and source. A write updates only the part that was just computed, so the analysis during playback and the one while charging cannot overwrite each other. The UI only observes that table, so switching the source needs no new analysis. When the algorithm changes, raise `LocalInsightAnalysis.REVISION`; old results are recomputed on the next play or charge.
- `ui/component/playback/progress` draws the chorus in the progress bar: the outline comes from the primary mood, the colours blend up to three moods, and only the mark being played ripples; secondary marks have half the height and tint. While playback is away from every mark the track shape does not change and its path is reused.

### Bilibili

- `ConditionalHttpDataSourceFactory` attaches `Referer` and `User-Agent` to media CDN requests.
- Cookies go only to trusted HTTPS CDN hosts.
- The overseas COS CDN uses `Range: bytes=0-` when the whole audio is requested from the start.
- The Akamai backup CDN uses public request headers.
- After the last candidate fails with an HTTP error, the player refreshes the stream URLs once, until playback advances or a new playback request starts.

### YouTube Music

- Playback includes platform range-transfer compatibility, a seek refresh policy and prefetching.
- Playback resolution reuses login cookies, anonymous sessions, bootstrap, `player.js` and PoToken caches.
- A rejected playback candidate falls back to EJS/HLS.
- Large seeks in long audio use a shorter startup-recovery window, skipping the normal playback-start watchdog timeout.

### NetEase

- Playback lowers the quality automatically when permission, a playable result or a full track is unavailable.
- If the track is still unplayable, a Bilibili source or local audio is matched automatically, according to settings.
- When the platform refuses a download, the same setting saves the matched Bilibili source instead. Clips and compilations, whose length does not fit the song, are not saved.

### Karaoke

- `KaraokeAudioSink` sits before the effects and output sinks. It hands decoded PCM to a background thread for separation, then mixes vocals and accompaniment at their own levels. It passes audio through untouched when off.
- Separation slides over windows of about 6 seconds, works ahead of playback, and keeps the vocals. When it falls behind, the original plays without interruption.
- Sources at 88.2 kHz and above are downsampled before separation. The accompaniment is the original samples minus the vocals, so high-frequency content is kept.
- The manifest, model, and inference runtime are downloaded from a GitHub Release or imported from files. The runtime's SHA-256 is pinned in the app, and it is loaded only after it passes the check.
- Once the user turns on the GitHub proxy, `ReleaseRoutes` sends the downloads of both features through the proxy first and falls back to a direct connection; switching routes continues with the part already downloaded. A manifest that came through a proxy must match the SHA-256 in the app, and the other files are checked against the manifest. When publishing new models, update `KARAOKE_MANIFEST_SHA256` and `LYRIC_ALIGN_MANIFEST_SHA256` together with the addresses.
- Karaoke and lyric alignment share one runtime. If ARM64 CPU features are unavailable, lack `atomics`, or list `sme2` without `sme`, both use the separate `arm64-v8a-baseline` package from `vocal-separation-v5` and reuse the same models. If every core has `atomics` and `sme` and none has `sme2`, the `arm64-v8a-sme` package is preferred; an installed original package keeps working and is replaced with the next model download or import. If the accelerated package cannot be downloaded or fails verification, the installed original stays in use, or the original is installed instead. If its files are changed later, they are deleted before loading and the original is used. If intact files cannot be loaded, the device stops choosing that accelerated build; after an app restart it uses the original, which is downloaded if it is not installed. For offline import on those devices, select the [compatible runtime](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) alongside the karaoke files or the lyric timing offline pack.
- Both models also have an NPU runtime and a GPU runtime. Both compute with ggml and share one set of 16-bit weights per model. The GPU runtime goes through the OpenCL driver of the phone, which needs Android 12 and the `libOpenCL.so` declaration in the manifest. Section 5.8 of [vocal separation](./research/vocal-separation_EN.md) lists the changes to the backend. `KaraokeGpuCatalog` lists the supported chips and pins the size and hash of the runtime.
- Before the NPU or GPU is opened, an unfinished attempt is noted, and it is cleared after the first window. If the driver takes the app down, the CPU is used next time. Each processor has its own record. Auto never picks the GPU.
- The first time the NPU or GPU runtime is used with a set of weights, and for the GPU also after a driver change, it computes a built-in sound and compares the result with an answer that comes with the library. If they differ too much, the CPU takes over. The runtime catches OpenCL errors itself and reports a failure, so they do not take the app down.
- On the Dimensity 9300, 9400 and 9500, the runtime `nvs-mtk-2` calls the Neuron Adapter that comes with the phone. It contains no file from MediaTek and uses the same 16-bit weights. At first use the network is compiled on the phone and compared with the result of the CPU; if it differs or is too slow, it is not used, and after two setups that did not finish there is no further attempt. `KaraokeDimensityCatalog` holds the supported chips and the checksums. Auto does not pick it.
- Each runtime has two generations. The Standard model needs the new one; an installed old one keeps running the Ultra model and is deleted only after the new one is installed. Both may be loaded one after the other in the same process, so the new generation uses other names for its Java classes and its DSP library. Change these names again whenever the interface or the DSP library changes.
- The performance mode is recommended from the processor and memory, then adjusted during playback from measured speed, temperature, and battery saver.

### Word-by-word lyric alignment

- It adds timing and does not recognize lyrics. The input is the audio being played and the lyrics already there; the output is the time each word is sung. Lyrics without timestamps can be aligned too.
- `LyricAligner` works only while the player page, floating lyrics, or system lyrics are using the result, and it is cancelled when nobody is looking. Side-screen lyrics cannot be seen with the screen off, so it waits until the screen is on. Only one song is processed at a time. Audio comes from the local file or a fully cached online song. If the cache is not complete, `LowestQualityFetcher` fetches a separate copy in the lowest quality into a temporary file, which is deleted after listening and never enters the playback cache. Nothing is fetched on metered networks, and a download stops when the device moves to one; it then waits for the playing copy to be fully cached. After a song change it waits one second before fetching, so songs that are skipped quickly use no data. `SongUrlResolver.lowestQualityUrls` picks the address from the cache key being played, so a song switched to Bilibili uses the same video. Songs from music servers, audio relayed by a listen-together room, and preview clips are not fetched separately and wait for the full cache.
- The model, reading tables, and runtime are downloaded from a GitHub Release or imported from files, either as the offline pack or as separate files selected together. On devices that need the compatible runtime, also select the [compatible package](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip). The model and reading tables are checked against the manifest, and the runtime against the SHA-256 built into the app.
- The whole song is first decoded by the system or the built-in decoder. The native `lyricalign/` layer resamples it to 16 kHz and computes the mel spectrogram. The model listens in 20-second windows that move 16 seconds at a time and gives the most likely sound every 20 milliseconds. The lyrics are then looked up in the reading tables, and dynamic programming places the readings on the timeline.
- A song that has been heard stays in memory for two minutes, so changing the lyric source does not need another pass. Results are stored in the cache directory, keyed by audio, lyrics, and model version, up to 2000 songs.
- The whole song is first aligned without looking at the times in the lyrics, and the majority of lines gives the overall offset. The corrected line times then serve as hints for a second alignment. Lines lose more points the further they are from the hint, up to a limit, so a wrong time cannot outweigh a clearly audible voice.
- In Japanese lyrics, kana in brackets after kanji are treated as readings, as in `宙(そら)`: they are used as the reading of the kanji and the brackets are not sung again. Digits followed by kanji or kana are read in Japanese, so `2人` is looked up as `二人`.
- Once a line has its place, every word is placed again within the time span of that line. The probabilities of all ways to sing it are added up and the most concentrated place is taken, without crossing the lines before and after. With loud accompaniment, following only the single most likely path would push a run of words off together.
- When the manifest has a second model, both models listen and the average of the two is used. A line without a timestamp is shown word by word only when both models place it in the same spot. In lyrics with timestamps the same applies to lines far from the written time; lines close to it only need both models to agree, even when the singing is less clear.
- Lines that are not in the audio (shortened versions, credits mixed into the lyrics) are skipped as a whole and do not take sound from their neighbors.
- When the lyrics have no timestamps, the same lyrics are aligned once more in reverse order as a control. If the real lyrics do not fit clearly better, they are taken as not belonging to this song and everything stays as it was.
- Each line is judged separately. Lines that cannot be trusted stay line-synced. Without timestamps a line appears at the aligned position, so the judgment is looser; with timestamps it falls back to the written time, so the judgment is stricter. Translation and transliteration move with their original line.
- Lyrics that already have word times are left alone by default. With “Always calibrate word timing” on they are checked too: if the whole song is off by one fixed amount, the lyrics are only shifted and keep their word times; otherwise the newly computed times replace them. When all times would be replaced and fewer than half the lines can be trusted, nothing changes. For a plain shift, a few trusted lines are enough if they span more than half of the song and agree on the same amount. After the user switches back to the original times, those lyrics are not calibrated automatically again.
- The lyric offset keeps working: the result stores the offset used during alignment, and later adjustments still move everything as a whole from there.
- Editing song info always uses the original lyrics. The computed times are not written to files.
- The inference runtime is the one karaoke uses, so whichever feature installs it first saves the other the download. Its thread pool is shared by the whole process, and changing the thread count invalidates loaded models, so `InferenceThreadPoolGate` coordinates the two: vocal separation during playback goes first, and alignment gives way after finishing its current window.

### USB exclusive playback

Supported devices and options:

- Devices: **UAC1.0** and compatible **UAC2.0 Type I PCM**.
- Options: device, sample rate, bit depth, buffer policy, compatibility toggles, 32-bit PCM, software PCM-float conversion, and background buffer.
- Native exclusive output tries the exact source rate first. If that format is unavailable and compatibility fallback is on, it tries a rate the device reports as compatible.
- With bit-perfect volume on, software gain is fixed at 0 dB.

UAC2 asynchronous explicit-feedback topologies:

- The clock chain, feedback endpoint and report period are resolved.
- Runtime Report v2 exposes feedback state, endpoint, rate, holdover and long-gap reacquisition counters.

Safeguards in the player layer:

- Startup watchdogs, foreground/background health audits and keep-alive checks.
- Generation-coordinated AudioSink reconfiguration.
- Dynamic transfer scaling and native-transfer backpressure recovery.
- A bounded number of retries when a deferred native runtime refresh is read in foreground or background.
- System-output fallback when needed.
- Wake behavior chosen by network or local source.
- USB exclusive playback restored after foreground/background switches.

USB attach handling is controlled by a setting. When it is off, both the Activity alias and the playback service ignore the `USB_DEVICE_ATTACHED` wake path.

### DLNA / UPnP casting

- Split across `protocol/`, `server/`, `audio/`, and `session/` for SSDP discovery, UPnP SOAP / GENA control, a LAN-scoped HTTP Range media server, staged container metadata normalization, and player session bridging.
- Supports lossless FLAC direct streaming, lossless WAV (optional RIFF ID3v2.3) compatibility fallback, adaptive direct streaming for lossy online tracks, and per-device strict lossless blocking.
- Supports `SetNextAVTransportURI` next-track pre-queuing and natural track-end continuation across `STOPPED` and `PAUSED_PLAYBACK` renderer transitions.

## Search and data sources

### UI search

- `Explore` integrates NetEase, Bilibili and YouTube Music as separate sources, without mixing results.
- NetEase can switch among songs, playlists and artists. NetEase and Bilibili support lazy pagination.
- Bilibili search offers songs from the music category, videos from all categories, and creators. Selecting a creator opens their uploader profile. [Explore screenshot](images/bilibili-explore-search.png)
- Link recognition accepts direct links and share text containing short links.
- Bilibili video links keep the `p` / `cid` part target.
- Bilibili collection shares prefer the UGC season from video details and fall back to the linked `season_id`.
- Search history is stored locally. Display and recording can be turned off independently under Settings > Home and library.

### Metadata and encyclopedia

- The playback screen uses `SearchManager` with NetEase and QQ Music to fill in cover, lyrics and track metadata.
- `NeteaseSongEncyclopediaRepository` loads the encyclopedia by NetEase song identity and caches it in memory with an expiry.
- A track change cancels old requests and validates request generations, so stale results never replace the current song.
- When optional data such as artists or credits fails to load, only that content degrades.
- Local listening statistics and the online encyclopedia are shown separately.

### Lyrics

Capabilities:

- Original, translated, phonetic and word-timed lyrics, lyric sharing and manual editing.
- Besides platform lyrics, LRCLIB is integrated as an external lyrics client.
- Parsing drops credit lines at the start and end, plus copyright notices and platform promotion lines (such as those Kugou or Kuwo insert) anywhere; when nothing else is left, the original lyrics are kept.

The Match entry in the lyrics editor:

- Search keywords can be edited, or a source can be chosen before searching.
- Results are cached temporarily per source, and switching the source filter reuses the cache.
- Title, credit and production-info lines are stripped automatically.
- Candidates are ranked by title, artist, album, duration and lyric type, with word-timed lyrics first and regular candidates retained.

Source preference (Settings > Lyrics > Source preference):

- The default source can be `Automatic` / `NetEase` / `Kugou` / `QQ Music` / `LRCLIB` / `AMLL TTML`.
- `Prefer Word-Timed Lyrics` can be toggled.
- Defaults are `Automatic` with word-timed preference on.
- Searching a specific source by title and artist validates track duration. An unknown or mismatched duration falls back to automatic lyrics.
- Online tracks show cached lyrics first and query the chosen source in the background.
- A match replaces the lyrics, and a miss keeps the existing ones.
- Changing preferences clears cached results immediately.

Other lyric sources:

- **Bilibili CC subtitles**: a standalone setting, on by default, effective after signing in to Bilibili. Music notes such as ♪ around each AI subtitle line are removed, and cues that hold only notes do not become lyric lines.
- **Phonetic completion**: when the active source has no phonetics, they are filled in from NetEase while the current source's original and translated text is kept.
- Phonetics supplied by the source, and phonetics edited or cleared by the user, take precedence over completion.

**Default lyric offsets**: the `Lyric Offset` card adjusts offsets for 6 sources, with per-source reset and reset all.

| Lyric Source | Default Offset |
| :--- | :--- |
| NetEase | `1000 ms` |
| QQ Music | `500 ms` |
| Kugou / LRCLIB / AMLL TTML / Bilibili CC | `0 ms` |

### Lyricon integration

- `LyriconManager` sends the current song, playback state, position, word-timed lyrics and translated lyrics to Lyricon and SuperLyric.
- Position is pushed by an independent 200 ms feed loop and calibrated against an elapsed-realtime anchor.
- Translation lines are matched by timing, and lyric-card caching is kept.
- Song sharing can produce Xiaomi Super Island URLs.
- Status-bar lyrics depend on vendor support and target selected devices.

### Side lyrics island

- The island is one way to show floating lyrics. Permission, hiding inside the app and the on/off switch stay in `FloatingLyricsOverlayController`; its window, gestures and drawing live in `lyrics/floating/island/`.
- CJK characters stand upright one by one. Text that does not fit is split into two even columns, then ends with an ellipsis. A line containing any horizontal letters or digits becomes a horizontal card.
- The island folds into a thin line when lyrics are unavailable. This automatic state is never saved. During normal playback, a gap shorter than 3 seconds keeps the previous lyric visible. Seeking into a gap folds the island immediately. The line stays hidden until the track has played, then returns even if the track is paused when you leave the app.
- Word progress shares `calculateLineProgress` with Now Playing. In the background the position is only reported at lyric boundaries, so `LyricClock` extrapolates between reports at the playback speed. Redrawing stops when the island is folded, playback is paused, the line is finished or the screen is off.
- Background blur uses the system `BackgroundBlurDrawable` and only covers the shape of the island. The public `setBackgroundBlurRadius` needs a `Window`, and `FLAG_BLUR_BEHIND` blurs the whole screen. When the layer is missing or the system turns blur off, the island becomes opaque.
- An app cannot read what is behind an overlay, so text contrast is calculated for the worst background: sung text keeps at least 4.5:1 on all three materials.

### NetEase

- **Artist entry points**: search, Home, playlist/album detail pages and Now Playing keep `neteaseArtists` metadata, used to open artist detail pages.
- **Playlist cache**: `NeteasePlaylistCacheRepository` caches playlist headers, tracks, recent-track signatures and save time.
- `NeteaseCollectionDetailViewModel` publishes cached data before refreshing the network, and reuses the cache when the signature is unchanged or the network or parsing fails.
- **Cloud storage**: `NeteaseCloudViewModel` pages through `/weapi/v1/cloud/get`.
- Each item becomes a playable `SongItem` from `simpleSong`, falling back to file name and item metadata.
- Cloud tracks resolve playback URLs the same way as regular NetEase tracks.
- The cloud page reuses the regular playlist detail shell (`PlaylistModernDetailFrame`): the header cover comes from the newest uploaded track, and it offers in-order playback, shuffle, repeat modes, header/docked search, batch download and export to a local playlist.
- While the list is only a loaded prefix, whole-list playback and whole-list export stay disabled; exporting explicitly selected tracks is still allowed.

## Mods

Mods are JavaScript scripts that users install themselves, either one `.js` file or a ZIP package of several files. [`:mod`](../modules/mod/README.md) runs them. The reasons behind the design and the measured cost are in [the design of the mod system](./architecture/mod-system_EN.md), and the API is in the [developer docs](./mod/README_EN.md).

- **Entry point**: `ModManager` installs mods, turns them on and off, grants permissions and reads their settings. The rest of the app talks only to it.
- **ZIP packages**: `pack` reads and writes them and checks paths, counts, sizes and digests. Files refer to each other with standard `import`, only inside their own package, and an error names the file and the line.
- **Isolation**: every script runs in a separate `isolatedProcess` with its own thread, engine and memory limit. That process has no network or file access and exits after about 2 idle minutes.
- **Permissions**: every request goes to `ModBroker` in the main process, which decides by the permissions granted at that moment and caches nothing. The credentials of accounts the app itself is signed in to (platforms, music servers and sync) are never passed to a script. The source of a mod is different: it receives what the user types into its sign-in form and the result of a QR code or web sign-in.
- **Hooks**: playback, lyrics, search, downloads, playlists and Home ask mods through `ModHooks`. Without a subscriber this costs one read of a bit mask.
- **Looks**: `ModAppearance` merges backgrounds, effects, icons, theme colors and texts into immutable data that the interface draws. No script runs while drawing.
- **Sources**: mod sources appear in Explore, Library and search like the built-in platforms. `SourceOrderSettings` stores their order.
- **Record**: `ModTraces` notes the object, permission, duration and result of every call and shows them under Activity on the page of the mod. It does not record contents.
- **Failures**: a mod that stops answering, uses up its memory, or crashes the script process three times within ten minutes is turned off. Ordinary script errors are only logged. When a mod crashes the app, `ModCrashRecovery` turns it off at the next launch and gives the reason. If it cannot tell which mod it was, the app opens in safe mode and the user decides which ones to turn off.

## Local data and security

### Local storage

- General settings use `DataStore`. KSP generates setting keys, backup allowlists and settings UI metadata.
- Theme mode is managed by `ThemeMode`: light, dark, and Auto (follow system).
- Platform cookies, YouTube auth data, GitHub tokens and WebDAV passwords are stored encrypted with `Android Keystore + EncryptedSharedPreferences`.
- Local playlists, recent plays, playback stats and favorite snapshots persist mainly through `Room`. `:database` owns entities, DAOs and migrations.
- Legacy JSON serves as an upgrade-import and failure-fallback path, and fallback files use atomic writes.
- Playlist JSON import/export and remote sync formats are maintained by their own flows.
- Favorites and playback stats first load on IO coroutines.
- If the primary store fails to read, the original data is kept. Related writes, backups and sync wait for a successful load and can retry on later operations.

### Sync architecture

- Sync payload models shared by GitHub and WebDAV live in `:model` under `data/model/sync/`.
- `:sync` owns transport, encrypted credential state, sessions, compatible codecs, sanitization, merging and scheduling policies.
- Android repository and WorkManager adapters belong to `:local`.
- GitHub/WebDAV managers connect to the shared session through backend interfaces.
- Deletion records and undo operations share one merge policy, so a locally restored song is not removed again by a stale deletion record.
- The device identifier is a locally generated UUID, not `ANDROID_ID`.

Automatic sync:

- With auto sync enabled for a configured provider, opening the app immediately queues persistent sync work, which also runs during playback.
- When both providers are enabled, WebDAV starts 10 seconds later.
- The auto sync setting and sync-format upgrade approval decide whether the work may run.

### GitHub sync and the V5 archive

- Archives use a Protobuf record stream with ZSTD content chunks, each compressed object at most 2 MiB.
- A root manifest commits the complete snapshot. Each lyric is stored once, and later syncs upload only changed records and new lyrics.
- Repositories store raw binary bodies, read through the raw endpoint pinned to a fixed remote commit.
- Base64 in API requests is only a transport envelope.

The commit path depends on the current changes, not on total archive size:

- Eligible commits within the fast-path budgets publish atomically via GraphQL `createCommitOnBranch` with `expectedHeadOid`.
- Other commits first write binary blobs, trees and commits through the Git Data API.
- The default branch then advances atomically via GraphQL `updateRefs` (`beforeOid`, `force=false`).

### Sync format upgrade

- New installations default to V5.
- Existing installations with a configured sync target show the upgrade dialog on first launch of the new version.
- Newly configured targets prompt for an upgrade when traditional cloud data, V3, or V4 is detected.
- The new format is not backward compatible. Update every participating device before confirming.
- Confirming syncs immediately and migrates that target's cloud data, preserving all legacy lyrics.
- After a target reaches V5, its upgrade prompt disappears. Failures and cancellations can be retried.
- While an upgrade is deferred, the app stays usable and sync for that target is paused.
- The client cannot verify the versions of offline devices automatically.

## Downloads, local import, and backups

### Download flow

- Downloads use a shared `OkHttpClient`, not the system `DownloadManager`.
- Default concurrency is **6**, adjustable in Settings up to **8**.
- Files are written first to working files under `files/download_staging/`, then committed to the app-managed directory or a user-selected SAF directory.
- Audio metadata is prepared before commit. Lyrics, covers, `.npmeta.json` and audio tags are written after.
- `DownloadExecutionRoomStore` persists download operations and recovery state through Room.
- `DownloadTaskStore` owns in-memory task presentation and progress.
- On startup, `GlobalDownloadManager` waits for the existing queue to settle before restoring unfinished tasks, so old and new queues do not overwrite each other.
- Completed audio found quickly through the download index or cached snapshot is settled as complete, skipping repeated media requests and SAF probes.

### Resume

Downloads resume automatically, by transfer type:

- **Direct HTTP transfers**: read the working file size and append `Range: bytes=<offset>-`.
- **Chunked range transfers**: resume by byte offset, for platform candidates that need explicit Range requests.
- **HLS downloads**: record the segment index and downloaded byte count, and resume from the `.hls.json` checkpoint.

Recovery and cancellation:

- Each working file also stores `.resume.json` metadata, used to rebuild pending tasks after an app restart.
- `GlobalDownloadManager` scans and restores unfinished downloads on startup.
- Retries after network fluctuation keep the downloaded part.
- When Wi-Fi loss puts a task in `WAITING_NETWORK`, its checkpoint is kept and it continues after the network recovers or the user confirms.
- Manual cancellation cleans up working files and rolls back partially written audio and sidecars.

### Storage and directories

- The download directory index keeps a snapshot cache and sidecar references, reducing SAF directory walks.
- An empty directory read does not clear an existing index.
- SAF access is much slower than the app-private directory, so switch to a custom directory only when needed.
- Changing the download folder copies and checks files one by one. Old files are deleted and the folder is switched only after every target has been checked. After a kill, the next start continues from the position recorded in the journal.
- When an interrupted migration resumes, old files are checked once more before deletion. A source file another app changed after the copy stays in the old folder; the other files are still committed.
- Changing only the folder, without moving files, first waits until the new folder is saved in the settings, then scans it. The old folder's permission is given back after the scan result is published. If saving fails, the old folder stays in use. Downloads requested during the change continue once it is over.
- Android keeps one permission per folder, shared by downloads and the local music library. `DownloadDirectoryGrants` remembers which ones were requested only for downloads and gives back only those.
- Commits of different file names in one folder can run in parallel. A name the storage may rewrite, or a write that must list the folder for reconciliation, still takes the whole folder.
- `StorageUsageAnalyzer` groups usage into cleanable cache, downloaded content, diagnostics and app data.
- Cache cleanup covers only regenerable cache and share staging. Download working files, recovery state and downloaded songs are untouched.

### Local import and sharing

- `LocalAudioImportManager` imports external audio and scans device music.
- `LocalLibraryAutoRefresh` remembers scanned sources and the files last seen there. On startup, when Folders or Downloaded Songs is opened, or when MediaStore changes, it adds only files that appeared since then and removes entries confirmed to be gone. Entries stay while a storage volume is unmounted or a permission is missing.
- It also copies nearby `lrc/txt` lyrics and `cover/folder/front` images.
- Sharing a local song exposes a controlled directory URI directly when possible.
- A SAF/content URI that cannot be exposed is copied to `cache/shared_local_media` first, which is cleanable cache.
- Local scan previews can filter to tracks that already have metadata.
- Imports start from Library → Local → Folders: pick a folder or scan the whole device, then import from the preview. Multi-select in a folder or album removes songs from the library and keeps the audio files; a long press in Folders or the more menu of a folder removes the whole folder. That also stops its automatic scans and records it in `LocalLibraryRefreshState.removedFolders`, so a device scan or a scan of a parent folder does not bring its new files back until the folder, or a subfolder of it, is added again. A scan that is still running when the folder is removed is discarded.
- Folder and album pages reuse the playlist sort sheet, dragging and insertion. Their defaults are file name and album track order. The sort and the custom order are stored per page in `LocalLibrarySortRepository` (DataStore `local_library_sort`); they stay on the device and are not synced or backed up. Until a page has its own custom order, it uses the order the songs have in `LocalFilesPlaylist`, so an order arranged before the upgrade is still available. Sorting covers the songs directly in the folder; songs from subfolders follow them in the queue.
- Imported songs are stored in the `LocalFilesPlaylist` system playlist (id `-1002`). The UI calls it Downloaded Songs and shows only songs from the download directory plus imported files with a NetEase identity. Sync and backups keep the name Local Files.
- `MovedLocalSongsNotice` records how many manually added songs exist on the first start after the upgrade. When there are any, opening Downloaded Songs for the first time explains once that they moved to Folders.
- `NeteaseLibraryCopies` marks songs as downloaded in lists when an imported file is the same NetEase song, and leaves them out of batch downloads, using the same rules as `NeteaseLocalCopyIndex` at playback, except that entries in other playlists do not count when their file is gone or they point into the download directory. Otherwise a deleted download could not be downloaded again. Sidecar lookups such as lyrics and covers still use the download directory only.
- After a local playlist is created or enriched, the app fills in titles, artists, albums and covers in the background, keeping edited local metadata.
- Download "metadata post-processing" has its own toggle. When off, management metadata is still saved, but tags, lyrics and covers are no longer written into the audio file.

### Backup

- `BackupManager` supports playlist JSON backup and import.
- Configuration exports exclude login state by default. You can include music-service authorization and GitHub/WebDAV credentials, and optionally encrypt the file with a password.
- Imports accept legacy plaintext files, and encrypted files require the original password.
- Files without login state keep the device's existing accounts and sync credentials.

---

For release build and signing details, see [CONTRIBUTING_EN.md](../CONTRIBUTING_EN.md#release-build).
