[English](./mod-case-studies_EN.md) | [中文](./mod-case-studies.md)

# Android mod case studies in rendering, interaction and audio

The [main article](./mod-system_EN.md) describes script scheduling. These four cases follow a frame, a tap, a URL lookup and an audio block. Which state can survive a session, and what happens to late results? The cases use the same revisions as the article, Android `8a9c2a5f35` and Core `786d1bba27`.

## 1. Who draws the snow on the player screen?

The bundled [Snowfall mod](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/bundled/neri.snow.js) calls `neri.ui.effect` on startup and when a setting changes. It registers a shader, the amount of snow, a switch for crystals and the opacity at `player.overlay`. The snow can keep falling after the script process exits. To see why, consider how the script updates a declaration and how the app draws a frame.

**When a declaration takes effect**

[neri.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/neri.js) sends `ready` at startup. It then uses a microtask to batch registrations before sending `contribute`. Both messages carry a complete snapshot of the mod's declarations. When the script withdraws an effect, the next snapshot omits it.

[ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) decodes the message into [ModContributions](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/manifest/ModContributions.kt) and records the digest of the code that made the declaration in `declaredBy`. [ModRegistry](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) updates the hook table before publishing the list of installed mods through a `StateFlow`. It can combine routine disk writes. On the next launch the app reads the appearance and page entries from the index. It can wait until a page opens to ask the script for its contents.

**When two mods change the same thing**

[ModAppearance.of](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ui/ModAppearance.kt) processes active mods in reverse order of activation and checks permissions for each contribution. Within one mod, seasonal styles active today come before the usual style. The merge rule depends on what the mod changes.

| Target | Selection rule | What the user sees |
|---|---|---|
| Background, theme, cover effect | Take the first eligible declaration for each | Enabling a mod that only sets the theme leaves the existing background in place |
| Icons and text | Merge icons by slot and text by language and resource name, then apply language fallback | Two mods can replace the Home and Library icons independently |
| Effects behind and in front of the player content | Exclude stopped effects and keep the first three across both slots | Three higher-priority backdrops leave no room for Snowfall |

[ModContentHost](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModVisuals.kt) observes the result and refreshes the date when the app returns to the foreground. The [player screen](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/AppNowPlayingOverlay.kt) draws the background, backdrop effects, player content and overlays in that order. On Android 13 and later, [ModShader](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModShader.kt) creates a `RuntimeShader` and supplies the time and canvas dimensions at draw time. Changing the amount of snow updates a shader parameter. The host handles the motion of every frame locally.

**When to reduce detail**

[ModPlayerLayers](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModPlayerLayers.kt) limits the shorter side of the canvas to 900 pixels for overlays and backdrops and 540 pixels for background shaders. On larger screens it renders at a smaller size and scales the result up, sacrificing detail. Cover effects apply directly to the image layer and skip this step.

[ModFrameGuard](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModFrameGuard.kt) accumulates intervals between frame callbacks until they span at least 1.5 seconds. It marks a window as slow if intervals longer than 28 milliseconds account for more than half the elapsed time. For Snowfall the first slow window reduces the canvas limit to 60% of its original value. A second doubles the target interval between updates. The host stops the effect when the count of consecutive slow windows exceeds that layer's allowance.

[ModVisualRulesTest](../../app/src/test/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModVisualRulesTest.kt) feeds synthetic frame intervals to the guard to check brief stalls, sustained slowdowns and how the counter resets after recovery. The callbacks reflect the whole interface. Other drawing work can affect them, so a record of a stopped effect cannot tell us how much GPU time its shader consumed.

## 2. Two ways to tap a playlist cover

[My Home](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/examples/my-home.js) registers `home` and `playlist` with `neri.ui.page`, then calls `neri.ui.home` to request `home` as the app's Home screen. This requires both `ui.home` and `ui.page`. [ModHomes](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/ModHomes.kt) gives priority to the first mod that qualified. Users can choose another one. The app keeps its own wording for the [Home menu](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/tab/home/HomeModPage.kt), which identifies the mod and offers a way back to the built-in Home screen.

[ModPages](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/ModPages.kt) assigns a `view` number each time a page opens. The host sends `page.load` and the script returns a set of blocks. [BlockReader](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/BlockReader.kt) converts known types into Kotlin objects, skipping and logging unknown types. The [Compose renderer](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/mod/page/PageBlocks.kt) displays `covers` as a shelf of cover images. The next call depends on where the user taps.

| Gesture | What the block gives the host | What happens next |
|---|---|---|
| Tap the cover | An `open` target with the playlist ID and title | The app opens `playlist`. The script reads the playlist and initially returns up to 100 songs. Scrolling requests another batch through `page.more` |
| Tap the play button in the corner | A callback ID for `onClick` | The host calls the script via `page.run`. The script calls `neri.library.songs(id)` followed by `neri.player.playSongs` |

The example reads the song list into the script before slicing it. Paging reduces the initial number of items sent to the renderer. The script still has to hold the full result. The play button also goes through the `library.read` and `player.control` permission checks in [SongOperations](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/SongOperations.kt). [PlayerModPlayer](../../app/src/main/java/moe/ouom/neriplayer/core/mod/PlayerModPlayer.kt) passes the songs and starting position to `PlayerScriptPort.startQueue` on the main thread.

**Which messages survive a refresh?**

[pages.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/pages.js) keeps callback functions in the script and sends their IDs to the app. Replacing the whole page increments `revision`. While waiting for the host to reply, the script merges pending edits to each block by field, keeping the latest value for each field.

- **Late content.** [ModPageView](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/ModPageView.kt) spaces incremental updates 50 milliseconds apart and checks the revision again when applying them. A [test](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/page/ModPageViewTest.kt) pauses song parsing for revision 1 while revision 2 queues a full replacement. A subsequent edit from revision 1 to a text block with the same ID is discarded.
- **A tap in flight.** A user may have tapped an old button just before the new content appeared. When the host acknowledges a revision, the script retains the previous revision's handlers as well. A missing ID returns `gone`. The host reloads the page. A regular button needs another tap. For an edited control, the host can look up the handler again by block ID and retry once. [ModPagesTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/page/ModPagesTest.kt) covers both cases.
- **An app relaunch.** For Home, [PageFrames](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/PageFrames.kt) keeps the title and first 16 top-level blocks from a full page description and replaces callback IDs with distinct negative numbers. If the mod's sign-in marker, code digest, language, page name and parameters all match, [ModPageViewModel](../../app/src/main/java/moe/ouom/neriplayer/ui/viewmodel/mod/ModPageViewModel.kt) tries to restore this content before requesting a fresh page. An old cached button cannot accidentally invoke a new function that reused its ID.

These rules protect the displayed content, actions already in flight and data saved across launches. [PageFramesTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/page/PageFramesTest.kt) also simulates a late write after an account change. A restored Home screen can still lag behind the latest playlists. Check the result of the current load to tell whether the refresh succeeded.

## 3. One song, a stream URL and a cached file

A playlist can keep a song for years while its stream URL expires in minutes. A listener might get a preview first and the full track after signing in. To decide whether two requests can share a cached file, the player needs more information than the playlist does.

**Recovering the song identity.** For a regular mod source, [ModSongRef](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/extension/ModSongRef.kt) pairs the mod ID with a song ID defined by the mod. The host encodes the latter as UTF-8 followed by unpadded URL-safe Base64. It can recover both IDs from the song's `audioId` or `mediaUri`. The numeric field holds a single `Long` derived from a digest and cannot recover the original ID. After a reinstall, old playlists still depend on the source assigning the same meaning to each ID.

**Choosing a quality level.** [ModAudio.resolve](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModAudio.kt) asks [ModLevels](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/stream/ModLevels.kt) to rank the candidates for the requested quality, then calls `source.url` in order. In `lowerLevelsAreTriedOnlyWhenThatMayHelp` in [ModSourceAnswersTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/audio/ModSourceAnswersTest.kt), the user chooses `hires`. The source declares its custom `master` level comparable to that choice.

| Level the script receives | Reply | Host decision |
|---|---|---|
| `master` | Membership required, lower levels allowed | Continue |
| `lossless` | Same refusal, lower levels still allowed | Continue |
| `high` | Returns a URL | Stop and store under the app's key `exhigh` |

A missing URL allows another attempt. An explicit refusal requires `tryLower` to continue. Otherwise the host stops and preserves the reason. The host tries at most five levels and checks whether 20 seconds have elapsed before it tries another. The last call can finish after that mark.

**From a URL to a file.** [ModStreams](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModStreams.kt) turns the answer into a `ModStream` with up to 16 distinct URLs. It uses the reported quality if recognized, falling back to the level just requested. A regular mod song's cache key includes the first 16 bytes of the SHA-256 digest of `audioId` in hexadecimal, followed by the quality key. [ModPlaybackUrls](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/url/resolve/ModPlaybackUrls.kt) accounts for several further distinctions.

- When the script marks a preview, the key gets a `~preview` suffix and the clip duration stays out of the track duration field. The [download path](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/runtime/ModDownloadSource.kt) also refuses to save that preview as a whole track. This depends on the source labelling clips accurately.
- The player records the origin and file ID separately as the representation identity, falling back to the mod's MD5 value when the ID is missing. When a playlist URL is present, the player disregards the manifest size as a measure of audio length in bytes.
- Given a remaining URL lifetime of `T`, the player uses `T − min(10 s, T / 2)`. In [ModPlaybackUrlsTest](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/url/resolve/ModPlaybackUrlsTest.kt), a 600-second lifetime gives 590 usable seconds and a 10-second lifetime still gives 5.

**Replacing a built-in source.** For a NetEase song, `ModAudio.replace` first asks subscribers to `playback.resolve` one by one. If none returns a usable answer, [LxAudio](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/LxAudio.kt) tries compatible LX Music scripts. The original platform can use the existing song ID. For another platform, [LxSongs](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/LxSongs.kt) must find a matching ID first. Different recordings can share a title, so a working URL alone cannot establish a match.

The LX path pairs scripts with platforms and quality levels, interleaves the alternatives and moves repeatedly slow combinations to the back. [AttemptRace](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/AttemptRace.kt) starts another candidate immediately on failure or after 1.5 seconds of silence when capacity allows. The production limit is six simultaneous candidates. Once a usable answer arrives, higher-ranked candidates already in flight get up to 700 ms to catch up.

The [virtual clock tests](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/audio/AttemptRaceTest.kt) illustrate the effect of that 700 ms allowance. Times are relative to the start of A, the higher-ranked candidate.

| A's reply | B's reply | Selection |
|---|---|---|
| 2,000 ms | Started at 1,500 ms, returned at 1,600 ms | A at 2,000 ms after an extra 400 ms |
| Still pending | Started at 1,500 ms, returned at 1,700 ms | B at 2,400 ms |

These cases check the trade-off between priority and waiting time. Measuring time to audible playback also requires accounting for song matching, downloading and decoding.

## 4. Who processes the sound when a script adjusts a parameter?

An equalizer slider can wait for a call to another process. The player has to keep delivering audio blocks. Scripts declare the order and parameters of effects with [`neri.audio.chain`](../mod/audio-effects_EN.md) and make temporary adjustments with `neri.audio.set`. The mod record stores the declaration. Temporary adjustments live in memory. The host processes samples locally and the effects API keeps raw PCM out of the script.

```text
Script settings → ModSound → AudioChainPlan
                                   ↓
                             AudioChainLink
                                   ↓
Decoded PCM → KaraokeAudioSink → AudioChainSink → AudioEffectsAudioSink
```

[ModSound](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sound/ModSound.kt) combines eligible mods in activation order. [ModSoundPlan](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sound/ModSoundPlan.kt) allows up to 16 nodes per mod, including up to two reverbs, and 32 nodes overall. If a mod does not fit, the host skips the entire mod and considers the next one. In the [composition test](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/sound/ModSoundPlanTest.kt), four mods request 16, 10, 7 and 6 nodes in order. The first two use 26 slots. The third gets `full` and the fourth fits exactly. A set of filters designed to work together therefore stays intact when space runs out.

Before publishing, [AppMods.followSound](../../app/src/main/java/moe/ouom/neriplayer/core/mod/AppMods.kt) records the participating mods for crash recovery. If recording fails, it publishes an empty plan and retries after 30 seconds. [AudioChainLink](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChain.kt) exchanges the latest plan and playback status through `volatile` fields. Publishing a plan and hearing its effects can occur at different times. The set of installed owners lets the UI distinguish a mod that is starting from one already processing sound.

The [player assembly](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/engine/ReactiveRenderersFactory.kt) places mod effects after vocal removal and before the app's own effects. [AudioChainSink](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChainSink.kt) can see a different plan with each incoming PCM block. How it switches depends on the [sequence of nodes](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/playback/chain/AudioChainPlan.kt).

- **Parameter change.** If node type and owner match at every position, the player keeps the existing processing state. A reverb tail can continue to decay as the user moves a slider.
- **Structural change.** Before the first sound the player can build the chain immediately. During playback [AudioChainBuilder](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChainBuilder.kt) builds it in the background and the [native engine](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/native/dsp/neri_dsp_chain.cpp) crossfades over 40 ms. If a combined build fails and the native library is available, the builder tries adding one mod at a time in order. The installed set can be smaller than the plan.
- **Output temporarily blocked.** [PcmTransformSink](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/output/PcmTransformSink.kt) retains the processed block. When the same block is submitted again it continues delivering the remaining data. Reprocessing would advance the internal clock of an echo faster than playback.

[AudioChainSinkTest](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChainSinkTest.kt) makes the downstream sink refuse the block twice and clears the plan after the first refusal. The third submission succeeds, with just one call to the simulated native processor in total. This checks the buffer handoff. [Native tests](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/native/tests/neri_dsp_chain_test.cpp) use signals to check parameter smoothing and transitions. Neither test establishes power consumption or perceived sound quality on a particular phone.

[Research index](./README_EN.md) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
