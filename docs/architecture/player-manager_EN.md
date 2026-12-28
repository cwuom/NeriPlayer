[English](./player-manager_EN.md) | [中文](./player-manager.md)

# PlayerManager and its owners

`PlayerManager` is the player's facade: public playback commands, read-only state flows, and references to the owners. It holds no mutable state of its own (zero `var` properties and zero non-private `MutableStateFlow`-style holders); `tools_pub/quality/god_objects.py` keeps it that way.

State, and the behavior that only concerns that state, lives in owner classes: the state is private or `private set`, and it changes only through named methods. When an owner needs other player state it depends on a small interface (a port), adapted to `PlayerManager` by a `PlayerManager*Port` object; unit tests use a fake port.

## Owners

| Reference on `PlayerManager` | Type (package) | Responsible for |
| --- | --- | --- |
| `engine` | `PlayerEngineHandles` (`lifecycle/runtime`) | `application`, `player`, the playback cache and conditional HTTP factory, the initialization gate, state files, the cache limit, the offload startup fallback flag, the flag that switches to bundled FFmpeg when the platform decoder cannot keep up, and offload failures by route type and codec |
| `runtimeSession` | `PlayerRuntimeSession` (`lifecycle/runtime`) | `ioScope` / `mainScope` and the owners rebuilt on every initialization (stats, USB routing and liveness, audio device route, sound, transport, sleep timer), carrying the previous USB state across rebuilds |
| `initialization` | `PlayerInitialization` (`lifecycle`) | Session setup, preference restoration, engine initialization, settings subscriptions, and rollback |
| Collaborators of `initialization` | `PlayerStartupPreferences` / `PlaybackEngineFactory` / `PlayerSettingsObservers` | Apply startup preferences, assemble the Media3 engine and data sources, and observe playback settings and committed lyric overrides |
| `audioOffload` / `audioRouteControl` | `PlaybackAudioOffload` / `PlaybackAudioRouteControl` | Update offload preferences, handle audio becoming noisy and USB exclusive settings, and cancel USB recovery |
| `cacheClearing` / `playerRelease` | `PlaybackCacheClearing` / `PlayerRelease` | Clear audio and image caches and release the playback session and engine in order |
| `playerPreferences` | `PlayerPreferencesOwner` (`preferences`) | Settings snapshots: quality, lyric source, lyric outputs, playback behavior, output routing; atomic per-topic updates that return the previous value for observers |
| `playbackVolume` | `PlaybackVolumeOwner` (`playback/volume`) | Fades, the delayed pause, and muting/restoring on audio route loss |
| `playbackAttempt` | `PlaybackAttemptOwner` (`playback/attempt`) | The current start attempt: request token, `playJob`, pending load, URL candidates, failure count, position generation, track-end deduplication |
| `songPlaybackStart` | `SongPlaybackStart` (`playback/start`) | Walks through one start in order. It does no work itself and only decides where to stop |
| Stages of a start | `PlaybackStartAdmission` / `PlaybackRequestOpening` / `PlaybackStartPrefetch` / `PlayerMediaLoading` / `PlaybackStartAnnouncement` | Whether and from where the song may play; a new request token; background prefetching gives way; the player stops; screen, notification and saved state switch to the song |
| Looking up the address and finishing | `PlaybackStartRun` / `PlaybackSourceResolution` / `ResolvedMediaStart` / `UnplayableSongHandling` / `PlaybackSongHydration` | Look up the address in the background and act on the result; pick a candidate and hand it to the player; skip, stop or report when the song cannot play; fill in missing covers and song details |
| `managedStart` | `ManagedPlaybackStart` (`playback/start`) | Startup fades, main-thread player actions, USB audio routing, and engine repeat mode |
| `playbackTransport` | `PlaybackTransport` (`playback`) | Play, pause, resume, stop while preserving the queue, and wait for a shared stream |
| `progressUpdates` | `PlaybackProgressUpdates` (`playback`) | Progress polling, automatic skipping, lyric synchronization, and progress persistence |
| `queueNavigation` | `PlaybackQueueNavigation` (`playback`) | Next and previous track, track completion, failure advancement, shuffle, and repeat |
| `playbackStartCommands` | `PlaybackStartCommands` (`playback/start`) | Start playback from a playlist, the current queue, or Bilibili videos |
| `playbackCandidates` | `PlaybackCandidateFailover` (`playback/attempt`) | Configuring, clearing and switching backup URLs |
| `playbackStartupWatchdog` / `playbackRuntimeWatchdog` | `watchdog` package | Polling and recovery for start-up and mid-playback stalls; decisions stay in the `:playback:logic` policies |
| `playbackProgressTicker` | `PlaybackProgressTicker` (`watchdog`) | The progress polling job |
| `urlRefresh` | `PlaybackUrlRefreshState` (`url/refresh`) | The in-flight refresh, cooldown, Bilibili HTTP error dedup, the one-shot server retry position |
| `currentMedia` | `CurrentPlaybackMediaOwner` (`url/refresh`) | The resolved media URL, audio info and resolve time |
| `songUrlResolver` | `SongUrlResolver` (`url/resolve`) | Source selection across local files, cache, servers, and streaming platforms |
| `platformPlaybackUrls` / `shareablePlaybackStreams` | `NeteasePlaybackUrls` / `BiliPlaybackUrls` / `YouTubePlaybackUrls` / `ShareablePlaybackStreams` | Platform URLs and shareable streams for LAN and Listen Together |
| Local resolver used by `songUrlResolver` | `LocalPlaybackUrls` | Managed local and downloaded audio lookups, permission checks, and retries |
| `playbackMediaItems` / `playbackUrlCache` | `PlaybackMediaItems` / `PlaybackUrlCache` | Media items and cache keys, offline cache verification and invalidation |
| `urlRefresher` | `PlaybackUrlRefresher` | Start URL refreshes, apply results, and resume playback |
| Created at engine initialization | `PlaybackPlayerListener` / `PlaybackPlayerErrorHandling` | Synchronous Media3 callbacks and ordered playback error recovery |
| Created at engine initialization | `DecoderStarvationFallback` | Switches to bundled FFmpeg when sound keeps breaking and playback falls behind although the media is buffered |
| `playbackDemand`, `mediaPrefetcher`, `youtubePrefetch`, `genericUrlPrefetch` | `prefetch` package | Playback demand priority, writing into the playback cache, the YouTube window and warm-up, next-track prefetch |
| `externalLyricOutput` | `ExternalLyricOutputOwner` (`lyrics/output`) | Bluetooth/Dynamic Island/floating lyric lines, the ColorOS timeline, Xiaomi Super Island and Live Update, Lyricon |
| `lyricsCaches` | `PlayerLyricsCaches` (`metadata`) | NetEase and YouTube Music lyric LRU caches |
| `nowPlaying` | `NowPlayingStateOwner` (`state`) | Current song, playWhenReady, engine state, play-button state, repeat mode, output device, queue display revision, source playlist |
| `playbackResume` | `PlaybackResumeOwner` (`state`) | Resume intent, the per-session auto-resume suppression, the pending cold-start resume position |
| `statePersistClock`, `eventChannels`, `localPlaylists` | `state` package | Persistence throttling, one-shot events and commands, the local playlist mirror |
| `playbackStatus`, `playbackProgressOwner`, `listenTogetherGate`, `playbackFade`, `lyricDefaultOffsets`, `queueStore`, … | Existing owners | Position and playing state, duration, the Listen Together gate, fade preferences, lyric default offsets, the queue |
| `lyricsLoader` / `lyricOffsetEditor` | `LyricsLoader` / `LyricOffsetEditor` | Lyric source selection and platform lyric loading, per-song offset edits and default-offset rebasing |
| `cacheAndQualitySettingsObservers` / `playbackBehaviorSettingsObservers` | `CacheAndQualitySettingsObservers` / `PlaybackBehaviorSettingsObservers` | Cache, quality, playback behavior, and playlist subscriptions |
| `soundSettingsObservers` / `lyricSettingsObservers` | `SoundSettingsObservers` / `LyricSettingsObservers` | Fade, sound, lyric source and output, and Bilibili subtitle preference subscriptions |
| `storageCacheMaintenance` / `playbackCacheDescriptors` | `StorageCacheMaintenance` / `PlaybackCacheDescriptors` | Cache clearing and estimation with retention, playback cache descriptors and safety markers |
| `trafficAwarePlaybackQuality` / `neteaseFallbackResolver` | `TrafficAwarePlaybackQuality` / `NeteaseFallbackResolver` | Network-aware quality selection and NetEase fallback to local audio or Bilibili |
| `storagePermissionEvents` / `serverPlayback` / `neteaseInputFormat` | `StoragePermissionEvents` / `ServerPlayback` / `NeteaseInputFormat` | Local permission errors, server track URLs and recovery, NetEase input format |
| `currentSongFavorites` / `localMetadataBaseline` | `CurrentSongFavorites` / `LocalMetadataBaseline` | Current-track favorites and playlist actions, preservation of original local metadata |
| `usbRoutePlayerSnapshots` / `lateLongFormResume` / `platformPlayHistoryObserver` | `UsbRoutePlayerSnapshots` / `LateLongFormResume` / `PlatformPlayHistoryObserver` | USB playback snapshots, late resume for long audio, and platform play history reporting |
| `statePersistence` | `PlayerStatePersistence` | Playback snapshots, debounced and immediate writes, queue restoration, cold-start resume and local source validation |
| `queueCommands` | `PlaybackQueueCommands` | Queue display snapshots, single and batch inserts, moves, removals, and remote queue updates |
| `mutations` / `metadataPublication` | `SongMetadataMutations` / `SongMetadataPublication` | Serialize metadata commits and publish to the queue, current song, and repositories |
| `customMetadata` / `localAssets` | `SongCustomMetadata` / `LocalSongAssetWriter` | Manual metadata edits, and local tag, artwork, and lyric embedding |
| `lyricPersistence` | `SongLyricPersistence` | Lyric and translation edits, sidecar writes, and committed lyric overrides |
| `heartbeat` / `seek` | `PlaybackHeartbeat` / `PlaybackSeek` | Heartbeat mode and queue refill, seeking, and output synchronization |
| `listenTogetherStreams` | `ListenTogetherStreams` | Listen Together shared and fallback streams |
| `sourceHold` | `PlaybackSourceHold` (`hold`) | `PlaybackNetworkResume` tries to resume when connectivity returns. `PlaybackStorageHold` tries to resume once the SD card or USB drive is remounted and the file is readable. |
| `serviceRestart` / `outputSettings` | `PlaybackServiceRestart` / `OutputSettingsObservers` | Save the playback checkpoint and intent before service restart, and observe output and USB settings |
| `serverRecovery` / `dlnaPlayback` | `ServerPlaybackRecovery` / `DlnaPlaybackBridge` | Retry position after a server source failure, DLNA handoff, and cached media reads |

## Feature hosts

Features access the player through host interfaces. The adapters forward calls and return the original state flows. Feature code owns the decisions.

| Feature | Interface | Adapter file |
| --- | --- | --- |
| LAN playback | `LanPlayerHost` | `lan/PlayerManagerLanHostPort.kt` |
| USB exclusive | `UsbExclusivePlayerHost` | `usb/PlayerManagerUsbExclusiveHostPort.kt` |
| Playback service | `PlaybackServicePlayerHost` | `service/PlayerManagerPlaybackServiceHostPort.kt` |
| DLNA session | `DlnaSessionPlayerHost` | `dlna/session/PlayerManagerDlnaSessionHostPort.kt` |
| Lyricon | `LyriconLyricsPlayerHost` | `integration/lyrics/PlayerManagerLyriconLyricsHostPort.kt` |
| Listen Together | `ListenTogetherPlaybackHost`, `ListenTogetherStreamPlayerHost` | `ltw/PlayerManagerListenTogetherHostPort.kt` |
| Playback watchdogs | `PlaybackWatchdogPort`, `PlaybackStartupWatchdogPort`, `PlaybackRuntimeWatchdogPort` | `watchdog/PlayerManagerWatchdogPort.kt` |
| Playback failure recovery | `PlaybackFailureRecoveryPort` | `PlayerManagerFailureRecoveryWiring.kt` |

## Conventions

- Put new state in an owner. `PlayerManager.kt` provides the facade and assembles dependencies. The gate rejects growth in `var` properties, non-private mutable holders, extension files and lines.
- Frequently read handles keep read-only getters on the facade (`player`, `ioScope`, `initialized`, …); writes always go through owner methods.
- `PlayerManager` has zero production extension members. Classes coordinate owners through explicit constructor dependencies and use small ports to call back into the facade.
- Tests change state through the owners' `@VisibleForTesting` hooks (`installForTest`, `overrideForTest`, `restoreForTest`, …), never by reflecting on `PlayerManager` fields.
- Owner classes are in the CRAP scope (`config/quality/crap-scope/playback-runtime.json`); new methods need unit tests and CRAP ≤ 9.
