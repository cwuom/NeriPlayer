[English](./spatial-audio_EN.md) | [中文](./spatial-audio.md)

# Spreading stereo songs into spatial audio for headphones: preparation, placement data and rendering

> **Summary**　This document describes how NeriPlayer turns an ordinary stereo song into 5.1 and then into sound for headphones, with the spatial renderer that comes with the phone's system. There are two steps. First, a background job separates the vocals once, works out where each frequency band should go and how much its tone has to be corrected, and stores about 0.3 MB of "placement data" per song. Then, during playback, the original song plus this data gives six channels in real time. No copy of the song is stored. Both apps share one C++ core. The app's own sound effects (equaliser, compressor, reverb and so on) can be used at the same time.
>
> **The listening result first**: three rounds of blind listening by one person during development did not show that the spatial version sounds better, nor that it is clearly worse. When the same songs were heard a second time, the result went from 8 better, 3 equal, 1 worse to 4 better, 3 equal, 5 worse. The feature is therefore off by default and labelled experimental. The new method on the iPhone, a mixer inside the app, has not been listened to on a real device.

| Item | Content |
|---|---|
| Document version | 1.2, 2027-01-01 (adds the preparation speed on two phones; Android prefers the small voice model as well) |
| First implementation | 2026-12-31 |
| Data format | `NSP1`, algorithm revision 1 |
| Shared core | `native/spatial` in NeriPlayer-Core (analysis, data format, rendering) |
| Android code | [`core/player/spatial`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/spatial), [`core/player/prepare`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/prepare) |
| iOS code | [`Audio/Spatial`](../../ios/app/NeriPlayer/Audio/Spatial), [`Audio/Prepare`](../../ios/app/NeriPlayer/Audio/Prepare), [`Audio/Native`](../../ios/app/NeriPlayer/Audio/Native) |
| Requirements | Android 12L (API 32) or later on a phone and headphones that support the system's spatial audio; iOS 18 or later with any headphones |
| Related documents | [Vocal separation](./vocal-separation_EN.md), [Audio DSP](./audio-dsp_EN.md) |

## 1. The problem

Phones come with spatial audio. Given 5.1 sound, the system works out what each ear should hear if every channel were a loudspeaker at a fixed place in a room, and it can follow head movements. Most songs, however, only have a left and a right channel. On the Android phone used for testing, the system plays stereo as it is, without spatial rendering (section 7.5).

To make use of the system's renderer, two channels first have to become five. Three things make this hard.

1. **Stereo does not say who is where.** Voice, drums and guitar are all mixed into two channels. Their places can only be estimated.
2. **Moving a sound changes its tone.** Sound from the front and from the side reaches the ear with different amounts of treble and bass. Spreading a song without care makes it dull or harsh.
3. **The phone has to do it while playing.** Separating vocals costs a lot of energy and cannot be repeated for every playback. Storing a 5.1 copy would take several times the space.

The constraints, in order of importance:

| Constraint | How it is met |
|---|---|
| Never worse than the original | Three measures are checked after analysis; songs that fail always play the original. Off by default |
| Not one byte changed when a condition is missing | Without headphones, with the system feature off, without data, or with another recording, the original plays |
| No copy of the song | Only "where" and "how much tone" are stored; the data contains no sound |
| Low energy use during playback | The expensive separation is done ahead of time; playback only needs a few Fourier transforms |
| The app's own effects keep working | They always work on two channels: before spreading on Android, after the sound for the two ears has been made on iOS |

### 1.1 Existing methods and the work of this project

Existing methods used here: distributing sound to more channels by comparing left and right in each frequency band [1]; the equivalent rectangular bandwidth (ERB) frequency scale [2]; processing by window, transform, inverse transform, window and overlap-add [3]; the convention that centre and surround are multiplied by 0.707 when 5.1 is folded down to stereo [4]; and adaptive binary range coding [5]. The vocals come from this project's existing separation model, see [Vocal separation](./vocal-separation_EN.md).

The work of this project: the placement rules and their parameters; a tone correction that computes the loudness at the ear from energies and correlations alone, without synthesising the sound; the data format; checking that the recording being played is the analysed one; the integration in both apps; and letting several effect engines share one gain reduction. No systematic literature search was made, and nothing here is claimed to be the first of its kind.

## 2. Overview

```mermaid
flowchart TB
    subgraph Once, ahead of time
        A[Audio in the lowest quality] --> B[Vocal separation]
        A --> C[Analyser]
        B --> C
        C --> D{Would it get worse?}
        D -- no --> E[(Placement data, about 0.3 MB)]
        D -- yes --> F[(Empty file: play the original)]
    end
    subgraph Every playback
        G[The song in any quality] --> H[Is it the same recording?]
        E --> H
        H --> I[Renderer: two channels to six]
        I --> J[Android: system spatial audio<br/>iPhone: system mixer inside the app]
        J --> K[Headphones]
    end
```

The lowest audio quality is enough for the analysis. In a test, data computed from a 128 kbps MP3 and applied to the lossless original came out almost the same as data computed from the lossless file (section 7.2). For songs that have not been downloaded this also saves traffic. The audio and the separated vocals are deleted afterwards; only the data stays.

## 3. Frequency bands and time steps

All computation works on cells. A cell is one frequency band during one short time step.

**Time**: each step lasts $1024/44100 \approx 23.2$ ms. The data is indexed in seconds, not in samples, so data computed at 44.1 kHz also fits a 48 kHz version.

**Frequency**: there are 104 fine bands.

- 20–200 Hz is split evenly into 8 bands. They are used for tone correction only and never change position.
- 200 Hz–16 kHz is split into 96 bands according to the resolution of the ear, which is fine at low and coarse at high frequencies. The ERB scale describes this:

$$E(f) = 21.4\,\log_{10}(1 + 0.00437 f)$$

$E(200)=5.84$ and $E(16000)=39.61$, a difference of 33.77. Divided by 96, one band is about 0.35 ERB, a third of an auditory band. Fine bands decide how much goes to the centre, because the harmonics of a voice are narrow. Surround and tone do not need that detail: every 3 bands form a group (every 4 at low frequencies), 34 groups in total, each about one auditory band wide.

**Transform length**: 4096 points at 44.1 kHz, about 93 ms. At other sample rates the available length closest to 93 ms is used, for example 4480 points at 48 kHz, so that a bin stands for nearly the same frequency everywhere.

For each cell, four numbers are kept for the song $X$, the vocals $V$ and the accompaniment $A = X - V$, plus one for the overlap between the vocals and the middle of the song, 13 in total:

$$
LL=\sum|X_L|^2,\quad RR=\sum|X_R|^2,\quad LR=\sum X_L X_R^{*}\ (\text{real and imaginary}),\quad
\mathrm{common}=\sum \mathrm{Re}\left(V_M X_M^{*}\right)
$$

with $X_M=(X_L+X_R)/2$. The analyser keeps these numbers for a few dozen steps and never the spectrum of the whole song, so its memory use does not depend on the length of the song.

## 4. Placement: where each cell goes

There are only two moves: part of the sound goes to the centre channel straight ahead, and part goes to the surround channels at the sides. Everything below 200 Hz stays in the front left and right, because the ear barely hears a direction there and moving it would only change the tone.

### 4.1 How much goes to the centre

The voice is usually the most central sound of a song. In a channel of its own it keeps its tone much better when the head turns: measured with Apple's generic ear shape and a 10-degree turn, a central voice changes by 2.5 dB when it stays in left and right, and by 0.6 dB when it is in the centre channel.

First, how central is the voice itself? With a moving average over 9 steps (about 0.2 s), the agreement of left and right, from $-1$ to $1$, is

$$c = \frac{2\,\mathrm{Re}(LR_V)}{LL_V + RR_V}$$

Next, how much of the middle of the song is voice?

$$r = \frac{\mathrm{common}}{\sum|X_M|^2}$$

The share moved to the centre is

$$q = s(f)\cdot \mathrm{ramp}\left(\frac{c-0.3}{0.6}\right)\cdot \mathrm{ramp}(r)$$

$\mathrm{ramp}(x)$ limits $x$ to the range 0 to 1. $s(f)=\mathrm{ramp}(\log_2(f/300)+0.5)$ moves nothing below 212 Hz and follows the rule fully above 424 Hz. Backing vocals and reverb, which differ between left and right, have a small $c$ and stay where they are.

What moves is **the middle of the original song**, not the vocals produced by the separation model. The model only answers how much of a cell is voice, so its artefacts never enter the sound.

### 4.2 How much goes to the surround

Two kinds of the remaining sound suit the sides: sound that is unrelated between left and right (reverb, ambience, pads), and sound that clearly sits on one side (a guitar panned left).

- Looseness: $\ell = 1 - \dfrac{\sqrt{(LL-RR)^2 + 4|LR|^2}}{LL+RR}$. It is 0 for a single source and 1 when left and right are equally loud and completely unrelated.
- Offset: $o = \dfrac{|LL-RR|}{LL+RR}$. It is 1 when the sound is on one side only.

$$b = s(f)\cdot a(f)\cdot\max\left(0.5\,\mathrm{ramp}\frac{\ell-0.05}{0.75}(1-0.8h),\ 0.5\,\mathrm{ramp}\frac{o-0.3}{0.5}(1-0.4h)\right)$$

$a(f)$ falls to 0 between 8 and 11 kHz, because very high frequencies become clearly darker from the side and behind. $h$ says whether this moment is an accent: it starts when a step is 3 dB louder than the mean of the six before it and is full at 8 dB. Less goes to the surround when a drum hits, so the punch stays in front. The accompaniment and the remaining voice get their own $b$, which are then merged by energy.

The upper limit is 0.5 because more does not help. In a test with three times as much surround, the width hardly changed while the high-frequency punch became weaker (section 7.3).

### 4.3 The rendering formula

For each bin of the left channel, with the middle $X_M=(X_L+X_R)/2$:

$$
C=\sqrt2\,t_c\,q\,X_M,\quad
FL=t_r\,(1-b_L)(X_L-qX_M),\quad
SL=\sqrt2\,t_r\,b_L(X_L-qX_M)
$$

The right side is symmetric. $t_c$ and $t_r$ are the tone corrections of the next section. Assume both are 1 for now. Folding down to stereo in the usual way (centre and surround times $1/\sqrt2$) gives

$$FL+\tfrac{1}{\sqrt2}C+\tfrac{1}{\sqrt2}SL = (1-b_L)(X_L-qX_M)+qX_M+b_L(X_L-qX_M)=X_L$$

**Whatever $q$ and $b$ are, the sum is exactly the original song.** This is the main reason for choosing these formulas: a wrong decision puts a sound in the wrong place at worst, but never loses or adds sound.

### 4.4 A worked example

In one cell, a voice is in the middle with 1 in each channel, and a guitar is only on the left with 0.5, unrelated to the voice. Then $LL=1.25$, $RR=1$, $\mathrm{Re}(LR)=1$.

1. The voice is identical on both sides: $c=1$, $\mathrm{ramp}((1-0.3)/0.6)=1$.
2. The middle has the energy $(1.25+1+2)/4=1.0625$, of which 1 is voice: $r=0.94$. Above 424 Hz, $q=0.94$, which rounds to 1 when stored in 8 levels.
3. $X_M=$ voice $+\frac12$ guitar. After moving it, $+\frac12$ guitar is left on the left and $-\frac12$ guitar on the right.
4. Folded to stereo: left = voice + ½ guitar + ½ guitar = the original left; right = voice + ½ guitar − ½ guitar = the original right.

The example also shows the weakness of the method. When a voice and a guitar share a cell, half of the guitar goes to the centre with the voice, and the other half stays at the sides in opposite phase, so its direction becomes blurred. Fine bands make this rarer but do not remove it. A real solution has to separate the instruments one by one, which is not done here.

If the cell contains only the guitar on the left: $q=0$, $\ell=0$, $o=1$, and without an accent $b_L=0.5$. The front left gets 0.5 and the left surround 0.707, which folds to $0.5+0.707\times0.707=1$.

## 5. Tone correction: as loud and as bright as before

### 5.1 Why it is needed

In the system's renderer, every loudspeaker has a different frequency response at the ear. Measured with Apple's generic ear shape: a voice left in the left and right channels is about 9 dB weaker at 2 kHz than at low frequencies; alone in the centre channel, 2 kHz is about 2 dB stronger, and 6.3–8 kHz is 4–5 dB weaker. In an early blind test, the version with tone correction was better in all 7 clips (6 songs, 6 wins; the probability by chance is 1/64). This is the only clear result of all three rounds.

The goal: **at every moment and in every auditory band, the total energy at the two ears equals that of the original stereo.**

### 5.2 The energy at the ear without making the sound

The direct way is to filter all six channels with the ear responses and measure the result. That is slow, and the app would have to ship the ear filters.

It is not necessary. The energy at the ear depends on only two things: the energies of the channels and their correlations, and the energy responses of the loudspeakers at the ear and how they interact. When two signals $u$ and $v$ pass through $H_u$ and $H_v$ and are added, the energy is

$$|H_u|^2|u|^2+|H_v|^2|v|^2+2\,\mathrm{Re}\left(H_uH_v^{*}\cdot uv^{*}\right)$$

The 13 numbers of section 3 contain every $|u|^2$ and $uv^*$ that is needed. $|H|^2$ and $H_uH_v^*$ can be measured once per band, again 13 numbers. The whole computation is multiplication and addition and never touches the sound.

The table was measured from the output of the system's spatial mixer on macOS, averaged over three head directions (ahead and both sides) and over left and right. It contains no impulse responses, and they cannot be recovered from it. **It describes one generic ear shape, not everyone's ears and not every phone's renderer.** With another renderer, the correction is less exact.

### 5.3 Correcting in two steps

The voice and the rest have to be corrected separately. Correcting them together only gets the sum right while the balance between voice and accompaniment still changes: in the early version the voice became weaker in all 12 songs, by a median of 1.18 dB.

1. The **centre** gets a fixed correction that depends only on the ear shape and is the same for every song.
2. The **other channels** are corrected every 46 ms to be as loud as the accompaniment in the original, by at most ±6 dB, smoothed over about 0.15 s so that the level does not pump.
3. The two also add up or cancel each other at the ear, so a last correction of at most ±3 dB is applied to both.

With separate correction, the deviation of the voice went from −1.18 dB to 0.05 dB.

### 5.4 Songs that would get worse are left alone

After the analysis, everything is computed again from the values that are really stored, after rounding. Three measures are checked:

| Measure | Meaning | Limit |
|---|---|---:|
| Tone | Standard deviation over the bands of the mean difference from the original, without the overall level | 1 dB |
| Wobble | How much the difference at each moment moves around its mean, weighted by energy | 1 dB |
| Voice | Change of the voice's level relative to the accompaniment | 1 dB |

If any limit is exceeded, an empty file is stored. It means "always play the original for this song", and the song is not analysed again. 1 dB is roughly where a level change becomes audible. It was chosen by hand and has not been calibrated in listening tests.

## 6. What is stored and how it is played

### 6.1 The placement data

| Content | Per step | Levels | How often |
|---|---:|---:|---|
| Share to the centre, $q$ | 96 | 8 (3 bits) | every step |
| Share to the surround, $b$, left and right | 2 × 32 | 8 (3 bits), range 0–0.5 | every second step |
| Tone correction, centre and rest | 2 × 34 | 32 (5 bits), 0.75 dB each | every second step |
| Loudness of the original | 1 | 32 (5 bits), 2 dB each | every step |

Without compression this is $96\times3+5+\frac{64\times3+68\times5}{2}=559$ bits per step on average. Four minutes have $240/0.02322=10336$ steps, about 722 KB.

The data is compressed with adaptive binary range coding: each small integer walks down a tree bit by bit, and the probability at each fork follows the data. The table for a centre value is chosen from the value of the same band one step earlier and the value one band lower, so steady passages take almost no space. Tone and loudness are stored as differences from the previous value. The result is about 0.3 MB per song.

The header has 16 bytes: the mark `NSP1`, the algorithm revision, the number of steps and a checksum, all little-endian. Data with a wrong mark, another revision, a wrong checksum, a number of steps that does not end exactly where the data ends, or a length above about 6 hours is treated as missing. Any change of the algorithm raises the revision, which makes old data invalid.

Both apps limit the total to 512 MB, about 1,700 songs of four minutes. Beyond that, the songs not played for the longest time are removed until 90% is left. Automatic preparation stops adding when the space is nearly full. It remembers which songs it has done; a song whose placement data was removed, or turned out to be damaged, is done again.

### 6.2 The data must belong to the recording

One song often exists in several versions: masters from different services, live versions, 30-second previews. Placement data applied to another recording would make the voice jump around at the wrong moments. There are three checks.

1. **Data is stored per recording, not per title.** Replacements from another service, previews and songs received from another listener's room never look up data. Local files are identified by their content.
2. **The length** must not differ by 3 seconds or more (iOS).
3. **The loudness is compared during playback.** While playing, the renderer compares the real loudness with the stored sequence and finds the best match within 8 steps (±0.19 s). Below a correlation of 0.5 it returns smoothly to "everything in front" within half a second. Above 0.75 it is enabled again, with the time difference refined to a fraction of a step by a parabola. Passages with almost constant loudness say nothing about the match and leave the decision as it is. After about 10 seconds without a match, the data is taken to belong to another recording and playback goes back to plain stereo: as long as the output is 5.1, even the two front channels pass through the system's headphone renderer and sound different from stereo.

The third check also takes care of encoder delay: the start of the same song often differs by tens of milliseconds between quality levels.

### 6.3 The renderer

```text
For every hop (a quarter of the window, 1024 samples at 44.1 kHz):
    take 4096 samples of left and right, apply a Hann window, transform     # 2 times
    compute the loudness of this step and update the alignment with the data
    take q, b and t for this moment: interpolate between steps, then to every bin
    for each of the five output channels:
        build the spectrum with the formula in 4.3, inverse transform,
        apply the Hann window, overlap-add                                 # 5 times
    multiply by 0.794 / 1.5
    pass all six channels through one limiter into the output queue         # LFE is always 0
```

- A Hann window applied twice with a quarter hop always adds up to 1.5, which is divided out.
- **Everything is 2 dB lower** (0.794). The peaks of six channels can exceed those of the original, and limiting them directly would squeeze the music itself. With 2 dB of headroom, the limiter reduces the level by at most 1.45 dB in the 10 test songs, and only at single moments.
- The limiter looks at the peak of every 64 samples and 4 such steps ahead. All six channels get the same gain, so directions do not move.
- The LFE channel is always 0. Apple's renderer does not apply the ear filter to it, which would add about 10 dB of bass.
- The renderer needs about 0.1 s of look-ahead (one window plus the limiter). That part is dropped at the start and filled in at the end, so the length and position of the output match the input.

### 6.4 Android: after all effects

The renderer is part of the output stage. It comes after the equaliser, loudness normalisation and the other processing, and turns two channels into 5.1 for the system. It is active only when all of the following hold, and it only switches between two blocks of data:

- spatial audio is on in the settings and the song has data;
- the system's `Spatializer` is available and enabled and confirms that it can render 5.1 at this sample rate and bit depth;
- Bluetooth or wired headphones are in use. The phone's loudspeaker also reports "available" and has to be excluded by the app;
- no exclusive USB output, no LAN listening room and no vocal removal.

The left/right balance is applied after spreading. Front and surround channels are multiplied by the factor of their side. Both ears hear the centre, so it takes the smaller factor, and the missing part goes to the front channel of the side that was not turned down. Folded down to stereo, the result equals the balance applied to two channels.

When the feature is turned off or the headphones are unplugged during a song, the 0.1 s already taken in is played first, and the original continues with the next block. Lossy files often end with padding from the encoder; when the channel count changes, the player library drops a piece of that length, a few tens of milliseconds at most. The playback position counts the data taken in, so lyrics stay in time.

### 6.5 iPhone: the sound for two ears is made inside the app

On the iPhone an app can change the sound only inside the audio processing tap of the system player. Three limits were measured:

- when the song itself has two channels, the system **folds six channels from the tap down to left and right**, and front and back are lost (section 7.5);
- the tap receives at most 4096 frames at a time, and asking again within the same callback returns the same frames, so it **cannot read ahead**;
- computing inside the tap would therefore be 0.1 s late, and the beginning and end would not fit.

Because of the first limit, the app no longer hands over six channels. It makes the sound for the two ears itself, with the system's own spatial mixer (`AUSpatialMixer`, 5.1 sound field, headphone output, no reverb). The tone correction of section 5.3 was measured with this mixer, so the two fit together. The system is told not to apply spatial audio to this song again, which would blur it.

$$\begin{bmatrix} e_L \\ e_R \end{bmatrix} = (1-m)\,h \begin{bmatrix} x_L \\ x_R \end{bmatrix} + m \sum_{c=1}^{6} \begin{bmatrix} H_{L,c} * y_c \\ H_{R,c} * y_c \end{bmatrix}$$

$x$ is the original sound, $y_c$ are the six channels after spreading, $H$ are the mixer's filters from each direction to each ear, $h=0.794$ is the room left for peaks (−2 dB), and $m$ moves between 0 and 1 within 30 ms.

Because of the other two limits, a separate background thread reads the same song with its own decoder and fills a ring buffer with about 3 seconds of six channels. The audio thread fetches the frames for the current position. If they are not ready, it uses the original sound. The buffer is refilled only when less than 1.2 s is left, which lets the processor sleep longer. About 5 seconds after a pause, refilling stops until playback continues.

For some files the position reported by the player can be wrong by more than half a second after a seek. After every seek, a short piece of the sound that is really playing is therefore located in the decoder's output. This happens with MP3 and FLAC, which play the original sound until the position is confirmed.

**What counts as headphones.** On a loudspeaker this processing only makes the sound worse, so it is used with headphones only. The system names wired and USB headphones. It does not tell Bluetooth headphones from Bluetooth speakers: a device that reports support for spatial audio is treated as headphones, and for the others the user turns on "These are headphones" in the settings. The answer is stored on the device only.

### 6.6 Together with the app's own effects

The equaliser, compressor, reverb and so on run in another engine, which handles two channels at a time. Android applies the effects first and spreads afterwards. The iPhone makes the sound for the two ears first and then applies the effects. In both orders the effects engine gets two channels, so nothing special is needed.

**The original sound still plays** on the iPhone with pitch shifting, karaoke and effect chains from mods. The spread sound is decoded and computed ahead of time, so they cannot reach it.

### 6.7 When it is computed

The placement data comes from the "prepare songs" feature and shares a queue with lyric alignment and mood detection. Songs can be chosen by hand, or "prepare songs while charging" does a part of the library every day, only while charging and on Wi-Fi.

- Spatial audio needs a vocal separation model. Android shares it with karaoke and prefers the small one of about 25 MB; when only the large one is installed, the small one is added on an unmetered network. The iPhone downloads a small model of 26.6 MB for this; the much larger one for karaoke is not needed here (section 7.4).
- The iPhone splits a song in the middle and works on both parts at once, prepares several items at the same time, and downloads the next song in advance.
- Background work gives way to the song that is playing. It stops when the phone is hot, in power saving mode, and while karaoke is in use.
- Neither audio nor vocals are kept. Only the placement data remains.

## 7. Measurements

All numbers except the listening results come from an unpublished experiment log. The sound at the ear is always simulated with Apple's generic ear shape. **It is not the renderer of OPPO or other phones, and not a personal ear shape.**

### 7.1 The version in the apps compared with the research version

10 songs (AlbumDB [6], CC BY 4.0, lossless stereo masters), medians:

| | Tone dB | Roughness of the response dB | Wobble dB | Voice dB | Wider (just noticeable steps) |
|---|---:|---:|---:|---:|---:|
| Research version (Python) | 0.34 | 0.36 | 0.20 | 0.03 | 0.41 |
| C++ version | 0.48 | 0.47 | 0.42 | 0.13 | 0.44 |
| C++ version, 2 dB lower, with limiter | 0.45 | — | 0.28 | — | — |

All 10 songs passed the checks of section 5.4; the largest deviation of the voice was 0.71 dB. The C++ version is slightly worse because it uses 34 groups instead of continuous bands and rounds the values, in exchange for very small data. For "wider", one just noticeable step is a change of 0.075 in the correlation between the ears. 0.44 steps means that **most songs do not sound clearly wider**.

### 7.2 Is low audio quality enough?

Data computed from audio of different quality, applied to the lossless original, compared at the ear with the full version (12 songs, 8 seconds each; lower is better):

| Audio used for the analysis | Difference dB |
|---|---:|
| Lossless | −24.6 |
| 128 kbps MP3 | −24.5 |
| 64 kbps AAC | −23.2 |
| 128 kbps, shifted by 10 ms | −24.4 |
| 128 kbps, shifted by 50 ms | −21.1 |

Quality matters little, but the time has to fit to about 10 ms, which is why section 6.2 is needed.

### 7.3 Tried and not used

| Method | Result |
|---|---|
| Training a small model to find the central voice (11 to 235 million multiply-adds per second, four sizes) | −6.1 dB at best, against −12.9 dB for the existing separation model, which is used instead |
| A small model for reverb and ambience | Learned only −0.5 dB, that is, to send almost nothing to the surround |
| Three times as much surround | Width hardly changed; in narrow songs the high-frequency punch went from −0.02 to −0.57 dB |
| Correcting all six channels together | The sum was right, but the voice was still about 1 dB too weak |
| Copying the placement of a 7.1.4 mix | On the same album, the voice is 4.3 dB weaker in the engineer's 7.1.4 mix than in the stereo mix. That is a different mix and conflicts with the aim of not changing the song |
| Guessing with formulas or a small model which sounds the engineer placed around the listener | See below |

The last item in more detail. Every AlbumDB song has a stereo and a 7.1.4 master, which allows a test: from one stereo cell alone, can one tell whether the engineer put it in front or around the listener? One song at a time was left out for testing. The score is the probability of telling a random "around" cell from a random "front" cell; 0.5 is guessing.

| | Median | Range |
|---|---:|---:|
| Frequency only | 0.59 | 0.57–0.64 |
| Level, offset and correlation of the cell | 0.72 | 0.63–0.84 |
| Plus the share of voice, struck or sustained, and the last second | 0.735 | 0.61–0.87 |
| The same clues with a small model | 0.738 | 0.66–0.84 |

The target was 0.8, and it was **not reached**. The formula is not the cause: 53% of the sound the engineer placed around the listener is almost exactly in the middle of the stereo mix. Only knowing which instrument it is would tell where it goes. The formula was kept, and no model was added for placement.

### 7.4 Speed and size

| Item | Value | Source |
|---|---:|---|
| Placement data | about 0.3 MB per song (4 minutes) | measured |
| Analysis, without vocal separation | about 200 times faster than real time | measured on a Mac |
| Vocal separation, small model, neural engine | about 252 times faster than real time | measured on a Mac (M5) |
| Vocal separation, small model, graphics processor | about 432 times faster than real time | measured on a Mac (M5) |
| iPhone 14 Pro: decoding and analysis | about 184 times faster than real time | measured with a song of 190 seconds |
| iPhone 14 Pro: the same with vocal separation, two parts at once on the neural engine | about 117 times faster, 1.6 seconds per song | same |
| iPhone 14 Pro: the same with one part / with the graphics processor added | about 64 / 120 times faster | same |
| OnePlus 15: vocal separation, small model, processor with 1 / 2 / 4 threads | about 22 / 32 / 38 times faster | measured |
| OnePlus 15: vocal separation, large model, graphics processor | about 9 times faster | measured |
| Ring buffer on the iPhone | about 3 seconds of six channels in floating point, about 3 MB | calculated |

On the iPhone the graphics processor adds only 2% and can fail, so it is not used. Android uses two threads: more threads hardly help and only make the phone warmer.

The processor load and energy use during playback have **not been measured yet**.

**Is the small model good enough?** For 50 excerpts of MUSDB18-HQ, placement data was made from the true vocals, from the vocals of the small model and from those of the large model. The rendered sound was then compared:

| Compared with data from the true vocals | Small model | Large model |
|---|---:|---:|
| Difference at the ears (lower is better) | −31.8 dB | −35.4 dB |
| Loudness difference per band, median | 0.10 dB | 0.08 dB |
| Loudness difference per band, worst song | 0.26 dB | 0.15 dB |
| Songs that pass the checks of section 5 | 50 / 50 | 50 / 50 |
| Operations per second | 1 | 11 times as many |

The difference is far below the 1 dB that can be heard, so the small model is used.

### 7.5 Does the system really render spatial audio?

The system state was read, without changing anything, on an OPPO-family phone (Android 17) with Enco X3 headphones. During 5.1 playback the system reported `isSpatialized=true` with the channel mask `0x3f`, and the spatial output thread was running; during stereo playback it was `false`. The phone uses the standard Android interface, so the app does not need any private interface of the manufacturer. The 5.1 sound in this check came from a browser; the app's own six-channel output did not exist yet.

On the iPhone the opposite was found. A sound that moved every 2 seconds, from front left to front right, back right and back left, was played to AirPods Pro through a six-channel processing tap. Only left and right could be heard, not front and back. The system had folded the six channels down to two, which is the reason for the method in section 6.5.

## 8. Listening

All three rounds had a single listener, the maintainer, who did not know which version was which. Check questions were mixed in and all of them were answered correctly in the rounds below.

| Round | Device | Content | Result |
|---|---|---|---|
| Second | iPhone + AirPods Pro | 6 songs, 4 versions, scored | All 7 clips better with tone correction than without; spatial against original: 2 wins, 3 losses, 1 very close |
| Third | Android + Enco X3 | 12 songs, spatial or original | 8 better, 3 equal, 1 worse |
| Third, repeated | same | the same 12 songs | 4 better, 3 equal, 5 worse |

The material of the first round was prepared, but no scores are on record. The rule fixed before the third round was at least 5 wins in each of the two groups of 6 songs ("wide" and "narrow"). It was not met in either pass. In the repetition, only 6 of 14 questions went the same way as before. The only intended change was the loudness alignment, so the advantage of the first pass probably came from loudness or chance.

This document therefore **does not claim that the spatial version sounds better**. The listening used an early algorithm; nobody has yet listened to the separate correction of section 5.3 or the compressed data of section 6.1. The rule for the next test is already fixed: loudness is aligned once and locked, 5 songs are heard 4 times each in random order, and only 15 or more of 20 choices for the spatial version count as better (probability by guessing: 2.1%).

## 9. Tests

- **Shared core**: 7 test programs pass, both in a release build with warnings as errors and with memory checking. They cover the stereo fold-down, rejection of damaged and truncated data, complete beginnings and ends, other sample rates, falling back when the recording does not match, and the limiter.
- **Android**: switching in the output stage, unplugging headphones, gapless playback, retrying when the output does not accept data, the conditions, storage and clean-up, and the analysis of a whole song.
- **iOS**: the voice goes to the centre, front and back sound different, effects and balance, sample-exact original sound when not allowed, starting in the middle, rejecting another recording, and the same result from two parts at once as from one. One more test plays silently through the real system player and checks that data is ready again after a seek and that the tap is removed when the feature is turned off.

## 10. Limitations

1. **No evidence that it sounds better.** See section 8.
2. **The new method on the iPhone has not been listened to on a real device.** The mixer inside the app was tested in the iOS 27 simulator. The sound does not follow head movements on the iPhone.
3. Tone correction uses one generic ear shape. With another renderer or other ears, the deviation will be larger than in the tables. How much larger has not been measured.
4. The change in width is usually below one just noticeable step. A clearly wider sound would require separating and placing single instruments, which costs more energy and can damage the sound more easily.
5. When a voice and another instrument share a cell, the direction of that instrument becomes blurred (section 4.4).
6. The measures do not include whether the sound seems to be outside the head, or how far apart the instruments are.
7. The comparison with a human mix covers one album and one engineer.

## 11. References

1. C. Avendano, J.-M. Jot. *A Frequency-Domain Approach to Multichannel Upmix*. Journal of the Audio Engineering Society, 52(7/8), 740–749, 2004.
2. B. R. Glasberg, B. C. J. Moore. *Derivation of auditory filter shapes from notched-noise data*. Hearing Research, 47(1–2), 103–138, 1990.
3. J. B. Allen, L. R. Rabiner. *A unified approach to short-time Fourier analysis and synthesis*. Proceedings of the IEEE, 65(11), 1558–1564, 1977.
4. ITU-R BS.775. *Multichannel stereophonic sound system with and without accompanying picture*.
5. G. N. N. Martin. *Range encoding: an algorithm for removing redundancy from a digitised message*. Video & Data Recording Conference, Southampton, 1979.
6. AlbumDB, *Extraordinary* (Tom McKenzie), CC BY 4.0, [Zenodo 19683001](https://zenodo.org/records/19683001).
