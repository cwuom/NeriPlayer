[English](./README_EN.md) | [中文](./README.md) | [Türkçe](./README_TR.md)

<h1 align="center">NeriPlayer</h1>

<div align="center">

<h3>✨ A native Android audio player uniting multi-source streaming, local libraries, self-hosted servers (preview), and word-synced lyrics 🎵</h3>

<p><strong>🖥️ Looking for the PC version? <a href="https://github.com/cwuom/NeriPlayer-Desktop">Visit the NeriPlayer Desktop repository →</a></strong></p>

<p><strong>🔬 Researchers: <a href="#for-researchers">technical documents, reading order and how to cite →</a></strong></p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases">
    <img alt="Downloads" src="https://img.shields.io/github/downloads/cwuom/NeriPlayer/total?style=social" />
  </a>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest">
    <img alt="Stable release" src="https://img.shields.io/github/v/release/cwuom/NeriPlayer?label=Release" />
  </a>
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white" />
  <a href="https://t.me/ouom_pub">
    <img alt="Telegram" src="https://img.shields.io/badge/Telegram-@ouom__pub-blue" />
  </a>
  <a href="https://t.me/neriplayer_ci">
    <img alt="CI Builds" src="https://img.shields.io/badge/CI_Builds-@neriplayer__ci-orange" />
  </a>
</p>

<p>
  <img src="icon/readme-banner.svg" width="100%" alt="NeriPlayer — Modern Music Player" />
</p>

<p>
The project name and icon are inspired by "Kazamata Neri" from
"星空鉄道とシロの旅".
</p>

<p>
NeriPlayer is a native Android app for Android 9 (API 28) and above,
focused on multi-source exploration, online playback, local control, and
user-owned data.
</p>

🛠️ <strong>Active development</strong>

<a href="https://trendshift.io/repositories/23906" target="_blank"><img src="https://trendshift.io/api/badge/repositories/23906" alt="cwuom%2FNeriPlayer | Trendshift" style="width: 250px; height: 55px;" width="250" height="55"/></a>

</div>

> [!WARNING]
> **Self-hosted music server support is in preview and has not been sufficiently tested.**

---

> [!WARNING]
> This project is for learning and research only. Do not use it for illegal purposes. Access, play, or save content only where you have the rights, authorization, or platform permission to do so.
>
> The project provides no media content, keys, or paywall / DRM / region-bypass mechanisms, and no public cloud library, media proxy, or redistribution service.
>
> You can browse, search, and play public YouTube Music content available in the selected region as a guest. Personal libraries require account authorization. Member-only and restricted content remains subject to the provider's rules.
>
> This project and its maintainer do not accept any sponsorship, donation, or commercial funding.

## For Researchers

The research-relevant parts of NeriPlayer are described in separate technical documents in English and Chinese, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Each covers the method, the origin of its parameters, results, failed attempts and limitations, and states the source of every number together with the code and model versions. Start with the [index](./docs/research/README_EN.md), which explains how numbers are classified, the timeline of each feature, the use of AI tools and how to cite.

| Document | Content |
| :--- | :--- |
| [On-device word-level lyric alignment](./docs/research/lyrics-alignment_EN.md) | Word-level alignment of known lyrics to audio in Mandarin, Cantonese, Japanese and English; two acoustic models of 1.84 M parameters operate on the original mix, followed by whole-song dynamic programming and per-line confidence decisions. Training and evaluation code is public, see [Zenodo](https://doi.org/10.5281/zenodo.25461416) |
| [On-device real-time vocal separation](./docs/research/vocal-separation_EN.md) | The two separation models of karaoke mode, streaming scheduling, CPU and NPU inference and measured energy. Training and evaluation code is public, see [Zenodo](https://doi.org/10.5281/zenodo.25507511) |
| [Music emotion and high points](./docs/research/music-emotion-recognition_EN.md) | Mood estimation and high-point detection from acoustic features and lyrics |
| [Audio DSP](./docs/research/audio-dsp_EN.md) | The native effects engine (equalisation, compression, limiting, reverb and more) and per-track loudness normalisation |
| [USB exclusive output](./docs/research/usb-exclusive-output_EN.md) | A user-space USB Audio Class 1/2 driver, asynchronous feedback and resampling |
| [Synchronized playback](./docs/research/synchronized-playback_EN.md) | Clock synchronisation and start alignment for online Listen Together and LAN playback |
| [Data sync](./docs/research/data-sync_EN.md) | Archive-based sync over GitHub / WebDAV and conflict handling |
| [Library management](./docs/research/saf-download-storage_EN.md) | Downloading, adding songs, scanning and resumable folder migration on the Storage Access Framework |
| [Benchmark summary](./docs/benchmarks/README_EN.md) | The main measurements of all documents and their test environments |
| [Resource origins and licence scope](./docs/research/resources-and-licensing_EN.md) | Licences of code, model weights, training data, icons and documents |

Readers interested in the models may start with lyric alignment and vocal separation; readers interested in audio and systems work may start with USB exclusive output and audio DSP.

**How to cite**: cite the project with [`CITATION.cff`](./CITATION.cff) in the repository root ("Cite this repository" on GitHub generates APA and BibTeX). For the lyric alignment method or models, also cite the code archive: cwuom, *Neri Lyric Alignment*, version 3.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416). For the vocal separation method or models, cite cwuom, *Neri Vocal Separation*, version 5.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511). When citing specific numbers, give the document name and the commit.

```bibtex
@software{neri_lyric_alignment_2026,
  author    = {cwuom},
  title     = {Neri Lyric Alignment: On-Device Word-Level Lyrics-to-Audio Alignment for Mandarin, Cantonese, Japanese and English},
  version   = {3.0.0},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.25461416},
  url       = {https://doi.org/10.5281/zenodo.25461416}
}

@software{neri_vocal_separation_2026,
  author    = {cwuom},
  title     = {Neri Vocal Separation: On-Device Separation of Vocals and Accompaniment},
  version   = {5.0.0},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.25507511},
  url       = {https://doi.org/10.5281/zenodo.25507511}
}

@software{neriplayer_2026,
  author  = {cwuom and {NeriPlayer contributors}},
  title   = {NeriPlayer: a native Android audio player with on-device music analysis},
  version = {3a1efb048.12210310},
  year    = {2026},
  url     = {https://github.com/cwuom/NeriPlayer}
}
```

---

## Start here

| Quick Links | Description |
| :--- | :--- |
| [For Researchers](#for-researchers) | Technical documents for researchers, reading order and citation |
| [Getting Started](#getting-started) | Download APKs, grab CI builds, or build from source |
| [Key Features](#key-features) | Playback, audio effects, lyrics, and local management |
| [Platform Status](#platform-status) | What each platform supports |
| [Connecting a music server](#connecting-a-music-server) | Connect a self-hosted Navidrome / OpenSubsonic library (Preview) |
| [Listen Together Deployment](#listen-together-deployment) | Self-host a real-time listening room on Cloudflare Workers |
| [docs/implementation_EN.md](./docs/implementation_EN.md) | Architecture, module boundaries, startup flow, and tests |
| [CONTRIBUTING_EN.md](./CONTRIBUTING_EN.md) | Development setup, pull request workflow, and guidelines |

**Highlights**

| Dimension | Highlights |
| :--- | :--- |
| **Multi-Source & Self-Hosted** | NetEase Cloud Music, Bilibili, YouTube Music, local audio, and Navidrome / OpenSubsonic (Preview) in one shared queue |
| **Lyrics** | Line- and word-synced LRC / YRC / TTML, Bilibili CC subtitles, translation, transliteration, and multi-source matching; floating, status-bar, Bluetooth / car, and system outputs |
| **Audio & Visuals** | Media3 engine, self-built DSP, 10-band EQ, AutoEQ, karaoke vocal separation, 32-bit output, USB exclusive mode, DLNA / UPnP casting; Material You and Clean themes, fluid background, widgets, and launcher shortcuts |
| **Local-First & User-Owned Sync** | Data stays on the device by default; optional metadata sync to your own GitHub repository or WebDAV remote |
| **Built-In Recovery** | Offline mode, safe mode, JVM / Native crash logs, ANR traces, and debug probes |

## About

NeriPlayer is a native Android audio player built with **Jetpack Compose + Media3**. It brings **NetEase Cloud Music**, **Bilibili**, **YouTube Music**, **self-hosted music servers**, and **local audio** into one playback and library experience. Local playback and public YouTube Music content are available to guests. Personal libraries require signing in to the corresponding platform.

- **Self-hosted music (Preview)**: connect Navidrome / OpenSubsonic under Library → Music servers to browse and search albums, songs, and artists, with the existing player, artwork, lyrics, local favorites, playlists, and original-file offline downloads (see [Connecting a music server](#connecting-a-music-server)).
- **Local-first**: cache, downloads, playlists, history, settings, and auth data are stored on the device.
- **Optional sync**: playlists, favorites, recent plays, and playback stats can sync to your own GitHub repository (private by default when created in-app) or a WebDAV remote.
- **User-owned data**: synced data goes only to storage you control, never through a maintainer-operated server.
- **Account safety**: playback history and stats are not sent to third-party platforms by default. If you want platform rankings or watch history, turn on NetEase / Bilibili listening history sync separately in Settings → Third-party Sign-in.

> 💡 **Three independent features**
>
> - **Music servers**: connect your own Navidrome / OpenSubsonic library.
> - **Listen Together**: sync playback state across devices in real time.
> - **GitHub / WebDAV sync**: sync playlists, stats, and other metadata, without audio files or music server profiles and credentials.

Architecture, startup flow, and tests are covered in [docs/implementation_EN.md](./docs/implementation_EN.md) and [CONTRIBUTING_EN.md](./CONTRIBUTING_EN.md).

### Connecting a music server

> [!WARNING]
> Preview version with limited testing. Compatibility and stability vary by server, library, and network. Server write-back, Listen Together, and profile migration are not wired up yet.

1. Under Settings → Third-party platform sign-in → Music servers, enter a name, address, username, and password, then save once the connection check passes.
2. Use the server's base address, such as `https://music.example.com:4533/navidrome/`. Ports and reverse-proxy subpaths are fine; leave out `/app/` and `/rest/`.
3. Open Library → Music servers, pick a profile, and browse or search albums, songs, and artists. Open an artist to see their albums.
4. Switching categories keeps your query; searching inside an album filters only that album. When at least one music server is enabled, you can also use Explore → Music servers to search songs, albums, and artists across servers, browse newest, recently played, and frequently played albums, or play a random song mix.
5. Play a song, or add it to favorites, the queue, or a local playlist.
6. Lyrics come from the server's structured lyrics first, then the standard lyrics endpoint; when server lyrics are missing, the player reuses the local-song online lyric matcher while respecting manual edits, explicit clearing, and lyric-source preferences. Matches stay in the client without modifying server files.
7. Long-press a song or select several, then choose Download to local. If the server allows it, files keep their original format, with progress and retries in the download manager.
8. Finished downloads appear under Local music → Downloaded and stay playable offline or after you remove the profile.

**How it works**

- **Directory cache**: opening a profile loads and caches the full album, song, and artist directories. Searches use the local directories, and the cache is reused for 24 hours.
- **Manual refresh**: refresh after library changes; a failed refresh keeps the existing directories.
- **Media loading**: the cache holds metadata only. Artwork loads on demand and audio is fetched on playback or download.
- **Artist images**: server images first, otherwise the cover of the artist's last song that has one.
- **Credentials**: profiles and passwords live in encrypted local storage and are not migrated by sync.
- **Editing**: only the name and password can be changed. A new address or username needs a new profile, and existing playlist entries do not migrate.
- **Artwork sync**: covers sync as endpoint URLs without authentication parameters; private servers still require sign-in.
- **Multiple devices**: another Android device with the same address and username can load these covers. Desktop clients only keep the URLs for now.

See the [API contract](docs/music-server-api.md) for protocol and client behavior (Chinese).

---

## Key Features

### 🎧 Playback and audio quality

- **Multi-source and local playback**: NetEase Cloud Music, Bilibili, YouTube Music, and local audio share one queue.
- **Playback fallback**: NetEase lowers quality first; with the Bilibili fallback on, candidates are matched by title, artist, and duration, and repeated failures are skipped.
- **YouTube Music compatibility**: valid identity cookies are kept and rotated; if a cached `player.js` or playback candidate fails, playback falls back to EJS / HLS.
- **Audio effects**: self-built DSP with built-in presets, a 10-band equalizer, AutoEQ import, per-track loudness leveling (remembers each song, reads ReplayGain tags, per-source offsets), and 32-bit high-resolution output. Everything is bypassed when off.
- **Karaoke**: one tap on the player splits a song into vocals and accompaniment on the device, each with its own volume. It works while the song plays, recommends a performance mode for the device, and lets you set threads, overlap, lookahead, and the CPU limit yourself. The first use downloads a model and runtime from [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v3) (about 30 MB for the Standard model, 110 MB for Ultra, or import from files). After that it works offline, and no audio is uploaded.
- **USB exclusive output** supports UAC1.0 and compatible UAC2.0 Type I PCM DACs. You can disable USB attach handling. Bit-perfect mode requests the decoded PCM format and bypasses software volume and effects. The settings screen shows format conversions and whether the DAC confirmed the sample rate. End-to-end sample identity remains unverified.
- **DLNA / UPnP casting**: scan or manually add LAN renderers from the Now Playing output sheet, with lossless FLAC pass-through, WAV compatibility fallback, and adaptive direct streaming.
- **Background playback**: music keeps playing through the foreground media service after you switch apps or swipe NeriPlayer out of Recents.
- **Floating-window keep-alive**: optional invisible 1-pixel window that makes it less likely for the system to freeze background playback.
- **Playback behavior**: fade in/out, crossfade, pause on Bluetooth disconnect, mixing with other apps, and audio focus policy. Resume position and play mode are restored on launch.
- **Bilibili skipping**: SponsorBlock auto-skip and custom ranges; off by default and inactive during Listen Together.
- **Highlight detection**: the progress bar swells at the main chorus, and lower rises mark the other high points, with colours and an outline that follow the mood of the song. Tap any of them to start from its beginning. By default, labels from NetEase Cloud Music come first and on-device analysis adds to and corrects them; you can also use on-device analysis alone.

### 🎤 Lyrics

- **Line and word level**: LRC / YRC / TTML with highlighting, translation, transliteration, offset, tap-to-seek, and full-screen lyrics.
- **Generated word timing**: for Chinese (including Cantonese), English, and Japanese lyrics that only have line times, or no times at all, the app can listen to the song on the device and fill in when each word is sung. Off by default. Turning it on the first time downloads models of about 9 MB from [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3), plus a runtime of about 4 MB if karaoke is not installed; you can also save these files and import them from the device. After that it works offline, and no audio is uploaded.
- **Always calibrate lyric timing**: once enabled under generated word timing, lyrics that already have word times are also checked against the vocals. When one fixed offset explains the difference, the lyrics are only shifted; otherwise every word is timed again. The original times can be restored at any point.
- **CC subtitle lyrics**: Bilibili songs can use the video's CC subtitles, with track selection and an auto-generated fallback.
- **Sources and editing**: automatic source preference (NetEase Cloud Music / Kugou / QQ Music / LRCLIB / AMLL), plus manual matching and editing.
- **External output**: floating lyrics, status-bar lyrics, SuperLyric, Lyricon, Bluetooth lyrics, and car display.
- **ColorOS lock-screen lyrics**: experimental; needs Root or Shizuku and depends on ROM support.

### 🗂️ Library and local management

- **Add to NetEase playlists**: while playing from a NetEase Cloud Music source, open the top-right three-dot menu, choose “Add to NetEase playlist”, and pick one of your playlists.
  - Requires sign-in and a network connection.
  - The entry is hidden when playback falls back to Bilibili or local audio.
- **Category browsing**: local, favorites, NetEase Cloud Music, YouTube Music, and Bilibili entries. YouTube Music can be disabled entirely, and Bilibili music can be hidden from the home page alone.
- **Home discovery**: the domestic home shows charts, daily picks, and radar playlists. To choose which types of YouTube Music recommendations appear on the international home, open **Home & startup → Your recommendations** and toggle tracks, playlists, albums, or artists. Each home keeps its own layout.
- **Search**: per-platform search, with paging on NetEase Cloud Music, Bilibili, and YouTube Music.
- **Link recognition**: paste a share text with a title or short link to resolve NetEase Cloud Music, Bilibili, and YouTube Music content.
- **Import and batch artwork**: share import and folder scanning, plus one-tap batch matching and embedding of lyrics and artwork for local songs.
- **Batch song completion**: an entry at the top of every playlist recognizes songs from Bilibili video titles and fills in the title, artist, cover, lyrics, and translation. It can also listen to the vocals to pick the matching lyrics and generate word timing. Every result can be checked before saving, and the original title and cover can be restored. Titles and covers saved for songs in platform playlists stay on the device and are not synced.
- **Local artists and playlists**: grouped by display artist, with sorting, block insertion, and undo for deletions.
- Playlist sorting by album or track number and the local Albums view ignore source prefixes such as `Netease`, `网易云-` and `QQ-`. The original album metadata stays intact.
- **Song encyclopedia**: genres, language, BPM, credits, comment previews, similar songs, and related playlists.

### ⬇️ Downloads, cache, and storage

- **In-app downloads**: multi-platform audio with resume and startup recovery, 6 concurrent by default (adjustable 1–8).
- **Custom directory**: SAF directory and filename templates; existing downloads migrate when you switch.
- **Cache limit**: the audio cache is capped at 1 GB by default.
- **Keep recent plays**: a 0–1000 track slider keeps recently played songs; the current track is always protected.
- **Local import cache**: Settings → Storage & Cache → Clear Cache removes extracted covers with no remaining references and temporary scan indexes.
- **Cover retention**: covers still used by history, statistics, or other records are kept; covers used in the current session are reconsidered after the next cold start.

### 🔄 Sync, stats, and backup

- In Settings → Third-party Sign-in → Cross-platform sync → NetEase song favorites sync, choose where the player saves favorite NetEase songs. Two-way sync merges existing favorites first, then syncs additions and removals. It refreshes when you return to the app, and you can also sync manually from the same setting.
- After signing in, you can turn on [NetEase playlist sync](docs/images/netease-playlist-sync.png) separately on the same page. Using the heart on a playlist or its long-press menu saves the change locally, then adds or removes that playlist in your NetEase favorites. Existing favorites are not uploaded, and bulk removal stays local. If you are offline or sync fails, the local change is kept without automatic retries.
- **GitHub / WebDAV sync**: playlists, favorites, recent plays, deletion records, and playback stats, stored on remotes you own.
- **Playback stats**: explore track, artist, and album rankings, listening days, and listening by weekday and hour. Browse by day, week, month, year, or a custom date range. With sync enabled, recorded hourly totals are available across devices. Each listening interval's exact start and end times stay on the device that recorded it.
- **Music moods** lets you explore the different moods in each song. On-device analysis combines audio with common expressions in Chinese, Japanese, English and Korean lyrics. When lyrics are missing, the title provides a weak clue. Playback stats summarise moods, genres and tags by listening time. Select a mood to see its songs.
- **Traffic stats**: split into Wi-Fi, mobile, and roaming.
- **Backup and restore**: playlist JSON import and export.
- **Configuration export**: excludes login state by default; optionally encrypted with auth included.

### 🎨 Interface and personalization

- **Two UI styles**: Material You and a preview **Clean** style, which supports liquid glass.
- **Theme and display**: dynamic color, custom background, lyric font size, and UI scaling (0.6–1.2x on phones, 0.6–1.5x in car mode).
- **Fluid background**: a cover-colored `RuntimeShader` background on the player page that reacts to audio (Android 13+).
- **Desktop and car**: three widget sizes with standard and fully transparent variants; the mini player uses sharp artwork and bottom playback controls. Launcher shortcuts and Bluetooth car metadata are supported.
- **Large screens**: tablet landscape pins a full lyrics column; phone landscape switches between cover and lyrics. On a half-folded foldable, the cover stays above the hinge with the title and controls right below it.
- The system navigation bar stays visible by default. On tablets, you can enable “Hide system navigation bar in landscape” under Settings → General. If this option appears on a car display, leave it off to keep vehicle controls accessible.

### 👥 Listen Together

- **Unified entry**: switch between Cloud and LAN using the sliding tabs under Now Playing → More → Listen Together. The tablet mini-player and Settings use the same grouping.
- **Rooms**: create or join a room with real-time WebSocket sync.
- **Joining**: the first join needs an invite key; reconnects use a member key.
- **Synced state**: host / listener roles, repeat and shuffle modes, clock-offset correction, and host offline recovery.
- **Playback candidates**: the host can share up to 3 candidates; listeners resolve them with their own quality policy first.

- **LAN Listen Together** lets devices on the same Wi-Fi discover rooms or join by address. Manage rooms from the speaker button in the player, Now Playing → More, or Settings → Listen Together. The host can share audio, cover art, and lyrics. Members can play and pause by default. The Progress permission controls both skipping and seeking and is enabled by default. They can see the room volume and adjust their own device volume and timing offset. If the host grants volume control, members can also drag the room volume slider to adjust all devices together or change just the host device’s volume. Permission settings are saved on the host device. LAN rooms run separately from cloud rooms and currently do not support USB exclusive output. See the [module documentation](modules/ltwlan/README.md).

### 🛟 Stability and diagnostics

- **Offline mode**: detects network state and uses only local files and cache when offline.
- **Safe mode**: after a JVM / Native crash or system ANR, enter safe mode to export logs.
- **Developer mode**: tap the version number 7 times to enable debug probes and the log viewer.
- **In-app updates**: check manually anytime in Settings → About → App updates and choose the Release, Nightly, or CI channel. Automatic checks are off by default; turn them on during setup or on that page. They apply to Release only. Delta packages are preferred, every package is verified with SHA-256 before installing, and a failed patch falls back to the full APK.
  If installation stops, tap **Retry** to try opening the verified APK in the system installer. If that fails, open the release page and download the APK for your device’s architecture.

---

## Getting Started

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

For release build and signing details, see [CONTRIBUTING_EN.md](./CONTRIBUTING_EN.md#release-build).

---

## Platform Status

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

- Enable international mode in Settings → Language and content to show YouTube Music recommendations on Home. Explore supports songs, videos, artists, albums, featured playlists, and community playlists.
- You can change the app language at any time. With international mode on, select your content language and region on the same page. Under Content & discovery, choose how playlists are recommended and whether to hide explicit content or music videos. The globe icon on the international home screen opens this page. Devices with their system region set to mainland China default to Simplified Chinese for the content language and Japan for the content region.
- Eligible signed-in sessions renew automatically. Account settings show the renewal status. Network settings support HTTP and SOCKS5 proxies and DNS over HTTPS (DoH).
- Content access is subject to platform rules and account permissions.

### Self-Hosted Music Server (Navidrome / OpenSubsonic)

- Browse and search albums, songs, and artists; view an artist's albums.
- Uses the existing player, artwork, and lyrics.
- Supports local favorites, playlist management, and original-file offline downloads.
- Preview with limited testing; server write-back, Listen Together, and profile migration are not wired up yet.

### QQ Music

- Now Playing metadata and lyric completion.
- No login, playback, or library pages.

### Local Audio

- Share / open import, device and folder scanning, and playback.
- Add a folder or scan the whole device under Library → Local → Folders, then browse by folder, album, or artist. Songs recognized as NetEase tracks show as downloaded.
- Folder and album pages sort like playlists: by file name, title, duration, play count and more. In multi-select you can drag songs or move them to a position, and you can save or import a custom order. Each page remembers its own.
- After the first import the library updates itself when the app starts, when you open Folders, or when the system media library changes: new audio files are added, edited tags are re-read, and entries whose files are gone are removed. Songs you left out and songs or folders you removed do not come back, and other playlists and the files themselves are untouched. Turn it off under Settings → General → Auto-update local music.
- Artist grouping, sharing, and playlist management.

When online, tap a desktop-synced Bilibili multipart video in My Favorites or a local playlist to choose which part to play.

---

## Implementation Notes

Build versions, module boundaries, and key implementation paths are documented separately:

- [docs/implementation_EN.md](./docs/implementation_EN.md): build versions, the 15 owned libraries, entry points and navigation, playback and caching, search and data sources, local data and safety, downloads and backup.
- [CONTRIBUTING_EN.md](./CONTRIBUTING_EN.md#project-layout): module boundaries, extension paths, tests, and submission rules.

---

## Listen Together Deployment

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

For the full protocol, event model, and deployment details, see [np-submodule/NeriPlayer-LTW/README.md](./np-submodule/NeriPlayer-LTW/README.md).

---

## Sync

NeriPlayer can sync metadata to **your own** GitHub repository or a WebDAV remote file. Repositories created in-app are private by default, and you can also attach an existing one.

**Synced objects**: local playlists, favorite playlists, recent plays, recent-play deletion records, and playback stats.

### Usage

1. Open Backup & Sync in Settings.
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

## Roadmap

Plans change with maintainer capacity, platform availability, and community feedback.

- [ ] Video playback
- [ ] Continued expansion of third-party playback, library pages, and account support
- [ ] Fuller QQ Music account support, library data, and auth flow

Shipped work is tracked in [Releases](https://github.com/cwuom/NeriPlayer/releases) and the commit history.

---

## Bug Report

- Enable developer mode first (tap the **version number** 7 times in Settings). It turns on plain file logging, and crash logs are saved separately.
- Open an [issue](https://github.com/cwuom/NeriPlayer/issues) with the OS version, device model, app version, reproduction steps, and relevant logs.
- Filter logs on Windows: `adb logcat | findstr NeriPlayer`
- Filter logs on Linux / macOS: `adb logcat | grep NeriPlayer`

---

## Known Issues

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
- Karaoke needs an arm64 processor and about 3 GB of memory or more. It supports mono and stereo audio at 44.1, 48, 88.2, 96, 176.4, and 192 kHz, and plays the original for anything else. Some vocals can remain in the accompaniment, and results vary between songs.
- On older ARM64 devices without LSE, tap Download once in karaoke or generated word timing after upgrading to get the shared [compatible runtime](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v3/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) (about 2.8 MB). Installed models of the same version are reused. For offline import, select this ZIP alongside the karaoke files or the lyric timing offline pack.
- Generated word timing needs a 64-bit processor, and only songs up to 15 minutes are processed. Online songs that are not fully cached are loaded once more in the lowest quality, which is deleted after listening. On a metered network this is skipped and the song has to be fully cached first; the same goes for songs from music servers and audio relayed by a listen-together room. Cantonese lyrics are matched by their Mandarin reading, so they are less accurate. Lines that cannot be matched stay line-synced.
- DLNA / UPnP casting requires the phone and renderer on the same LAN; while casting, decoding happens on the remote renderer so local DSP effects, karaoke, and playback speed are bypassed.

### Bluetooth car

- AVRCP has no lyric field, so car lyrics are sent through the track title field. Refresh rate and artwork depend on the phone OS and head unit.
- Android Auto uses its standard in-car UI; no standalone Android Automotive OS build is provided.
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
- Listening history sync (off by default) is turned on per platform in Settings → Third-party Sign-in. A NetEase song counts toward listening records and rankings after 30 seconds or when it finishes, listed under this phone's name (such as OnePlus 15); Bilibili receives playback progress, and nothing is sent while the account has history paused on Bilibili. Failed reports never affect playback and are not retried.
- When a NetEase song is played, its downloaded file or the matching file in the local music library is used before the online source, so no playback URL is requested, and the listen still counts toward that song. The local library recognizes songs by the source tag inside the file: the tag NeriPlayer writes when downloading, and the song identifier that the official NetEase client leaves in its MP3 / FLAC downloads. A matching title alone is not enough. Playing those files straight from the local library counts toward the same song too.
- Bilibili SponsorBlock queries a public API and is disabled in Listen Together rooms.
- Highlights and moods are looked up on NetEase Cloud Music by song ID by default. Songs from other sources are looked up only when they have been matched to a NetEase track of the same length; otherwise they are analysed on the device. On-device analysis reads only local files or fully cached audio, runs once per song, pauses in power saving mode, and skips audio longer than 15 minutes. Downloaded songs are analysed in the background while the device is charging, without using the network. With on-device analysis as the source, recognition makes no network requests at all and uses only lyrics already on the device. Results stay on the device; turn the features off or change the source in **Settings → Playback**.

---

## Privacy

- No public cloud media distribution service, and no ad, third-party analytics, or crash-reporting SDKs.
- You choose and own the sync target; personal media data is never collected on a maintainer-controlled platform.
- Cache, downloads, local playlists, history, playback stats, settings, and auth data are stored on the device.
- Enabling GitHub or WebDAV sync sends metadata such as playlists, favorites, history, and playback stats to the remote you configure.
- Choosing NetEase only or Local and NetEase lets the app read your signed-in NetEase account's favorite songs and send song changes to that account.
- NetEase playlist sync is off by default. When enabled, it sends the playlist ID and your decision to add or remove it to the signed-in NetEase account. Configuration exports exclude this switch.
- Audio cache, downloaded files, cookies, and playback tokens are never uploaded to the developer.
- Playback history and stats are not sent to third-party platforms by default. Only after you enable listening history sync in Settings → Third-party Sign-in are song / video IDs, listening time, and playback progress sent to NetEase Cloud Music or Bilibili under your account. NetEase also gets a playback device named after this phone (its device name in system settings, or the maker and model), whose ID is derived from the login and that name, not from hardware identifiers.
- Configuration exports exclude login state by default; including it exports auth and sync credentials, so set a password and keep it private.
- Android system cloud backup and device transfer are disabled by default.
- Access logs and risk-control policies on third-party platforms are handled under those platforms' own privacy policies.

---

## Reference

NeriPlayer builds on or learns from the open-source projects below. Thanks to their authors and contributors.

### Platform APIs and stream resolution

- [netease-cloud-music](https://github.com/chaunsin/netease-cloud-music): NetEase Cloud Music API in Go, used as an API reference
- [NeteaseCloudMusicApi](https://github.com/Binaryify/NeteaseCloudMusicApi) and [api-enhanced](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced): NetEase Cloud Music API in Node.js, a reference for QR sign-in, Private Radio, and listening history reports
- [CurrentMusic](https://github.com/CurrentMusic-Team/CurrentMusic): self-hosted music player, a reference for naming the NetEase playback device
- [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect): community-maintained Bilibili API documentation
- [BilibiliSponsorBlock](https://github.com/hanydd/BilibiliSponsorBlock): community-submitted segments of Bilibili videos, used for automatic skipping
- [Metrolist](https://github.com/MetrolistGroup/Metrolist): third-party YouTube Music client, a reference for stream selection and parallel range downloads
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor): fallback for resolving YouTube audio streams
- [ejs](https://github.com/yt-dlp/ejs): JavaScript challenge solver from yt-dlp, used to resolve YouTube playback URLs
- [OpenSubsonic](https://opensubsonic.github.io/) and [Navidrome](https://github.com/navidrome/navidrome): the API specification and server that the self-hosted music server feature works with

### Lyrics

- [accompanist-lyrics-core](https://github.com/6xingyv/accompanist-lyrics-core): lyrics parsing, conversion, and export library
- [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui): karaoke lyrics component for Compose
- [LDDC](https://github.com/chenmozhijin/LDDC): multi-platform lyrics download and matching tool, a reference for the manual matching experience
- [LRCLIB](https://github.com/tranxuanthang/lrclib): open lyrics database, available as a lyrics source
- [AMLL TTML DB](https://github.com/amll-dev/amll-ttml-db): community-maintained TTML lyrics database, used to fill in word-level timing
- [Lyricon](https://github.com/tomakino/lyricon) and [SuperLyricApi](https://github.com/HChenX/SuperLyricApi): pass the current lyrics to external apps such as status bar lyrics
- [HyperNotification](https://github.com/xzakota/HyperNotification): builds Xiaomi Super Island notifications
- [Capsulyric](https://github.com/FrancoGiudans/Capsulyric) and [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived): origin of the ported Shizuku adapter behind Super Island lyrics

### Playback and audio

- [AndroidX Media3](https://github.com/androidx/media): the playback core, which also provides progressive playback and pitch-preserving speed correction for LAN Listen Together
- [FFmpeg](https://github.com/FFmpeg/FFmpeg): preferred decoder for FLAC and ALAC, through the Media3 extension
- [libusb](https://github.com/libusb/libusb): device access for USB exclusive output
- [TagLib](https://github.com/taglib/taglib) and [Kyant0/taglib](https://github.com/Kyant0/taglib): read and write audio tags and cover art; the latter is the Android wrapper
- [ExecuTorch](https://github.com/pytorch/executorch): runs the karaoke vocal separation and lyric alignment models on the device
- The Standard model used music from [Free Music Archive](https://github.com/mdeff/fma) and vocal targets generated by [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality).
- The Ultra model is based on [musetric/mel-band-roformer-duality-student](https://huggingface.co/musetric/mel-band-roformer-duality-student). See the [model notes](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v2).
- The lyric alignment models were trained on [GTSinger](https://github.com/AaronZ345/GTSinger), [M4Singer](https://github.com/M4Singer/M4Singer), music from Free Music Archive, and other data such as RWC, CSD, and Common Voice Cantonese, with training targets for real songs generated by [ZIPA](https://github.com/lingjzhu/zipa). Every source is listed in the [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt). The weights are licensed under CC BY-NC-SA 4.0 and may not be used commercially.

### Networking, Listen Together, and sync

- [OkHttp](https://github.com/lysine-dev/okhttp): HTTP and WebSocket client for platform requests, downloads, sync, and Listen Together
- [BeatSync](https://github.com/freeman-jiang/beatsync): its paired-probe algorithm is ported for LAN Listen Together clock sync, and the upstream implementation verifies the Kotlin port
- [Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket): the host's WebSocket server for room control messages in LAN Listen Together
- [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd): on-device HTTP server that shares audio with LAN room members and serves listening stats over MCP
- [zstd-jni](https://github.com/luben/zstd-jni): compresses sync data
- [Brotli](https://github.com/google/brotli): decompresses NetEase Cloud Music API responses

### Interface

- [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler): reference for the original fluid background shader on the Now Playing screen
- [Miuix](https://github.com/compose-miuix-ui/miuix): origin of the adapted continuous-curvature corners and tab bar motion
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass): origin of the adapted refraction and dispersion shader for the tab bar lens
- [MaterialKolor](https://github.com/jordond/MaterialKolor): generates Material 3 color schemes from a seed color
- [Coil](https://github.com/coil-kt/coil): loads and caches cover art and other images
- [ComposeReorderable](https://github.com/aclassen/ComposeReorderable) and [Reorderable](https://github.com/Calvin-LL/Reorderable): drag-and-drop list reordering
- [commonmark-java](https://github.com/commonmark/commonmark-java): parses Markdown in the in-app release notes

### System and utilities

- [Shizuku](https://github.com/RikkaApps/Shizuku): grants the access needed by Xiaomi Super Island and ColorOS lock screen island lyrics
- [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass): reaches the hidden APIs that system lyrics integrations need
- [ZXing](https://github.com/zxing/zxing): generates QR codes for sign-in
- [TinyPinyin](https://github.com/promeG/TinyPinyin): Chinese pinyin search and sorting

For base libraries such as AndroidX and Kotlin, see the [version catalog](./gradle/libs.versions.toml). Some directly imported or adapted sources and their licenses are listed in [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md).

---

## Contributing, Support, and License

- **Contributing**: read [CONTRIBUTING_EN.md](./CONTRIBUTING_EN.md) first. Core playback, local data, sync, and recovery paths are maintained first, and stable releases are published manually in feature batches.
- **Support**: donations are not accepted; issues, pull requests, and shared usage feedback are welcome.
- **License**: NeriPlayer is released under **GPL-3.0**. You may use, modify, and distribute it, and modified distributions must stay under GPL-3.0. Full terms are in [LICENSE](./LICENSE).
- **Native source license**: the [native source license note](./modules/native/src/main/cpp/README.md) grants an alternative license with attribution conditions for the NeriPlayer-owned native sources it lists. Third-party sources and unlisted content are excluded.
- **External native contributions**: a pull request does not enter that scope automatically; only an explicit dual-license statement does.
- **Third-party code**: the Xiaomi Super Island lyric Shizuku / XMSF network-isolation adapter ports GPL-3.0 Capsulyric sources; see [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md).

---

<p align="center">
  <img src="https://moe-counter.lxchapu.com/:neriplayer?theme=moebooru" alt="MoE Counter">
</p>

## Star History

<a href="https://www.star-history.com/?repos=cwuom%2Fneriplayer&type=timeline&legend=bottom-right">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&theme=dark&legend=bottom-right" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
    <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
  </picture>
</a>
