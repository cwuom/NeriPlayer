[English](./user-guide_EN.md) | [中文](./user-guide.md) | [Türkçe](./user-guide_TR.md)

# User guide

The [home page](../README_EN.md) covers downloading the app and getting started. This page describes every feature in detail, with its limits, known issues, and privacy notes.

- [Installing and other builds](#installing-and-other-builds)
- [Features](#features)
- [Platform support](#platform-support)
- [Connecting a music server](#connecting-a-music-server)
- [Using mods](#using-mods)
- [Sync](#sync)
- [Listen Together deployment](#listen-together-deployment)
- [Known issues](#known-issues)
- [Privacy](#privacy)
- [Reporting a problem](#reporting-a-problem)

> 💡 **Three independent features**
>
> - **Music servers**: connect your own Navidrome / OpenSubsonic library.
> - **Listen Together**: sync playback state across devices in real time.
> - **GitHub / WebDAV sync**: sync playlists, stats, and other metadata, without audio files or music server profiles and credentials.

## Installing and other builds

### a. Download the stable release (recommended)

Download the APK for your device architecture from the [latest stable release](https://github.com/cwuom/NeriPlayer/releases/latest).

| APK Architecture (ABI) | Target Devices |
| :--- | :--- |
| `arm64-v8a` | Most modern phones and tablets (recommended) |
| `armeabi-v7a` | Older 32-bit ARM devices |
| `x86` / `x86_64` | Desktop emulators, Intel devices, or Chromebooks |

> [!IMPORTANT]
> We publish stable releases manually once a batch of features is complete and passes testing. Some issues may still go undetected.

### b. Download a Nightly prerelease

Choose a prerelease marked **Nightly** on [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases). Each Nightly includes a signed APK for each of the four architectures listed above. CI checks the latest commit on the default branch daily at 22:00 (UTC+8) and publishes at most one Nightly per commit. Only the latest Nightly is kept.

If you run into a problem with a Nightly prerelease, you’re welcome to [report it anytime](https://github.com/cwuom/NeriPlayer/issues/new?template=bug-report.yml). Include the build version and steps to reproduce the problem so we can investigate.

### c. Download a CI build

1. Go to [Android CI](https://github.com/cwuom/NeriPlayer/actions/workflows/android_ci.yml), download the Artifacts from the latest successful build, and extract them.
2. Or visit [NeriPlayer CI Builds](https://t.me/neriplayer_ci).
3. Or pick the CI channel in Settings → About → App updates. After every master push that passes CI, the APK is synced to the rolling [`ci-build`](https://github.com/cwuom/NeriPlayer/releases/tag/ci-build) prerelease.

> CI on the master branch uploads an `arm64-v8a` APK by default.

**iPhone and iPad**: stable releases and Nightlies also carry the iOS preview, a file with `iOS-preview` in its name that ends in `.ipa`. For the latest changes, download `neri-ios-preview` from [iOS preview](https://github.com/cwuom/NeriPlayer/actions/workflows/ios_ipa.yml): open the most recent run in which Build IPA ran and look under Artifacts at the bottom. Commits that do not change the iOS app skip Build IPA, so their runs have no file. The preview has not been tested thoroughly, and you sign it with your own Apple ID to install it. [Follow these steps](../README_EN.md#iphone-and-ipad-preview).

### d. Local build

1. Clone the repository and initialize submodules:
   ```bash
   git clone --recursive https://github.com/cwuom/NeriPlayer.git
   cd NeriPlayer
   ```
2. Install JDK 17 and open the project with the latest stable Android Studio.
3. Running `:playback:runtime` JVM tests or the full module gate also needs a JDK 21 that Gradle can discover (production bytecode still targets 17).
4. Build and install the Debug APK:
   ```bash
   ./gradlew :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
5. On first launch, read the disclaimer and complete onboarding. Notification and local-music permissions are requested only after you allow them.
6. For debugging tools, tap the **version number** 7 times in Settings.

**About Debug builds**

- For testing only; performance and size differ from Release builds.
- They use `moe.ouom.neriplayer.debug`, an orange launcher icon, and a `DEBUG` name suffix, and can coexist with Release builds.
- Invitations shared from Debug use `neriplayer-debug://`; regular invitation links can still be pasted to join.
- A Debug build warning appears after onboarding. Once confirmed it stays dismissed; clearing app data or reinstalling shows it again.

To run from Android Studio, select the `app` run configuration and the `debug` variant for `:app` in Build Variants.
After changing the application ID configuration or switching branches, run **Sync Project with Gradle Files**. Otherwise the IDE may keep its cached launch package and start the installed Release build.

For release build and signing details, see [CONTRIBUTING_EN.md](../CONTRIBUTING_EN.md#release-build).

---

## Features

### 🎧 Playback and audio quality

- **Multi-source and local playback**: NetEase Cloud Music, Bilibili, YouTube Music, and local audio share one queue.
- **Custom bottom toolbar**: search Settings for "toolbar" to choose one to nine buttons for Now Playing and Lyrics. Drag the handles to reorder them. More contains unpinned actions and those that do not fit.
- **Swiping in Now Playing**: drag the cover left or right to change songs. The cover turns away and shrinks under your finger while the next or previous one swings in from the side, and a drag that is too short springs back. Holding the cover tilts it towards your finger. When the song has lyrics, swipe left anywhere outside the cover on a phone to open them and swipe right to return, or use the lyrics button in the toolbar. The cover cannot be dragged in a shared room that does not let you control playback.

  ![Swiping the cover to change songs: playing, halfway, and the next song](images/player-cover-swipe.webp)

- **Classic vinyl style**: choose "Classic vinyl" under Settings → Now Playing. The cover becomes a spinning record; when you pause, the tonearm lifts and the record comes to rest. Swipe the record to change songs, tap it for lyrics, and hold it to open the cover. The bottom row keeps only playback mode, previous, play, next and the queue. Everything else is under More in the top right corner. The playback mode key goes through repeat all, repeat one, shuffle, heartbeat mode (only with a NetEase login) and play in order.

  ![Classic vinyl style: playing, swiping to the next song, and the next song](images/player-vinyl.webp)

- **Speed and presets**: pin Speed, Presets or both. Tap Speed to pick a rate, drag the slider or select 1× for normal playback. Tap Presets to change the sound for the current output or turn effects off to compare. Both panels share your settings. LAN rooms control speed centrally. USB exclusive and 32-bit high-resolution output bypass speed changes. While casting, these controls apply only to local playback.
- **Playback fallback**: NetEase lowers quality first; with the Bilibili fallback on, candidates are matched by title, artist, and duration, and repeated failures are skipped.
- **YouTube Music compatibility**: valid identity cookies are kept and rotated; if a cached `player.js` or playback candidate fails, playback falls back to EJS / HLS.
- **Audio effects**: self-built DSP with built-in presets, a 10-band equalizer, AutoEQ import, per-track loudness leveling (remembers each song, reads ReplayGain tags, per-source offsets), and 32-bit high-resolution output. Everything is bypassed when off.
- **Karaoke**: one tap on the player splits a song into vocals and accompaniment on the device, each with its own volume. It works while the song plays, recommends a performance mode for the device, and lets you set threads, overlap, lookahead, and the CPU limit yourself. On newer Snapdragon flagships the panel can also use the NPU or the GPU. The Dimensity 9300, 9400 and 9500 can use their NPU; the first use prepares it on the phone for a few minutes while the original song plays. The GPU and the Dimensity NPU are experimental: Auto never uses them, and the CPU takes over if they fail. The first use downloads a model and runtime from [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5) (about 30 MB for the Standard model and 110 MB for Ultra; the versions for the NPU and GPU take about 15 MB and 210 MB; or import from files). After that it works offline, and no audio is uploaded.
- **USB exclusive output** supports UAC1.0 and compatible UAC2.0 Type I PCM DACs. You can disable USB attach handling. Bit-perfect mode requests the decoded PCM format and bypasses software volume and effects. The settings screen shows format conversions and whether the DAC confirmed the sample rate. End-to-end sample identity remains unverified.
- **DLNA / UPnP casting**: scan or manually add LAN renderers from the Now Playing output sheet, with lossless FLAC pass-through, WAV compatibility fallback, and adaptive direct streaming.
- **Background playback**: music keeps playing through the foreground media service after you switch apps or swipe NeriPlayer out of Recents.
- **Floating-window keep-alive**: optional invisible 1-pixel window that makes it less likely for the system to freeze background playback.
- **Playback behavior**: fade in/out, crossfade, pause on Bluetooth disconnect, mixing with other apps, and audio focus policy. Resume position and play mode are restored on launch.
- **Disliked list**: while a NetEase song plays, open More on the player page and tap "Don't like this song" or "Don't like this artist". It is skipped forever, a few times or for a few days; change that under Settings → Playback → Disliked list. Heartbeat mode does not recommend anything on the list. Private Radio and playlists skip it too, unless you turn off "Skip disliked songs when playing" on the same page. Songs you tap yourself still play.
- **Bilibili skipping**: SponsorBlock auto-skip and custom ranges; off by default and inactive during Listen Together.
- **Highlight detection**: the progress bar swells at the main chorus, and lower rises mark the other high points, with colours and an outline that follow the mood of the song. Tap any of them to start from its beginning. By default, labels from NetEase Cloud Music come first and on-device analysis adds to and corrects them; you can also use on-device analysis alone.

### 🎤 Lyrics

- **Line and word level**: LRC / YRC / TTML with highlighting, translation, transliteration, offset, tap-to-seek, and full-screen lyrics.
- **Generated word timing**: for Chinese (including Cantonese), English, and Japanese lyrics that only have line times, or no times at all, the app can listen to the song on the device and fill in when each word is sung. Off by default. Turning it on the first time downloads models of about 9 MB from [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3), plus a runtime of about 4 MB if karaoke is not installed; you can also save these files and import them from the device. After that it works offline, and no audio is uploaded.
- **Prepare songs**: select songs and tap the prepare icon in the tray to work out word timing, mood and highlights ahead of time, so they are ready when you play. Only the results are kept, never a second copy of the song. Songs that are not on the device are analysed in the lowest quality, without mobile data, and deleted afterwards. “Prepare songs while charging” under Settings → AI features → Prepare songs does a part every day, only while charging and on Wi-Fi. It is off by default.
- **Spatial audio (experimental)**: with headphones that support spatial audio, the voice and the bass stay in the middle, the drums in front, and the other instruments spread around you, worked out for each song. It works for ordinary stereo songs: a model of less than 1 MB is downloaded from GitHub the first time you turn it on, and each song is worked out while it plays, a few seconds after it is buffered, or ahead of time under Prepare songs. The Spatial audio settings let you choose the placement, drag the instruments around in a picture, and set the balance between voice and backing and the strength of each instrument, separately for each pair of headphones; what belongs to single instruments cannot be changed until a song is worked out, or when it is wide enough already. On the iPhone any headphones work; if Bluetooth headphones are not recognized, turn on “These are headphones” under Prepare songs. On Android, turn on “Render in the app” for headphones without spatial audio. Headphones with their own are calibrated once with the microphone of the phone when you first turn spatial audio on, which takes back the change of tone they make; noise cancelling or transparency may stay on, but do not switch it meanwhile. Calibration first listens to the room, then tries out the left and the right earbud, and says what to do when the earbud is not in place or both sides arrive as one channel; afterwards it plays the corrected sound again and drops a correction that does not help. The result is kept for each pair of headphones and can be exported and imported; headphones that have none yet use the result of another pair on the same phone. The equalizer keeps working; bass, width, surround and reverb pause, because they would make the sound hollow. It is off by default; switch it under Settings → AI features → Prepare songs, on the Space tab of the audio effects, or in the effects panel of the player, and compare. Not everyone finds it better.
- **Always calibrate word timing**: once enabled under “Sync lyrics word by word”, lyrics that already have word times are also checked against the vocals. When one fixed offset explains the difference, the lyrics are only shifted; otherwise every word is timed again. The original times can be restored at any point.
- **Line spacing**: set it between 50% and 200% in Settings → Lyrics → Lyrics and fonts. It applies to the player page, full-screen lyrics, and floating lyrics together and leaves the text size unchanged. The side island keeps its own fixed layout.
- **CC subtitle lyrics**: Bilibili songs can use the video's CC subtitles, with track selection and an auto-generated fallback.
- **Simplified/Traditional conversion**: shows Chinese lyrics in the script of your system language (or of the app language, if you picked Simplified or Traditional Chinese in the app), with separate forms for Taiwan and Hong Kong, and picks characters by the word (头发 → 頭髮, 以后 → 以後). It applies everywhere lyrics are shown, from the playback page to floating and Bluetooth lyrics, and leaves the kanji in Japanese lyrics alone. Only the display changes: saved, downloaded, and edited lyrics keep the original text, while lyric cards and copied text match what is on screen. Off by default; turn it on under “Settings → Lyrics” or in the lyric settings of the playback page. It is hidden when the system languages do not include Chinese.
- **Sources and editing**: automatic source preference (NetEase Cloud Music / Kugou / QQ Music / LRCLIB / AMLL), plus manual matching and editing.
- **External output**: floating lyrics, status-bar lyrics, SuperLyric, Lyricon, Bluetooth lyrics, and car display.
- **Side island**: another way to show floating lyrics, under “Settings → Floating and external lyrics → Display”. Lyrics run down the side of the screen and light up as they are sung; lines without word times advance evenly over the line.
  - Drag it to change its height or switch sides. Push it into the edge to fold it into a thin line in the cover color, and tap the line to open it again.
  - Lines containing English or other horizontal scripts are shown upright on a small card instead.
  - It folds into the thin line during intros, instrumental breaks and songs without lyrics, and opens again at the next line.
  - On Android 12 and later, with window blur enabled by the system, it uses a glass look that follows the system light or dark mode. When blur is unavailable, for example in battery saver, it falls back to a solid cover color.
- **ColorOS lock-screen lyrics**: experimental; needs Root or Shizuku and depends on ROM support.

### 🎙️ Song recognition

Tap the microphone icon at the top right of Explore. There are three ways to listen:

- **Microphone**: hears what is playing around you. If NeriPlayer itself is playing, it pauses and does not start again by itself; press play to go on. In a Listen Together room it does not pause, because that would stop the whole room.
- **Other apps**: hears the sound of another app on the phone, on Android 10 and later. The system asks whether to share the screen. Only the sound is used, not the picture. After allowing it, switch to the other app and play the song. A notification tells you the result. Some apps do not let others record their sound; use the microphone then.
- **File**: pick an audio or video file. Only its first minute is used.

The app asks after 6 seconds of sound, and goes on to 9 and 15 seconds when the answer is not certain. Results are sorted by confidence and marked high, medium or low, and several versions are listed so you can compare them. Tap one to play it: it takes the place of the current song, and the rest of the queue is kept. The menu on the right adds to favorites, downloads and queues.

NetEase Cloud Music is the recognition service for now, and no login is needed. After too many tries in a short time it refuses for a while, so wait a minute. Humming, live covers and very noisy places are usually not recognized.

### 🗂️ Library and local management

- **Add to NetEase playlists**: while playing a NetEase song, open the top-right three-dot menu, choose “Add to NetEase playlist”, and pick one of your playlists.
  - Requires sign-in and a network connection.
  - It also works when the song falls back to Bilibili or local audio, and for songs downloaded from NetEase.
- **Category browsing**: local, favorites, NetEase Cloud Music, YouTube Music, and Bilibili entries. YouTube Music can be disabled entirely, and Bilibili music can be hidden from the home page alone.
- **NetEase podcasts**: on Home, in the library and in search. To hide them everywhere, turn off **NetEase podcasts** under **Home and library → Start and input**. Switch to **NetEase podcasts** on the Explore tab to browse by category and search podcasts and episodes, no sign-in needed. The **NetEase podcasts** tab in the library lists what the signed-in account follows and marks how many episodes are new. An episode of any length picks up where you left off, and the list shows how far you got. The player tells you when it does so; tap **Start over** to hear it from the beginning. This follows **Remember playback progress** in the playback settings. Episodes play, download and go into playlists like any other song, and subscribing or unsubscribing also changes the NetEase account. Which updates you have already seen is kept on this device only.
- **Local Radio**: under **Library → Radio**, pick today’s mood, the occasion (studying, a workout, a commute and so on) and what you want to hear (instrumental, languages or genres, several at once if you like), and it keeps playing from the songs whose mood was analyzed. **Play from** limits it to some playlists. The auto playlists below are made by mood, occasion and kind, the longest first, and update themselves as more songs are analyzed. Hold one to select several: play or download them together, add them to another playlist, or save each as a local playlist. It needs 30 analyzed songs to start; with fewer than 37 songs to play from it needs 80% of them, at least 10. If there are too few, choose playlists to prepare right on the card.
- **Last played**: a playlist, album, artist or podcast opens at the song you played last and marks its row; long audio and podcasts show how far you got. The list stays where it is when that song is already in view, or you have scrolled or searched yourself.
- **Song subtitles**: under **Home and library → Show song subtitles**, on by default. Song lists and the player show the translated title from NetEase Cloud Music in lighter brackets after the song name, or the first alias or film note when there is no translation. Downloads keep the subtitle, so it is there offline too. Copying a song name copies the main title only.
- **Search by translated title**: in playlists, the library, the download manager and the play history you can find a song by its saved translation or alias, or by the pinyin or pinyin initials of its name or translation. For example, “幻昼”, “huanzhou” and “hz” all find “Illusionary Daytime”. This also works while subtitles are hidden.
- **Home discovery**: the domestic home shows charts, daily picks, radar playlists, and NetEase podcasts. Parts you do not want can be turned off under **Home and library**. To choose which types of YouTube Music recommendations appear on the international home, open **Home and library → Your recommendations** and toggle tracks, playlists, albums, or artists. Each home keeps its own layout.
- **Search**: per-platform search, with paging on NetEase Cloud Music, Bilibili, and YouTube Music.
- **Find songs by lyrics**: type a line of lyrics into the search field under Library → Local → Playlists. Each result shows the matching line and the playlist it is in; tap one to play from there. Two Chinese characters or four letters are enough. Simplified and Traditional Chinese and letter case are treated as the same, and translations are searched too.
  - Lyrics already on the device come first: the lyrics cache left by NetEase songs you have played, and lyrics saved with a song (matched or edited by you). Local playlists, favorite playlists, downloads, play history, and cached NetEase playlists are covered.
  - When nothing on the device matches, the line is sent to NetEase Cloud Music, then to QQ Music if no certain match was found, and the song names they return are looked up in your playlists. Results whose lyrics could not be compared say so. When there are already results, or the words were typed in the artist, album, or folder view, this only happens after you tap “Look up translated titles and lyrics online”. Fewer than four Chinese characters or eight letters are only looked up as a title, not as lyrics. Nothing is sent in offline mode or with “Local music only” on.
  - “Show in playlist” to the right of a result opens that playlist, scrolls to the song and shows the line there. When the song is in several playlists you pick one first. Songs that are only in the play history have no such button.
  - The search field inside a local playlist, a NetEase playlist or album, the NetEase cloud drive, a YouTube Music playlist, or a Bilibili favorites folder or collection searches lyrics too, only within that playlist. Matches by title and artist come first, matches by lyrics follow. Nothing is sent on its own while the playlist is still loading.
  - **Find songs by translated title**: the same search field also knows translated titles and aliases. Typing 幻昼 finds “Illusionary Daytime” in your playlists, and the result says “Also known as 幻昼”. NetEase Cloud Music, QQ Music and Bilibili are asked in that order. A song only counts when a platform states the other title, or a video title names both titles and the artist.
  - Lyrics inside audio file tags, and lyrics that exist only on YouTube Music, Bilibili, or a music server, are not searched on the device. Those songs can still be found by the name the online lookup returns.
- **Link recognition**: paste a share text with a title or short link to resolve NetEase Cloud Music, Bilibili, and YouTube Music content.
- **Import and batch artwork**: share import and folder scanning, plus one-tap batch matching and embedding of lyrics and artwork for local songs.
- **Batch song completion**: available only in local playlists. Tap the sparkle icon in the top bar, or select several songs and choose “Tidy up song info” from the overflow menu. The tool recognizes songs from Bilibili video titles and fills in the title, artist, cover, lyrics, and translation. It can also listen to the vocals to pick the matching lyrics and generate word timing. Every result can be checked before saving, and the original title and cover can be restored. To use this feature with songs from a cloud playlist, add them to a local playlist first. While matching runs, songs are already sorted into ready, to check and the rest, and the number of songs handled at once can be changed.
- **Local artists and playlists**: grouped by display artist, with sorting, block insertion, and undo for deletions.
- **Handle several songs at once**: long-press a song in a playlist, album, podcast, play history, the download manager or a music server to select songs. A tray rises at the bottom.
  - **Play next** and **Add to queue** place them all in one go. They keep the order of the page, songs already in the queue move there, and the song that is playing stays where it is.
  - The icons above add the songs to your favorites or to a playlist and download them; where the list can be changed, they can be deleted or removed as well. Songs that are already favorites are skipped, and the notice offers an undo. There is no download when only local files are selected.
- Playlist sorting by album or track number and the local Albums view ignore source prefixes such as `Netease`, `网易云-` and `QQ-`. The original album metadata stays intact.
- Songs downloaded from NetEase get their track number, disc number and album artist written into the file, so a local album follows the order of the original one and duets stay in it. For older downloads without this information, opening the local library looks them up once on NetEase Cloud Music by song ID. The result is kept on the device and the files are not changed. Nothing is looked up in offline mode or with “Local music only” on.
- **Song encyclopedia**: genres, language, BPM, credits, comment previews, similar songs, and related playlists.

### ⬇️ Downloads, cache, and storage

- **In-app downloads**: multi-platform audio with resume and startup recovery, 6 concurrent by default (adjustable 1–8).
- **Ask for quality before downloading**: turn it on in Settings → Downloads, and a dialog asks for the quality before every download you start yourself, for one song or several. The choice counts for that download only, and Cancel downloads nothing. Each source has its own choice; songs from a self-hosted server have nothing to choose and are not asked about. Off by default. While it is on, the other download quality options are hidden, but automatic downloads still follow them.
- **Auto-download favorites**: turn it on in Settings → Downloads, and songs added to My Favorite Music are downloaded automatically over Wi-Fi. Off by default. When you turn it on, you can choose to download the songs already in the list too.
- **Custom directory**: SAF directory and filename templates; existing downloads migrate when you switch.
- **Cache limit**: the audio cache is capped at 1 GB by default.
- **Keep recent plays**: a 0–1000 track slider keeps recently played songs; the current track is always protected.
- **Local import cache**: Settings → Storage and cache → Clear Cache removes extracted covers with no remaining references and temporary scan indexes.
- **Cover retention**: covers still used by history, statistics, or other records are kept; covers used in the current session are reconsidered after the next cold start.

### 🔄 Sync, stats, and backup

- In Settings → Accounts → Cross-platform sync → NetEase song favorites sync, choose where the player saves favorite NetEase songs. Two-way sync merges existing favorites first, then syncs additions and removals. It refreshes when you return to the app, and you can also sync manually from the same setting.
- After signing in, you can turn on [NetEase playlist sync](./images/netease-playlist-sync.png) separately on the same page. Using the heart on a playlist or its long-press menu saves the change locally, then adds or removes that playlist in your NetEase favorites. Existing favorites are not uploaded, and bulk removal stays local. If you are offline or sync fails, the local change is kept without automatic retries.
- **GitHub / WebDAV sync**: playlists, favorites, recent plays, deletion records, and playback stats, stored on remotes you own.
- **Playback stats**: explore track, artist, and album rankings, listening days, and listening by weekday and hour. Browse by day, week, month, year, or a custom date range. With sync enabled, recorded hourly totals are available across devices. Each listening interval's exact start and end times stay on the device that recorded it.
- **Music moods** lets you explore the different moods in each song. On-device analysis combines audio with common expressions in Chinese, Japanese, English and Korean lyrics. When lyrics are missing, the title provides a weak clue. Playback stats summarise moods, genres and tags by listening time. Select a mood to see its songs. With sync enabled, the recognised moods, tags and tempo travel with the listening statistics, so other devices do not have to analyse the songs again; highlight positions are still found on each device.
- **Traffic stats**: split into Wi-Fi, mobile, and roaming.
- **Backup and restore**: playlist JSON import and export.
- **Configuration export**: excludes login state by default; optionally encrypted with auth included.

### 🎨 Interface and personalization

- **Two UI styles**: Material You and a preview **Clean** style, which supports liquid glass.
- **Theme and display**: dynamic color, custom background, custom app font (import a local `.ttf` or `.otf` font file and reset to the system font anytime), lyric font size, and UI scaling (0.6–1.2x on phones, 0.6–1.5x in car mode).
- **Fluid background**: a cover-colored `RuntimeShader` background on the player page that reacts to audio (Android 13+).
- **Desktop and car**: three widget sizes with standard and fully transparent variants; the mini player uses sharp artwork and bottom playback controls. Launcher shortcuts and Bluetooth car metadata are supported.
- **Large screens**: tablet landscape pins a full lyrics column; phone landscape switches between cover and lyrics. On a half-folded foldable, the cover stays above the hinge with the title and controls right below it.
- **TVs and TV boxes**: on Android TV, Google TV, and projectors the app switches to a separate TV interface, and the arrow, OK, and Back buttons reach everything. The app opens with the focus on the play button, so one press starts the music. Left and Right switch the pages at the top, and the common options are under Settings. Hold OK or press Menu for more actions on a song; the play, pause, skip, and fast-forward buttons control playback directly. To sign in to NetEase Cloud Music or Bilibili, scan the code on the TV with your phone. GitHub and WebDAV sync are under Settings too; for long entries such as a token or a server address, choose "Fill in on your phone", scan the code, and type there while both devices are on the same network. Moving and selecting with the remote plays a short key sound, which you can switch off under Settings → Interface
- **Android head units**: cars get their own interface. The player always stays in view, buttons and text are larger, and one tap skips a song, opens the lyrics, or changes the list. Arrow keys and knobs work as well
- **Driving mode**: tap the small car at the right end of the tab bar in the car interface. It keeps a player with large buttons and lists that start with one tap, and you can say the song you want if the unit has speech recognition. Lyrics, settings, sign-in, and typing are put away; tap Exit after parking to get the full interface back. The app opens the way you left it. Cars that run Android themselves turn it on while moving. Most aftermarket units do not tell apps whether the car is moving, so tap it yourself there

  ![Driving mode on a wide and an upright screen](images/car-driving-mode.webp)

- **Mods on the TV and in the car**: install and manage them under Settings → Mods, LX Music source scripts included. Choose "Send from your phone", scan the code, then pick a file or paste a link on the phone while both devices are on the same network. You can also type a link or pick a file on the device itself. The permissions are listed for you to confirm, as on the phone. To edit a mod or write your own, use the phone and send the finished file over. Buttons that mods put on Home and Explore appear in a row on Home and Search, and the pages they put in Library each get a section there
- **Changing the interface**: the app picks the phone, TV, or car interface by itself. If it guesses wrong, or you want every option of the phone interface, change it under Settings → Theme and display → Interface. On a TV or in the car it is under Settings → Interface
- **Auto-hide mini player on scroll**: enable “Auto-hide mini player on scroll” under Settings → Theme and display → Display (off by default). When enabled, scrolling down hides the bottom playback card, and scrolling up, switching pages, or jumping back to the top shows it again. It stays visible while you are selecting several songs.
- The system navigation bar stays visible by default. On tablets, you can enable “Hide system navigation bar in landscape” under Settings → Theme and display. If this option appears on a car display, leave it off to keep vehicle controls accessible.

### 👥 Listen Together

- **Unified entry**: switch between Cloud and LAN using the sliding tabs under Now Playing → More → Listen Together. The tablet mini-player and Settings use the same grouping.
- **Rooms**: create or join a room with real-time WebSocket sync.
- **Joining**: the first join needs an invite key; reconnects use a member key.
- **Synced state**: host / listener roles, repeat and shuffle modes, clock-offset correction, and host offline recovery.
- **Playback candidates**: the host can share up to 3 candidates; listeners resolve them with their own quality policy first.

- **LAN Listen Together** lets devices on the same Wi-Fi discover rooms or join by address. Manage rooms from the speaker button in the player, Now Playing → More, or Settings → Listen Together. The host can share audio, cover art, and lyrics. Members can play and pause by default. The Progress permission controls both skipping and seeking and is enabled by default. They can see the room volume and adjust their own device volume and timing offset. If the host grants volume control, members can also drag the room volume slider to adjust all devices together or change just the host device’s volume. Permission settings are saved on the host device. LAN rooms run separately from cloud rooms and currently do not support USB exclusive output. See the [module documentation](../modules/ltwlan/README.md).

### 🧩 Mods

- **One file is one mod**: install a `.zip` or `.js` file from storage or a link under Settings → Mods. One switch turns it on, and you can disable or uninstall it at any time.
- **Eleven are built in**: LX Music sources, Festivals, Snowfall, Falling petals, Drizzle, Fireflies, Fireworks, Sky lanterns, Aurora, Starry sky and Cover ripple.
- **What they can change**:
  - Content: music sources, lyrics, search results, the queue, song details, playlists and Home recommendations, or all of Home.
  - Looks: the dynamic background, visual effects, how the cover moves when the song changes, icons, the theme color and app texts.
  - Controls: gestures, vibration, volume, and sound processing such as bass and reverb.
  - Interface: menu items, dialogs, messages at the bottom of the screen, pages of their own, buttons and tabs in the top bar, and cards on Home, in playlists and in the player.
- **Playlists and accounts**: with your consent a mod can read and change local playlists, see your listening history and downloads, and read and change playlists in your NetEase Cloud Music, Bilibili and YouTube Music accounts. It never gets your credentials.
- **Permissions**: listed one by one before installation and adjustable later. An update that wants more asks first, and Activity shows what a mod has done.
- **Write your own**: a guide for new mods, an editor with completion, checks and trial runs, and a connection for AI apps. A mod can have several files, and you share it as one exported ZIP.

See [Using mods](#using-mods) for how to use them and what to look out for.

### 🛟 Stability and diagnostics

- **Offline mode**: detects network state and uses only local files and cache when offline.
- **Safe mode**: after a JVM / Native crash or system ANR, enter safe mode to export logs.
- **Developer mode**: tap the version number 7 times to enable debug probes and the log viewer. It can also show the TV and car interfaces on a phone.
- **In-app updates**: check manually anytime in Settings → About → App updates and choose the Release, Nightly, or CI channel. Automatic checks are off by default; turn them on during setup or on that page. They apply to Release only. Delta packages are preferred, every package is verified with SHA-256 before installing, and a failed patch falls back to the full APK.
- **When GitHub can't be reached**: the app first tries GitHub's other download address. If that fails too, it asks whether to turn on a GitHub proxy. The proxy is off by default. Once it is on, downloads may go through it or straight to GitHub, whichever works. It is only used for app updates and for the files that karaoke and word timing need, and is run by third parties who can see your IP address and the files you download. If one of those downloads fails because GitHub can't be reached, a button to turn on the proxy appears below the error. You can switch it on or off on the App updates page, or enter your own proxy address (https, the kind that goes in front of a GitHub link). On a TV, both are under Settings → About. No connection and a wrong device clock are reported separately, because a proxy cannot fix them.
  If installation stops, tap **Retry** to try opening the verified APK in the system installer. If that fails, open the release page and download the APK for your device’s architecture.

---

## Platform support

### NetEase Cloud Music

- Login, search, curated playlists, albums, cloud storage, playback, downloads, lyrics, and metadata completion.
- Playback fallback when permission is missing; local favorites can sync to "My Favorites".
- Artist pages, song encyclopedia, and artist following.
- Comments support hot / latest / recommended sorting, nested replies, and copy; signed-in users can like, post, and reply.
- Subject to platform rules and account permissions.

### Bilibili

- Web and QR login, video search, created and subscribed favorites, and collections.
- Multi-part videos play and download as audio.
- Home shows Hot and Original music charts and popular music videos.
- Link recognition keeps the selected part and restores collection context from `season_id`.
- Comments support hot / latest sorting and nested replies; signed-in users can interact.
- Audio-focused; no full video feed.

### YouTube Music

- The app uses your SIM card, system language, and time zone to decide whether you are in mainland China. You can also choose under Settings → Language and content → Region. With International selected, Home shows YouTube Music recommendations, and NetEase and Bilibili stay out of the way until you sign in to them. Explore supports songs, videos, artists, albums, featured playlists, and community playlists.
- You can change the app language at any time. With the region set to International, select your content language and region on the same page. Under Content and discovery, choose how playlists are recommended and whether to hide explicit content or music videos. The globe icon on the international home screen opens this page. Devices with their system region set to mainland China default to Simplified Chinese for the content language and Japan for the content region.
- Eligible signed-in sessions renew automatically. Account settings show the renewal status. Network settings support HTTP and SOCKS5 proxies and DNS over HTTPS (DoH).
- Content access is subject to platform rules and account permissions.

### Self-Hosted Music Server (Navidrome / OpenSubsonic)

- Browse and search albums, songs, and artists; view an artist's albums.
- Uses the existing player, artwork, and lyrics.
- Supports local favorites (optionally kept in sync with the server), original-file offline downloads, and editing the playlists and ratings on your server.
- Preview with limited testing; Listen Together and profile migration are not wired up yet.

### QQ Music

- Now Playing metadata and lyric completion.
- No login, playback, or library pages.

### Sources from mods

- A source you installed or wrote appears in Explore, Library and search. If it needs an account, sign in under Settings → Accounts.
- If a source lets you add songs to its playlists, it has a group of its own at the top of "Add to playlist" on the player page. Open it to pick a playlist or make a new one. For several songs, select them first and use the menu.
- Each mod decides what it can search and play and whether its playlists can be changed. The app ships and recommends no sources, see [Using mods](#using-mods).

### Local Audio

- Share / open import, device and folder scanning, and playback.
- Add a folder or scan the whole device under Library → Local → Folders, then browse by folder, album, or artist. Songs recognized as NetEase tracks show as downloaded.
- If songs are found but do not play after an update, check the permission to read local music, then scan the same folder again. When the system media library has been rebuilt, songs at the same path get a new playback address and keep their playlist order and your edits. There is no need to reinstall the app or delete files.
- Folder and album pages sort like playlists: by file name, title, duration, play count and more. In multi-select you can drag songs or move them to a position, and you can save or import a custom order. Each page remembers its own.
- After the first import the library updates itself when the app starts, when you open Folders, or when the system media library changes: new audio files are added, edited tags are re-read, and entries whose files are gone are removed. Songs you left out and songs or folders you removed do not come back, and other playlists and the files themselves are untouched. Turn it off under Settings → General → Auto-update local music.
- Artist grouping, sharing, and playlist management.
- **Auto-sync remote sources into a local playlist**: Tap the sync icon in any custom local playlist (or choose **Auto-sync sources** from the playlist's overflow menu in Library) to link one or more signed-in NetEase playlists and Bilibili favorite folders. Entries stay updated automatically as tracks are added or removed in the source platforms (when opening the playlist, returning to the app, or via periodic background sync). Manually added songs are preserved, including ones you removed and added again yourself and ones you also added on another device, and an incomplete or failed fetch never deletes existing tracks. Synced songs you delete from the playlist are not added back; to restore them, unlink the source and select it again. Songs the platform has taken down are not added, and ones synced earlier stay in the playlist. When unlinking a source, you can choose to keep its songs or remove tracks synced exclusively from that source.
- **Sync new songs to NetEase**. Enable this option for one NetEase playlist you own. Only new NetEase tracks added on this device are sent. Existing songs, other services and scanned files are excluded. Once a song is confirmed on both sides, removing it on NetEase removes it here unless another source still has it. Local removals stay local. Turning off auto-sync, disabling the source or unlinking it stops uploads and clears pending additions.

When online, tap a desktop-synced Bilibili multipart video in My Favorite Music or a local playlist to choose which part to play.

---

## Connecting a music server

> [!WARNING]
> Preview version with limited testing. Compatibility and stability vary by server, library, and network. Listen Together and profile migration are not wired up yet.

1. Under Settings → Accounts → Music servers, enter a name, address, username, and password, then save once the connection check passes.
2. Use the server's base address, such as `https://music.example.com:4533/navidrome/`. Ports and reverse-proxy subpaths are fine; leave out `/app/` and `/rest/`.
3. Open Library → Music servers, pick a profile, and browse or search albums, songs, artists, playlists, favorites, genres, and radio stations. Open an artist to see their albums, plus a biography, top songs, and similar artists when the server knows them. Playlists include your own and those other users share with you; Favorites are the songs, albums, and artists starred on the server, and albums and artists can be favorited on their own pages. Radio lists the internet stations an administrator added on the server's website; tap one to play it. Stations cannot be downloaded. The TV and car interfaces list playlists and albums here, playlists first.
4. Switching categories keeps your query; searching inside an album filters only that album. When at least one music server is enabled, you can also use Explore → Music servers to search songs, albums, and artists across servers, browse newest, recently played, frequently played, and highest rated albums, or play a random song mix.
5. Play a song, or add it to favorites, the queue, or a playlist. Add to playlist lists the playlists in the app and those you may change on the song's server. Under Playlists you can create a playlist on the server; the menu at the top right of a playlist renames, shares, or deletes it, and long-pressing songs lets you select and remove them. Rate, in a song's menu, saves the rating on the server; Play similar songs starts with that song and continues with similar ones chosen by the server, which needs a service such as Last.fm connected. Create public link, also in the menu of albums and playlists, makes a share on the server: anyone with the link can listen without signing in, and the server must have sharing turned on. The menu next to the server name saves the current queue to the server, continues the queue of another device here, and lets administrators scan the server for new music. These changes are written to the server right away and show up in other clients. Favorites stay in the app by default. Turn on Music server favorites sync, under Favorites or Settings → Accounts, to keep My Favorite Music and the songs starred on the server the same: the first sync merges both lists, and after that a change on either side also changes the other.
6. Lyrics come from the server's structured lyrics first, word by word when the server has word times, then the standard lyrics endpoint; when server lyrics are missing, the player reuses the local-song online lyric matcher while respecting manual edits, explicit clearing, and lyric-source preferences. Matches stay in the client without modifying server files.
7. Long-press a song or select several, then choose Download. If the server allows it, files keep their original format, with progress and retries in the download manager.
8. Finished downloads appear under Local music → Downloaded and stay playable offline or after you remove the profile.

**How it works**

- **Directory cache**: opening a profile loads and caches the full album, song, and artist directories. Searches use the local directories. Albums, songs, and artists are reused for 24 hours. Playlists and favorites are read again after one minute, so changes made in another client show up when you reopen them.
- **Manual refresh**: refresh after library changes; a failed refresh keeps the existing directories.
- **Media loading**: the cache holds metadata only. Artwork loads on demand and audio is fetched on playback or download.
- **Artist images**: server images first, otherwise the cover of the artist's last song that has one.
- **Credentials**: profiles and passwords live in encrypted local storage and are not migrated by sync.
- **Editing**: only the name and password can be changed. A new address or username needs a new profile, and existing playlist entries do not migrate.
- **Artwork sync**: covers sync as endpoint URLs without authentication parameters; private servers still require sign-in.
- **Multiple devices**: another Android device or the desktop app can load these covers once the same address and username are added.

See the [API contract](./music-server-api.md) for protocol and client behavior (Chinese).

---

## Using mods

A mod is one `.zip` or `.js` file. It can add a music source, change backgrounds and icons, add visual effects, rewrite lyrics or app texts, and bring gestures, vibration and pages of its own. It can even replace Home. Find them under Settings → Mods.

**Bundled mods**

They come with the app. LX Music sources and Festivals are on by default, the others are off:

- **LX Music sources**: open its page to import custom source scripts for LX Music from a file or a link. Explore then gets a tab named after the script, where you can search the platforms it supports. The app ships no source scripts and recommends none
- **Festivals**: on a festival the navigation icons change, a small ornament appears next to the Home title, and the greeting follows. Ordinary days look as usual. To keep the look of one festival all year, choose it under Always show
- **Snowfall, Aurora** and others: an effect or a different background for the player page, with sliders for amount, color and so on

**Installing a mod someone else wrote**

1. Choose From a file or From a link. On a TV or in the car you can scan a code and send it from your phone.
2. The sheet lists every permission it asks for, every website it can reach and, for a ZIP, the files inside. Go through them and turn off what you do not want to give.
3. Tap Install. You can change permissions, disable or uninstall the mod on its page at any time. Uninstalling also deletes its saved data, settings and sign-in. Songs from it stay in your playlists but can no longer play.

If an update asks for more permissions, it waits for your answer first.

While you use a mod and it needs a permission that is off, the app asks whether to allow it. After refusing twice you can also choose "Don't ask again". To be asked again, open the page of the mod and tap "Ask again".

**How to judge a mod**

- A mod that only changes the look does not need network access. If it asks for it, find out why
- "Can reach any website" means it can send whatever it receives anywhere. LX scripts all need this by design, so import only those you trust
- Mods never see your sign-in details on other platforms and cannot read files on your phone. See the [security notes](./mod/security_EN.md) for details
- To see what a mod has done since you installed it, open **Activity** on its page. It lists the sites it reached, the playlists it changed and what was refused, in order of time

**What the common permissions mean**

Permissions that only change the look, such as effects, icons and the theme color, are safe to give. The ones below touch your content or accounts and deserve a closer look. All others are explained when you are asked for them:

| Permission | What it allows | When to give it |
|---|---|---|
| Internet access | Reach the websites listed. "Can reach any website" means anywhere | For features that need the network, such as sources and sync |
| Account sign-in | It receives the account name and password you type into its sign-in form | Only to an author you trust, once you know which platform you are signing in to |
| Read your listening history | What you played, on which day and for how long | To mods that make statistics. If it also has network access, consider whether it might send this away |
| See your platform accounts, change your platform accounts | Read or change your playlists on NetEase Cloud Music, Bilibili and YouTube Music | To keep playlists in step across platforms. It never gets your credentials, and it asks every time before removing or unliking songs |
| Change your playlists | Create, rename and sort playlists, add and remove songs | To mods that tidy up playlists. Deleting a playlist always asks first |
| Replace interface text | Rewrite texts in the app, including button labels | To translations and similar mods. The pages for managing and authorizing mods are not affected |
| Take over Home | Show its own page as Home, or decide the order of its parts | When you want a different Home. "Use the app's own Home" is in the title bar and in Settings, and your Home settings are kept |
| Open a port, port for the local network | Let other apps on the phone, or devices on the same Wi-Fi, use the mod | For a web remote or shortcuts, and only on networks you trust |

**When a mod has taken over Home**

With the permission to take over Home, a mod can show its own page there. The Home options in Settings are then greyed out. A note above them says which mod is in charge, and its own settings are listed below. Tap "Use the app's own Home" to go back. Disabling or uninstalling the mod, or taking the permission away, does the same, and your earlier Home settings are still there. A mod that only changes the order leaves these options usable.

**When a source says a song cannot play**

Some sources tell you the reason: only a clip is available, a membership is required, or the song is not offered in your region. There may be a button that signs you in or opens an explanation. A song marked as a clip is never cached as the full song. The mod writes these messages, the app only shows them.

**Ordering sources**

Long-press a source tab in Explore and drag it to change the order. Several mod sources can be ordered the same way. Explore opens on the first one. The same order is under Settings → Home and library → Explore source order.

**Editing the source**

Every mod's page can open its source for editing, and changes apply as soon as you save. Bundled mods can be restored to the original. To write one from scratch, tap **New mod**. It guides you from the first choice to the finished mod, and an AI can write it for you, see [Writing mods on the phone](./mod/editor_EN.md). The full reference is in the [developer docs](./mod/README_EN.md).

**When something goes wrong**

A mod that stops answering, uses up its memory or crashes the process it runs in three times within ten minutes is turned off. Ordinary script errors are only logged. A mod that crashes the app is turned off at the next launch. In both cases a dialog names the mod and the reason. Its settings and data are kept, and you can turn it on again on its page. If the app cannot tell which mod it was, it enters safe mode, which lists the mods in use at that moment. You can disable only those or all mods.

---

## Sync

NeriPlayer can sync metadata to **your own** GitHub repository or a WebDAV remote file. Repositories created in-app are private by default, and you can also attach an existing one.

**Synced objects**: local playlists, favorite playlists, recent plays, recent-play deletion records, and playback stats.

### Usage

1. Open Settings → Backup and restore.
2. For GitHub, create a Personal Access Token with the `repo` scope.
3. Validate the token, then create the default private repository or attach an existing one.
4. Enable automatic sync, or tap Sync now.

New installs use V5 directly. After an update, a dialog asks you to confirm that every device is updated, and syncing stays paused until you do. Update every device that participates in sync first, then confirm and sync immediately to migrate the address.

### Behavior

- 🔒 **Credentials**: the GitHub token and WebDAV password are stored in `Android Keystore + EncryptedSharedPreferences`.
- ⚠️ **Transport**: plain-HTTP addresses show a cleartext warning.
- 🔄 **Scheduling**: a change syncs after 5 seconds, plus an hourly periodic sync.
- 🔀 **Merging**: playlists, history, stats, and deletion records use a three-way merge. This is background two-way sync, not real-time push.
- 📦 **Remote format**: V5 uploads ZSTD chunks incrementally and stores each lyric once.
- 🧷 **Write protection**: strong-ETag conditional writes are preferred; Nutstore and similar services check manifest fingerprints instead.
- 🔓 **Encryption**: remote files are not end-to-end encrypted.

---

## Listen Together deployment

NeriPlayer includes Listen Together. You can deploy your own server or use one deployed by someone else.

- In-repo server source: `np-submodule/NeriPlayer-LTW`
- Public deployment template: [TheSmallHanCat/NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW)

The server runs on **Cloudflare Workers** and **Durable Objects** and syncs in real time over WebSocket.

### One-click deploy to Cloudflare Workers

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/TheSmallHanCat/NeriPlayer-LTW)

In the app's Settings you can set the server address, test availability, and reset the local Listen Together identity.

- Room IDs are 6 readable characters.
- Nicknames are 1–24 characters: Chinese, Latin letters, and digits.
- The first join must use the key in the invite link.
- Cloud rooms support online tracks. LAN rooms also support local audio.

For the full protocol, event model, and deployment details, see [np-submodule/NeriPlayer-LTW/README.md](https://github.com/TheSmallHanCat/NeriPlayer-LTW#readme).

---

## Known issues

### Network

- Use split-tunneling rules for third-party platforms; a global proxy can make some APIs return unexpected data.

### Downloads

- Downloads use the in-app manager rather than the system download service. They support resume and startup recovery, within the app's background lifecycle limits.
- Manual cancel clears checkpoints and partial files; only network-policy pauses and recoverable errors keep resume state.
- A custom SAF directory is easier to access externally, but scanning, migration, and writes are slower than in the app's private directory.

### USB exclusive output

- Needs a compatible DAC and a foreground service. If playback stops with the screen off, lift battery and background restrictions as prompted in Settings.
- UAC2 asynchronous mode needs a single explicit feedback endpoint and a supported clock topology; implicit feedback and unverifiable topologies are unsupported.
- Turn off USB exclusive mode to use system audio output.
- Phone and DAC compatibility needs real-device checks.

### Audio output

- 32-bit high-resolution output bypasses loudness leveling, channel balance, audio visualization, and in-app playback speed. Turn it off when you need those features.
- If a song plays without sound, open More on the player page and tap "No sound?" to switch to compatible playback: the app decodes AAC, MP3, Opus, and Vorbis itself instead of using the phone's decoder, which may use slightly more battery. You can also turn it on or off under Settings → Playback.
- Karaoke needs an arm64 processor and about 3 GB of memory or more. It supports mono and stereo audio at 44.1, 48, 88.2, 96, 176.4, and 192 kHz, and plays the original for anything else. Some vocals can remain in the accompaniment, and results vary between songs.
- On older ARM64 devices without LSE, tap Download once in karaoke or generated word timing after upgrading to get the shared [compatible runtime](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) (about 2.8 MB). Installed models of the same version are reused. For offline import, select this ZIP alongside the karaoke files or the lyric timing offline pack.
- Generated word timing needs a 64-bit processor, and only songs up to 15 minutes are processed. Online songs that are not fully cached are loaded once more in the lowest quality, which is deleted after listening. On a metered network this is skipped and the song has to be fully cached first; the same goes for songs from music servers and audio relayed by a listen-together room. Cantonese lyrics are matched by their Mandarin reading, so they are less accurate. Lines that cannot be matched stay line-synced.
- DLNA / UPnP casting requires the phone and renderer on the same LAN; while casting, decoding happens on the remote renderer so local DSP effects, karaoke, and playback speed are bypassed.

### Bluetooth car

- AVRCP has no lyric field, so car lyrics are sent through the track title field. Refresh rate and artwork depend on the phone OS and head unit.
- Android Auto uses its standard in-car UI.
- There is no separate build for Android Automotive OS, where the car itself runs Android. Install the same package; the library can also be browsed and played from the media center of the car. Whether third-party apps can be installed is up to the car maker, and so far this has only been tried on the official emulator.
- Car projection hosts such as CarLife mixed casting on OPPO Car+ read the system media session to fill the in-car card and to control playback. The card's favorite button appears only for songs that can be favorited directly. The host's lyric panel, play mode button and media app entry depend on its certified app list and cannot be enabled from the app side.

### Lyrics

- Transliteration needs transliteration data in the platform response or embedded tags.
- Generated lyric cards live in the app cache directory and can be freed by clearing the cache.
- ColorOS lock-screen lyrics are experimental, need vendor support plus Root / Shizuku, and should be re-checked after system updates.

### Platform scope

- Bilibili focuses on search, favorites, collections, and audio playback, not a full video discovery feed.
- QQ Music is used only for Now Playing metadata and lyric completion.

### Sync and export

- Remote sync files are not end-to-end encrypted.
- Configuration exports exclude login state by default. If you include auth credentials, set a password and keep it safe; it is not stored in the export file and cannot be recovered.
- When concurrent updates fork the same branch, a conflict is reported and remote commits are never force-overwritten.

### Other

- Long-audio position memory never overrides a start position you set, and is not itself written back to third-party platform history.
- Listening history sync (off by default) is turned on per platform in Settings → Accounts. A NetEase song counts toward listening records and rankings after 30 seconds or when it finishes, listed under this phone's name (such as OnePlus 15); Bilibili receives playback progress, and nothing is sent while the account has history paused on Bilibili. Failed reports never affect playback and are not retried.
- When a NetEase song is played, its downloaded file or the matching file in the local music library is used before the online source, so no playback URL is requested, and the listen still counts toward that song. The local library recognizes songs by the source tag inside the file: the tag NeriPlayer writes when downloading, and the song identifier that the official NetEase client leaves in its MP3 / FLAC downloads. A matching title alone is not enough. Playing those files straight from the local library counts toward the same song too.
- Bilibili SponsorBlock queries a public API and is disabled in Listen Together rooms.
- Highlights and moods are looked up on NetEase Cloud Music by song ID by default. Songs from other sources are looked up only when they have been matched to a NetEase track of the same length; otherwise they are analysed on the device. On-device analysis reads only local files or fully cached audio, runs once per song, pauses in power saving mode, and skips audio longer than 15 minutes. Downloaded songs are analysed in the background while the device is charging, without using the network. With on-device analysis as the source, recognition makes no network requests at all and uses only lyrics already on the device. Results stay on the device; turn the features off or change the source in **Settings → AI Features**.

---

## Privacy

- No public cloud media distribution service, and no ad, third-party analytics, or crash-reporting SDKs.
- You choose and own the sync target; personal media data is never collected on a maintainer-controlled platform.
- Cache, downloads, local playlists, history, playback stats, settings, and auth data are stored on the device.
- Enabling GitHub or WebDAV sync sends metadata such as playlists, favorites, history, and playback stats to the remote you configure.
- Choosing NetEase only or Local and NetEase lets the app read your signed-in NetEase account's favorite songs and send song changes to that account.
- NetEase playlist sync is off by default. When enabled, it sends the playlist ID and your decision to add or remove it to the signed-in NetEase account. Configuration exports exclude this switch.
- Audio cache, downloaded files, cookies, and playback tokens are never uploaded to the developer.
- When a search by lyrics or translated title in the library or a playlist finds nothing on the device, the typed text is sent to NetEase Cloud Music, QQ Music and Bilibili without your account. Nothing is sent in offline mode or with “Local music only” on.
- Song recognition records only after you tap start. The recording is thrown away afterwards and never written to a file. Only a sound fingerprint computed from it is sent to NetEase Cloud Music, without your account, and the sound cannot be rebuilt from it.
- Playback history and stats are not sent to third-party platforms by default. Only after you enable listening history sync in Settings → Accounts are song / video IDs, listening time, and playback progress sent to NetEase Cloud Music or Bilibili under your account. NetEase also gets a playback device named after this phone (its device name in system settings, or the maker and model), whose ID is derived from the login and that name, not from hardware identifiers.
- Configuration exports exclude login state by default; including it exports auth and sync credentials, so set a password and keep it private.
- Android system cloud backup and device transfer are disabled by default.
- Access logs and risk-control policies on third-party platforms are handled under those platforms' own privacy policies.

---

## Reporting a problem

- Enable developer mode first (tap the **version number** 7 times in Settings). It turns on plain file logging, and crash logs are saved separately.
- Open an [issue](https://github.com/cwuom/NeriPlayer/issues) with the OS version, device model, app version, reproduction steps, and relevant logs.
- For the iOS preview, use [this form](https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml). The log is under Settings → General → App log. Export it before closing the app and attach it.
- Filter logs on Windows: `adb logcat | findstr NeriPlayer`
- Filter logs on Linux / macOS: `adb logcat | grep NeriPlayer`
