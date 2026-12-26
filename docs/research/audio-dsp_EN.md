[English](./audio-dsp_EN.md) | [中文](./audio-dsp.md)

# Native Audio Effects Engine, Per-Track Loudness Normalisation and High-Resolution Output

> **Summary** This document describes the C++ audio effects engine, per-track loudness normalisation and 32-bit high-resolution output of NeriPlayer. The engine processes PCM in front of the Media3 output sink without look-ahead delay; parameters are smoothed by the number of rendered frames, the components added by bass boost, treble boost and virtual bass are constrained by a separate enhancement limiter, and the player falls back to the original PCM if native processing fails. In host tests with synthetic signals at 48 kHz, the automatic preamp attenuation needed for +6 dB of bass fell from −5.1 dB to −1.25 dB, and mid pumping with a kick near full scale fell from 2.8 dB to 0.08 dB. Loudness normalisation accumulates an unweighted RMS and reads ReplayGain and R128 tags, but does not implement the measurement methods of BS.1770 or EBU R128. As of 2026-12-21, no formal listening test has been carried out, and the CPU load and battery use of the engine on phones have not been measured.

| Item | Value |
|---|---|
| Document version | 1.0, 2026-12-21 |
| First implemented | System equalizer and loudness enhancer: 2026-03-24, commit `26d3aca9d`. Per-track loudness normalisation: 2026-07-14, commit `4f423ee2d`. High-resolution output: 2026-07-15, commit `34f58c622`. Native engine: 2026-10-07, `b6c9d940a`, the first commit on the branch of [PR #502](https://github.com/cwuom/NeriPlayer/pull/502); the PR was squash-merged as `285beb6b2` at 2026-10-08T14:33:07Z, so its branch commits are not part of the master history. Dates of direct commits are given in the committer's time zone (UTC+8) |
| Public release | The native engine first appeared in [NeriPlayer-285beb6b.10082255](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-285beb6b.10082255) (2026-10-08). All behaviour described here is contained in [NeriPlayer-29bc2168b.12181817](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-29bc2168b.12181817) (2026-12-18). The code covered by this document is identical in [NeriPlayer-3a1efb048.12210310](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-3a1efb048.12210310) (2026-12-20), the latest stable release as of 2026-12-21 |
| Main code | [`cpp/dsp`](https://github.com/cwuom/NeriPlayer/tree/24621b0b3/modules/native/src/main/cpp/dsp), [`audio/effects`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/effects), [`audio/processing`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/processing), [`audio/loudness`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/loudness) |
| Authors | `cwuom`. Per-device effect profiles were contributed by `WhiteZeek` ([PR #860](https://github.com/cwuom/NeriPlayer/pull/860)). An early fix for pops when toggling the equalizer was committed by `TheSmallHanCat` (`872fc1536`) |
| Version described | Parameter layout version 1; code at master `24621b0b3`. The audio code covered here has not changed since `c20c97121`, on which the reruns of sections 6 and 7 were made |

## 1. Abstract

NeriPlayer replaces the Android system equalizer (Equalizer) and loudness enhancer (LoudnessEnhancer) with an effects engine implemented in C++. The engine sits in front of the Media3 output sink (AudioSink) and processes decoded PCM. Its output has the same length as its input, and it introduces no look-ahead delay. The processing chain consists of a preamp, graphic and parametric equalizers, bass and treble, harmonics and saturation, stereo processing, reverb, a speaker optimiser, compression and limiting. When effects are off or all parameters are neutral, the data passes through byte for byte. Parameter smoothing uses the number of rendered frames as its time base, so the result does not depend on the size of the system callbacks. The components added by bass boost, treble boost and virtual bass are constrained by a separate limiting stage, which prevents strong low frequencies from modulating the level of the whole song. If native processing fails, the player falls back to the original PCM.

Per-track loudness normalisation is a separate module. It accumulates an unweighted RMS during playback, stores the measurement per track, and reads ReplayGain and R128 tags. It does not implement the measurement methods of ITU-R BS.1770 or EBU R128. High-resolution output makes Media3 use a 32-bit float `AudioTrack`, at the cost of bypassing loudness normalisation and several other later stages.

There are 29 native tests and a set of allocation-failure tests. As of 2026-12-21, no formal listening test has been carried out, and no CPU measurement of the engine on a phone has been published. For this document, scripts evaluated the formulas in the code to produce worked examples of frequency responses, step responses, limiting and loudness gains. Every value obtained in this way is marked as calculated.

### 1.1 Adopted methods and contributions of this project

The established methods adopted here are the biquad coefficient formulas [1]; the reverberation structure of comb and all-pass filters by Schroeder and Moorer [2][3], whose delay lengths equal the tuning values of the public-domain Freeverb [4] (identified by comparing the values); headphone crossfeed [5][6]; virtual bass, which uses harmonics to evoke the perception of low notes [7]; feed-forward compression with a quadratic soft knee [8]; triangular probability density dither (TPDF dither) [9]; and the ReplayGain tag format [12].

The contributions of this project are the selection, order and parameters of the stages; limiting applied only to the enhancement components; smoothing that keeps its position within a block across callbacks; pass-through and retry after failures; and the corresponding tests. No literature search was made for these techniques, so no claim of novelty is made.

## 2. Problem and constraints

A player handles decoded PCM, that is, amplitude values at a fixed sample rate. Effects must modify these values before they reach the audio hardware. The design is subject to six constraints.

- System effects depend on the device vendor's implementation, and bands and availability vary between devices. The equalizer of early versions had only the 5 bands offered by the system (anchors at 60, 230, 910, 3600 and 14,000 Hz). Issue #251 requests custom bands and Q values and was still open as of 2026-12-21.
- Processing runs on the playback thread. If that thread waits for a lock or for disk I/O, or computes for too long, the `AudioTrack` underruns. A limiter that needs to know a peak in advance must delay the whole signal; this design introduces no additional delay.
- With effects off, the output must equal the input, and system offload (decoding on dedicated hardware to save power) must remain possible.
- Switching effects and dragging parameters must not cause pops. A gain that jumps within one sample introduces a step into the waveform, which is audible as a click.
- One parameter set should give the same result on USB, Bluetooth and system output, whose callback sizes differ.
- No native error may interrupt playback.

## 3. Background and related work

The decibel expresses a ratio on a logarithmic scale: a gain $g$ corresponds to $20\log_{10}g$ dB, so ×2 is about +6 dB and ×0.5 about −6 dB. In dBFS, digital full scale 1.0 is 0 dB; samples are bounded by 0 dBFS, and anything beyond is clipped. RMS is the square root of the mean of the squared samples and reflects average energy, while the peak is the largest absolute sample value. The mid signal is defined as $(L+R)/2$ and the side signal as $(L-R)/2$. Vocals are usually concentrated in the mid, and the sense of space is carried mainly by the side.

The biquad coefficient formulas are taken from Bristow-Johnson's cookbook [1]. Giannoulis et al. [8] compare detector placement and topologies for compressors; this project uses the common feed-forward form with smoothing in the log domain. Among loudness standards, ITU-R BS.1770 [10] defines K-weighting, 400 ms blocks and gating, EBU R128 [11] specifies programme loudness on that basis, and ReplayGain 2.0 [12] uses −18 LUFS as its reference level. Section 4.9 lists the differences between this project and these standards.

## 4. Method

### 4.1 The playback chain

```mermaid
flowchart LR
    A[Decoder PCM] --> B[Read loudness tags]
    B --> C[Karaoke, optional]
    C --> D[Native effects engine]
    D --> E{USB exclusive?}
    E -- yes --> F[Native USB output]
    E -- no --> G[Media3 DefaultAudioSink]
    G --> H[Loudness normalisation]
    H --> I[Channel balance]
    I --> J[Tap for visualisation]
    J --> K[AudioTrack]
```

Media3 calls the object that accepts PCM and plays it an AudioSink. AudioSinks can be wrapped in layers, with the outer one modifying the data before passing it to the inner one. The diagram shows the order assembled by `buildAudioSink` in [`ReactiveRenderersFactory.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/engine/ReactiveRenderersFactory.kt).

Two properties of this structure deserve mention. First, on the system output path the loudness normaliser follows the effects engine, so it measures the signal with effects applied. Second, USB exclusive output does not pass through `DefaultAudioSink` and therefore has no loudness normalisation. Bit-perfect mode also skips the effects engine. USB exclusive output skips it by default, and the user can allow processing.

### 4.2 Processing order inside the engine and the main loop

```mermaid
flowchart TD
    A[Preamp] --> B[10-band graphic EQ]
    B --> C[10-band parametric EQ]
    C --> D[Subsonic high-pass when bass is boosted]
    D --> E[Bass shelf, treble boost, virtual bass]
    E --> F[Enhancement limiter]
    F --> G[Treble cut]
    G --> H[Warmth]
    H --> I[Exciter]
    I --> J[Vocal clarity]
    J --> K[Stereo image]
    K --> L[Crossfeed]
    L --> M[Surround]
    M --> N[Reverb]
    N --> O[Speaker optimiser]
    O --> P[Compressor]
    P --> Q[Output gain, limiter, soft clip]
```

When bass is cut, the bass shelf moves in front of the enhancement limiter and is processed separately, and a treble cut is placed after the enhancement limiter, so that the limiter cannot undo a cut. When nothing is boosted, the enhancement limiter is reset and starts from a gain of 1 the next time it is used.

The engine divides time into logical blocks of fixed length: 64 frames in Eco and Balanced mode, and 32 frames in High mode. A frame is the set of samples of all channels at one instant. The number of frames per system callback is not fixed, so one logical block may span several callbacks, and `blockOffset` records how many frames of the current block have been processed. The main loop corresponds to `process` in [`neri_dsp_engine.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/dsp/neri_dsp_engine.cpp) and proceeds as follows.

```text
process(input, output, bytes):
    not configured, null pointer, or bytes not whole frames -> return -1
    if idle (mix and its target are both 0)                 -> copy memory, return idle
    switch on the processor's flush-to-zero bit
    while frames remain:
        n = min(block length - blockOffset, frames left)
        if idle by now: copy the remaining bytes unchanged, leave the loop
        decode n frames to float left and right, and keep a dry copy
        blend = linear path of the master mix over these n frames
        run the stages in order (at blockOffset 0, first update
                                 smoothed values and filter coefficients)
        if a NaN or infinity appears:
            clear all histories, output the dry n frames, recoveries += 1
        else: output = dry + blend * (processed - dry)
        encode n frames (dither only if blend ends above 0)
        blockOffset += n, back to 0 when the block is full
    add up frames and time, restore the flush-to-zero bit, return status bits
```

The status bits are 1 (idle), 2 (processed) and 4 (a recovery occurred), and they can be set together. Mono input is copied to two channels for processing, and the output is the mean of the two. The work buffers are 5 float arrays of 128 frames (left, right, dry left, dry right, mid), 2,560 bytes in total. They are allocated during configuration, and processing allocates no memory.

### 4.3 Numeric format and dither

| Item | Behaviour |
|---|---|
| Input and output | 16, 24 and 32-bit integer and 32-bit float PCM, 1 or 2 channels, 8 to 768 kHz. The output format equals the input format |
| Internal representation | Samples are 32-bit float. Biquad coefficients and states are 64-bit float |
| Integer scaling | Reading divides by $2^{15}$, $2^{23}$ and $2^{31}$. Writing multiplies back, rounds to the nearest integer and saturates |
| Non-finite input | NaN and infinity in float input are treated as 0 |
| Float output | Limited to −1 to 1 |
| Denormals | The processor's flush-to-zero flag is set during processing and restored afterwards: FPCR on arm64, FPSCR on armv7 (added by PR #940), MXCSR on x86 |

Denormals are floating-point numbers of very small magnitude, and some processors compute with them much more slowly. The tails of reverbs and filters decay into this range, and flushing them to zero prevents silent passages from costing more computation than music. A 32-bit integer sample that is processed is represented in 32-bit float with an effective precision of about 24 bits, so this path is not lossless.

When writing 16 bits, a rounding error that is correlated with the signal appears as distortion. A sine with an amplitude of 0.4 LSB (least significant bit, 1/32768 at 16 bits) rounds to 0 at every sample, and the signal vanishes. Dither adds a small random value before rounding, which turns the error into stationary noise that is independent of the signal. The engine takes the difference of two uniformly distributed random values, giving a triangular distribution over ±1 LSB, known as TPDF [9]. The random values come from the linear congruential generator $s\leftarrow 1664525\thinspace s+1013904223\pmod{2^{32}}$, of which the top 24 bits are used, with initial value `0x9e3779b9` and one sequence shared by both channels.

```text
write16(value, channel):
    scaled = value * 32768
    if dither is allowed:
        shaped = High mode ? scaled - error[channel] : scaled
        q = round(shaped + u1 - u2)
        error[channel] = High mode ? clip(q - shaped, -2, 2) : 0
        scaled = q
    write clip(scaled, -32768, 32767)
```

The quantisation error has a variance of $1/12$ LSB², the triangular dither $1/6$ LSB², together $1/4$ LSB². A full-scale sine has a power of $2^{30}/2$ LSB², so the signal-to-noise ratio is $10\log_{10}(2^{29}/0.25)=93.3$ dB. Without dither, under the assumption of a uniform error, it would be 98.1 dB. The additional 4.8 dB of noise is the cost of removing signal-correlated distortion.

High mode subtracts the quantisation error of the previous sample from the current one. With total error $e$ the output is $y_n=x_n+e_n-e_{n-1}$, so the noise transfer function is $1-z^{-1}$, with magnitude $2\sin(\pi f/f_s)$. The total noise power doubles (signal-to-noise ratio 90.3 dB), but the noise is moved from low to high frequencies. The calculated values at 48 kHz are given in the table.

| Frequency | 100 Hz | 1 kHz | 4 kHz | 8 kHz | 16 kHz | 24 kHz |
|---|---|---|---|---|---|---|
| Relative to unshaped noise | −37.7 dB | −17.7 dB | −5.7 dB | 0 dB | +4.8 dB | +6.0 dB |

Hearing is most sensitive between 1 and 5 kHz, so this noise distribution is perceptually favourable. A simulation of 200,000 samples following the logic of the code gives error variances of 0.251 and 0.501 LSB², in agreement with the derivation. Eco mode disables dither, and output in 24 bits, 32 bits and float receives no dither. Dither is applied only inside the engine and does not protect the later bit-depth conversion in Media3, see section 4.10.

### 4.4 Parameter smoothing

While a slider is dragged, the interface may produce dozens of discrete values per second. Applied directly, each change would leave a step in the waveform. The engine moves each parameter towards its target along a first-order exponential. With target $x_{target}$, the continuous form is $\dot x=(x_{target}-x)/\tau$, and its exact solution after a time $\Delta t$ multiplies the distance to the target by $e^{-\Delta t/\tau}$. With $\Delta t=N/f_s$ this gives

$$x_{k+1}=x_k+(x_{target}-x_k)\left(1-e^{-N/(0.025f_s)}\right) \tag{1}$$

where $N$ is the block length in frames, $f_s$ the sample rate in Hz, $k$ the block index, and the time constant $\tau$ is 25 ms. Because the exact solution is used, different block lengths lie on the same curve at block boundaries. Within a block, gains move linearly from the start to the end of the block, and frame $i$ (counted from 0) uses $x_k+(x_{k+1}-x_k)(i+1)/N$. Once the difference from the target is at most $10^{-4}\max(1,\lvert x_{target}\rvert)$, the parameter takes the target value directly (snapping). Otherwise the exponential would not arrive in finite time, and filter coefficients would be recomputed indefinitely.

| Parameter | Value | Source |
|---|---|---|
| Time constant | 25 ms | `neri_dsp_engine.cpp` |
| Block length | 64 frames, 32 in High mode; 1.33 ms and 0.67 ms at 48 kHz | Same file |
| Snap threshold | $10^{-4}$, relative | [`neri_dsp_primitives.h`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/dsp/neri_dsp_primitives.h) |

Worked example: at 48 kHz with 64-frame blocks, the preamp changes from 0 dB to −12 dB, a linear gain change from 1 to 0.25119. The smoothing coefficient is $1-e^{-64/1200}=0.05194$.

| Blocks | 0 | 1 | 2 | 4 | 7 | 8 | 12 |
|---|---|---|---|---|---|---|---|
| Time (ms) | 0 | 1.33 | 2.67 | 5.33 | 9.33 | 10.67 | 16 |
| Gain | 1.0000 | 0.9611 | 0.9242 | 0.8561 | 0.7667 | 0.7399 | 0.6460 |

10 ms corresponds to frame 480, the midpoint of block 8, where the gain is $(0.7667+0.7399)/2=0.7533$, or −2.461 dB. The continuous exponential gives −2.463 dB at that instant, so linear interpolation introduces a difference of only 0.002 dB. The largest change of gain per sample is about 0.0006, which does not form an audible step. Snapping occurs at block 168 (224 ms), at which point the parameter has fully arrived. A fade of the master switch from 1 to 0 takes 173 blocks, about 231 ms.

Filter frequency, gain and Q are smoothed by equation (1) as well, with coefficients recomputed once per block and held constant within it. A filter type has no intermediate state; it switches at a block boundary and clears the filter history. Low-pass, high-pass, notch and band-pass filters have no gain parameter that could go to zero, so they switch on and off without a fade.

The earlier implementation advanced one full block per callback, so shorter callbacks made parameters move faster. PR #983 changed this to keep the position within the block; section 7.2 gives the result. The master switch uses the same mechanism to move between the original and the processed signal. When the engine comes back from idle, all stages clear their history and are set directly to their targets, and only the master mix fades in from 0.

### 4.5 Biquad filters

Equalizer bands, shelves, crossovers and all high-pass and low-pass filters are built from the same second-order IIR filter, the biquad. With only two state values it realises peaks, notches, steps and roll-offs at low computational cost. Its transfer function is

$$H(z)=\frac{b_0+b_1z^{-1}+b_2z^{-2}}{1+a_1z^{-1}+a_2z^{-2}} \tag{2}$$

The coefficients follow [1] and are derived from an analogue prototype. For the peaking filter the prototype is

$$H(s)=\frac{s^2+s\thinspace A/Q+1}{s^2+s/(AQ)+1},\qquad A=10^{G/40}$$

where $s$ is the normalised complex frequency and $s=j$ corresponds to the centre frequency. Substituting $s=j$ cancels the $s^2+1$ terms and leaves $A^2=10^{G/20}$, which is exactly $G$ dB. As $s$ tends to 0 or infinity the response tends to 1, so the signal far from the centre frequency is unchanged. The bilinear transform $s=\frac{1}{\tan(w_0/2)}\cdot\frac{1-z^{-1}}{1+z^{-1}}$, with $w_0=2\pi f_0/f_s$, then maps the prototype to discrete time. This transform compresses the whole analogue frequency axis into 0 to $f_s/2$. The centre frequency maps exactly, and other frequencies are compressed more strongly the closer they are to $f_s/2$. At a sample rate of 48 kHz, a 16 kHz peaking filter is therefore steeper on its right side than on its left. With $\alpha=\sin w_0/(2Q)$ and $c=\cos w_0$, the code uses the coefficients in the table (before division by $a_0$).

| Type | $b_0$ | $b_1$ | $b_2$ | $a_0$ | $a_1$ | $a_2$ |
|---|---|---|---|---|---|---|
| Peak | $1+\alpha A$ | $-2c$ | $1-\alpha A$ | $1+\alpha/A$ | $-2c$ | $1-\alpha/A$ |
| Low-pass | $(1-c)/2$ | $1-c$ | $(1-c)/2$ | $1+\alpha$ | $-2c$ | $1-\alpha$ |
| High-pass | $(1+c)/2$ | $-(1+c)$ | $(1+c)/2$ | $1+\alpha$ | $-2c$ | $1-\alpha$ |
| Notch | $1$ | $-2c$ | $1$ | $1+\alpha$ | $-2c$ | $1-\alpha$ |
| Band-pass | $\alpha$ | $0$ | $-\alpha$ | $1+\alpha$ | $-2c$ | $1-\alpha$ |

The low shelf sets $\beta=2\sqrt A\thinspace\alpha$ and uses $b_0=A[(A+1)-(A-1)c+\beta]$, $b_1=2A[(A-1)-(A+1)c]$, $b_2=A[(A+1)-(A-1)c-\beta]$, $a_0=(A+1)+(A-1)c+\beta$, $a_1=-2[(A-1)+(A+1)c]$ and $a_2=(A+1)+(A-1)c-\beta$. The high shelf inverts the sign in front of every $c$ and the signs of $b_1$ and $a_1$.

Frequency is limited to 5 Hz to $0.45f_s$ and Q to 0.1 to 24, and non-finite input yields pass-through coefficients. The upper limit $0.45f_s$ allows centre frequencies up to 19,845 Hz for a 44.1 kHz source. The filter is computed in transposed direct form II, with 5 multiplications and 4 additions per channel and sample and two stored state values, in the following steps.

```text
y  = b0*x + z1
z1 = b1*x - a1*y + z2
z2 = b2*x - a2*y
```

The stereo version interleaves the two channels, so the two independent recursions can execute in parallel in the processor.

Coefficients and states are 64-bit float, while samples between stages remain 32-bit float. The following calculation shows why the wider format is necessary. The poles of a low-frequency filter lie close to $z=1$. The cut-off is determined by the small difference $1+a_1+a_2\approx w_0^2$, while $a_1\approx-2$, and 32-bit floats between 1 and 2 are spaced $1.19\times10^{-7}$ apart. The table gives calculated values for the subsonic high-pass (25 Hz, Q 0.707); "32-bit coefficients" means that only the coefficients are rounded to 32 bits while all other arithmetic stays in 64 bits.

| Sample rate | $1+a_1+a_2$ | Cut-off implied by 32-bit coefficients | Attenuation at 12 Hz (64-bit and 32-bit coefficients) |
|---|---|---|---|
| 48 kHz | $1.07\times10^{-5}$ | 24.95 Hz | −12.98 dB, −12.97 dB |
| 192 kHz | $6.69\times10^{-7}$ | 24.74 Hz | −12.98 dB, −12.85 dB |
| 768 kHz | $4.18\times10^{-8}$ | 29.84 Hz | −12.98 dB, −15.51 dB |

The precision of the states matters more. With a 1 kHz sine of amplitude 0.25 through the same high-pass, the RMS of the difference between 32-bit and 64-bit arithmetic is −89.8 dBFS at 48 kHz and −74.7 dBFS at 192 kHz; the latter already exceeds the noise of 16-bit dither. The rounding error of every sample remains in the recursion, and the closer the poles are to $z=1$, the longer it accumulates, so the problem grows with the sample rate and with lower cut-off frequencies. These figures come from one particular test signal, and other content gives different results.

### 4.6 The stages one by one

This section follows the processing order. $a$ denotes the strength of an effect, from 0 to 1. Unless stated otherwise, the response tables are calculated from the formulas in the code at 48 kHz. The interface usually allows a narrower range than the engine, and both are given where they differ. The interface ranges are defined in [`AudioEffectsNormalization.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/playback/effects/AudioEffectsNormalization.kt), and the engine limits are in `applyParams` of `neri_dsp_engine.cpp`.

#### 4.6.1 Preamp and automatic headroom

Boosting any band raises peaks, and a song close to full scale then exceeds full scale. The preamp is one gain in front of all processing; the engine allows −24 to +12 dB and the interface −12 to +6 dB. Automatic headroom is on by default. It estimates the largest boost of the current settings and subtracts it from the preamp.

Subtracting the full boost for the worst case would make songs clearly quieter, although moments in which the peaks of all bands exceed full scale together are rare. The code therefore evaluates the equalizer curve at 160 logarithmically spaced points from 20 Hz to 20 kHz, takes the largest boost $M$ (dB, at least 0), subtracts only 85% of it and leaves the remainder to the limiter. The headroom $H$ is

$$H=\mathrm{clip}\left(0.85M+2.5a_{vb}+1.5a_{exc}+1.0a_{warm}+1.5a_{vocal},\ 0,\ 18\right)\ \text{dB} \tag{3}$$

The four $a$ values are the strengths of virtual bass, exciter, warmth and vocal clarity. A positive bass shelf counts at only 30% in $M$, because the enhancement limiter of section 4.6.6 handles bass that exceeds full scale; the subsonic high-pass still counts with the full boost. The calculation is done on the Kotlin side in [`AudioEffectsResponse.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/playback/effects/AudioEffectsResponse.kt), always with the response at 48 kHz. The preamp that reaches the engine is already the user's preamp minus $H$.

| Setting (calculated) | $M$ | $H$ |
|---|---|---|
| Bass shelf +6 dB at 100 Hz | 1.47 dB | 1.25 dB |
| Graphic EQ, 1 kHz band alone at +6 dB | 6.00 dB | 5.10 dB |
| Graphic EQ, all ten bands at +6 dB | 8.84 dB | 7.52 dB |
| "Bass boost" preset: bass +7 dB, graphic EQ +1, +1, +0.5 dB, virtual bass 0.25 | 3.00 dB | 3.18 dB |

The 3.18 in the last row is $0.85\times3.00+2.5\times0.25$. The preamp itself is implemented as one multiplication, and its only state is one smoothed value.

The estimate ignores the level of the song, so songs that already have headroom are lowered as well. Imported AutoEQ text usually carries its own negative preamp, and automatic headroom subtracts again on top of it. The resulting attenuation is larger than necessary, and the user has to switch automatic headroom off manually.

#### 4.6.2 Graphic equalizer

The graphic equalizer (graphic EQ) offers 10 fixed bands for users who do not adjust filter parameters directly. The centre frequencies rise in octaves from 31.25 Hz to 16 kHz, all with peaking filters of Q 1.41; the engine range is ±15 dB and the interface range ±12 dB. Q is approximately the centre frequency divided by the bandwidth, and 1.41 corresponds to a bandwidth of about one octave, equal to the band spacing.

| Frequency | 250 Hz | 500 Hz | 707 Hz | 1 kHz | 1,414 Hz | 2 kHz | 4 kHz |
|---|---|---|---|---|---|---|---|
| Response with only the 1 kHz band at +6 dB | +0.22 dB | +1.14 dB | +3.00 dB | +6.00 dB | +3.00 dB | +1.13 dB | +0.21 dB |

The responses of neighbouring bands add up. With all ten bands at +6 dB, the mids are raised by about 8.8 dB, with a maximum of 8.85 dB. The value on a slider is therefore the gain of that band alone, and the combined result must be read from the curve. The curve on the settings page is drawn on the Kotlin side with the same formulas.

Bands with a gain of 0 are skipped, and their history is cleared when they are enabled again. With all ten bands active, one stereo frame needs about 100 multiplications and 80 additions. During smoothing, each band also recomputes its coefficients once per block, which involves a sine, a cosine and a power. Each band stores 4 state values.

#### 4.6.3 Parametric equalizer

The parametric equalizer (parametric EQ) also has 10 bands, each with a type, frequency, gain and Q, for precise corrections such as compensating the measured response of headphones. The types are peak, low shelf, high shelf, low-pass, high-pass, notch and band-pass. The engine allows 10 Hz to 30 kHz, ±24 dB and Q 0.1 to 24; the interface allows 20 Hz to 20 kHz, ±24 dB and Q 0.1 to 20. The cost equals that of the graphic equalizer.

AutoEQ and Equalizer APO text can be imported [13]. From parametric text, at most 10 bands are taken, the remaining bands are skipped and their number is reported, and the preamp is limited to −12 to +6 dB. `GraphicEQ` text is interpolated on a logarithmic frequency axis onto the 10 graphic bands, which loses detail.

Two cases at extreme settings require comment. A narrow peak with +24 dB and Q 20 rings for a long time at its centre frequency; the engine does not prevent such settings and relies on the output limiter for protection. 10 cascaded low-pass filters remove almost the entire signal, which is likewise treated as the user's choice.

#### 4.6.4 Bass

Bass uses a low shelf with Q 0.707. The engine range is ±15 dB and 30 to 400 Hz, the interface range ±12 dB and 40 to 250 Hz, and the default is 100 Hz. A low shelf raises everything below the corner frequency, and at the corner frequency the gain is exactly half of the set value in dB.

The boost of a low shelf extends all the way down to 0 Hz. Most listeners cannot perceive content below 20 Hz, and most devices cannot reproduce it, so that part of the boost only consumes headroom. A boost therefore first inserts a subsonic high-pass filter whose cut-off depends on the boost $G$ (dB) and the shelf frequency $f$ (Hz):

$$f_c=5+\left(\mathrm{clip}(0.25f,16,30)-5\right)\cdot\mathrm{clip}(G/4,0,1)\ \text{Hz} \tag{4}$$

As $G$ rises from 0 to 4 dB, $f_c$ moves smoothly from 5 Hz to its target, so that a small boost does not abruptly remove the lowest bass. For $G\le0$ there is no high-pass, and a bass cut is a static shelf. For $f=100$ Hz, $G=1$ gives $f_c=10$ Hz, $G=2$ gives 15 Hz, and $G\ge4$ gives 25 Hz.

| Frequency | 5 Hz | 12 Hz | 20 Hz | 30 Hz | 50 Hz | 55 Hz | 100 Hz | 200 Hz | 500 Hz |
|---|---|---|---|---|---|---|---|---|---|
| +6 dB shelf alone | +6.00 | +6.00 | +5.99 | +5.95 | +5.62 | +5.47 | +3.00 | +0.38 | +0.01 |
| 25 Hz high-pass | −27.97 | −12.98 | −5.37 | −1.71 | −0.26 | −0.18 | −0.02 | 0 | 0 |
| Combined (dB) | −21.97 | −6.98 | +0.62 | +4.24 | +5.36 | +5.28 | +2.98 | +0.38 | +0.01 |

The native tests measure −6.98 dB at 12 Hz and 5.28 dB near 55 Hz, in agreement with the calculated values. The stage runs two stereo biquads per frame with 8 state values in total and is implemented in [`neri_dsp_filter_stages.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/dsp/neri_dsp_filter_stages.cpp).

#### 4.6.5 Treble and virtual bass

Treble uses a high shelf with Q 0.707. The engine range is ±15 dB and 1 to 16 kHz, the interface range ±12 dB and 2 to 14 kHz, and the default is 8 kHz. At +6 dB the response is +0.02 dB at 2 kHz, +0.28 dB at 4 kHz, +3.00 dB at 8 kHz and +5.92 dB at 16 kHz.

Virtual bass addresses a different problem. A phone speaker cannot reproduce 50 Hz, and no amount of shelf boost changes that. A listener presented with evenly spaced partials such as 100, 150 and 200 Hz perceives a pitch of 50 Hz, the "missing fundamental" phenomenon [7]. Partials generated from the low-frequency content can therefore give a small speaker a sense of bass. The algorithm is as follows.

```text
per frame:
    mid = (L + R) / 2
    low = two cascaded low-passes(mid, f, Q 0.707)
    env = envelope(|low|, attack 6 ms, release 90 ms)
    n   = clip(low / (env + 1e-5), -3, 3)
    s   = 0.7 * tanh(1.6 n) + 0.3 n^2
    h   = low-pass(high-pass(s * env, 1.2 f), 6 f)
    L += 1.6 a h;  R += 1.6 a h
```

Dividing by the envelope and multiplying it back makes the proportion of harmonics independent of the level. A non-linearity applied directly to $low$ would produce almost no harmonics at low levels and too many at high levels. $\tanh$ is an odd function and produces the 3rd and 5th harmonics; $n^2$ is even and produces the 2nd harmonic and a DC component, which the following high-pass removes. The $10^{-5}$ prevents a division by 0 in silence.

Worked example: with $f=100$ Hz, $a=1$ and a 50 Hz sine as input, the components of the added signal in steady state have the levels relative to the input given in the table. Input amplitudes of 0.25 and 0.025 give identical results, which confirms that the envelope normalisation works.

| Component | 50 Hz | 100 Hz | 150 Hz | 200 Hz | 250 Hz |
|---|---|---|---|---|---|
| Relative to the input | −15.1 dB | −16.9 dB | −17.9 dB | −50.6 dB | −30.7 dB |

In the first milliseconds of a note the envelope lags and $n$ exceeds 1; the limit of ±3 prevents a momentary overshoot. The engine allows $f$ from 40 to 300 Hz, the interface 50 to 200 Hz. The state is 4 mono biquads and 1 envelope, and each frame additionally needs 1 division and 1 $\tanh$. A frequency change replaces the coefficients immediately, without smoothing.

#### 4.6.6 Enhancement limiter

The enhancement limiter is the stage with the largest effect in bass processing. The first version lowered the whole preamp by 85% of the bass boost and left the remainder to the output limiter. Users reported that switching bass on seemed to pull the overall volume down and lacked power (PR #533). The calculation explains this. +6 dB of bass corresponds to a preamp attenuation of $0.85\times6=5.1$ dB, so mids and highs fall by 5.1 dB as a whole. At 55 Hz, where the kick drum lies, the level first falls by 5.1 dB and is then raised by 5.5 dB by the shelf, so the two nearly cancel. For the kick signal of the tests the calculated net boost is only 0.19 dB. The practical effect of enabling bass boost was therefore that the bass stayed almost unchanged while everything else became quieter.

If the preamp is not lowered and the output limiter handles the excess, the problem takes a different form. The output limiter applies one gain to the whole signal, so each kick that exceeds full scale also pushes down vocals and guitars, which is heard as pumping.

In both approaches the cost is borne by components that were not boosted. The enhancement limiter splits the signal into the original part $x$ and the part $d$ added by the enhancement (the sum of bass boost, treble boost and virtual bass), and applies a gain only to $d$:

$$y=x+g\thinspace d,\qquad g^*=\min_{L,R}\ \mathrm{clip}\left(\frac{0.87-\mathrm{sgn}(d)\thinspace x}{\lvert d\rvert},\ 0,\ 1\right) \tag{5}$$

$g^*$ is the largest gain allowed for the current sample. For $d>0$ the condition is $x+gd\le0.87$, for $d<0$ it is $x+gd\ge-0.87$, and solving each for $g$ gives equation (5). $x$ is never multiplied by any gain, so excessive bass reduces only the enhancement, and mids and highs are unaffected.

```text
before the enhancement: dry = current signal
after it, for each frame:
    added = wet - dry
    target = smaller g* of the two channels (1 when |added| < 1e-7)
    if target < gain:             gain = target, hold = 40 ms
    else if target <= 1.002*gain: hold = 40 ms
    else if hold > 0:             hold -= 1
    else: gain += (target - gain) * (1 - exp(-1 / (fs * 0.25)))
    output dry + gain * added
```

| Parameter | Value | Description |
|---|---|---|
| Ceiling | 0.87 (−1.21 dBFS) | Source comment: leaves room for small later gains such as warmth and the exciter |
| Hold | 40 ms, 1,920 frames at 48 kHz | Source comment: covers about one period of 25 Hz, so that the gain is constant within a period |
| Recovery | Time constant 250 ms | Rate at which the gain rises after the hold |
| 1.002 | About 0.017 dB | The hold restarts while the target is at most 1.002 times the current gain |

The table gives worked examples. Rows three and four show that the enhancement gives way almost or completely when the original signal is already large. In row five, $d$ and $x$ have opposite signs, the sum has a smaller magnitude, and no limiting is needed.

| $x$ | $d$ | $g$ | Output | Note |
|---|---|---|---|---|
| 0.25 | 0.25 | 1 | 0.50 | Full +6 dB |
| 0.60 | 0.60 | 0.45 | 0.87 | 3.2 dB of boost remains |
| 0.85 | 0.85 | 0.024 | 0.87 | 0.2 dB of boost remains |
| 0.90 | 0.50 | 0 | 0.90 | Original already over the ceiling, left to the output limiter |
| 0.90 | −0.50 | 1 | 0.40 | Opposite signs |

In row two $g$ is 0.45. It starts to recover after the 40 ms hold and is 0.57 at 100 ms after the event, 0.80 at 290 ms and 0.93 at 540 ms.

To compare approaches, the bass-related stages were reimplemented in Python with the same formulas and fed the signal of the native tests: a 55 Hz kick of amplitude 0.6 every 500 ms plus a steady 1 kHz tone of amplitude 0.25, with +6 dB of bass. Section 6 defines net boost and mid pumping.

| Approach (calculated) | Net kick boost | Mid pumping | Samples on which the output limiter acted |
|---|---|---|---|
| Preamp −5.1 dB, shelf, output limiter | 0.19 dB | 0.00 dB | 0 |
| Preamp −1.25 dB, shelf, whole-signal limiter | 2.49 dB | 1.86 dB | 153 |
| Preamp −1.25 dB, shelf, enhancement limiter | 1.69 dB | 0.07 dB | 0 |

The third row agrees with the test output of the native engine (1.69 dB, 0.08 dB, 0), which shows that the reimplementation matches the engine. Compared with whole-signal limiting, the enhancement limiter yields 0.8 dB less kick boost and keeps the mids nearly constant. The approach has two limitations. For recordings already close to full scale, the effect of bass boost becomes much weaker. The kick waveform is also altered while limiting is active; the tests confirm with steady sines that no harmonics are added, but transient distortion was not measured separately.

The state is 1 gain, 1 hold counter and two dry copies of 128 frames, with two divisions per frame.

#### 4.6.7 Warmth

Warmth imitates the mild saturation and softened highs of tape and valve equipment. The stage first applies a spectral tilt, a 220 Hz peak of $+1.8a$ dB (Q 0.8) and a 9 kHz high shelf of $-2.5a$ dB (Q 0.707), followed by a biased saturation with $d=1+2.5a$ and $b=0.08a$:

$$s(x)=\frac{\tanh(d(x+b))-\tanh(db)}{d\thinspace(1-\tanh^2(db))},\qquad m=x+0.45a\thinspace(s(x)-x) \tag{6}$$

Subtracting $\tanh(db)$ maps zero input to zero output. Dividing by $d(1-\tanh^2(db))$ divides by the slope of the curve at zero, so small signals have a gain of exactly 1 and only larger signals are bent. The bias makes the two half-waves asymmetric, which produces even harmonics. The asymmetry also introduces a DC component, which is removed at the end by the first-order 12 Hz high-pass $y_n=m_n-m_{n-1}+(1-k)y_{n-1}$ with $k=1-e^{-2\pi\cdot12/f_s}$.

The table gives calculated values for a 1 kHz sine at $a=1$, with harmonic levels relative to the output fundamental.

| Input amplitude | Gain of the fundamental | 2nd harmonic | 3rd harmonic |
|---|---|---|---|
| 0.1 | +0.05 dB | −33.8 dB | −48.9 dB |
| 0.5 | −1.37 dB | −28.9 dB | −26.6 dB |
| 1.0 | −2.74 dB | −35.5 dB | −24.6 dB |

Harmonics of $\tanh$ above $f_s/2$ fold back to frequencies unrelated to the original signal, which is aliasing. At 48 kHz, for a 10 kHz input of amplitude 0.5 at $a=1$, the 3rd harmonic belongs at 30 kHz; the calculation shows that it folds back to 18 kHz, 28.3 dB below the fundamental. The engine uses no oversampling to prevent aliasing. The strength is taken as the midpoint of each block rather than varied per sample. Each frame needs 2 stereo biquads and 2 $\tanh$ evaluations.

#### 4.6.8 Exciter

The exciter adds partials to the high frequencies so that dull recordings sound clearer. The stage extracts the highs $h$ with a high-pass filter (2 to 10 kHz in the interface, 1.5 to 12 kHz in the engine, 5 kHz by default, Q 0.707), and the drive is $d=2+8a$:

$$u=\frac{\tanh(dh)+0.3\tanh^2(dh)}{d}-h,\qquad y=x+a\left(0.35h+0.9\thinspace\mathrm{HP}(u)\right) \tag{7}$$

Subtracting $h$ removes the linear part from the saturated result and keeps only the newly generated components. A second high-pass removes low-frequency by-products such as difference tones. The stage also gives an ordinary treble lift of about $0.35a$.

For $a=1$ and an input amplitude of 0.25 the calculation gives the following results. With a 6 kHz input, the fundamental rises by 2.5 dB, and new components appear at 12 kHz with −28.1 dB and at 18 kHz with −21.7 dB relative to the input. With a 9 kHz input, the 3rd harmonic lies at 27 kHz and folds back to 21 kHz with a level of −21.5 dB, again without oversampling protection. At 3 kHz, below the corner frequency, the phase of the high-pass causes a slight cancellation, and the response is −0.56 dB. A frequency change replaces the coefficients immediately. Each frame needs 4 mono biquads and 2 $\tanh$ evaluations, with 8 state values.

#### 4.6.9 Vocal clarity

In most songs the voice is in the mid, so this stage modifies only the mid signal, which reduces its effect on instruments at the sides. The mid passes through three filters in series: a 3.2 kHz peak of $+5a$ dB (Q 0.9), the region of consonants and articulation; a 280 Hz peak of $-2.5a$ dB (Q 1.0) to reduce muddiness; and a 10 kHz high shelf of $+1.5a$ dB (Q 0.707). The difference between the processed and the original mid is added to both channels, so the side signal is exactly unchanged.

The response of the mid at $a=1$ is −2.45 dB at 280 Hz, +0.44 dB at 1 kHz, +2.72 dB at 2 kHz, +4.99 dB at 3.2 kHz, +2.87 dB at 5 kHz and +1.27 dB at 10 kHz. Drum and bass partials in the mid are altered as well. Each frame needs 3 mono biquads.

#### 4.6.10 Stereo image

This stage performs several operations in one loop, in the order vocal removal, side high-pass, width, mono and channel swap.

```text
m_high = mid - low-pass(mid, 160 Hz)
L -= v * m_high;  R -= v * m_high
recompute mid, side
if mono bass is on: side = high-pass(side, 20 to 300 Hz)
side *= mono ? 0 : width            (width 0 to 2)
L = mid + side;  R = mid - side;  swap if asked
```

Vocal removal relies on the assumption that the voice is in the mid. It subtracts the mid above 160 Hz and keeps the lows of drums and bass. It also removes a snare drum or guitar solo in the centre, and a voice with stereo reverb leaves its tail behind. The operation is unrelated to model-based vocal separation, which is described in [vocal separation](./vocal-separation_EN.md).

Mono bass removes low frequencies from the side signal. At a setting of 120 Hz it attenuates the side by 12.3 dB at 60 Hz and by 24.1 dB at 30 Hz. A width of 2 raises the side by 6 dB, so content in opposite phase may exceed full scale and is left to the limiter. Width and vocal removal are smoothed; the mono, swap and mono-bass switches take effect immediately and may cause a slight jump. The state is 2 mono biquads.

#### 4.6.11 Crossfeed

With loudspeakers, the sound of the left speaker also reaches the right ear, slightly later and with weaker highs. Headphones lack this path, and recordings with extreme left-right separation therefore tend to cause listening fatigue. Crossfeed adds part of the opposite channel to each channel [5][6]. With $\mathrm{LP}$ a first-order 700 Hz low-pass, $D$ a delay of 0.28 ms (13 frames at 48 kHz after rounding, or 0.27 ms) and $g=0.5a$:

$$L'=L+g\left(\mathrm{LP}(R_{n-D})-\mathrm{LP}(L)\right) \tag{8}$$

The right channel is processed symmetrically. The low-pass models the shadowing of high frequencies by the head. Subtracting the own channel after the same low-pass keeps the total level approximately constant. With a signal only in the left channel and $a=1$, the calculated levels at the two ears are given in the table.

| Frequency | 100 Hz | 300 Hz | 700 Hz | 2 kHz | 5 kHz |
|---|---|---|---|---|---|
| Left ear | −5.8 dB | −4.4 dB | −2.2 dB | −0.6 dB | −0.3 dB |
| Right ear | −6.1 dB | −6.8 dB | −9.0 dB | −15.6 dB | −23.0 dB |

A source comment states that centred vocals and overall loudness remain unchanged. This holds only at very low and at high frequencies. For identical channels, equation (8) reduces to $1+g\thinspace\mathrm{LP}(z)(z^{-D}-1)$. The delay introduces a phase difference between the opposite and the own low frequencies, so their difference is not zero. The calculated response for a centred signal is given in the table.

| Frequency | 100 Hz | 300 Hz | 500 Hz | 1 kHz | 2 kHz | 3 kHz |
|---|---|---|---|---|---|---|
| $a=0.35$ | −0.05 dB | −0.41 dB | −0.89 dB | −1.39 dB | −0.28 dB | +0.21 dB |
| $a=1$ | −0.13 dB | −1.10 dB | −2.65 dB | −4.73 dB | −0.50 dB | +0.61 dB |

The minimum of the response lies near 920 Hz, −4.8 dB at $a=1$, where vocals become audibly thinner. The existing tests do not check this. The state is two delay rings of 16 frames and 4 low-pass state values, with about 6 multiplications per frame. The stage is implemented in [`neri_dsp_space_stages.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/dsp/neri_dsp_space_stages.cpp).

#### 4.6.12 Surround

Surround creates a sense of space from a small number of early reflections. Both channels are first band-limited to 220 to 6,500 Hz by first-order filters, which avoids muddy lows and harsh highs, and then enter delay lines. Each output channel reads 6 taps, with the parameters given in the table.

| Tap | 1 | 2 | 3 | 4 | 5 | 6 |
|---|---|---|---|---|---|---|
| Delay (ms) | 5.3 | 8.9 | 13.7 | 17.1 | 23.3 | 29.9 |
| Frames at 48 kHz | 254 | 427 | 658 | 821 | 1,118 | 1,435 |
| Gain | 0.32 | −0.27 | 0.22 | −0.18 | 0.14 | −0.10 |
| Source channel | Opposite | Own | Opposite | Own | Opposite | Own |

The delays are not integer multiples of one another and the signs alternate, which reduces the comb filtering that results when the same frequencies are repeatedly reinforced. The wet signal is multiplied by $0.6a$, and the side by $1+0.5a$. The root of the sum of squares of the six gains is 0.53, so for uncorrelated signals the wet part is about −9.9 dB at $a=1$. In the worst case, the sum of absolute gains, 1.23, multiplied by 0.6 gives 0.74, which can push peaks beyond full scale; the limiter then acts. The taps are fixed, so mono material still receives comb coloration. The delay lines occupy 16 KB at 48 kHz, and each frame needs about 20 multiplications.

#### 4.6.13 Reverb

Reverb models the tail formed by repeated reflections of sound in a room. The engine uses Schroeder's structure with the delay lengths of Freeverb [4]: parallel comb filters produce dense echoes and their decay, and several stages in series diffuse the echoes.

```text
per frame:
    in  = 0.015 * (L + R), minus its part below 160 Hz, delayed by 0 to 120 ms
    for each channel:
        sum = 0
        each of 8 comb filters:
            d     = buffer[idx]
            store = d * (1 - damp) + store * damp
            buffer[idx] = in + store * feedback
            sum  += d
        each of 4 series stages:
            d = buffer[idx];  buffer[idx] = sum + 0.5 d;  sum = d - sum
    L += 1.5 a * left result;  R += 1.5 a * right result
```

At 44.1 kHz the comb lengths are 1116, 1188, 1277, 1356, 1422, 1491, 1557 and 1617, and the series stages 556, 441, 341 and 225. The right channel adds 23 to each length, and other sample rates scale the lengths proportionally and round them. `feedback` is $0.7+0.28\thinspace room$ and `damp` is $0.4\thinspace damping$.

The decay time can be derived directly. Each circulation through a comb filter of length $D$ (frames) multiplies the sound by the feedback $g$. A decay of 60 dB requires $g^n=10^{-3}$, so

$$T_{60}=\frac{-3D}{f_s\log_{10}g} \tag{9}$$

The damping low-pass has a gain of 1 at DC and less than 1 at high frequencies, so highs decay first. The table gives calculated low-frequency values for the shortest and the longest comb filter.

| Room size | $g$ | Low-frequency $T_{60}$ |
|---|---|---|
| 0 | 0.70 | 0.49 to 0.71 s |
| 0.5 | 0.84 | 1.00 to 1.45 s |
| 1 | 0.98 | 8.65 to 12.54 s |

With room 0.5 and damping 0.5, the $T_{60}$ of the longest comb filter is 1.03 s at 5 kHz and 0.65 s at 10 kHz. The feedback is at most 0.98, always below 1, so the reverb cannot diverge; at the largest room size, however, the tail lasts close to 10 s.

The series stages are commonly called all-pass filters, but the Freeverb form is only an approximation. Its transfer function is $(-1+1.5z^{-N})/(1-0.5z^{-N})$, with a magnitude that varies between 1 and 1.67. The squared impulse response sums to 2.33, so each stage adds about 3.7 dB of energy on average. Eco mode reduces the comb filters to 4 and the series stages to 2, and multiplies the wet signal by 1.41 as compensation. The factor 1.41 makes up only for the 3 dB lost by halving the comb filters and not for the two missing series stages. By the impulse response, Eco mode therefore has about 7.3 dB less wet signal than the other modes at identical settings, and switching the power mode changes the reverb level.

With room and damping both at 0.5 and $a=1$, the wet energy is about 0.3 dB below the dry signal, and with a pre-delay of 0 the first echo arrives after 25.3 ms. Memory grows with the sample rate. At 48 kHz the reverb takes about 144 KB, surround and crossfeed together about 17 KB, about 160 KB in total; at 192 kHz the total is 640 KB, and at 768 kHz it is 2.56 MB. These buffers are allocated when the engine is configured, whether reverb is enabled or not. Changes of room, damping and pre-delay take effect immediately, without smoothing.

#### 4.6.14 Speaker optimiser

This stage is enabled only when the output device is the phone's built-in speaker. Its purpose is to protect a small driver while increasing loudness and clarity. The processing order is as follows.

```text
fourth-order high-pass -> virtual bass -> clarity -> side widening -> two-band compression
```

The high-pass consists of two cascaded biquads with Q 0.5412 and 1.3066, a fourth-order Butterworth high-pass. Low frequencies that a small driver cannot reproduce only increase the excursion of its membrane and cause distortion. The default cut-off depends on the device class, 180 Hz for phones, 120 Hz for tablets and 70 Hz for large speakers, and it can be set manually from 40 to 400 Hz. Calculated values for 180 Hz are given in the table.

| Frequency | 45 Hz | 90 Hz | 120 Hz | 180 Hz | 250 Hz | 360 Hz |
|---|---|---|---|---|---|---|
| Response | −48.2 dB | −24.1 dB | −14.3 dB | −3.0 dB | −0.3 dB | 0 dB |

Virtual bass is the algorithm of section 4.6.5, at 1.4 times the cut-off frequency (at least 60 Hz), limited to 70 to 260 Hz. Clarity $c$ consists of a 2.8 kHz peak of $+4c$ dB (Q 0.8) and an 8 kHz high shelf of $+3c$ dB. Widening multiplies the side by $1+0.6w$.

When the loudness strength $e$ is above 0, the signal is split at 1.2 kHz into two bands, which are compressed separately and then summed. The low-pass and the high-pass of the split each consist of two cascaded biquads with Q 0.7071, a fourth-order Linkwitz–Riley crossover, whose two outputs sum to a flat magnitude response (calculated deviation at most 0.0002 dB). The split prevents strong low-frequency transients from also pressing down the highs. The parameters are derived from $e$ as given in the table.

| Parameter | Low band | High band | $e=0.4$ (default) | $e=1$ |
|---|---|---|---|---|
| Threshold (dB) | $-8-22e$ | Same | −16.8 | −30 |
| Ratio | $2.5+1.5e$ | $2.5+2.5e$ | 3.1 and 3.5 | 4 and 5 |
| Attack, release, knee | 4 ms, 140 ms, 6 dB | Same | Same | Same |
| Make-up gain (dB) | $-0.55\thinspace T(1-1/R)$ | Same | 6.3 and 6.6 | 12.4 and 13.2 |

A make-up gain of $-T(1-1/R)$ would return an input at 0 dBFS to exactly 0 dBFS. The code applies 55% of it and keeps the remainder as headroom. At $e=1$ quiet passages are raised by more than 12 dB, and the noise floor rises with them. The effect has not been calibrated for the speaker of any particular model, and the cut-off is given only for three size classes. At full load each frame needs 8 stereo biquads, 4 mono biquads and two detectors. A change of strength recomputes the compressor parameters immediately.

#### 4.6.15 Compressor

The compressor reduces the level difference between loud and quiet passages, for example when listening to recordings with a wide dynamic range in noisy surroundings. The detected level is the larger absolute value of the two channels, $L=20\log_{10}\max(\lvert l\rvert,\lvert r\rvert)$, and both channels receive the same gain so that the stereo image does not shift. With threshold $T$, ratio $R$ and knee width $W$, the target gain change is

$$\Delta=\begin{cases}0 & L-T\le -W/2\cr \left(\frac1R-1\right)\frac{(L-T+W/2)^2}{2W} & |L-T|\le W/2\cr \left(\frac1R-1\right)(L-T) & L-T> W/2\end{cases} \tag{10}$$

The middle segment is a parabola that joins the straight segments with continuous value and slope at both ends, hence the name soft knee. $\Delta$ is smoothed in the dB domain, with the attack time when the target is lower and the release time otherwise; both coefficients are $1-e^{-1/(f_s t)}$. The final gain is $10^{\Delta/20}$ multiplied by the make-up gain.

The table gives calculated steady-state values for the default parameters $T=-18$ dB, $R=2$ and $W=6$ dB.

| Input (dB) | −40 | −24 | −21 | −18 | −15 | −12 | −6 | 0 |
|---|---|---|---|---|---|---|---|---|
| Output (dB) | −40 | −24 | −21 | −18.375 | −16.5 | −15 | −12 | −9 |

For $L=-18$, $L-T=0$ and $\Delta=-0.5\times3^2/12=-0.375$ dB. The attack time is the time needed to complete 63% of a change. With an attack of 10 ms and a target of −6 dB, the change is −3.8 dB after 10 ms, −5.2 dB after 20 ms and −5.96 dB after 50 ms, so transients in the first milliseconds pass the compressor and are handled by the limiter that follows.

The engine allows a threshold of −60 to 0 dB, a ratio of 1 to 20, an attack of 0.1 to 200 ms, a release of 5 to 2,000 ms, a knee of 0 to 24 dB and a make-up of 0 to 24 dB. The interface additionally provides a single "amount" $s$, which maps to $T=-10-26s$, $R=1.5+4.5s$, an attack of $12-6s$ ms, a release of 180 ms, a knee of 8 dB and a make-up of $-0.5\thinspace T(1-1/R)$. At $s=0.5$ these are −23 dB, 3.75, 9 ms and 8.4 dB.

The detector uses the instantaneous absolute value without a preceding RMS stage. With a very short attack, low-frequency signals are compressed and released repeatedly within one period, which causes distortion. Each frame needs one logarithm and one power, which makes this one of the more expensive stages of the engine. Eco mode evaluates the detector every 4 frames, converts the time constants to that rate and holds the gain constant in between. Switching on, switching off and changes of make-up gain are not smoothed. The stage is implemented in [`neri_dsp_dynamics_stages.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/dsp/neri_dsp_dynamics_stages.cpp).

#### 4.6.16 Output gain, limiter and soft clip

The output gain allows ±24 dB in the engine and ±12 dB in the interface. The limiter that follows keeps samples below the ceiling $C$, which is −1 dB (0.891) by default, with an interface range of −6 to 0 dB. Its target gain is

$$g^*=\min\left(1,\frac{C}{\max(|l|,|r|)}\right) \tag{11}$$

The state machine is the same as in the enhancement limiter: the gain falls immediately when the ceiling is exceeded, holds for 15 ms and recovers with a time constant of 80 ms by default. Without look-ahead, the gain jumps on the very sample that exceeds the ceiling, and that jump is itself a form of distortion; in exchange, no delay is introduced.

The hold time determines how much low frequencies distort. The absolute value of a sine reaches a peak once per half period. Without a hold, the gain rises between two peaks, which modulates the signal with its own low frequency and produces harmonics. 15 ms is the half period of 33.3 Hz, so a steady sine above 33 Hz always reaches its next peak within the hold, and the gain remains locked. The table gives calculated results for a sine of amplitude 0.5 raised by 12 dB into the limiter.

| Frequency and hold | Total harmonic distortion |
|---|---|
| 50 Hz, no hold | −32.8 dB |
| 50 Hz, 40 Hz, 34 Hz, 15 ms | Numerical noise only |
| 30 Hz, 15 ms | −88.9 dB |
| 25 Hz, 15 ms | −53.8 dB |
| 20 Hz, 15 ms | −36.9 dB |

The first row agrees with the −33 dB that PR #533 recorded for the previous version. Loud content near 20 Hz still distorts, although such content is uncommon in music.

Worked example of a transient: a peak of 1.5 arrives, $g=0.891/1.5=0.594$, or −4.5 dB. After the 15 ms hold the gain recovers and is −3.9 dB at 25 ms after the peak, −2.6 dB at 50 ms, −1.4 dB at 95 ms, −0.5 dB at 175 ms and −0.2 dB at 255 ms. The whole signal is lowered during this time, which is the origin of the pumping of heavy limiting.

The final soft clip processes each sample independently and also runs when the limiter is off. For $\lvert x\rvert\le0.98$ the output is unchanged; otherwise it is $0.98+0.02\tanh((\lvert x\rvert-0.98)/0.02)$ with the sign preserved. Value and slope are continuous at the joint. 1.0 maps to 0.9952 and 1.1 to 1.0000, and the output magnitude never exceeds 1. With the limiter on and a ceiling of −1 dB, no sample reaches 0.98 and the soft clip has no effect. It acts only when the ceiling is above about −0.18 dB or the limiter is off, and in the latter case a heavily overloaded signal approaches a square wave.

The limiter detects sample peaks only. The continuous waveform between samples can be higher, which is the true peak; it cannot be detected without oversampling, so the reconstructed waveform is not guaranteed to stay below the ceiling. The state is 1 gain and 1 counter, with one comparison per frame and one division when the ceiling is exceeded.

### 4.7 Passing parameters, threads and engine lifetime

The settings interface and the playback thread must not wait for each other. Each change on the settings side creates an immutable snapshot containing a generation number, the active flag, the parameter array, whether processing is allowed with USB exclusive output, and the output route. The snapshot is written to an atomic reference by compare-and-swap, and the generation increases by one. The playback thread reads the reference once at the start of each new buffer. If the generation is unchanged it does nothing; otherwise it passes the whole parameter set to C++. A parameter set always takes effect as a whole, and a mixture of old and new parameters cannot occur. Interface changes are published immediately, and writes to disk are coalesced with a delay of 250 ms; see [`AudioEffectsOwner.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/effects/AudioEffectsOwner.kt) and [`AudioEffectsRuntimeState.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/effects/AudioEffectsRuntimeState.kt).

Across the language boundary the parameters are 104 32-bit floats, 416 bytes, with booleans encoded as 0 and 1. The layout is given in the table.

| Index | Content |
|---|---|
| 0 to 7 | Master switch, quality mode, preamp, output gain, limiter switch, ceiling, release, dither |
| 8 to 18 | Graphic EQ switch and 10 gains |
| 19 to 69 | Parametric EQ switch; 10 bands, each with switch, type, frequency, gain, Q |
| 70 to 79 | Bass gain and frequency, treble gain and frequency, virtual bass strength and frequency, warmth, exciter strength and frequency, vocal clarity |
| 80 to 90 | Vocal removal, width, mono-bass frequency, mono, swap, crossfeed, surround, reverb strength, room, damping, pre-delay |
| 91 to 97 | Compressor switch, threshold, ratio, attack, release, knee, make-up |
| 98 to 103 | Speaker optimiser switch, high-pass frequency, harmonics, loudness, clarity, widening |

C++ fixes the total count and several key indices with compile-time assertions, and Kotlin checks the count at run time. The definitions are in [`neri_dsp_params.h`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/dsp/neri_dsp_params.h) and [`NeriDspParams.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/playback/effects/NeriDspParams.kt). A parameter set containing a non-finite value or the wrong number of values is rejected as a whole. When the master switch is turned off, neutral parameters are sent, and the stages glide to neutral while the master mix fades out.

The engine object itself has no lock and is by convention used only by the playback thread. The risk lies in its release. If Kotlin held a raw pointer, a mistaken use after release would access memory that had already been freed. In the current implementation Kotlin holds an increasing 64-bit token, and C++ maps tokens to a `shared_ptr` in a locked table (PR #985), with the operations shown below.

```text
create():       build the engine, lock, token = previous + 1, insert; failure returns 0
acquire(token): lock, look up, copy the shared_ptr; empty if not found
destroy(token): lock, take the node out of the table; free the memory after unlocking
process(token): acquire fails -> return -1; else process, the object cannot be freed meanwhile
```

Tokens are never reused, and a lookup of an expired token fails and returns an error. Freeing the reverb buffers may be slow, so it happens outside the lock and the playback thread does not wait for it. Input and output must be direct buffers, and the entry point checks address, offset and length against their bounds; heap buffers are first copied into direct memory.

The changes of engine state on the events listed below are given in the table.

| Event | Handling |
|---|---|
| Sample rate, channel count or bit depth changes | All stage buffers are reallocated, and parameters are set directly to their targets without a fade |
| Quality mode changes | Stages are rebuilt, and the master mix is kept |
| Seek or buffer flush | Filters, delay lines and limiter state are cleared, parameters are set to their targets, and reverb tails are cut |
| Effects enabled again | History is cleared, and the master mix fades in from 0 |
| Player reset or release | The engine and temporary buffers are released |

Every 1 s the playback thread reads and clears 8 integer counters, including frames, processing time, largest limiter reduction and compressor reduction. The load shown on the settings page is processing time divided by audio duration; it covers only the engine itself, not decoding or system mixing.

### 4.8 Full bypass and failure handling

Bypass operates at three levels. If no processing is active, the sink neither calls native code nor copies data, and offload remains available; the default anti-clipping limiter does not count as processing, whereas a limiter modified by the user does. When the engine is idle, it passes data through by memory copy. Frames after a completed fade-out pass through byte for byte. "Bypass" here means only that the effects engine does not change the data; system mixing, resampling and loudness normalisation further downstream are not covered.

Media3 specifies that when the downstream sink has not fully accepted a buffer, it returns false, and the caller must call again with the same buffer. The effects sink must therefore remember whether that buffer was submitted as original or as processed data and may not switch between them halfway. The logic is in [`AudioEffectsAudioSink.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/effects/AudioEffectsAudioSink.kt) and proceeds as follows.

```text
handleBuffer(buffer):
    if buffer is being submitted unchanged: keep submitting it unchanged
    if buffer is not the block being waited for:
        read the snapshot
        unsupported format, or inactive and the engine is idle -> submit unchanged
        USB exclusive and processing not allowed -> release the engine, submit unchanged
        less than one frame                      -> submit unchanged
        this generation has already failed       -> submit unchanged
        get and configure the engine, send parameters, process into an own buffer
        any step fails -> release the engine, remember the generation, submit unchanged
    hand the result downstream; if not fully accepted return false, same block next time
    mark the input as consumed only after everything was accepted
```

| Case | Handling (PR #985) |
|---|---|
| Native library unavailable, or configuration, parameter update, processing or allocation fails | The engine is released, the current buffer goes downstream as original PCM, and the settings page shows the reason |
| Retry condition | Only after the parameters or the audio format change, so that the engine is not rebuilt for every buffer |
| Downstream accepts only part of the data | The same buffer is resubmitted unchanged, and effects switch only at buffer boundaries |
| Handle of a released engine | The call returns an error and does not access freed memory |
| Byte count is not a whole number of frames | The engine rejects it; the sink passes only whole frames and copies the remainder unchanged |
| Non-finite values in the result | That segment is output dry, the history is cleared and the event is counted |

On failure the processed signal is replaced directly by the original, without a fade, and the level may change abruptly. When effects are switched off, the sink keeps feeding the engine until it reports idle, so a normal switch-off has a complete fade-out. When USB exclusive output does not allow processing, the engine is released immediately, without a fade-out.

### 4.9 Per-track loudness normalisation

#### 4.9.1 Target and measurement

The average level of songs varies between years and platforms, and listeners have to adjust the volume repeatedly when tracks change. Loudness normalisation estimates the average level of each song and brings it to a common target with a slowly changing gain. The feature has its own switch, is off by default, and is implemented in [`VolumeNormalizer.kt`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/processing/VolumeNormalizer.kt).

For each playback buffer, the RMS and the largest absolute value are computed over the samples of all channels together. A buffer with an RMS below 0.00177828 (−55 dBFS) is treated as silence. It is not accumulated, and the target gain keeps its current value, so that an empty intro is not mistaken for a quiet song and boosted strongly. Other buffers add to a sum of squares weighted by their number of samples. The target gain is

$$g=\mathrm{clip}\left(\min\left(\frac{0.12589254}{RMS}\thinspace g_{source},\ \frac{0.7943282}{peak}\right),\ 0.25118864,\ g_{max}\right) \tag{12}$$

$RMS$ is the accumulated value of the song so far and $peak$ the accumulated peak. Equation (12) corresponds to a target of −18 dBFS RMS, a sample peak no higher than −2 dBFS, and a gain reduction of at most 12 dB. The maximum boost $g_{max}$ is 6 dB by default and can be set to 0, 3, 6, 9, 12 or 15 dB. $g_{source}$ is an offset of −6 to +6 dB set per source (NetEase Cloud Music, Bilibili, YouTube Music, local files and others). Before any measurement exists, the gain equals this offset.

The gain approaches its target with a time constant of 0.25 s downwards and 4 s upwards. For a buffer of duration $t$ the coefficient is $1-e^{-t/\tau}$, with a linear transition within the buffer. In effect, the fast fall suppresses a sudden rise in level early, and the slow rise limits erroneous boosts during quiet intros.

#### 4.9.2 Peak guard inside a buffer

An average gain does not prevent individual peaks from exceeding the ceiling, so each buffer also receives a gain curve per frame. Because the whole buffer is in memory, the algorithm can look ahead, but only as far as the end of the current buffer.

```text
for each frame i:  env[i] = min(linear path of the average gain, 0.794 / peak of the frame)
backwards:         env[i] = min(env[i], env[i+1] + up)          falls in advance
forwards:          env[i] = min(env[i], previous value + down)  recovers slowly
                   the first previous value is the last gain of the previous buffer
multiply frame by frame, remember the gain of the last frame
```

`up` is the full gain range ($1.995-0.251$ by default) divided by the number of frames in 5 ms, and `down` is the same range divided by the number of frames in 100 ms; at 48 kHz they are 0.00727 and 0.000363 per frame. The two passes produce the largest gain curve that satisfies the peak constraint of every frame and has a bounded slope.

Worked example: the average gain is 1.5 and the buffer has 960 frames (20 ms). Frame 100 has a peak of 0.9 and requires a gain of $0.794/0.9=0.883$. The difference of 0.617 divided by 0.00727 is about 85 frames, so the gain starts to fall at frame 16. It is 1.246 at frame 50, 0.890 at frame 99 and 0.883 at frame 100. It then rises by 0.000363 per frame and needs 1,699 frames (35 ms) to return to 1.5, continuing into the next buffer. If the peak is at frame 10, there are not enough frames for a gradual fall, and frame 0 has to jump directly from 1.5 to 0.955, an abrupt change of −3.9 dB. The test `future peak does not duck the start of the next block` verifies that a peak at the end of a buffer does not lower the start of that buffer prematurely.

#### 4.9.3 A worked example over several buffers

The conditions are 48 kHz stereo, 0.1 s per buffer, no memory, a source offset of 0 dB and a maximum boost of 6 dB. The results are given in the table.

| Buffer | Content, RMS / peak | Accumulated RMS | Target | Coefficient | Gain at the end of the buffer |
|---|---|---|---|---|---|
| 1 | Silence, −66 dBFS | None | Stays at 1 | — | 0.00 dB |
| 2 | −24 dBFS / 0.25 | −24.0 dBFS | +6.0 dB | 0.025 | +0.21 dB |
| 3 | −24 dBFS / 0.25 | −24.0 dBFS | +6.0 dB | 0.025 | +0.41 dB |
| 4 | −9 dBFS / 0.98 | −13.5 dBFS | −4.5 dB | 0.330 | −0.92 dB |
| 5 | −9 dBFS / 0.98 | −11.9 dBFS | −6.1 dB | 0.330 | −2.32 dB |

Buffers 2 and 3 have a low level and raise the gain slowly, and the target turns downwards as soon as the chorus arrives. If a whole song is at −10.5 dBFS RMS with 20 ms buffers, the gain starts at 0 dB and is −3.3 dB after 200 ms, −6.0 dB after 500 ms, −7.3 dB after 1 s and finally −7.5 dB. Conversely, a song at −26 dBFS needs +6 dB but reaches only +1.7 dB after 1 s, +4.2 dB after 4 s and +5.4 dB after 8 s. The second case is the origin of the problem reported in issue #629: the gain started again from 1 at every track change, and the reporter estimated a difference of 3 to 6 dB between two platforms.

#### 4.9.4 Memory and tags

PR #770 addresses this by starting the gain from the correct initial value. For songs measured for at least 20 s, the RMS, peak and duration are stored under a key of track identity and actual source. At most 4,000 songs are kept, and the least recently played are evicted. The same song may have different masters on different platforms, so the key includes the source. The stored quantity is the measurement rather than the gain, and the gain is recomputed on every playback, so old records remain valid when the maximum boost or a source offset changes.

```text
start of a song:
    memory exists         -> prior = memory, weighted by its duration, at most 120 s
    else a loudness tag   -> prior = converted tag value, weight 60 s
    else                  -> no prior
    with a prior, the sum of squares and the peak start from it, and the gain is the target
    a late prior is accepted only while less than 3 s have been measured
during playback: report this playback's own measurement (without the prior)
                 every 30 s, on track change and on stop
saving: duration >= 20 s, and at least 80% of the old duration or 120 s, to replace a record
```

The lower limit of 20 s prevents a preview clip from standing for a whole song, and the conditions of 80% and 120 s prevent fragments from overwriting a complete measurement when the listener skips around. These reasons are given in the comments of [`LoudnessMeasurement.kt`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/processing/LoudnessMeasurement.kt). Seeking does not clear the accumulated values, and a passage heard twice is counted twice.

The file holds an int version (1) and an int record count, followed for each record by a UTF string key, a float RMS, a float peak and a float number of seconds, all big-endian. A record takes about a hundred bytes, so 4,000 records take a few hundred KB. Writes are coalesced with a delay of 5 s and go to a temporary file that is then renamed. A wrong version or damaged content discards the whole file, at the cost of measuring again. Keys longer than 2,048 characters are skipped. The playback thread modifies only in-memory data, and a background thread writes to disk. The store is implemented in [`LoudnessMeasurementStore.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/loudness/LoudnessMeasurementStore.kt).

The tags read are the ReplayGain track gain and peak, from ID3 TXXX frames, Vorbis comments and iTunes custom entries. When they are absent, `R128_TRACK_GAIN` is read, divided by 256 and increased by 5 dB, which converts the −23 LUFS reference to −18 LUFS [14]. Gains beyond 60 dB in absolute value and peaks outside 0 to 10 are treated as invalid. A tag gain $G$ is converted to $RMS=0.12589254\cdot10^{-G/20}$; for example, $G=-6$ dB gives −12 dBFS, and the starting gain is exactly −6 dB. Without a peak tag the peak is recorded as unknown and filled in by the measurement. Album gain is not read, so when a whole album is played in sequence, the intended relative loudness between its tracks is flattened.

A song with neither memory nor tag still adjusts gradually from its original level on first playback. PR #770 verified one song on an emulator: its recorded RMS was −10.5 dBFS, and the next playback started directly at −7.5 dB. As of 2026-12-21, no listening comparison has been made on a real device.

#### 4.9.5 Differences from BS.1770 and EBU R128

| Item | BS.1770 / R128 | This project |
|---|---|---|
| Frequency weighting | K-weighting | None |
| Blocks | 400 ms with 75% overlap | Playback buffers of varying length |
| Gating | Absolute gate at −70 LUFS and relative gate at −10 LU | A single gate at −55 dBFS |
| Channels | Sum of weighted channel powers | Mean over all samples |
| Peak | True peak estimated by oversampling | Sample peak |
| Loudness range (LRA) | Defined in the R128 family | None |
| Time of measurement | Usually a pre-scan of the whole song | Accumulated during playback |

A code comment equates −18 dBFS RMS with −18 LUFS, but the two are different quantities. The gap has three sources, which can be estimated separately.

The first is frequency weighting. K-weighting raises high frequencies and attenuates low ones to approximate the perception of loudness at moderate levels. Calculated with the commonly cited BS.1770 filter coefficients for 48 kHz (not checked item by item against the text of the standard), its gain for sines is given in the table.

| Frequency | 30 Hz | 60 Hz | 100 Hz | 200 Hz | 500 Hz | 1 kHz | 2 kHz | 5 kHz |
|---|---|---|---|---|---|---|---|---|
| K-weighting | −8.3 dB | −2.9 dB | −1.1 dB | −0.3 dB | 0.0 dB | +0.7 dB | +3.1 dB | +4.0 dB |

A song with its energy concentrated around 60 Hz is judged louder by this project than by the standard and is turned down more; a song with much high-frequency content is treated the other way round.

The second is the combination of channels. The standard adds the power of both channels, whereas this project takes the mean. For identical left and right channels the two differ by $10\log_{10}2=3.0$ dB. Near 1 kHz the +0.7 dB of K-weighting cancels the −0.691 dB in the formula of the standard, so a mono sine at −18 dBFS RMS is about −18 LUFS, while an identical stereo signal is about −15 LUFS. For ordinary stereo music, the effective target of this project is therefore about 3 dB louder than −18 LUFS.

This difference causes an internal inconsistency. Consider a stereo song at −12 LUFS, for which a tag gives −6 dB. If its energy is concentrated in the mids, this project measures an RMS of about −15 dBFS, which corresponds to −3 dB. On first playback the song starts at −6 dB from the tag; as new measurements accumulate, the target moves towards −3 dB and is about −4.8 dB after 60 s of playback. Later playbacks from memory start directly at −3 dB. In a library where only some files carry tags, tagged songs are systematically quieter on first playback. This is an estimate derived from the formulas and was not measured on real songs.

The third is the relative gate. The standard excludes passages more than 10 LU below the overall level, while this project counts everything. Classical music with a wide dynamic range therefore receives a lower average than under the standard, its loud passages are raised more, and the peak guard then holds them down.

### 4.10 High-resolution output

#### 4.10.1 Scope of the float path

"32-bit high-resolution output" is off by default, takes effect after a restart, and is not used with USB exclusive output. FLAC and ALAC are decoded by the bundled FFmpeg in preference to the platform, because the platform decoders of some devices end early or fail.

With the switch on, `DefaultAudioSink` allows float output and declares to decoders that it accepts float directly. On that basis, the FFmpeg renderer outputs float for every format except AC-3, regardless of the bit depth of the file. Platform decoders (`MediaCodec`) are asked for float from API 24 upwards, and the device decides whether to comply. With the switch off, [`ReactiveRenderersFactory.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/engine/ReactiveRenderersFactory.kt) presents the FFmpeg renderer with a sink without float support, so the renderer outputs 16 bits. The following table was compiled from the Media3 1.10.1 source and the bytecode of the bundled FFmpeg extension; as of 2026-12-21 it has not been confirmed item by item on a device.

| Source | Switch off | Switch on |
|---|---|---|
| 16-bit FLAC, ALAC (FFmpeg) | Decoded to 16 bits; later stages active; 16-bit output | Decoded to float; later stages bypassed; float output |
| 24-bit FLAC, ALAC (FFmpeg) | Converted to 16 bits in the decoder; later stages active; 16-bit output | Decoded to float; later stages bypassed; float output |
| AAC, MP3 and others (platform decoder) | Usually 16 bits; later stages active; 16-bit output | If the decoder delivers float, later stages are bypassed; if it delivers 16 bits, same as off |
| 16-bit WAV | 16 bits; later stages active | Still 16 bits; later stages active |
| 24-bit, 32-bit or float WAV | The engine processes at the original depth; then truncated to 16 bits; later stages active | Enters the engine at the original depth; converted to float for output; later stages bypassed |
| USB exclusive | Handled by the native USB output, which does not use this switch | Same |

"Later stages" are loudness normalisation, channel balance, the visualisation tap and in-app speed change. On the float path, Media3 1.10.1 attaches neither custom processors nor speed change, as the project README also states. The effects engine sits further upstream and, according to the code, still processes, with float input directly. The settings page describes the switch as one that "bypasses effects", which is inconsistent with the behaviour of the code. As of 2026-12-21 this inconsistency has not been confirmed on a device.

Row five involves one further detail. When Media3 converts 24-bit and 32-bit integers to 16 bits, it simply discards the low bits, without dither. The engine's own dither applies only when the engine itself outputs 16 bits, so this case is not protected. With the switch off, this is the confirmed undithered bit-depth reduction in the chain analysed here; whether the FFmpeg decoder dithers when it converts 24 bits to 16 bits was not verified for this document.

For 16-bit sources, float output adds no information; its only benefit is that the engine's result need not be rounded to 16 bits again. The sample rate and bit depth that reach the DAC are determined by the system mixer and cannot be guaranteed by the app.

#### 4.10.2 Size of the output buffer

The buffer of `AudioTrack` holds audio that has been written and is waiting to be played; if the app stalls for longer than the duration of its content, an underrun occurs. Two underrun reports are on record. In the first, at 192 kHz, there were 11 underruns while the media buffer still held about 16 s, and the longest interval without a write was 1.49 s, longer than the 640 ms buffer (PR #656). In the second, the buffer was 480 ms, and only 85 to 127 ms remained in the media buffer at the underrun (PR #698). [`SystemAudioTrackBufferSizeProvider.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/SystemAudioTrackBufferSizeProvider.kt) was therefore changed to compute the buffer size as

$$\text{bytes}=\max\left(D,\ \min\left(\max\left(f_sT,\ \lfloor 2D/b\rfloor\right),\ \lfloor 4\thinspace\mathrm{MiB}/b\rfloor\right)\cdot b\right) \tag{13}$$

$b$ is the number of bytes per frame. $T$ is 2 s for sample rates of at least 176.4 kHz and 1 s otherwise. $D$ is the Media3 default, 4 times the system minimum buffer, limited to 250 to 750 ms. A code comment gives the reason for the factor 2: dynamic scheduling consumes part of the written audio, and room for one more late delivery should remain.

The table is calculated with equation (13). System minimums marked * come from the tests; the others are assumed for illustration, and real values are reported by the device.

| Format | System minimum | Media3 default | This project | Duration |
|---|---|---|---|---|
| 44.1 kHz, 16-bit stereo (4 bytes) | 14,144 | 56,576 (321 ms) | 176,400 | 1,000 ms |
| 44.1 kHz, 4 bytes | 32,768* | 131,072 (743 ms) | 262,144 | 1,486 ms |
| 48 kHz, float stereo (8 bytes) | 46,128* | 184,512 (480 ms) | 384,000 | 1,000 ms |
| 192 kHz, 8 bytes | 61,440 | 384,000 (250 ms) | 3,072,000 | 2,000 ms |
| 384 kHz, 8 bytes | 100,000 | 768,000 (250 ms) | 4,194,304 | 1,365 ms |
| 384 kHz, 6-channel float (24 bytes) | 32,768* | 2,304,000 (250 ms) | 4,194,288 | 455 ms |

At 384 kHz the 4 MiB limit takes effect first, and the buffer is shorter than 2 s. The last row is rounded down to whole frames, which is why it is not 4,194,304. If the minimum reported by the device itself exceeds 4 MiB, the device value is used. A larger buffer means more data to discard on pause and seek and more data to fill before playback starts. The delay before a change of effect parameters becomes audible also grows, because parameters affect only data not yet written. If the system fails to allocate a large buffer, Media3 retries repeatedly with half the size.

## 5. Data

The engine contains no trained components. The tests use synthetic signals: sine waves, a kick drum modelled by an exponentially decaying 55 Hz sine (time constant 80 ms, every 500 ms) over a steady 1 kHz tone, and various integer and float samples. No song audio is used.

## 6. Experimental setup

Section 7 uses the following metrics.

- Boost: the ratio of output to input amplitude at a given frequency, in dB. The net kick boost uses only the 55 Hz component within the first 60 ms of each kick.
- Mid pumping: the difference between the largest and the smallest amplitude of the 1 kHz component in 20 ms Hann windows advanced by 10 ms, skipping the first 1 s, minus the same quantity for the input. Values closer to 0 indicate less modulation of the overall level by the bass.
- Total harmonic distortion (THD): the combined amplitude of harmonics 2 to 9 relative to the fundamental. Lower is better.
- Limiter events: the number of samples on which the output limiter reduced its gain. The code counts once for every sample that lowers the gain further, and one rising edge above the ceiling can count for many consecutive samples, so this number is not the number of audible limiting events.

The tests run at 48 kHz. On 2026-12-20, master `c20c97121` was rebuilt on an ARM64 Mac in Release and in ASan/UBSan (memory error and undefined-behaviour checks), and all tests passed in both builds; the Release test binary was run again on 2026-12-21 with output identical to the first run. The audio code covered here is unchanged between `c20c97121` and `24621b0b3`. No test was run on an Android device while this document was written. Values marked as calculated come from separately written Python scripts that apply the formulas of the code in 64-bit floating point; the scripts are not in the repository.

## 7. Results

### 7.1 Bass processing (PR #533)

Both kick scenarios use +6 dB of bass and a −1.25 dB preamp. In the normal-level scenario the kick and the mids have amplitudes of 0.35 and 0.15, and in the near-full-scale scenario 0.6 and 0.25. The preset scenario uses +7 dB of bass and a −3 dB preamp, with a small amount of graphic EQ and virtual bass. The 12 Hz scenario has no preamp. The THD scenario is a sine of amplitude 0.5 with 12 dB of output gain. Each scenario is one deterministic synthetic signal that is run once, and repeated runs give identical results. Except for the automatic preamp row, the "after" column was reproduced on `c20c97121`.

| Scenario | Before | After |
|---|---|---|
| Kick at normal level, net boost | Not recorded | 3.8 dB, mid pumping 0 dB, 0 limiter events |
| Kick near full scale, net boost | 1.5 dB | 1.7 dB |
| Same, mid pumping | 2.8 dB | 0.08 dB |
| Same, limiter events | 124 | 0 |
| "Bass boost" preset, kick | Not recorded | 2.3 dB, mid pumping 0.10 dB, 0 limiter events |
| 12 Hz subsonic tone | +6 dB | −7 dB |
| Automatic preamp for +6 dB of bass | −5.1 dB | −1.25 dB |
| THD while limiting 50 Hz | −33 dB | No measurable harmonics (−176 dB on rerun, which is numerical noise) |

The kick boost changes little. The largest changes are in mid pumping and preamp attenuation, which is consistent with the report that the overall volume was pulled down. At a setting of +6 dB, the kick near full scale gains only 1.7 dB, and the enhancement limiter removes the rest; songs with little headroom can therefore gain only a limited amount of bass.

The "before" column is taken from the PR text, and the complete settings of the previous version were not recorded. A Python reimplementation of the old method (a shelf extending to 0 Hz and an output limiter without hold) gives a net boost of 2.7 dB, pumping of 1.7 dB and 153 events with a preamp of −1.25 dB, and 3.0 dB, 2.9 dB and 200 events with a preamp of 0 dB. Neither matches 1.5 dB, 2.8 dB and 124 at the same time. These three values can therefore serve only as a record of their time and should not be compared precisely with the "after" column. The THD row, by contrast, can be reproduced from the formulas (−32.8 dB). The results also do not quantify any improvement in perceived quality. The test signal contains only a kick at a single frequency and one steady tone, whereas the mids of real songs vary continuously, which makes pumping harder to perceive.

### 7.2 Smoothing and callback size (PR #983)

The table gives the actual gain 10 ms after a −12 dB change of the preamp at 48 kHz.

| Callback size | Before the fix | After the fix |
|---|---|---|
| 16 frames | −7.907 dB | −2.461 dB |
| 64 frames | −2.461 dB | −2.461 dB |
| 32, 48 and 1024 frames | Not recorded | −2.461 dB |

Both groups of values follow from equation (1). After the fix, section 4.4 gives −2.461 dB. Before the fix, every callback advanced a full step; 480 frames contain 30 callbacks of 16 frames, and 30 steps give $0.2512+0.7488\times(1-0.05194)^{30}=0.4024$, or −7.907 dB. On devices with small callbacks, parameters therefore moved about 4 times faster than designed, and fades approached abrupt changes. The difference exists only during the tens of milliseconds in which a parameter changes; once settled, the two versions are identical.

### 7.3 Test coverage

| Test | What it checks |
|---|---|
| [Engine tests](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/tests/dsp/neri_dsp_engine_test.cpp), 29 cases | Bit-exact pass-through when off; error of a neutral chain below $10^{-6}$; EQ gain error within 0.6 dB; in all three quality modes, input cut into callbacks of 1 to 97 frames differs from processing in one piece by at most $2\times10^{-6}$; limiter ceiling respected; speaker high-pass, zero width and mono input; round trip of integer formats; finite output of at most 1 after 5 s with extreme parameters; return to idle after switching off; the items of section 7.1; rejection of released handles |
| [Allocation-failure test](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/tests/dsp/neri_dsp_allocation_test.cpp) | Injects a failure at each of the 42 allocations of the first configuration and the 29 of a sample-rate change, and checks recovery; rejects incomplete frames. The allocation counts depend on the build environment |
| [Sink tests](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/audio/effects/AudioEffectsAudioSinkTest.kt), 15 cases | With a mock engine and a mock downstream sink: pass-through, partial consumption, USB bit-perfect output, fade-out to idle, failures and retries |
| [Normaliser tests](../../modules/playback/logic/src/test/java/moe/ouom/neriplayer/core/player/audio/processing) | Gain limits, peak guard, priority of memory and tags, late priors, format changes, bit-exact output when off |
| [Buffer size tests](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/audio/SystemAudioTrackBufferSizeProviderTest.kt), 6 cases | The limits, whole-frame rounding, device minimum and encoded output of section 4.10.2 |

The coverage of the existing tests is limited in the following respects. No test checks the frequency response of any stage other than the equalizers, the shelves and the speaker high-pass. Warmth, exciter, vocal clarity, crossfeed, surround and reverb appear only in checks such as finite output and independence from callback partitioning, and their acoustic correctness rests on the derivation of the formulas. No test compares the loudness result with a standard meter, and none covers the format selection of high-resolution output on a real device.

### 7.4 Buffering and performance

- On an emulator with 192 kHz output and writing deliberately stopped for about 1.49 s, a 640 ms buffer had 1 underrun and a 2 s buffer had 0 (PR #656).
- On an emulator with 96 kHz output and writing stopped for 449 ms, the old buffer had 1 underrun and the new one 0 (PR #698).
- Sample-rate conversion on the USB exclusive path uses a separate Kaiser-windowed polyphase sinc resampler with 32 zero crossings on each side and a stop band of about −90 dB. On a desktop processor (compiled with `-Oz`) it takes about 6 ms per second of audio from 44.1 to 48 kHz and 23 ms from 192 to 48 kHz. Small phone cores are estimated at 4 to 5 times the desktop figure and were not measured (PR #502).
- As of 2026-12-21, no CPU or battery measurement of the effects engine has been published. The effects page shows the live load, but no data was kept.

Each underrun test was run once with an artificial stall. They show only that a buffer longer than the stall does not underrun, which follows almost by definition. They do not explain why the stalls occurred, and the reporting devices were not retested.

## 8. Negative results and rejected approaches

- System equalizer and loudness enhancer. The initial assumption was that the effects built into the system would suffice. Their bands, however, are determined by the device, and the loudness enhancer applies the same fixed gain to every song, which does not address level differences between songs. PR #502 replaced both with the native engine.
- Making room for bass by lowering the whole preamp. The assumption was that sufficient headroom avoids distortion. The first version lowered the preamp by 85% of the bass boost, so +6 dB of bass lowered mids and highs by 5.1 dB, which was perceived as a lower volume. After switching to limiting only the added part, the preamp needs to be lowered by just 1.25 dB.
- An instantaneous limiter without hold. Its gain moved back and forth within one bass period, producing harmonics at −33 dB for 50 Hz and 2.8 dB of mid pumping. With a hold of 15 ms, steady sines above 33 Hz no longer produce harmonics. The removal of mid pumping is due mainly to the enhancement limiter and cannot be achieved by the hold alone; see the comparison in section 4.6.6.
- A bass shelf that boosts down to 0 Hz. Inaudible subsonic content consumed the headroom, and a subsonic high-pass that tightens with the boost replaced it.
- Advancing a full smoothing block on every callback. Shorter callbacks made parameters move faster, see section 7.2.
- Switching to the processed buffer immediately during playback. Media3 requires a partly accepted buffer to be resubmitted unchanged; violating this threw an `IllegalArgumentException`, and playback crashed. The problem was fixed before PR #502 was merged, by the branch commit `b18567899`, and effects have switched only at buffer boundaries since then.
- Adjusting every song from its original level. With a rise time constant of 4 s, the level in the first seconds after a track change remained uneven (issue #629). With memory and tags, this no longer occurs for songs that have a record, but it still occurs when an untagged song is played for the first time. A pre-scan of the whole song is not implemented, and PR #770 lists it as not done.
- Output buffers of about 0.5 s. The reported underruns occurred with a 480 ms buffer. Buffers were then enlarged to 1 s or more, at the cost of more data to fill when starting or seeking.

## 9. Limitations and threats to validity

- No formal listening test has been carried out. PR #533 states that the audible result was not evaluated subjectively. All figures in this document come from synthetic signals or from formulas.
- Virtual bass, warmth and the exciter are non-linear and run without oversampling, so high-frequency input causes aliasing. In the calculated example, a 10 kHz input with warmth at full strength produces an alias component at 18 kHz, 28 dB below the fundamental. Its extent in real music was not measured.
- The limiter has no look-ahead and does not detect true peaks. Strong transients may distort, and later lossy coding, such as for Bluetooth transmission, may overshoot. Loud sines below 33 Hz are still modulated by the limiter.
- With strong crossfeed, centred vocals lose up to 4.8 dB near 1 kHz, contrary to the source comment.
- By calculation, Eco mode has about 7.3 dB less reverb than the other modes.
- The compressor switch and make-up gain, the speaker high-pass, mono and swap, the room parameters of the reverb and the limiter ceiling are not smoothed and may cause slight jumps while being adjusted.
- The normaliser does not measure LUFS. Songs with much bass are judged louder than they sound, and tags and the project's own measurements may differ systematically by about 3 dB. As of 2026-12-21, the error has not been compared with a standard meter.
- On system output, the normaliser measures the signal after effects. When effects change, stored measurements are biased until the song is measured again.
- With high-resolution output off, WAV files of 24 bits or more are truncated to 16 bits without dither.
- CPU load on phones, battery use and the actual waveform at the output were not measured. The underrun tests ran on emulators, and the reporting devices were not retested. Switching effect profiles per device was not verified on a range of real devices either.
- The allocation-failure tests simulate single failures and cannot guarantee recovery when the whole system runs out of memory.
- A comment in `VolumeNormalizationAudioProcessor` states that it receives float PCM when high-resolution output is on. On the system output path of Media3 1.10.1, however, float output bypasses custom processors, so the float branch is never executed on that path. This document describes the behaviour of the code.

## 10. Reproducibility

```bash
cmake -S modules/native/src/main/cpp/tests/dsp -B .tmp/dsp-host -DCMAKE_BUILD_TYPE=Release
cmake --build .tmp/dsp-host --parallel
ctest --test-dir .tmp/dsp-host --output-on-failure
```

Adding `-DDSP_TEST_SANITIZER=asan-ubsan` with a separate build directory runs the memory checks. `ctest` runs all 5 test programs in that directory, which also include tests for vocal separation, lyric alignment and crash signal handling; the ones relevant here are `neri_dsp_engine_test` and `neri_dsp_allocation_test`. The engine test prints the values of section 7.1. CI runs both builds in [`android_native_ci.yml`](../../.github/workflows/android_native_ci.yml). The normaliser tests are run with the following command.

```bash
./gradlew :playback:logic:testDebugUnitTest --tests '*audio.processing*'
```

All code is public under GPL-3.0. The project's own source in `dsp/` is additionally available under an alternative licence, see the [native licence notes](../../modules/native/src/main/cpp/README.md). No scripts were kept for the "before" column of section 7.1 or for the one-off measurements of section 7.4. The calculated values can be recomputed from the formulas and coefficients given in this document.

## 11. Version history

Dates of PRs are merge times in UTC; dates of direct commits are commit times in UTC+8.

| Date | Change | Source |
|---|---|---|
| 2026-03-24 | System equalizer, loudness enhancer, speed and pitch | `26d3aca9d`, released the same day as NeriPlayer-26d3aca.03242352 |
| 2026-03-28 | Fewer pops when toggling the equalizer | `872fc1536`, `TheSmallHanCat` |
| 2026-07-14 | Channel balance; per-track loudness normalisation | `bf9a14e63`, `4f423ee2d` |
| 2026-07-15 | 32-bit high-resolution output; float support in channel balance and loudness normalisation | `34f58c622`, `910d06147` |
| 2026-07-16 | Request for custom bands and Q values, still open as of 2026-12-21 | Issue #251 |
| 2026-10-08 | Native effects engine | #502 |
| 2026-10-15 | Master switch also controls the speaker optimiser; bass processing reworked | #528, #533 |
| 2026-11-12 | 2 s buffer from 176.4 kHz upwards | #656 |
| 2026-11-21 | Larger buffers at other sample rates | #698 |
| 2026-11-29 | Loudness memory, ReplayGain and R128 tags, maximum boost, source offsets | #770, issue #629 |
| 2026-12-09 | Effect profiles per device | #860, `WhiteZeek` |
| 2026-12-15 | Flush-to-zero for denormals on armv7 | #940 |
| 2026-12-18 | Smoothing independent of callback size; recovery after failures | #983, #985 |
| 2026-12-18 | Stable release NeriPlayer-29bc2168b.12181817 | Release page |
| 2026-12-20 | Stable release NeriPlayer-3a1efb048.12210310, no change to the code covered here | Release page |
| 2026-12-27 | The engine moved to [NeriPlayer-Core](https://github.com/cwuom/NeriPlayer-Core), shared with the desktop app, with parameter layout version 3: two loudness compensation parameters and a soft start of speaker loudness at the end, all kept at 0 on phones; the speaker high-pass frequency and the compressor make-up gain change smoothly. The steady-state sound is the same, and the text above still describes version 1 | NeriPlayer-Core `761c1d9` |

## 12. References

1. R. Bristow-Johnson. Audio EQ Cookbook. [W3C Note](https://www.w3.org/TR/audio-eq-cookbook/)
2. M. R. Schroeder, B. F. Logan. "Colorless" artificial reverberation. *IRE Transactions on Audio*, AU-9(6), 209–214, 1961. [doi:10.1109/tau.1961.1166351](https://doi.org/10.1109/tau.1961.1166351)
3. J. A. Moorer. About this reverberation business. *Computer Music Journal*, 3(2), 1979. [doi:10.2307/3680280](https://doi.org/10.2307/3680280)
4. Jezar at Dreampoint. Freeverb, described by J. O. Smith: [ccrma.stanford.edu](https://ccrma.stanford.edu/~jos/pasp/Freeverb.html)
5. B. B. Bauer. Stereophonic earphones and binaural loudspeakers. *Journal of the Audio Engineering Society*, 9(2), 1961.
6. Bauer stereophonic-to-binaural DSP (bs2b): [bs2b.sourceforge.net](https://bs2b.sourceforge.net/)
7. E. Larsen, R. M. Aarts. *Audio Bandwidth Extension*. Wiley, 2004. [doi:10.1002/0470858710](https://doi.org/10.1002/0470858710)
8. D. Giannoulis, M. Massberg, J. D. Reiss. Digital dynamic range compressor design: A tutorial and analysis. *Journal of the Audio Engineering Society*, 60(6), 399–408, 2012.
9. R. A. Wannamaker, S. P. Lipshitz, J. Vanderkooy, J. N. Wright. A theory of nonsubtractive dither. *IEEE Transactions on Signal Processing*, 48(2), 499–516, 2000. [doi:10.1109/78.823976](https://doi.org/10.1109/78.823976)
10. ITU-R BS.1770-5. Algorithms to measure audio programme loudness and true-peak audio level, 2023. [itu.int](https://www.itu.int/rec/R-REC-BS.1770)
11. EBU R 128. Loudness normalisation and permitted maximum level of audio signals. [tech.ebu.ch](https://tech.ebu.ch/publications/r128)
12. ReplayGain 2.0 specification. [Hydrogenaudio](https://wiki.hydrogenaudio.org/index.php?title=ReplayGain_2.0_specification)
13. AutoEq: [github.com/jaakkopasanen/AutoEq](https://github.com/jaakkopasanen/AutoEq)
14. RFC 7845. Ogg Encapsulation for the Opus Audio Codec (defines `R128_TRACK_GAIN`). [rfc-editor.org](https://www.rfc-editor.org/rfc/rfc7845)
