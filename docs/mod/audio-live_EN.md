[English](./audio-live_EN.md) | [中文](./audio-live.md)

# Moving with the sound

There are two ways to get at the sound that is playing:

| What you want | What to use | Permission |
|---|---|---|
| Draw a spectrum or a waveform, or let a picture move with the sound | Declare `uniform shader spectrum;` in a shader | Nothing extra |
| Do something with the numbers in the script | `neri.audio.listen` | `audio.read` |

If you only want to draw, use the first one. The shader reads what the app has prepared, the script does not run at all, and it uses the least power.

For the tempo, the mood and the climaxes of a whole song use `audio.analysis`, described in [section 7 of the guide](./guide_EN.md#7-events-the-player-and-playlists). There is no need to keep listening for those.

## Drawing it in a shader

Shaders of the dynamic background (`neri.ui.background`) and of effects (`neri.ui.effect`) can both use this. It needs Android 13.

| Uniform | How to read it | What you get |
|---|---|---|
| `uniform shader spectrum;` | `spectrum.eval(float2(x * 64.0, 0.5))` | `x` from 0 to 1 goes from bass to treble. `.r` is how loud that part is now, `.g` is its recent peak, which falls slowly. Both are 0 to 1 |
| `uniform shader waveform;` | `waveform.eval(float2(x * 128.0, 0.5))` | `x` from 0 to 1 is a short piece of the waveform. `.r` is 0 to 1 and rests at 0.5 when there is no sound |

The app prepares only what a shader declares. If neither is declared there is no cost at all. Nothing is computed either while the picture stands still, away from the player page, or while the app is in the background.

```js
neri.ui.effect('bars', {
  slot: 'player.backdrop',
  shader: `
    uniform float2 resolution;
    uniform half4 accent;
    uniform shader spectrum;

    half4 main(float2 position) {
      float2 uv = position / resolution;
      float column = floor(uv.x * 32.0) + 0.5;
      float heard = spectrum.eval(float2(column * 2.0, 0.5)).r;
      float a = step(1.0 - uv.y, heard * 0.2) * 0.4;
      return half4(accent.rgb, 1.0) * half(a);
    }`,
})
```

`level` (volume) and `beat` keep working next to it.

`spectrum` has 64 points and blends smoothly between them. For separate bars, round down and add 0.5 as above. A complete example is [spectrum-bars.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/spectrum-bars.js).

No song is playing in the preview pictures of the editor and the AI tools. They use a made-up sound that follows the seconds, the volume and the beat of the preview.

## Listening in the script

```js
// @permission audio.read
const stop = neri.audio.listen({ bands: 16, fps: 10 }, ({ bands, beat, positionMs }) => {
  if (beat > 0.6) console.log(`a strong beat at ${positionMs} ms`)
})
```

The options can be left out: `neri.audio.listen((frame) => { … })`. The function you get back stops it. A mod can listen in one place at a time, so to change the options stop first and start again.

| Option | Default | Range | Meaning |
|---|---|---|---|
| `bands` | 32 | 1 to 128 | How many parts 40 Hz to 16 kHz is split into, evenly by pitch |
| `fps` | 20 | 1 to 30 | At most how many times a second. Fewer uses less power |
| `waveform` | 0 | 0 to 256 | How many points of the waveform you want, 0 for none |
| `background` | `false` | | Whether to go on listening while the app is in the background |

Each frame:

| Field | Meaning |
|---|---|
| `positionMs` | Where in the song this moment is |
| `bands` | How loud each part is, from bass to treble, 0 to 1. It rises fast and falls a little slower, so it does not flicker when you draw it as it is |
| `low` `mid` `high` | How loud it is below 250 Hz, from 250 Hz to 4 kHz, and above 4 kHz, 0 to 1 |
| `rms` `peak` | The average loudness and the highest point since the last frame, 0 to 1, not smoothed |
| `beat` | Whether there was a beat since the last frame. 0 is none, larger is stronger, at most 1 |
| `waveform` | Only when you asked for it, -1 to 1 |

The numbers describe **what you hear at this moment**. The equalizer, the speed and vocal removal are already in them, and the playback buffer is taken into account. Pitch, volume normalization, balance and the volume keys do not change them, so a lower volume does not make the spectrum smaller. The app does not know the delay of Bluetooth headphones, so there a picture can be slightly early.

Beats are guessed from the sound. They are reliable in songs with clear drums. Strings or a voice alone may have none.

### If your function is slow

The app sends the next frame only after your function, including the promise it returns, has finished with the last one. A slow function simply gets fewer frames and never a backlog, so you do not have to skip frames yourself. A beat that was missed in between is counted in the next frame. Being slow is not an error, and the same function never runs twice at the same time.

The app stops sending after 5 errors in a row, or when one frame is still not finished after 5 minutes, which usually means it waits for a promise that never settles. The log names the reason. It starts again when you change the script, turn the mod off and on, or when the script stops and calls `listen` again.

### Why nothing arrives

```js
const { live, reason } = await neri.audio.listenState()
```

| `reason` | Meaning |
|---|---|
| `null` | It can be heard, `live` is `true` |
| `'idle'` | The script is not listening |
| `'paused'` | Nothing is playing |
| `'background'` | The app is in the background and the options do not say `background: true` |
| `'casting'` | The sound is on the device you are casting to |
| `'unsupported'` | The sound does not pass through the app, for example because a chip decodes it. You may also see this for a moment right after you start |
| `'failed'` | Your function kept failing or never finished a frame, so the app stopped sending |

While nothing can be heard the app does not send frames full of zeros, so silence is never confused with a quiet song. The first second may be missing too, because that sound had already been handed to the system before you started.

You can test without music: choose `audio.listen` in the trial runs of the editor. The app sends two seconds of made-up sound at 120 beats a minute and tells you how long your slowest frame took.

## What it costs

While no mod listens and no shader uses `spectrum`, nothing is added: no copy, no computation, and the app can still let a chip do the decoding to save power.

While somebody listens:

- The sound has to pass through the app, so decoding on the chip is paused. This is the main cost in power, and the reason why mods do not listen in the background unless they ask to.
- The playback thread only makes one extra copy. The analysis runs on another thread.
- The messages to the script are about 5 KB per second with the default options, and about 64 KB per second with every option at its maximum.

This processor time was measured on a computer, a Mac with an Apple chip. A phone is several times slower, and it has not been measured on one yet:

| For one second of music | Time |
|---|---|
| Copying, 48 kHz stereo 16 bit | about 0.3 ms |
| Copying, 192 kHz stereo float | about 2.3 ms |
| Analysis, 32 bands 20 times a second | about 0.6 ms |
| Analysis, 128 bands 30 times a second with a waveform | about 0.7 ms |

The time your own function takes is not in it. Copying allocates no memory and takes no lock, so it does not interrupt playback.

## About the permission

`audio.read` is a medium risk. A mod gets only the numbers above. It cannot get a recording that could be turned back into sound, and it cannot reach the microphone. But the changes of a spectrum can give away which song is playing, and a mod with network access can send them out. The install page tells the user so.

Using `spectrum` in a shader does not need the permission: a shader can only draw and has no way to pass on what it read.
