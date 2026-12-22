<div align="center">

English | [中文](./README.md) | [Türkçe](./README_TR.md)

<img src="icon/readme-banner.svg" width="100%" alt="NeriPlayer" />

<h1>NeriPlayer</h1>

<h3>All your music, wherever it lives, in one player</h3>

<p>
YouTube Music, NetEase Cloud Music, Bilibili, your own music server, and the songs on your phone.
Search them, save them, and play them from a single queue.
</p>

<p><strong>Free · Open source · No ads</strong></p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest"><img height="42" alt="Download for Android" src="https://img.shields.io/badge/Download_for_Android-4F5B92?style=for-the-badge&logo=android&logoColor=white" /></a>
  &nbsp;
  <a href="https://github.com/cwuom/NeriPlayer-Desktop/releases/latest"><img height="42" alt="Get the desktop app" src="https://img.shields.io/badge/Desktop_app-6B7280?style=for-the-badge" /></a>
  &nbsp;
  <a href="https://neri.kano.kim/en/"><img height="42" alt="Visit the website" src="https://img.shields.io/badge/Website-6B7280?style=for-the-badge" /></a>
</p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest"><img alt="Latest stable release" src="https://img.shields.io/github/v/release/cwuom/NeriPlayer?label=Stable" /></a>
  <a href="https://github.com/cwuom/NeriPlayer/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/cwuom/NeriPlayer/total?label=Downloads" /></a>
  <img alt="Android 9 and newer" src="https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white" />
  <a href="https://t.me/ouom_pub"><img alt="Telegram channel" src="https://img.shields.io/badge/Telegram-@ouom__pub-26A5E4?logo=telegram&logoColor=white" /></a>
</p>

<img src="docs/images/readme/hero-en.webp" width="100%" alt="Five phone screenshots: the library, the player with three different songs, and a playlist. The player takes a different colour from each cover" />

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

### Lyrics light up word by word

The original, a translation, and a romanization can show together. Tap a line to jump to it. On a tablet in landscape, the cover sits on the left and the full lyrics stay on the right.

Some songs only have timing for whole lines. Turn on Generate Word-Timed Lyrics and the phone listens to the song and fills in the timing for English, Chinese, and Japanese lyrics. Lyrics can also appear in a floating window, in the status bar, and on your car's screen.

<img src="docs/images/readme/lyrics-en.webp" width="100%" alt="The player on a tablet: cover and buttons on the left, Chinese lyrics with English translation on the right, the current line brightest" />

### Turn the singer down, or tune the sound to your taste

Tap the microphone in the player and the song splits into vocals and music, each with its own volume. It all happens on the phone while the song plays, and no audio is uploaded. The first time, you download a model. The standard one is about 30 MB.

For everyday listening there are 29 sound presets, a 10-band equalizer, and AutoEQ headphone corrections. If you own a USB DAC, you can send audio straight to it. If you have a DLNA speaker or TV, you can cast to it.

<img src="docs/images/readme/sound-en.webp" width="100%" alt="On the left, the karaoke panel with vocals at 0% and music at 100%. On the right, the ten-band equalizer curve" />

### Playlists you can move in, and mistakes you can undo

Paste a track list and the app looks for each song on NetEase Cloud Music and Bilibili. You can preview the matches and swap them before importing.

Every change to a playlist is recorded: songs added, removed, moved, or renamed. If you delete something by accident, tap Undo, or roll the playlist back to before that step.

<img src="docs/images/readme/playlists-en.webp" width="100%" alt="Three screenshots: a finished playlist import, the playlist activity list, and a playlist" />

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
- **Downloads** let you listen offline, and interrupted ones pick up where they stopped
- **Sleep timer** counts down, or stops after the current song or playlist
- **Widgets and Android Auto** let you change songs without opening the app, and control playback from the car
- **Playback stats** show who you play most, when you listen, and what mood your music has been in
- **Highlights**: the progress bar swells where the chorus is, and a tap takes you there
- **Comments** from NetEase Cloud Music and Bilibili, right beside the song

The [user guide](./docs/user-guide_EN.md) describes every feature in detail.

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

## For developers and researchers

| Looking for | Go to |
| :--- | :--- |
| Building the app or contributing code | [Contributing guide](./CONTRIBUTING_EN.md), [implementation overview](./docs/implementation_EN.md), [architecture quick reference](./docs/architecture/README_EN.md) |
| Hosting your own Listen Together server | [Deployment](./docs/user-guide_EN.md#listen-together-deployment) |
| How lyric alignment, vocal separation, USB output, and the rest work | [Research documents](./docs/research/README_EN.md), [benchmark summary](./docs/benchmarks/README_EN.md) |
| Citing the project | [How to cite](./docs/research/README_EN.md#how-to-cite), [`CITATION.cff`](./CITATION.cff), and the archived code for [lyric alignment](https://doi.org/10.5281/zenodo.25461416) and [vocal separation](https://doi.org/10.5281/zenodo.25507511) |

Next on the list are video playback, fuller QQ Music support, and more account features for each platform. Issues, pull requests, and stories about how you use the app are all welcome.

## Thanks and license

NeriPlayer builds on many open-source projects, including [Media3](https://github.com/androidx/media), [FFmpeg](https://github.com/FFmpeg/FFmpeg), [accompanist-lyrics](https://github.com/6xingyv/accompanist-lyrics-ui), [ExecuTorch](https://github.com/pytorch/executorch), and [Miuix](https://github.com/compose-miuix-ui/miuix). The [acknowledgements](./docs/acknowledgements_EN.md) list them all.

The project is released under [GPL-3.0](./LICENSE). You may use, modify, and distribute it, and modified versions must stay under GPL-3.0. Some of its own native sources also have an [alternative license](./modules/native/src/main/cpp/README.md), and third-party code is listed in [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md).

The project name and icon are inspired by Kazamata Neri from 星空鉄道とシロの旅.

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
