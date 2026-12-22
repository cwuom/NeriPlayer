<div align="center">

English | [中文](./README.md) | [Türkçe](./README_TR.md)

<img src="icon/readme-banner.svg" width="100%" alt="NeriPlayer" />

<h1>NeriPlayer</h1>

<h3>All your music, wherever it lives, in one player</h3>

<p>
The project name and icon are inspired by Kazamata Neri from 星空鉄道とシロの旅.
</p>

<p><strong>Free · Open source · No ads · About 17 MB</strong></p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest"><img width="330" alt="Download for Android" src="https://img.shields.io/badge/Download_for_Android-4F5B92?style=for-the-badge&logo=android&logoColor=white" /></a>
  &nbsp;
  <a href="https://github.com/cwuom/NeriPlayer-Desktop/releases/latest"><img width="174" alt="Get the desktop app" src="https://img.shields.io/badge/Desktop_app-6B7280?style=for-the-badge" /></a>
  &nbsp;
  <a href="https://neri.kano.kim/en/"><img width="126" alt="Visit the website" src="https://img.shields.io/badge/Website-6B7280?style=for-the-badge" /></a>
</p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest"><img alt="Latest stable release" src="https://img.shields.io/github/v/release/cwuom/NeriPlayer?label=Stable" /></a>
  <a href="https://github.com/cwuom/NeriPlayer/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/cwuom/NeriPlayer/total?label=Downloads" /></a>
  <img alt="Android 9 and newer" src="https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white" />
  <a href="https://t.me/ouom_pub"><img alt="Telegram channel" src="https://img.shields.io/badge/Telegram-@ouom__pub-26A5E4?logo=telegram&logoColor=white" /></a>
</p>

<p>
  🔬 <strong>Researchers: <a href="#for-researchers">technical documents, public code, models, and how to cite&nbsp;→</a></strong>
</p>

<p>
  <a href="https://doi.org/10.5281/zenodo.25461416"><img alt="Lyric alignment DOI" src="https://img.shields.io/badge/Lyric_alignment-10.5281%2Fzenodo.25461416-1682D4" /></a>
  &nbsp;
  <a href="https://doi.org/10.5281/zenodo.25507511"><img alt="Vocal separation DOI" src="https://img.shields.io/badge/Vocal_separation-10.5281%2Fzenodo.25507511-1682D4" /></a>
</p>

<p><img src="docs/images/readme/hero-en.webp" width="100%" alt="Five phone screenshots: the library, the player with three different songs, and a playlist. The player takes a different colour from each cover" /></p>

<br>

<table>
<tr>
<td width="46%"><a href="#mood-recognition-the-progress-bar-shows-how-a-song-feels"><img src="docs/images/readme/highlight-mood-en.webp" width="100%" alt="An enlarged progress bar that swells at the high point in pink, purple, and orange" /></a></td>
<td width="54%">
<h3>Mood recognition</h3>
<p>The colours on the progress bar show how the song feels. The hills are its high points. Tap one to jump there.</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#word-timing-the-phone-listens-and-lyrics-light-up-word-by-word"><img src="docs/images/readme/highlight-word-en.webp" width="100%" alt="Enlarged lyrics halfway through “Neri, Neri!”, with the first word already lit" /></a></td>
<td width="54%">
<h3>Word timing</h3>
<p>Your phone listens to the song once, and ordinary lyrics light up word by word with the voice.</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#karaoke-turn-the-singer-down-and-take-over"><img src="docs/images/readme/highlight-karaoke-en.webp" width="100%" alt="The karaoke panel with vocals at 0% and music at 100%" /></a></td>
<td width="54%">
<h3>Karaoke</h3>
<p>Turn the vocals off, keep the music, and sing. Each has its own volume.</p>
</td>
</tr>
</table>

<p><a href="#songs-from-everywhere-side-by-side">Many sources, one queue</a> &nbsp;·&nbsp; <a href="#pick-a-folder-and-your-own-files-are-sorted">Local library</a> &nbsp;·&nbsp; <a href="#playlists-in-the-order-you-want">Playlist order</a> &nbsp;·&nbsp; <a href="#listen-together-with-friends">Listen together</a></p>

<p><sub>Audio is processed on your phone only and never uploaded.</sub></p>

</div>

## Install

1. Open the [latest stable release](https://github.com/cwuom/NeriPlayer/releases/latest), scroll to **Assets**, and tap the file with **`arm64-v8a`** in its name that ends in `.apk`. It is about 17 MB.
2. Open the downloaded file. If Android asks whether to allow apps from this source, choose Allow.
3. Start the app and follow the setup: pick a language and a look, connect the platforms you use, and play something. You can skip the platforms and connect them later.

You need Android 9 or newer. Phones, tablets, and foldables all work. If that file will not install, pick the one for your device:

| Your device | Look for this in the file name |
| :--- | :--- |
| Phones and tablets from recent years | `arm64-v8a` |
| Very old 32-bit phones | `armeabi-v7a` |
| Android emulators on a PC, Chromebooks with an Intel processor | `x86_64`, or `x86` if that fails |

You do not have to come back here for updates: open Settings → About → App updates in the app. To try new features early, see [other builds](./docs/user-guide_EN.md#installing-and-other-builds).

**It runs on computers too.** Get the Windows, macOS, or Linux version from [NeriPlayer Desktop](https://github.com/cwuom/NeriPlayer-Desktop).

## First steps

The app itself is available in English and Chinese.

| What you want | What to do |
| :--- | :--- |
| Play the songs on your phone | Open Library → Local → Folders and add a music folder, or scan the whole device. No sign-in needed |
| Use YouTube Music | Turn on Settings → Language and content → Internationalization. Public songs play without signing in. Your own library needs an account |
| Use NetEase Cloud Music or Bilibili | Sign in under Settings → Third-party Sign-in. Your playlists and favorites appear in Library, and Explore searches everything else |
| Bring a playlist from somewhere else | Copy the track list (one song per line) or a playlist link, open Library → Local → Playlists, and tap the clipboard icon next to the new playlist row. Songs are matched on NetEase and Bilibili |
| Connect your own Navidrome | Add the address and account under Settings → Third-party Sign-in → Music servers. This feature is a preview, and the [full steps are here](./docs/user-guide_EN.md#connecting-a-music-server) |
| Move to a new phone or use several devices | Export a backup or turn on automatic sync under Settings → Backup & Restore |

## What it is like to use

### Songs from everywhere, side by side

The songs you like are often spread over several apps. In NeriPlayer, one song can come from YouTube Music, the next from Bilibili, and the one after that from a lossless file on your phone, all in the same queue. Favorites, lyrics, sound effects, and the player are shared too, so you do not have to switch apps for one song.

<img src="docs/images/readme/sources-en.svg" width="100%" alt="Illustration: songs from YouTube Music, Bilibili, NetEase Cloud Music, your music server, and files on your phone all lead into one queue" />

- **Find**: pick a platform in Explore and search, or paste a link someone sent you
- **Queue**: tap Play Next to put a song first in line, or drag songs in the queue to reorder them
- **Mix**: one playlist of your own can hold both online songs and songs on your phone
- **When a song will not play**: NetEase Cloud Music songs are retried at a lower quality. With Playback source fallback turned on, the app also looks for the same song on other sources

### Pick a folder, and your own files are sorted

No account and no connection needed. Choose a music folder or scan the whole device, and your songs are arranged by folder, artist, and album. You can search and sort each view.

<img src="docs/images/readme/library-en.webp" width="100%" alt="Three library screenshots: songs on the phone by folder, by artist, and by album" />

- **New songs show up by themselves**: after the first import, added, edited, and deleted files are picked up automatically
- **Lyrics and covers in one go**: match missing lyrics and covers in bulk. They are written into the song files, so other players can show them too
- **Fix what is wrong**: edit the title, artist, cover, and lyrics yourself
- **Your files stay put**: removing a song from the library does not delete it from your phone

### Playlists in the order you want

Tap Select, hold the handle on the right of a song, and drag it where you want it. If you would rather not drag, sort by title, artist, album, duration, or date added, or by play count, listening time, or last played, in either direction. Save the result as your custom order, or import an order from a TXT or CSV file.

<img src="docs/images/readme/order-en.webp" width="100%" alt="On the left, a playlist in selection mode with a drag handle beside each song. On the right, the sort options: custom order, title, artist, album, play count, and more" />

You can bring playlists from elsewhere too. Paste a track list and the app looks for each song on NetEase Cloud Music and Bilibili. You can preview the matches and swap them before importing.

Every change to a playlist is recorded: songs added, removed, moved, or renamed. If you delete something by accident, tap Undo, or roll the playlist back to before that step.

<img src="docs/images/readme/playlists-en.webp" width="100%" alt="Three screenshots: a finished playlist import, the playlist activity list, and a playlist" />

### Word timing: the phone listens, and lyrics light up word by word

Many lyrics only say when each line starts, and some have no times at all, so whole lines light up at once. NeriPlayer lets the phone listen to the song and work out when each word is sung. The lyrics then light up word by word, along with the voice.

<img src="docs/images/readme/word-timing-en.svg" width="100%" alt="Illustration: ordinary lyrics have one start time for the whole line. After the phone listens, every word in the line has its own time" />

- **English, Chinese (including Cantonese), and Japanese** are supported, even when the lyrics have no times
- **Fast**: a four-minute song takes about 1.3 seconds on a OnePlus 15
- **Careful**: lines it is not sure about are still shown as whole lines
- **Works offline**: the first use downloads models of about 9 MB, plus a runtime of about 4 MB if karaoke is not installed

Turn it on under Settings → Lyrics → Generate Word-Timed Lyrics, and songs are handled as they play. It works out the timing only, so the song still needs lyrics. To see how it works, read the [technical document](./docs/research/lyrics-alignment_EN.md).

The original, a translation, and a romanization can show together. Tap a line to jump to it. On a tablet in landscape, the cover sits on the left and the full lyrics stay on the right. Lyrics can also appear in a floating window, in the status bar, and on your car's screen.

<img src="docs/images/readme/lyrics-en.webp" width="100%" alt="The player on a tablet: cover and buttons on the left, Chinese lyrics with English translation on the right, the current line brightest" />

### Mood recognition: the progress bar shows how a song feels

The colours on the progress bar mean something. Each mood has its own colour: energetic is orange, sad is blue, calm is cyan. The tallest hill is the main high point, with the strongest mood in the middle and other moods on either side. The lower hills are other high points. Tap any hill to play from its beginning.

The shape follows the mood too. Passionate songs rise steeply, and gentle ones are low and wide.

<img src="docs/images/readme/mood-en.webp" width="100%" alt="On the left, enlarged progress bars of two songs, swelling with colour at the high point. On the right, the music moods in the stats, one colour for each mood" />

To see which moods you listen to most, open Playback Stats and tap a mood for its songs. Recognition is on by default. It starts from NetEase Cloud Music's labels and adds the phone's own analysis, or you can use the phone's analysis alone. Moods are estimates and may not match how a song feels to you. The method is described in the [technical document](./docs/research/music-emotion-recognition_EN.md).

### Karaoke: turn the singer down and take over

Tap the microphone in the player and the song splits into vocals and music, each with its own volume. It all happens on the phone while the song plays, and no audio is uploaded. The first time, you download a model. The standard one is about 30 MB. The [technical document](./docs/research/vocal-separation_EN.md) explains how it works.

For everyday listening there are 29 sound presets, a 10-band equalizer, and AutoEQ headphone corrections. If you own a USB DAC, you can send audio straight to it. If you have a DLNA speaker or TV, you can cast to it.

<img src="docs/images/readme/sound-en.webp" width="100%" alt="On the left, the karaoke panel with vocals at 0% and music at 100%. On the right, the ten-band equalizer curve" />

### Light, smooth, and reliable

The download is about 17 MB. The models for karaoke and word timing are fetched only when you use them. There are no ads, and no analytics or crash-reporting SDKs.

- **Suits different phones**: on first launch the app looks at your phone's hardware and recommends a level of motion effects. On a modest phone, Light puts smoothness and battery first. In battery saver, or when the phone gets very hot, the expensive effects switch off by themselves
- **Big libraries open quickly**: the app shows your library as it was last time and checks it in the background. On a OnePlus 15, checking a download folder with 1,000 songs took 0.7 to 1.9 seconds
- **Keeps playing with the screen off**: on an emulator, 20 minutes of playback with the screen off had no interruptions and used about 1.7% of one CPU core on average. Six more minutes with under 350 MB of free memory and all 4 cores busy had no dropouts either
- **Picks up where it stopped**: interrupted downloads resume, and reopening the app returns to your last song and position. With no connection, it uses only downloaded and cached songs
- **A way back after a crash**: the next launch opens in safe mode, where you can export your playlists and settings first
- **Small updates**: the app downloads a patch when it can, and checks the file before installing

Test conditions and more results are in the [benchmarks](./docs/benchmarks/README_EN.md). The screen-off tests are recorded in [#714](https://github.com/cwuom/NeriPlayer/pull/714).

### Two complete looks

Clean has a translucent liquid-glass bottom bar. Material You takes its colours from your wallpaper or the cover. Both have the same features, in light and dark. You can also change the background picture, accent colour, interface size, and app icon.

<img src="docs/images/readme/themes-en.webp" width="100%" alt="The Clean look in light and dark on the left, and the Material You look in light and dark on the right" />

### Listen together with friends

Open a room and send the invite. Everyone hears the same song at the same moment, and phones and computers can share a room. On the same Wi-Fi you can open a local room, so several phones play together, including songs stored on the phone.

### Carry on at your computer

[NeriPlayer Desktop](https://github.com/cwuom/NeriPlayer-Desktop) runs on Windows, macOS, and Linux, with desktop lyrics and global shortcuts. With sync turned on, your phone and computer share the same playlists, favorites, and stats.

<img src="docs/images/readme/desktop-en.webp" width="100%" alt="The desktop home page: navigation on the left, recommended songs and playlists in the middle, playback controls along the bottom" />

### And also

- **Private Radio and Heartbeat mode** keep the music going when you do not feel like choosing
- **Downloads** save songs from each platform to a folder you choose, for listening offline
- **Sleep timer** counts down, or stops after the current song or playlist
- **Widgets and Android Auto** let you change songs without opening the app, and control playback from the car
- **Playback stats** show who you play most and when you listen
- **Comments** from NetEase Cloud Music and Bilibili, right beside the song

The [user guide](./docs/user-guide_EN.md) describes every feature in detail.

## For Researchers

The research-relevant parts of NeriPlayer have their own technical documents in English and Chinese, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Each covers the method, the origin of its parameters, results, failed attempts, and limitations, and gives a source for every number. Start with the [index](./docs/research/README_EN.md).

**Two model projects, with training code, evaluation code, and models all public:**

- **On-device word-level lyric alignment**<br>
  Adds the sung time of every word to existing lyrics in Mandarin, Cantonese, Japanese, and English. Two acoustic models of 1.84 M parameters operate on the original mix, followed by whole-song dynamic programming and per-line confidence decisions. On 20 English JamendoLyrics songs, the single model `nla-t-v2` has a median word-onset error of 0.045 s with 94.7% of words within 0.3 s (6 of the songs were used for tuning)<br>
  [Document](./docs/research/lyrics-alignment_EN.md) · [Code](https://github.com/cwuom/neri-lyric-alignment) · [Models](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) · [DOI](https://doi.org/10.5281/zenodo.25461416)
- **On-device real-time vocal separation**<br>
  The two separation models of karaoke mode, streaming scheduling, CPU and NPU inference, and measured energy. On the 50 test songs of MUSDB18-HQ, the mean whole-song vocal SDR is 7.64 dB (Standard) and 10.90 dB (Ultra)<br>
  [Document](./docs/research/vocal-separation_EN.md) · [Code](https://github.com/cwuom/neri-vocal-separation) · [Models](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4) · [DOI](https://doi.org/10.5281/zenodo.25507511)

**Other documents:**

| Document | Content |
| :--- | :--- |
| [Music emotion and high points](./docs/research/music-emotion-recognition_EN.md) | Mood estimation and high-point detection from acoustic features and lyrics |
| [Audio DSP](./docs/research/audio-dsp_EN.md) | The native effects engine (equalisation, compression, limiting, reverb and more) and per-track loudness normalisation |
| [USB exclusive output](./docs/research/usb-exclusive-output_EN.md) | A user-space USB Audio Class 1/2 driver, asynchronous feedback and resampling |
| [Synchronized playback](./docs/research/synchronized-playback_EN.md) | Clock synchronisation and start alignment for online Listen Together and LAN playback |
| [Data sync](./docs/research/data-sync_EN.md) | Archive-based sync over GitHub / WebDAV and conflict handling |
| [Library management](./docs/research/saf-download-storage_EN.md) | Downloading, adding songs, scanning and resumable folder migration on the Storage Access Framework |
| [Benchmark summary](./docs/benchmarks/README_EN.md) | The main measurements of all documents and their test environments |
| [Resource origins and licence scope](./docs/research/resources-and-licensing_EN.md) | Licences of code, model weights, training data, icons and documents |

**How to cite**: cite the project with [`CITATION.cff`](./CITATION.cff) in the repository root. "Cite this repository" on GitHub generates APA and BibTeX from it. If you use the lyric alignment or vocal separation method or models, also cite the matching DOI above. Ready-made BibTeX entries are under [How to cite](./docs/research/README_EN.md#how-to-cite). When citing specific numbers, give the document name and the commit.

## Questions

**Does it cost anything?**<br>
No. The app is free, has no ads, and does not accept donations or sponsorship.

**Can I play songs that need a paid membership?**<br>
That depends on your own account. NeriPlayer does not supply any music, and it has no way around paywalls, DRM, or region limits.

**Do I have to sign in?**<br>
No. Songs on your phone and public YouTube Music content play without an account. Without signing in to NetEase Cloud Music or Bilibili, their search, playlists, and playback may be limited.

**Where do my account and listening history go?**<br>
By default they stay on your phone, and the app contains no advertising, analytics, or crash-reporting SDKs. If you turn on sync, playlists and stats are written only to your own GitHub repository or WebDAV and never pass through the developer's server. The synced file is not end-to-end encrypted, so keep it somewhere private. The full details are under [Privacy](./docs/user-guide_EN.md#privacy).

**Music stops when I leave the app. What can I do?**<br>
The system has most likely closed the app to save power. In your phone's settings, allow NeriPlayer to run in the background and set its battery use to unrestricted.

**Is there an iOS version?**<br>
No. There is only the Android app and the [desktop app](https://github.com/cwuom/NeriPlayer-Desktop).

**Where do I get help?**<br>
For questions about using the app, ask in [Discussions](https://github.com/cwuom/NeriPlayer/discussions/categories/q-a). If something is broken, open an [issue](https://github.com/cwuom/NeriPlayer/issues) with your phone model, Android version, app version, and what you did before it happened. [Adding a log](./docs/user-guide_EN.md#reporting-a-problem) helps us find the cause sooner. The answer may already be in the [known issues](./docs/user-guide_EN.md#known-issues).

> [!IMPORTANT]
> This project is for learning and research only. Do not use it for illegal purposes. Access, play, or save content only where you have the rights, authorization, or platform permission to do so.
>
> The project provides no media content, keys, or paywall / DRM / region-bypass mechanisms, and no public cloud library, media proxy, or redistribution service.
>
> This project and its maintainer do not accept any sponsorship, donation, or commercial funding.

## For developers

- **Building the app or contributing code**: [contributing guide](./CONTRIBUTING_EN.md), [implementation overview](./docs/implementation_EN.md), [architecture quick reference](./docs/architecture/README_EN.md)
- **Hosting your own Listen Together server**: [deployment](./docs/user-guide_EN.md#listen-together-deployment)

**Support for new platforms is no longer accepted.** Please do not open pull requests that add another music platform.

Next on the list are video playback and more account features for the current platforms. Issues and pull requests about existing features are welcome, and so are stories about how you use the app.

## Thanks and license

NeriPlayer builds on many open-source projects, including [Media3](https://github.com/androidx/media), [FFmpeg](https://github.com/FFmpeg/FFmpeg), [accompanist-lyrics](https://github.com/6xingyv/accompanist-lyrics-ui), [ExecuTorch](https://github.com/pytorch/executorch), and [Miuix](https://github.com/compose-miuix-ui/miuix). The [acknowledgements](./docs/acknowledgements_EN.md) list them all.

The project is released under [GPL-3.0](./LICENSE). You may use, modify, and distribute it, and modified versions must stay under GPL-3.0. Some of its own native sources also have an [alternative license](./modules/native/src/main/cpp/README.md), and third-party code is listed in [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md).

<div align="center">

<a href="https://trendshift.io/repositories/23906" target="_blank"><img src="https://trendshift.io/api/badge/repositories/23906" alt="cwuom%2FNeriPlayer | Trendshift" width="250" height="55" /></a>

<a href="https://www.star-history.com/?repos=cwuom%2Fneriplayer&type=timeline&legend=bottom-right">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&theme=dark&legend=bottom-right" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
    <img alt="Star history" width="720" src="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
  </picture>
</a>

<img src="https://moe-counter.lxchapu.com/:neriplayer?theme=moebooru" alt="Visit counter" />

</div>
