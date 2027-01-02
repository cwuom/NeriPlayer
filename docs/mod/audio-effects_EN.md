[English](./audio-effects_EN.md) | [中文](./audio-effects.md)

# Sound effects

A mod can change the sound that is playing: equalizer, reverb, echo, compression, stereo width, channel mixing. The script only says which nodes it wants and with which parameters. The app computes the sound in native code on the playback thread. The script does not keep running, and it never receives the audio.

- [1. A first effect chain](#1-a-first-effect-chain)
- [2. The four calls](#2-the-four-calls)
- [3. All nodes](#3-all-nodes)
- [4. The order the sound passes through](#4-the-order-the-sound-passes-through)
- [5. When it does not work](#5-when-it-does-not-work)
- [6. Protection and limits](#6-protection-and-limits)
- [7. Power and processor time](#7-power-and-processor-time)
- [8. Trying and debugging](#8-trying-and-debugging)
- [9. Recipes](#9-recipes)

## 1. A first effect chain

```js
/**
 * @neri 1
 * @id com.example.warm
 * @name A little warmer
 * @permission audio.effects
 * @setting {"key":"bass","type":"slider","title":"Bass","min":-6,"max":9,"step":0.5,"default":3}
 */

function apply() {
  neri.audio.chain([
    { type: 'lowshelf', id: 'bass', frequency: 110, gain: neri.settings.get('bass') },
    { type: 'highshelf', frequency: 9000, gain: -1.5 },
    { type: 'reverb', decay: 1.1, size: 0.4, mix: 0.12 },
  ])
}

apply()
neri.settings.onChange(apply)
```

Once installed, the song that is playing changes at once. Drag the slider in the settings and the sound follows smoothly, without clicks. For a complete example see [night-listening.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/night-listening.js). When you create a mod, **Sound effects** is one of the starting points.

## 2. The four calls

| Call | What it does |
|---|---|
| `neri.audio.chain(nodes)` | Declares the whole chain. Call it again to replace it, `[]` removes it |
| `neri.audio.set(id, params)` | Glides some parameters of one node. Only changes the live sound |
| `neri.audio.clear()` | Removes the whole chain, the same as `chain([])` |
| `neri.audio.state()` | Whether it is working right now, and why not |

**`chain` is a declaration.** Like the dynamic background and the theme color, it is kept with the mod and works after the app restarts without starting the script. When the mod or the permission is turned off, its processing starts to fade out at once and is gone after about 40 milliseconds. Other mods are not affected. If only the numbers of a chain change, they glide. If the kinds of nodes or their order change, the old and the new chain are cross-faded. To switch a node off for a while, `enabled: false` or `mix: 0` is therefore smoother than taking it out of the array, and the tail of a reverb is not cut.

**`set` is temporary.** It writes nothing to storage, which makes it good for following a song, a menu or the beat. The sound goes back to what `chain` declares when an idle script is shut down and runs again, and when the mod or the permission was turned off. To keep a change, put the number into `neri.storage` or a setting and use it in `chain`. Several calls to `set` in the same turn reach the app as one.

```js
// echoes that fall on the beat, needs player.read
neri.on('audio.analysis', ({ bpm }) => {
  if (bpm) neri.audio.set('echo', { time: 60000 / bpm })
})
```

**`state` resolves to**:

```js
const { active, reason, cpu, reduction, nodes, notes } = await neri.audio.state()
// active     true while it is working
// reason     why it is not working, see section 5. null while it is
// cpu        percent of one processor core in use
// reduction  dB taken away by the final protection. Often above 3 means it is too loud overall, lower some gain
// nodes      the parameters each node really uses, defaults filled in
// notes      parameters that were out of range and pulled back. Absent when there are none
```

A node without an `id` is named after its kind and position: if the third node is a reverb, it is `reverb3`. If a kind, a parameter name or a number is wrong, `chain` and `set` throw an error that lists what is possible.

`neri.has('audio.reverb')` tells whether the app knows a kind of node, `neri.has('audio.chain')` whether it has this feature at all.

## 3. All nodes

Every node takes `mix` and `enabled`. `mix` is how much of the effect is heard: 0 is the untouched sound, 1 only the processed one. Its default is 0.25 for the reverb, 0.3 for the echo, 0.5 for the chorus and 1 for all others. Frequencies are in Hz, gains in dB and times in milliseconds, only `decay` of the reverb is in seconds. Numbers out of range are pulled back to the nearest end.

### Tone

| Kind | What it does | Parameters (range, default) |
|---|---|---|
| `gain` | Volume | `gain` -60 to 12, 0. -60 is silence |
| `peak` | Boosts or cuts around a frequency | `frequency` 10 to 22000, 1000; `q` 0.1 to 18, 1; `gain` -24 to 18, 0 |
| `lowshelf` | Everything below a frequency | `frequency` 100; `q` 0.707; `gain` 0 |
| `highshelf` | Everything above a frequency | `frequency` 8000; `q` 0.707; `gain` 0 |
| `lowpass` | Keeps what is below a frequency, falling by 12 dB per octave | `frequency` 12000; `q` 0.707 |
| `highpass` | Keeps what is above a frequency | `frequency` 40; `q` 0.707 |
| `bandpass` | Keeps only a band | `frequency` 1000; `q` 0.707 |
| `notch` | Removes a very narrow band, such as 50 Hz hum | `frequency` 1000; `q` 4 |
| `saturation` | A little warm distortion, with the volume made up | `drive` 0 to 24, 6 |

A higher `q` is narrower. All filters share the ranges of `peak`.

### Dynamics

| Kind | What it does | Parameters (range, default) |
|---|---|---|
| `compressor` | Brings loud and quiet parts closer together | `threshold` -60 to 0, -24; `ratio` 1 to 20, 3; `attack` 0.1 to 200, 10; `release` 5 to 2000, 150; `knee` 0 to 24, 6; `makeup` 0 to 12, 0 |
| `limiter` | Limits the loudest parts | `ceiling` -24 to 0, -1; `release` 5 to 1000, 80 |
| `tremolo` | Volume swings back and forth | `rate` 0.05 to 20, 4; `depth` 0 to 1, 0.5; `spread` 0 to 1, 0, the offset between left and right |

### Space

| Kind | What it does | Parameters (range, default) |
|---|---|---|
| `reverb` | Reverb, as if in a room | `decay` 0.1 to 10 seconds, 1.5; `size` 0 to 1, 0.5; `damping` 0 to 1, 0.5, how fast the highs fade; `predelay` 0 to 200, 10; `width` 0 to 1, 1 |
| `delay` | Echoes | `time` 1 to 1000, 250; `feedback` 0 to 0.9, 0.3; `tone` 200 to 20000, 8000, the highest frequency kept in the echoes; `pingpong` alternates left and right, off by default |
| `chorus` | Chorus, a thicker sound | `rate` 0.02 to 10, 0.8; `depth` 0 to 10, 3; `delay` 0.5 to 30, 8; `feedback` 0 to 0.9, 0 |

### Channels

| Kind | What it does | Parameters (range, default) |
|---|---|---|
| `width` | Wider or narrower stereo | `width` 0 to 2, 1 leaves it alone and 0 is mono; `monoBelow` 0 to 300, 0, sounds below it become mono |
| `balance` | Balance, only turns the other side down | `position` -1 to 1, 0 |
| `pan` | Moves to one side and takes the other side along, so nothing is lost | `position` -1 to 1, 0 |
| `channels` | Mixes left and right again | `ll`, `lr`, `rl`, `rr` -1 to 1; or a ready-made `mode` |
| `crossfeed` | Sends some of the sound to the other ear, so headphones sound more like speakers | `amount` 0 to 1, 0.3 |

`channels` computes: left output = `ll` × left + `lr` × right, right output = `rl` × left + `rr` × right. `mode` can be `mono` (the average on both sides), `swap` (left and right exchanged), `left`, `right` (one channel on both sides) or `side` (only what differs between left and right, which makes centered vocals quieter).

A mono song has no left and right, so these five are skipped. In a multichannel song these five and the three space effects only change front left and front right. All other nodes change every channel.

## 4. The order the sound passes through

```text
decoder → vocal removal → effect chains of the mods → the app's own effects (equalizer and others) → speed and pitch → output
```

- When several mods declare a chain, **the one turned on first comes first** and hands its result to the next. Turning a mod off and on again in the mod list moves it to the end.
- When one mod changes its nodes, the whole chain is built again, and the reverb tails of the other mods pass over to the new one within 40 milliseconds. Changing parameters does not do this.
- Speed changes come after the chain, so at 1.5x the echoes are 1.5 times closer as well and stay in time with the song.
- In gapless playback the tail continues into the next song. Seeking and skipping clear it. The tail of the very last song is not played out by itself.
- The chain adds no latency, so lyrics and pictures stay in sync.

## 5. When it does not work

The `reason` of `neri.audio.state()` and the **Sound effects** row on the details page of the mod say the same thing.

| `reason` | Meaning |
|---|---|
| `none` | No chain is declared |
| `permission` | The user did not allow `audio.effects` |
| `full` | All mods together ask for more than 32 nodes or too much memory, so this one, turned on later, was left out as a whole |
| `idle` | Nothing is playing |
| `starting` | The player has just received it and is getting ready, usually for less than a second |
| `offload` | The chip still decodes by itself. The app is changing to playback it can process, usually within seconds |
| `usb` | Exclusive or bit-perfect USB output |
| `cast` | Playing on another device, the sound does not pass through the phone |
| `format` | More than 8 channels, or an encoding passed through to an amplifier |
| `overload` | It used more than 30% of a processor core for 5 seconds and was stopped. It is tried again with other nodes or another format |
| `unavailable` | It cannot be used on this device |

**Exclusive and bit-perfect USB output are never broken silently.** Users choose them to get the sound without a single bit changed, so the chains of mods do not work there by default. They take effect together with the app's own effects only if the user allowed effects in the USB settings and bit-perfect output is off.

## 6. Protection and limits

- A mod may use 16 nodes, 2 of them reverbs, and all mods together 32 nodes and 16 MB of memory. The nodes of a mod are either all in or all out, never half. When there is no room, the mod turned on later is left out and the earlier ones keep working.
- Two protections always sit at the end of the chain and cannot be turned off. The result may be at most 12 dB louder than the sound was recently, and peaks never exceed full scale. So nothing clips and nothing suddenly gets painfully loud.
- Feedback ends at 0.9, echoes at 1 second and the reverb at 10 seconds, so the sound always dies away.
- 16, 24 and 32-bit integers and floating point, 8 kHz to 768 kHz and 1 to 8 channels are supported. 16-bit output is dithered.
- While no mod declares a chain, this stage does not run at all and power-saving hardware decoding stays available. With a chain the app decodes in software, because sound decoded by the chip cannot be processed.
- Convolution with recorded impulses is not supported, and neither are algorithms of your own that work on single samples.

## 7. Power and processor time

Everything is computed in native code. On the playback thread there are no allocations, no locks and no calls into the script. Measured on a Mac with an M5, 48 kHz stereo, one core:

| What | Load |
|---|---|
| One filter, compressor or channel node | 0.03% to 0.12% |
| One reverb | about 0.2% |
| All twenty kinds at once | about 0.5% |
| All twenty, 192 kHz stereo | about 2.5% |
| All twenty, 48 kHz 5.1 | about 0.9% |

The processor of a phone is slower. See `cpu` in `state()` or the details page of the mod for the real number. What matters more is that declaring a chain turns hardware decoding off, so listening with the screen off uses a little more power. Call `clear()` when you do not need the chain instead of leaving one with every node disabled.

## 8. Trying and debugging

**Try it** in the editor has an entry `audio.chain`, and AI tools can run it with `mod_run`. It only computes and does not touch the song that is playing. It returns:

- the numbers each node really uses, and which ones were out of range;
- the combined response of the filters and gains at ten frequencies from 32 Hz to 16 kHz, in dB;
- whether the chain is working right now.

```json
{
  "active": true,
  "nodes": [{ "id": "bass", "type": "lowshelf", "enabled": true, "mix": 1, "frequency": 110, "q": 0.707, "gain": 3 }],
  "response": { "32 Hz": 3.0, "63 Hz": 2.7, "125 Hz": 1.1, "1000 Hz": 0.0 }
}
```

Reverb, echo and compression change over time and are not part of the response.

## 9. Recipes

```js
// clearer vocals: no rumble, a little more at 3 kHz, less ups and downs
neri.audio.chain([
  { type: 'highpass', frequency: 90 },
  { type: 'peak', frequency: 3000, q: 0.9, gain: 3 },
  { type: 'compressor', threshold: -24, ratio: 2.5, makeup: 3 },
])

// headphones that sound like speakers
neri.audio.chain([
  { type: 'crossfeed', amount: 0.35 },
  { type: 'reverb', decay: 0.4, size: 0.15, damping: 0.7, mix: 0.08 },
])

// an old radio
neri.audio.chain([
  { type: 'channels', mode: 'mono' },
  { type: 'highpass', frequency: 350 },
  { type: 'lowpass', frequency: 3200 },
  { type: 'saturation', drive: 10 },
])

// both channels when only one earbud works
neri.audio.chain([{ type: 'channels', mode: 'mono' }])
```
