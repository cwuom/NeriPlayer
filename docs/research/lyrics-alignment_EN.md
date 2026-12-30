[English](./lyrics-alignment_EN.md) | [中文](./lyrics-alignment.md)

# On-device word-level lyric alignment

> **Summary** The system adds sung times for every character (every word in English) to existing lyrics on the phone, for Mandarin, Cantonese, English and Japanese. The acoustic part is a 1.84-million-parameter network distilled from ZIPA that takes the original mix as input without vocal separation; version 3 runs two models trained on different data, one inference pass each, and checks them against each other, after which a deterministic C++ dynamic program solves the whole song at once and decides per line whether word-level display is trustworthy. On eight hand-annotated test sets (8,629 lines), version 3 reduces wrongly displayed lines without line times from 509 to 290; on 20 English JamendoLyrics songs, `nla-t-v2` reaches a median word-onset error of 0.045 s with 94.7% of words within 0.3 s. A four-minute song takes 1.31 s on a OnePlus 15. The main limitations are that the test sets were used repeatedly for tuning, speed was measured on one phone only, and Cantonese was evaluated only on speech converted to singing; the models and the training and evaluation code are public ([doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416)).

| Item | Content |
|---|---|
| Document version | 1.1, 2026-12-29 |
| First implementation | Commit `912dc4023` (the C++ aligner) on 2026-12-19, merged with [#1038](https://github.com/cwuom/NeriPlayer/pull/1038) on 2026-12-20; [#1051](https://github.com/cwuom/NeriPlayer/pull/1051), merged on 2026-12-21, switched the app's download address to version 3 |
| Public release | [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3): the first model `nla-t-v3`, the second model `nla-c-v3`, and the pronunciation table `nla-pron-v3` (Mandarin, Cantonese, English, Japanese). The earlier release [`lyric-alignment-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v1) is retained for older app versions; the model it contains is `nla-t-v2` |
| Training and evaluation code | [cwuom/neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment), GPL-3.0, covering data preparation, training, evaluation, export and the C++ aligner used by the app. Version 3.0.0 is archived on Zenodo, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416) (all versions: [doi:10.5281/zenodo.25461415](https://doi.org/10.5281/zenodo.25461415)) [22] |
| Main code | [`lyricalign/`](https://github.com/cwuom/NeriPlayer/tree/24621b0b3/modules/native/src/main/cpp/lyricalign) (C++), [the `align` package of `:lyrics`](../../modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/align), [the `align` package of `:playback:runtime`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lyrics/align) |
| Author | [cwuom](https://github.com/cwuom) |
| Versions described | Code: master `24621b0b3`, alignment rule revision 10; between `569c649ed` and `24621b0b3` the lyric-alignment code changed only in runtime selection during installation ([#1052](https://github.com/cwuom/NeriPlayer/pull/1052), Section 5.13). Models: `nla-t-v1`, `nla-t-v2`, `nla-t-v3`, `nla-c-v3`. Pronunciation tables: `nla-pron-v1`, `nla-pron-v3` |

## 1. Summary

Many lyrics files give only the start time of each line, or no timing at all, whereas karaoke-style highlighting requires a time for every word. This system performs one inference pass over the whole recording on the phone and supplies the sung onset of each word of the existing lyrics (each character in Chinese and Japanese). The lyric text is provided by the user or by the lyrics source; the system neither recognises nor rewrites it.

The input is a complete song with its accompaniment and a set of lyrics in Mandarin, Cantonese, English or Japanese; the lyrics may carry word times, line times only, or no times. The acoustic part is a convolution-plus-attention network with 1.84 million parameters and a cost of about 0.072 GMAC per second of audio. It takes the mix directly as input and emits posteriors over 127 phonetic symbols every 20 ms. It is distilled from ZIPA, a public general-purpose phone recogniser: the teacher receives the separated vocals and the student receives the mix. Version 3 contains two models with the same architecture and different training data; each performs one inference pass over the whole recording, their posteriors are averaged, and a cross-model agreement check is applied.

The alignment part is a deterministic dynamic program in C++ that solves the whole song at once. It admits vocals that are not in the lyrics, optional words that are not sung, and lines that are absent from the audio. Line times supplied with the lyrics are first used to estimate the global offset and then enter the solution as a bounded soft cost. Each line is judged separately for word-level display; a line judged untrustworthy remains highlighted as a whole line.

On eight hand-annotated test sets (8,629 lines in total, most of them deliberately made harder), the two models of version 3 were compared with the single model of version 2 under the same app code. Without line times, wrongly displayed lines (lines shown word by word at a wrong position) fell from 509 to 290, and the share of words with an onset error of at most 0.3 s rose from 83.9% to 85.5%; with line times the corresponding figures are 94 to 77 and 86.6% to 87.8%. On the 20 English songs of JamendoLyrics (no line times, mix as input), `nla-t-v2` alone has a mean word-onset error of 0.246 s and a median of 0.045 s, with 94.7% of words within 0.3 s; 6 of these songs were used for tuning. No directly comparable public results were found for Mandarin, Japanese or Cantonese. On a OnePlus 15, version 3 processes a four-minute song (with line times, from opening the audio to obtaining the word times) in 1.31 s and version 2 in 0.89 s; speed was measured on this phone only.

### 1.1 Prior methods and contributions of this work

The system reuses the following known methods.

- The CTC state topology (blanks between symbols) and forced alignment based on it [1].
- A state for arbitrary content outside the lyrics, the same idea as `<star>` in the torchaudio tutorial [2].
- Distillation from a general-purpose phone recogniser as teacher; the teacher is the existing ZIPA [3].
- Supervision of time positions with onset and offset labels in addition to CTC, as in AIST 2025 [4]; determination of lines first and of words within lines afterwards, as in the per-line decoding of Spotify 2023 [5].
- The forward-backward algorithm, 8-bit dynamic quantisation, log-mel spectrograms, depthwise separable convolution and self-attention, all of which are standard.

The contribution of this project is the combination of these parts into a system that runs on a phone, together with the following specific designs.

- Line times, missing lines, unsung optional words and interludes are solved jointly in one state chain (Section 5.5).
- A reversed-lyrics control decides whether the lyrics match the recording (Section 5.7).
- A set of per-line display rules, and a cross-model agreement check on line-start positions (Sections 5.7 and 5.10).
- After the lines are fixed, words within each line are re-placed using the posterior over all paths (Section 5.8).
- Pronunciation tables for Chinese, English and Japanese that require no tokeniser, including the handling of Japanese glosses and numbers (Section 5.4).

No systematic novelty search was carried out, so none of these designs is claimed to be the first of its kind.

## 2. Problem and constraints

### 2.1 Three kinds of input

Let the lyrics be expanded into a sequence of pronunciation symbols $k_1,\dots,k_N$ and the audio be divided into $T$ frames of 20 ms. The task is to find non-decreasing frame indices $f_1\le f_2\le\dots\le f_N$ such that symbol $i$ is sung from frame $f_i$. This is a forced-alignment problem: the content is known and only the timing is sought. It is easier than speech recognition because the content need not be inferred, but it carries a risk that recognition does not: given wrong lyrics, the algorithm still returns a set of times. Much of the design described below serves to detect this case.

| Timing in the lyrics | Treatment |
|---|---|
| Word times | Used directly by default. The user may request a new alignment against the recording, or only a measurement of the global offset (Section 5.11) |
| Line times only | Line times serve as a reference. They may carry a global offset and individual lines may be wrong, so the offset is estimated first and the times then act as a soft cost |
| No times | Whether the lyrics match the recording is decided first; lines and words are then placed jointly |

Disagreement between a lyrics file and the recording is common. The audio may be a shortened version; the lyrics may contain credits or lines from another song; bracketed backing vocals may not be sung; and recordings frequently contain ad-libs that the lyrics omit. The aligner must still return times for the parts that are correct and identify the parts that are not.

### 2.2 Constraints

- Processing runs on the phone; no audio is uploaded.
- The system does not depend on vocal separation. Removing the accompaniment before alignment would make the problem easier, as the example in Section 9.5 shows; however, the app's standard separation model at the time cost 4.61 GMAC/s, 64 times one model here, so run-time separation was too expensive. The network is therefore trained to process the mix directly.
- A wrong display is less acceptable than no display. A word-level highlight at a wrong position is conspicuous, whereas falling back to whole-line display loses nothing. This article therefore counts "displayed and correct" separately from "displayed but wrong" and gives priority to controlling the latter.
- Models and tables are not shipped in the APK. They are downloaded on demand, about 9 MB for version 3.
- Only songs of up to 15 min and only 64-bit devices are supported.

## 3. Related work

| Work | Approach | Relation to this article |
|---|---|---|
| Durand et al., 2023 [5] | Contrastive learning of a joint audio–text representation, 1.2 million parameters, trained on 87,785 songs, no vocal separation | Main comparison for English. It has fewer parameters than the model here; from the architecture described in the paper, its encoder is estimated to cost about 8.16 GMAC per second of audio, because it applies two-dimensional convolutions at a higher time-frequency resolution |
| Cheng et al., 2025 [4] | CTC plus a reconstruction loss and a frame-wise masked cross entropy on phonemes; vocals separated first with HT Demucs; trained on 2,681 DALI songs | Shows that supplementing CTC with onset labels is effective |
| Kang et al., 2023 [6] | Hierarchical cascade, about 67,000 internal English and Korean songs | Comparison in the table |
| Gupta et al., 2020 [7] | Acoustic model with genre information | Comparison in the table |
| Zhu et al., 2025, ZIPA [3] | Multilingual phone recognition with CTC output, 50 frames per second | Teacher model |
| Qwen3-ForcedAligner-0.6B [8] | General-purpose speech forced alignment | Measured baseline |
| HubertFA [9] | Forced alignment for singing annotation | Candidate teacher, not adopted |

Most of this work evaluates timing accuracy under the assumption that the lyrics are correct. The app must additionally decide whether the lyrics can be trusted. No public evaluation was found for this part (missing lines, mismatched songs, per-line decisions), so the corresponding test sets in Section 8 were constructed by this project; Section 7.2 describes the construction.

## 4. System overview

```mermaid
flowchart LR
  A[Audio, decoded piece by piece] --> B[Resample to 16 kHz<br/>log-mel 100 frames/s]
  B --> C1[Model 1<br/>20 s windows, middle 16 s kept]
  B --> C2[Model 2<br/>same windows]
  C1 --> D[Average of frame-wise posteriors<br/>50 frames/s × 127]
  C2 --> D
  L[Lyric text] --> P[Pronunciation table<br/>Mandarin / Cantonese / English / Japanese]
  P --> E
  D --> E[First whole-song alignment<br/>line times ignored]
  T[Line times, optional] --> O[Vote for the global offset]
  E --> O
  O --> F[Second whole-song alignment<br/>line times as a soft cost]
  F --> G[Per-line confidence<br/>cross-model agreement check]
  G --> H[Posterior re-placement within lines<br/>line ends from voicing]
  H --> I[Word-level or whole-line display]
```

When the lyrics have no line times, or no global offset can be estimated, the second pass is skipped and the result of the first pass proceeds directly to the confidence decision. A device with only version 2 installed has a single model; the averaging and checking steps are absent and all other steps are unchanged.

Array sizes for a 240 s song and one model (computed from the constants, not measured):

| Data | Shape and type | Size |
|---|---|---|
| 16 kHz mono | 3,840,000 samples, consumed and discarded as they arrive | not applicable |
| Mel spectrogram | 24,000 × 80, `uint16` | 3.84 MB in blocks of 1,024 frames, each released after use |
| Network input, one window | `[1, 80, 2000]`, `float32` | 0.64 MB |
| Frame-wise posteriors | 12,000 × 127, `uint16` | 3.05 MB; with two models the average is a third copy |
| Voicing logit $v_t$ | 12,000, `float32` | 0.05 MB |
| Backtracking table, 2,195 states | 12,000 × 549 bytes | 6.59 MB, at most 12 MiB |

The cost of the acoustic part grows linearly with duration, that of the alignment part with "frames × lyric length". On real songs the former accounts for most of the running time (Section 8.9).

## 5. Method

### 5.1 Front end

Code: [`neri_lyricalign_resampler.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_resampler.cpp), [`neri_lyricalign_mel.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_mel.cpp).

The network input is a log-mel spectrogram: the signal is divided into short frames, the power spectrum of each frame is computed, the bins are merged into 80 bands on the mel scale, and the logarithm is taken. The front end must match the implementation used in training; otherwise the network encounters an input distribution absent from training. Training uses a Python resampling library and the PyTorch spectrogram, while the phone uses a C++ implementation written for this project, so all constants below are taken from the training side.

#### Resampling

Music is usually sampled at 44.1 or 48 kHz and the network uses 16 kHz. The channels are mixed to mono and converted with a polyphase windowed-sinc filter. With source rate $f_s$ and $g=\gcd(f_s,16000)$, the upsampling factor is $U=16000/g$ and the downsampling factor is $D=f_s/g$. Output sample $n$ lies at position $nD/U$ in the source; the integer part selects the input segment and the remainder $nD \bmod U$ selects the coefficient phase.

$$h(x)=c\thinspace\mathrm{sinc}(c\thinspace x)\thinspace w_\beta(x/H),\qquad c=0.95\cdot\min\left(1,\ \frac{16000}{f_s}\right)$$

Here $x$ is measured in source samples, $w_\beta$ is a Kaiser window with $\beta=8$, and $H=\lceil 32/c\rceil$ rounded up to a multiple of 8. The coefficients of each phase are normalised to sum to 1, so the DC gain is independent of the phase.

| Parameter | Value | Role and basis |
|---|---|---|
| Supported source rates | 8,000 to 768,000 Hz | Input validation range; other rates are rejected |
| Zero crossings per side | 32 | Source comment: chosen so that the passband matches the training resampler up to 7.3 kHz. The first version had too wide a transition band and attenuated from 7 kHz |
| Passband factor | 0.95 | Same source comment |
| Kaiser $\beta$ | 8 | Sets the stop-band attenuation, about 81 dB by the design formula (see below) |
| Maximum number of phases | 512 | When the greatest common divisor of the rate and 16,000 is small, $U$ becomes large; beyond the limit the remainder is scaled down to one of 512 phases |

Computed from these constants (not measured): at 44.1 kHz, $U/D=160/441$, the cutoff is 7,600 Hz, each output sample uses 192 coefficients, and there are 160 phases with 30,720 coefficients; at 48 kHz, $U/D=1/3$, with 208 coefficients and a single phase. The Kaiser design formula gives a stopband attenuation of about 81 dB and a transition band from about 7.0 to 8.2 kHz. The mel spectrogram extends only to 7.8 kHz, so the transition band affects only the top two or three bands.

The native test [`neri_lyricalign_test.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/tests/dsp/neri_lyricalign_test.cpp) feeds sines of 200, 3,000 and 6,800 Hz at 7 source rates from 22.05 to 192 kHz (including the unusual 44,056 Hz) and requires an amplitude error below 1%; at source rates of 44.1 kHz and above it also feeds a 9 kHz sine and requires a residue below $10^{-3}$. It further checks that feeding 1, 577 or 44,100 samples at a time yields bit-identical results. No sample-by-sample comparison with the training resampler was made.

#### Mel spectrogram

1. Hop 160 samples (10 ms), frame length 400 samples (25 ms), multiplied by a periodic Hann window and padded with 56 zeros on each side for a 512-point FFT, giving the power spectrum $P_k[i]$, $i=0,\dots,256$, at 31.25 Hz per bin.
2. Frame $k$ is centred on sample $160k+80$. The window of frame −1 also covers the start of the song, so 280 zeros are prepended and computation starts at frame −1; silence is appended at the end so that the last frames have complete windows. Frames outside the song are treated as silence.
3. 80 triangular filters equally spaced on the mel scale $m(f)=2595\log_{10}(1+f/700)$, from 30 to 7,800 Hz. The triangles are linear on the mel axis and are not area-normalised.

$$E_{k,b}=\sum_i P_k[i]\cdot\max\left(0,\ 1-\frac{|m(31.25\thinspace i)-m_b|}{\Delta}\right),\quad \Delta=34.155\ \text{mel}$$

The computed band centres are 52.5 Hz for band 0, 679.5 Hz for band 20, 1,829 Hz for band 40, 3,936 Hz for band 60 and 7,546 Hz for band 79. The lowest band is about 45 Hz wide, wider than one FFT bin, so no band is empty.

#### Whole-song loudness normalisation

Loudness varies widely between songs. Training normalises each sample to an RMS of 0.1, and the phone must apply the same normalisation to the whole song. The gain $g=0.1/(\mathrm{rms}+10^{-6})$ is known only after the whole recording has been processed, by which time the spectra have already been computed. Because multiplying the power spectrum by $g^2$ is equivalent to adding $2\ln g$ to its logarithm, the system stores the unnormalised $\ln E$ and adds the constant when a window is read, without recomputing the spectrum. Windows heard before decoding has finished use the loudness known at that moment; see "Listening while decoding" in Section 5.3:

$$x_{k,b} = \frac{\max\left(\ln E_{k,b} + 2\ln g,\ \ln 10^{-6}\right) + 4}{4}$$

The addition of 4 and division by 4 only shift the values into the range used in training. $\ln E$ is stored as `uint16` from −40 upwards in steps of 1/1024; the resulting error in $x$ is at most half a step, 0.00012.

Worked example: a 440 Hz sine of amplitude 0.2 has an RMS of 0.1414, so $g=0.7071$ and $2\ln g=-0.693$. The band with the highest energy is band 14 (centre 450.1 Hz), with $E=347.27$ and $\ln E=5.850$, giving $x=(5.850-0.693+4)/4=2.289$. A completely silent cell takes the floor value $x=(\ln10^{-6}+4)/4=-2.454$.

Invalid data is also handled at this stage: NaN and infinite samples are treated as 0, since a single invalid sample would otherwise corrupt the whole song through the RMS. The test `melMatchesTraining` compares the C++ output with reference values generated by PyTorch at a tolerance of $2\times10^{-3}$; further tests check that loudness does not affect the result, that invalid samples do not propagate, and that silent input produces a defined output.

The `uint16` storage was introduced later (experiment log E38, unpublished): mel memory decreased from 7.3 MB to 3.7 MB, resampling plus mel computation from 69–71 ms to 62–65 ms, and reading 15 windows from 12–13 ms to 0.6 ms, with a maximum difference of 0.0003 in the network input. The last speed-up arises because windows are stored in "band × time" order, which matches the memory layout of the network input.

### 5.2 The acoustic network

#### Input, output and model sizes

The network solves a local problem: which sound is sung within each 20 ms. The input is `[1, 80, 2000]` (80 bands, 20 s) and the output is `[1, 1000, 127]`, one score for each of 127 phonetic symbols in every 20 ms slot. Symbol 0 is the blank, which denotes that no new sound begins in the slot; this may correspond to silence or to a sustained note.

Three sizes were studied; every public model uses the smallest, T:

| Size | Width $d$ | Layers | Heads | Parameters | Cost |
|---|---|---|---|---|---|
| T (public) | 128 | 8 | 4 | 1.84 M | 0.072 GMAC/s |
| S (study only) | 192 | 10 | 4 | 5.02 M | 0.175 GMAC/s |
| B (timed only) | 288 | 12 | 6 | 13.33 M | 0.421 GMAC/s |

T was selected on the basis of the third training round: on the same data, S was only 0 to 1 percentage point better than T (Section 9.1).

#### Layer-by-layer structure

| Part | Operation | Output shape | Parameters | Multiply-adds per 20 s window |
|---|---|---|---|---|
| Input stem | `Conv1d(80→128, k=5, s=2)`, SiLU | `[1, 128, 1000]` | 51,328 | 51.2 M |
| | Depthwise `Conv1d(k=5, s=2)` | `[1, 128, 500]` | 768 | 0.32 M |
| | `Conv1d(1×1)`, SiLU | `[1, 128, 500]` | 16,512 | 8.2 M |
| 8 blocks, each | LayerNorm of the three sublayers | `[1, 500, 128]` | 768 | negligible |
| | Linear 128→256, GLU | `[1, 500, 128]` | 33,024 | 16.4 M |
| | Depthwise convolution, kernel 15, SiLU | same | 2,048 | 0.96 M |
| | Linear 128→128 | same | 16,512 | 8.2 M |
| | Q, K, V projections | same | 49,536 | 24.6 M |
| | 4-head attention matrices, 500 × 500 | same | 0 | 64.0 M |
| | Attention output projection | same | 16,512 | 8.2 M |
| | Feed-forward 128→384→128, SiLU | same | 98,816 | 49.2 M |
| Output | LayerNorm | `[1, 500, 128]` | 256 | negligible |
| | Symbol head 128→254, split into two slots | `[1, 1000, 127]` | 32,766 | 16.3 M |
| Total | | | 1,839,358 | 1.448 G |

Each block has 217,216 parameters, 1,737,728 over the 8 blocks, or 94% of the total. One window costs 1.448 GMAC and covers 20 s, hence 0.072 GMAC/s; because windows overlap, each second of audio is computed 1.25 times (Section 5.3), and a 240 s song costs 21.7 GMAC per model. The attention matrices account for 35% of the computation and grow with the square of the window length. Linear layers hold 95.0% of the parameters, so quantising only these layers in Section 5.13 obtains most of the compression.

Every sublayer follows the residual pattern "normalise, compute, add to the input". GLU passes half of the linear output through a sigmoid and uses it to gate the other half. The depthwise convolutions provide local order; the network has no positional encoding, so attention itself is insensitive to distance and order information comes from the convolutions alone.

#### Receptive field

The two stride-2 convolutions of the stem make the blocks operate at 25 frames/s, 40 ms per slot, each slot covering 13 mel frames (130 ms) directly. The kernel-15 convolution of each block extends 7 slots to either side, accumulating to ±56 slots over 8 blocks, or ±2.24 s. Attention spans all 500 slots of the window, so the theoretical receptive field is the full 20 s. The 2 s of context retained on either side of each window (Section 5.3) roughly equals the 2.24 s of the convolutional part.

The blocks end at a resolution of 25 frames/s, and each slot finally emits two outputs, giving 50 frames/s. Attention thereby operates on half the sequence length, reducing the attention-matrix computation to one quarter, while the output retains 20 ms resolution.

#### Voicing logit

During training the network has an additional phoneme head with $2\times(60+1)$ outputs: 60 phoneme classes shared by Chinese, English and Japanese (including silence), plus a score for "a word starts here". This head is trained only on singing with hand-labelled onsets and offsets. Alignment does not use it, but it yields the voicing logit:

$$v_t = \ln\sum_{q\neq \text{silence}} e^{y_{t,q}} - y_{t,\text{silence}}$$

where $y_{t,q}$ is the head's score for class $q$ at frame $t$. The blank symbol cannot serve this purpose, because its posterior is also high during sustained notes. In version 3, $v_t$ is exported as column 128 for use in Section 5.9, which determines the end time of each word. The model files of versions 1 and 2 lack this column; the `voicing` field of the release manifest indicates to the app whether it is present.

### 5.3 Windowing and storage of posteriors

Code: [`neri_lyricalign_session.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_session.cpp).

The network input length is fixed at 20 s. Slots at the edge of a window lack context on one side, so only the middle 16 s of each window's output is retained and the 2 s on either side serve only as context. Window $j$ covers seconds $[16j-2,\ 16j+18)$ and retains $[16j,\ 16j+16)$. The outputs of successive windows are concatenated without cross-fading. A 240 s song requires $\lceil 240/16\rceil=15$ windows, so the network processes 300 s of input.

The 127 scores are passed through a softmax and stored as $-\ln p$ in `uint16` with steps of 1/1024, down to $e^{-64}$; NaN outputs are treated as least likely. A 240 s song occupies 3.05 MB, compared with 6.1 MB in floating point. Storage in 8 bits causes a measurable loss of accuracy (Section 9.6).

```text
function compute_posteriors(audio, models):
    resample and accumulate the mel spectrogram until the audio ends   # any block size gives the same result
    frames = samples × 50 / 16000
    windows = max(ceil(frames / 800), 1)        # a remainder shorter than one frame gets no window of its own
    for each model:
        for j = 0 … windows-1:
            read the mel spectrogram of window j with the whole-song gain
            run the network and keep the middle 800 frames
            store the posteriors of this model; store v as well when column 128 exists
            release mel blocks that every model has already processed
    discard the mel spectrogram once every model has finished
```

This describes the computation for a song that has already been decoded completely. In the app, decoding and inference overlap, as described below.

#### Listening while decoding

The first implementation decoded the whole song and then ran one model after the other, so the two durations added up. Now one thread decodes and accumulates the mel spectrogram while other threads run inference. While decoding waits for the file or the system decoder, the processor can be used for inference.

The obstacle is the loudness normalisation: the gain depends on the RMS of the whole song, but a window heard early can only use the RMS known at that moment. The rules are as follows.

1. Inference does not start before 45 s have been decoded. Many songs begin quietly, and an RMS taken too early says little about the song.
2. When a window is read for the first time, the current RMS $r_j$ is recorded and determines the gain. All models use the same $r_j$ for the same window.
3. The end of decoding gives the RMS $r$ of the whole song. If $|20\lg(r_j/r)|>3$ dB, the results of that window are discarded and every model computes it again with $r$.
4. If a window that is being computed when decoding ends has been invalidated, its result is dropped; invalidated earlier windows do not affect it.

```text
function next_window(model):
    j = first window this model has not heard
    if audio is complete:       return j if j < windows else HEARD_EVERYTHING
    if decoded time < 45 s or window j (including its 2 s of right context) is incomplete: return WAIT_FOR_AUDIO
    return j

on end of audio:
    for each window j that was read: if |20·log10(r_j / r)| > 3 dB: mark j as unheard for every model
```

Example: if the RMS is 0.080 after 45 s and 0.120 for the whole song, the difference is 3.5 dB and the first windows are heard again; with 0.110 for the whole song the difference is 2.8 dB and they are kept. In a simulation with 240 songs, 6.4% of the windows had to be computed again.

The limit of 3 dB is based on an error experiment: on 20 songs with manually annotated word times, a deliberate loudness error of 4 dB moved the start of fewer than 0.6% of the words by more than 0.05 s, and the accuracy did not change. Results heard early are therefore not bit-identical to results computed after decoding, but the differences stay within this range.

On Android, the two models take turns on a shared thread pool; on iOS, each model has one thread. When decoding or inference fails or is cancelled, the app waits for the other side to stop before it releases the data of the song. The cost is that the mel spectrogram cannot be released before decoding ends, so peak memory increases by at most about the size of one song's mel spectrogram (3.84 MB for a 4-minute song).

The procedure still cannot return a result while a song is being downloaded. Alignment requires the posteriors of the whole song, so it operates on local files, fully cached songs or a separately fetched temporary copy, and cannot return a result when only the beginning has been received.

Tests with constructed posteriors verify the following behaviour: 37 s of audio yields 3 windows, and a one-frame error in joining them causes a failure; each model must store its windows in the order in which it obtained them, and out-of-order storage, out-of-range indices and a change in the symbol count are rejected; listening while decoding gives the same result as listening afterwards; windows whose loudness differs too much are handed out again, and a result that was invalidated during its computation is not used; audio of a single sample still has one window, while a remainder shorter than one frame adds none; column `v` is stored separately from the posteriors; and the second model reads exactly the same mel spectrogram as the first. The correctness of the real network's output lies outside the scope of the native tests.

### 5.4 From text to phonetic symbols

Code: [`neri_lyricalign_pron.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_pron.cpp), [`LyricUnits.kt`](../../modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/align/LyricUnits.kt), [`LyricAlignPlan.kt`](../../modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/align/LyricAlignPlan.kt).

The aligner operates on phonetic symbols only, so every unit of text is first converted into one or more symbols. The device has neither a tokeniser nor a grapheme-to-phoneme model; all conversion relies on a binary pronunciation table that is downloaded on demand. The examples in this section use invented phrases, and their pronunciations were looked up in the public `nla-pron-v3.bin`. Because the teacher model writes aspiration and retroflex affricates as two symbols, `tʰ` and `ʈʂ` count as two symbols each in the examples.

#### Segmentation into units

A unit is the smallest element that is highlighted: one Chinese character, one kana together with any following small kana and long-vowel marks, or one English word. Punctuation is attached to the preceding unit, as is any unit without a known pronunciation; a line that contains no readable unit is excluded from alignment. Units inside brackets are marked as optional words and may be skipped when the posterior gives no evidence for them. If an entire line is enclosed in brackets, it is treated as ordinary lyrics.

Alignment requires at least 2 readable lines and at most 10,000 symbols. Credit lines, translations and romanisation lines are removed beforehand by [`LyricLineRoles.kt`](../../modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/align/LyricLineRoles.kt).

#### Language identification

The language is decided per line, by the following rules applied in order.

1. A line in which scripts other than Chinese, Japanese and Latin account for more than one fifth of the characters is excluded from alignment.
2. A line containing kana is read as Japanese.
3. A line containing Chinese characters but no kana is also read as Japanese if at least 20% of the lines with East Asian script in the same lyrics contain kana; otherwise it is read as Mandarin.
4. All remaining lines are read as English. English words are read as English in a line of any language.

The 20% threshold addresses Japanese songs that contain a few lines written entirely in kanji.

#### Table contents

| Language | Contents of `nla-pron-v3` | Bytes | Source |
|---|---|---|---|
| Mandarin | 26,703 characters, 408 syllables; one most common reading per character | 57,122 | pypinyin, pinyin-data |
| English | 124,926 words, plus 43 spelling rules for unknown words | 2,056,907 | CMUdict |
| Japanese | 161,690 entries of the form "kanji string plus up to two following kana → reading, cost" | 1,752,221 | UniDic (unidic-lite) |
| Cantonese | 27,479 characters, 5,499 words of up to four characters, 580 syllables | 123,650 | ToJyutping, rime-cantonese |

The complete file is 3,989,904 bytes. The version 1 table had no Cantonese section and 193,588 Japanese entries; the rebuilt table is smaller because a word whose reading can be composed from shorter entries no longer receives an entry of its own. The Cantonese section is appended at the end of the file, and older app versions ignore it. The table contains no pointers: each section is a sorted array searched by bisection. All offsets are validated at load time, and during development 600 randomly corrupted tables were loaded without any out-of-bounds access (36 of them still parsed).

#### Mandarin: one reading per character

| Lyrics | Symbols |
|---|---|
| 明天下雨 ("rain tomorrow") | m i ŋ · tʰ j ɛ n · ɕ j a · y |
| 行 (as in 银行, "bank") | ɕ i ŋ, the most common reading xíng; incorrect in this context |
| 乐 (as in 音乐, "music") | l ɤ, the most common reading lè; incorrect in this context |

Characters with several readings are therefore sometimes read incorrectly. No word dictionary was added to resolve them, on the basis of a perturbation experiment on singers unseen in training. When 10% of the characters were randomly assigned the reading of another character, the share of the unaffected characters within 0.3 s changed from 94.3% to 93.4%, and the reassigned characters themselves still reached 80.7%; when the reassigned characters received no reading at all, they reached only 69.6%. A wrong reading thus degrades mainly its own character, because correctly read characters constrain it on both sides. The same experiment motivated a further rule: an unknown character receives a guessed reading rather than none.

#### English

Lookup proceeds in the following order: the word as written; the word without surrounding quotation marks; for words ending in `in'` or `in`, the word with `g` appended; the word without apostrophes; and finally the spelling rules, applied from left to right with the longest matching rule first. Numerals are read digit by digit.

| Word | Lookup step | Symbols |
|---|---|---|
| tomorrow | as written | t ʌ m ɑ ɹ o ʊ |
| singin | `g` appended, read as singing | s ɪ ŋ ɪ ŋ |
| blorping (invented) | spelling rules | b l o ʊ ɹ p ɪ ŋ |
| 24 | digit by digit | t u · f ɔ ɹ |

When a word is split across several units, its symbols are distributed among the units in proportion to their number of letters.

#### Japanese: minimum-cost segmentation of kanji strings

The reading of a kanji depends on the whole word and on the kana that follow it; 走 in 走る, for example, is read ハシ. The table key therefore consists of a kanji string and up to two following kana. A run of consecutive kanji may consist of several words written together and must be segmented first. Let $\mathrm{cost}(i,j)$ denote the cost of the best entry for the substring $[i,j)$, expressed in integer multiples of one eighth and derived from the occurrence costs in the dictionary. The segmentation solves

$$C(j)=\min_{i\lt j}\ C(i)+\mathrm{cost}(i,j),\qquad C(0)=0$$

On a tie, the segmentation whose segment starts earlier is retained. An unknown single kanji costs 30 and receives an empty reading.

```text
function lookup_candidate(kanji_run, following_kana, inside_run):
    if inside_run and (no kana follows, or a particle follows and the entry is not a verb):
        first try entries marked as suffix              # 庫 in 冷蔵庫の reads コ, not クラ
    try with two, one, then zero following kana; return the first hit
```

As a worked example, consider 冷蔵庫の ("of the refrigerator"). The applicable entries are 冷 (レイ, 8.625), 冷蔵 (レイゾウ, 8.375), 蔵 (クラ, 7.625) and 庫 (suffix, コ, 10.625). The two candidate segmentations cost

- 冷 | 蔵 | 庫: $8.625+7.625+10.625=26.875$
- 冷蔵 | 庫: $8.375+10.625=19.0$, which is selected and read レイゾウコ.

A single character may have the lower individual cost (蔵 at 7.625 against 冷蔵 at 8.375); the longer entry is preferred because the segmentation contains fewer entries in total. Since the costs derive from word frequency alone, without connection costs between adjacent words, some common words are segmented incorrectly. 図書館へ ("to the library") admits two segmentations with the same cost of 16.625 (図 + 書館 $=7.375+9.25$, 図書 + 館 $=7.125+9.5$); the earlier-start rule selects the first, which is read ズショカン. Likewise, the last character of 誕生日 ("birthday") is read ヒ. Compared with a full morphological analyser (fugashi with unidic-lite), the version 1 table gave a different reading at 5.04% of 12,867 kanji strings. A later review against the vocals of real Japanese songs examined 2,765 of these places, and after correction the disagreement fell to 3.47%, excluding words corrected by hand. Aligning with the disputed readings produced no measurable loss of accuracy.

Once the reading of a string is fixed, its morae are divided evenly among its kanji, so character boundaries inside a word are approximate. The particles は and へ are read ワ and エ according to context, and a small kana replaces the vowel of the preceding kana, so that きょう yields k j o ɯ.

#### Japanese reading glosses and numerals

Japanese lyrics frequently give the intended reading of a kanji in brackets, as in 宙(そら), where the dictionary reading is チュウ but the lyricist intends そら. Earlier code read the kanji from the dictionary and additionally treated the bracketed kana as sung text, so the line acquired a sequence of symbols that was never sung and every subsequent word was placed too late. Under the revised rule, when brackets immediately follow kanji and contain only kana, the kana are taken as the reading of those kanji and the bracketed text is not aligned separately.

The extent of a gloss is determined as follows. Starting with the whole kanji run and shortening it by one character at a time from the front, the gloss covers the first suffix whose dictionary reading equals the gloss. If no suffix matches, the gloss covers the whole run; when the gloss has fewer morae than the run has characters, it covers only that many characters at the end of the run. A bracketed text with more than 5 morae per kanji on average, or with the same mora repeated at least 3 times in succession (as in wordless humming), is not treated as a gloss.

In Japanese lines, a numeral of at most four digits that does not begin with 0 and is immediately followed by kanji or kana is first converted to kanji numerals and then looked up, for example 2人 → 二人 → ふたり ("two people"). Before this rule such numerals were read as English ("two"). Numerals not followed by Japanese text (such as 300mm) are still read digit by digit in English. Common combinations of a numeral and a counter were added to the table with their fixed readings.

#### Cantonese

The written text of Chinese-character lyrics does not reveal whether they are sung in Mandarin or Cantonese. When the table contains a Cantonese section and at least 90% of the characters have a Cantonese reading, two alignment plans are built, the same posteriors are aligned once with each, and the plan with the larger value of

$$\frac1N\sum_{l=1}^{N}\ln\max(c_l, 10^{-3})$$

is used, with Mandarin preferred on a tie. Here $c_l$ is the line confidence of Section 5.7 and $N$ the number of lines. Averaging logarithms prevents a few lines with very high scores from deciding the outcome, and the floor of $10^{-3}$ bounds the influence of a single line that does not match at all. The acoustic model runs only once; the additional cost is one further alignment pass.

Cantonese words are matched by the longest entry of up to four characters, and the remaining characters are looked up individually. 明天下雨 is read m i ŋ · tʰ i n · h a · j y, and 行街 ("to go shopping") is read h a ŋ · k a j. Outside the word list, single-reading errors remain; 乐 in 音乐, for instance, is read l ɔ k instead of ŋ ɔ k.

The tests cover small examples of each rule: longest match, suffix readings, particles, the extent of a gloss, numerals, English guesses of different lengths, old tables without a Cantonese section, and rejection of corrupted tables. The accuracy of the readings on real lyrics is known only from the statistics above and from spot checks recorded in the experiment log; there is no automatic test for it.

### 5.5 Whole-song alignment

Code: [`neri_lyricalign_ctc.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_ctc.cpp).

#### Rationale for whole-song decoding

An earlier version first placed each line coarsely and then refined it within a small window around that position. When a line timestamp was wrong, the window contained no correct audio, and refinement could only select the best of several incorrect positions. In the current design the whole song forms a single dynamic program in which line timestamps, missing lines, optional words and interludes are represented as edges and costs of one graph. The total score decides among them, so no early decision can commit the alignment to an error that a later step cannot reverse.

The network output consists mostly of blanks with occasional symbol peaks, a pattern learned from the CTC output of the teacher. Each symbol is therefore represented by one state, and a blank state between consecutive symbols represents sustained notes or pauses. This is the CTC topology: during a long note the path remains in the blank state, and in fast passages it moves directly from one symbol to the next.

#### State chain

The complete lyrics are expanded into a single chain of states. Each line has the following structure.

```mermaid
flowchart LR
  F0((off-lyric<br/>vocal)) --> B0((blank)) --> S1((symbol 1)) --> B1((pause)) --> S2((symbol 2)) --> B2((blank)) --> F1((off-lyric<br/>vocal))
  S1 -.-> S2
  S2 -.-> F1
  F0 == "line skip" ==> F1
```

Dashed edges skip the intervening blank. Following the CTC rule, the blank between two identical adjacent symbols cannot be skipped, since one sung note and two would otherwise be indistinguishable. Lyrics with $N$ symbols and $L$ lines yield $S=1+2N+2L$ states. Between two lines the path must pass through the off-lyric vocal state for at least one frame (20 ms), so two lines sung without a gap are separated by one frame.

```text
function build_chain(lyrics, allow_missing_lines, line_hints):
    add OFF_LYRIC
    for each line:
        F = the state before the line
        if line_hints: register "line entry = first symbol of the line"
        for each symbol k of the line (continuous across word boundaries):
            add BLANK                       # plain blank before the first symbol, PAUSE blank afterwards
            add k; if k differs from the previous symbol, allow skipping the blank just added
            if k is the first non-optional symbol after a group of optional words:
                add shortcut from the state before the optional words to k, cost 16
                # if the optional words open the line and hints exist, the shortcut
                # starts at the opening blank of the line and k pays the line-time cost
        add BLANK
        if the line ends with optional words: add shortcut from the state before them to this BLANK, cost 16
        add OFF_LYRIC                       # the preceding BLANK may be skipped
        if allow_missing_lines: add shortcut F -> this OFF_LYRIC, cost 30 + 4 * symbols_in_line
```

#### Frame scores

The highest log posterior of each frame is subtracted first. Accumulated scores therefore stay small and single precision suffices; since every path subtracts the same quantity in the same frame, the comparison between paths is unaffected:

$$e_t(c) = \ln p_t(c) - \max_{c'}\ln p_t(c')\ \le 0$$

| State | Score |
|---|---|
| Symbols; blanks at line start and line end | $e_t(c)$ |
| Off-lyric vocal state | $-1.0$, i.e. always 1.0 below the most probable symbol |
| In-line pause | $e_t(\text{blank}) - 0.1\thinspace q_t$ |

The off-lyric vocal state absorbs ad-libs, backing vocals and speech in introductions. It does not depend on the content and costs 1.0 per frame. Where the lyrics fit the audio, the correct symbols score close to 0 and are preferred; where they do not, remaining in this state at −1.0 per frame scores higher than forcing a symbol with low posterior.

$q_t=1$ when the blank posterior is at least 0.5 in every frame within 35 frames (0.7 s) on either side, that is, when no new symbol onset is detected in the vicinity. The term was introduced in response to a specific class of error. A line-by-line inspection of the misaligned lines on MUSDB18 showed that in many lines the first words were placed correctly while the remainder was pushed past an interlude, in some cases by 10 to 23 s. With symbol and blank posteriors alone, interrupting a line for several tens of seconds incurs no cost. With this term, the in-line pause cost grows with the length of the pause:

| In-line pause | 2 s | 5 s | 12 s | 30 s |
|---|---|---|---|---|
| Cost (computed, assuming silence throughout) | 3.0 | 18 | 53 | 143 |

The 35 frames at each end lie close to a symbol onset and are not charged, so a 2 s breath costs almost nothing. The blank posterior is also high during sustained notes; because the cost is only 0.1 per frame, a note held for a long time remains a feasible explanation. Gaps between lines are not charged.

#### Recurrence

Let $s$ denote a state, with $\sigma_s=0$ if the preceding state may be skipped and $\sigma_s=\infty$ otherwise; $h_t(s)$ is non-zero only for the first symbol of a line:

$$D_t(s) = \mathrm{score}_t(s) + \max\begin{cases}
D_{t-1}(s)\cr
D_{t-1}(s-1) - h_t(s)\cr
D_{t-1}(s-2) - \sigma_s - h_t(s)\cr
D_{t-1}(u) - \kappa_{u\to s} - h_t(s) & \text{shortcut } u\to s
\end{cases}$$

The path starts in one of the first three states and ends in the best of the last three. Ties are resolved in the order stay, single step, skip; a shortcut is taken only if it scores strictly higher.

There are two kinds of shortcut, one over a group of optional words and one over an entire line (line skip). The line-skip cost $30+4n$ grows with the number of symbols $n$ in the line. A longer line incurs a larger total penalty when it is forced onto audio that does not contain it, so a fixed cost would make long lines easier to skip than short ones.

| Symbols in the line | 4 | 8 | 12 | 20 | 30 | 60 |
|---|---|---|---|---|---|---|
| Line-skip cost | 46 | 62 | 78 | 110 | 150 | 270 |
| Cost per symbol | 11.5 | 7.75 | 6.5 | 5.5 | 5.0 | 4.5 |

The per-symbol cost admits a direct interpretation: a line skip is preferred only when the symbols of the line score on average about 5 below the most probable content of the same interval, which corresponds to a posterior ratio of about 1/150.

#### Soft cost of line timestamps

The soft cost is charged only when the path enters the first symbol of a line. $\tau$ is the line timestamp after offset correction, in frames. When part of the audio may have been cut, each line has two candidate times and the nearer one applies:

$$h_t = \min\left(0.5\cdot\max(\min_j|t-\tau_j|-15,\thinspace0),\ 10\right)$$

| Distance between line start and line timestamp | ≤ 300 ms | 400 ms | 500 ms | 600 ms | ≥ 700 ms |
|---|---|---|---|---|---|
| Cost | 0 | 2.5 | 5 | 7.5 | 10 |

The cap of 10 corresponds to roughly two or three symbols with high posterior. A line timestamp that is wrong by 5 s therefore costs no more than 10, and clearly articulated singing outweighs it; when the singing is indistinct and several positions score similarly, 10 is sufficient to decide among them. When optional words at the start of a line are skipped, the cost is charged at the first sung symbol instead. A path that starts singing at frame 0 is exempt from this cost; the posterior re-placement within a line (Section 5.8) has no such exemption.

#### Parameters and their origin

| Parameter | Value | Origin (experiment log, unpublished) |
|---|---|---|
| Off-lyric vocal state | 1.0 | Values from 0.7 to 2.0 were retested after the pause cost was introduced; results were unchanged or slightly worse |
| Optional-word skip | 16 | 0, 2, 6, 9, 12, 16 and 20 were tested (E34). At 0, softly sung optional words are skipped as well |
| Line skip | $30+4n$ | E42; changing either constant by 10% to 50% changed results by less than 1 percentage point |
| In-line pause | 0.1, 35 frames, 0.5 | Selected on 94 songs of the MUSDB18 training split (E56): correct-display rate 77.8% → 82.0%, display-error rate 14.2% → 10.3%. A wide neighbourhood of values performs similarly, and a mild setting was chosen; from 0.3 upwards, the test sets with line timestamps become 0.4 to 1 percentage point worse |
| Line-timestamp tolerance, slope and cap | 15 frames, 0.5, 10 | Caps of 15, 20 and 40 were tested: a higher cap is better when all line timestamps are correct, but with 8% erroneous line timestamps mixed in, the number of misaligned lines increases |

These constants are defined at the top of [`neri_lyricalign_ctc.h`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_ctc.h) and `neri_lyricalign_ctc.cpp`.

#### Worked example

The following example is computed, not measured, and can be verified by hand. The lyrics consist of one line with two symbols A and B, the audio has 8 frames, and a third symbol C does not occur in the lyrics. The network posteriors are given in the following table.

| Frame | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 |
|---|---|---|---|---|---|---|---|---|
| Blank | .10 | .60 | .15 | .70 | .80 | .20 | .55 | .90 |
| A | .05 | .30 | .75 | .20 | .05 | .05 | .05 | .03 |
| B | .05 | .05 | .05 | .05 | .10 | .70 | .35 | .04 |
| C | .80 | .05 | .05 | .05 | .05 | .05 | .05 | .03 |

Frame 0 contains a vocal sound outside the lyrics, A occupies frames 1 and 2, and B frames 5 and 6. The chain has $1+2\times2+2\times1=7$ states: off-lyric, blank, A, pause, B, blank, off-lyric. For readability, the pause cost is omitted. In frame 2, for instance, $\max p=0.75$, so A scores 0 and the blank scores $\ln(0.15/0.75)=-1.61$. The recurrence yields the following values (two decimals; the optimal path is in bold).

| Frame | Off-lyric | Blank | A | Pause | B | Blank | Off-lyric |
|---|---|---|---|---|---|---|---|
| 0 | **−1.00** | −2.08 | −2.77 | | | | |
| 1 | −2.00 | **−1.00** | −1.69 | −2.77 | −5.26 | | |
| 2 | −3.00 | −2.61 | **−1.00** | −3.30 | −4.40 | −6.87 | −6.26 |
| 3 | −4.00 | −2.61 | −2.25 | **−1.00** | −3.64 | −4.40 | −5.40 |
| 4 | −5.00 | −2.61 | −5.03 | **−1.00** | −3.08 | −3.64 | −4.64 |
| 5 | −6.00 | −3.86 | −5.25 | −2.25 | **−1.00** | −4.33 | −4.08 |
| 6 | −7.00 | −3.86 | −6.26 | −2.25 | −1.45 | **−1.00** | −2.00 |
| 7 | −8.00 | −3.86 | −7.26 | −2.25 | −4.57 | **−1.00** | −2.00 |

The value of B in frame 5 is obtained from three predecessors: staying in B ($-3.08$), a single step from the pause state ($-1.00$) and a skip from A ($-5.03$). The maximum, $-1.00$, plus the score of B in this frame (0) gives $-1.00$. The best of the last three states is the blank at −1.00. Backtracking places A at frame 2 (40 ms) and B at frame 5 (100 ms). Exhaustive enumeration of all paths gives the same maximum score of −1.00. The evidence for A and B is $\ln0.75=-0.288$ and $\ln0.70=-0.357$, so the confidence of the line is $e^{-(0.288+0.357)/2}=0.725$ (Section 5.7).

#### Backtracking and memory

Each cell must record its predecessor, which is one of four cases (stay, single step, skip, shortcut) and fits exactly into 2 bits. The origin of a shortcut need not be stored, because at most one shortcut enters any state.

Taking 1,057 symbols, the average over the lyrics used in this project, and an assumed 40 lines, $S=1+2\times1057+2\times40=2195$. A 240 s song has 12,000 frames, giving 26.34 million cells, each requiring one addition and two or three comparisons. The inner loop is branch-free and can be vectorised by the compiler. The backtracking table occupies 549 bytes per frame, 6.59 MB in total.

The backtracking table is limited to 12 MiB, which in this example holds 22,919 frames (7.6 min). Longer songs are divided into blocks. The forward pass stores $D_t$ only at the beginning of each block; backtracking proceeds from the last block to the first and recomputes each block from its stored scores when it is reached.

```text
function best_path(posteriors, chain):
    B = min(12 MiB / bytes_per_frame, T)                  # frames per block
    for t = 0 … T-1:
        if t > 0 and t mod B == 0: checkpoint D         # start of the next block
        compute D_t; write back-pointers into row t mod B   # overwrites the previous block
    state = best of the last three states; fail if none is reachable
    for t = T-1 … 1:
        if t precedes the current block:
            restore the checkpoint of the previous block; recompute D and its back-pointers
        step back using the back-pointer table
```

Each block is recomputed at most once, so the total computation is less than doubled, and the result is bit-identical to that obtained with a full table. The longest song in the study lasted 14.6 min, with 244 lines and 6,359 symbols. Its full table requires 138 MiB; with 12 blocks, the peak memory increase fell from 157 MB to 25 MB, while the alignment time approximately doubled (Section 8.9). Alignment is abandoned when the number of states multiplied by the number of frames exceeds $2^{30}$; this long song reaches 54% of that limit.

#### Line-start correction

Occasionally a sound in the introduction resembles the first word of a line, and the optimal path places the first word there and the second word several seconds later. When the first word of a line precedes the second by more than 2 s, the first word is searched for again, on its own, within the 0.7 s preceding the second word. The new position is adopted if its confidence is at least 0.005 and at least 0.2 times that of the original position. A position with lower confidence is accepted because an isolated first word two seconds ahead of the rest of its line is itself implausible.

#### Tests

The tests use a synthetic singer: 12 symbols, 0.3 s per word, and network posteriors generated by the test program from known times with added interference. For this section the tests verify the following properties. Without line timestamps, every word lies within 20 ms of its true onset while other voices sing between the lines. After 20 s of audio is cut, the missing lines are skipped as a whole. An erroneous line timestamp does not outweigh the acoustic evidence, whereas the line timestamp decides between two positions with equal posteriors. A line is not stretched across an interlude, while a genuine long pause inside a line is preserved. Optional words at the start, middle and end of a line are skipped when they are not sung. A long song of 170 lines gives the same result with block-wise backtracking as with a full table, and exceeding the size limit returns a failure. Because the synthetic "network" in these tests makes almost no errors, the tests establish only that the rules behave as designed; accuracy on real recordings is reported in Section 8.

### 5.6 Global offset

Code: `voteOffset` in [`neri_lyricalign_song.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_song.cpp).

Downloaded lyrics are frequently early or late as a whole, because they were timed against a different release of the recording. Using such line timestamps directly as hints would pull every line in the wrong direction. The first pass therefore ignores line timestamps and aligns on acoustic evidence alone; the difference between the aligned time and the written time is then computed for each line. When most lines are aligned correctly these differences cluster, whereas misaligned lines deviate independently of one another and scatter widely.

The differences are sorted, and a two-pointer scan finds the densest 500 ms interval, whose median is taken as the offset. The interval must contain at least 5 lines and at least 40% of all lines for the offset to be accepted. No filtering by line confidence precedes this step, because the line alignments of an unrelated song do not reach 40% agreement.

As a worked example, consider the differences of 12 lines in milliseconds: 780, 830, 760, 5200, 810, 900, 790, −3100, 840, 800, 770, 850. The densest interval contains 10 lines with a median of 810 ms. Since 10 lines exceed $\max(5,\ 0.4\times12)$, the offset of 810 ms is accepted, and the two misaligned lines have no influence on it.

When a section of the audio has been cut, the parts before and after the cut have different offsets, and a single value fits only one of them. The estimator therefore enumerates cut points and votes separately on each side.

```text
function estimate_offset(differences, L):
    whole = densest 500 ms group over all lines
    if votes(whole) >= max(5, 0.4 * L): result = (whole, whole)
    need = max(votes(whole) + 4, ceil(1.15 * votes(whole)))    # votes required for two parts
    for cut = 5 … L-5:
        if each side has >= max(5, 0.4 * lines_on_that_side) votes
           and the two offsets differ by >= 2000 ms
           and votes(before) + votes(after) >= need and exceed the best so far:
            result = (offset_before, offset_after)
    return result, or none
```

Suppose, for example, that the first 8 lines lie near −300 ms and the last 6 near −20,300 ms because 20 s were cut in the middle. A single offset receives 8 votes, so a two-part offset requires 12; a cut after line 8 yields $8+6=14$ votes, so −300 ms and −20,290 ms are used. If the last 6 lines were instead at −1,500 ms, the two sides would differ by less than 2,000 ms; a single offset would then be retained, and the last 6 lines would be placed by acoustic evidence.

The thresholds on votes and on line counts prevent chance coincidences from being interpreted as a cut. Lines near the cut may belong to either side, and individual line timestamps may be wrong in any case, so every line receives both candidate times and the soft cost uses the nearer one.

Once an offset has been found, the song is aligned a second time with the corrected line timestamps. If no offset is found, the song is processed as if it had no line timestamps, but with stricter acceptance thresholds (Section 5.7).

The tests apply offsets of −2,700, 0 and 1,900 ms to the synthetic singer, together with ±60 ms of jitter and one line timestamp that is wrong by 5 s, and require the estimated offset to lie within 100 ms of the true value. A further test cuts 20 s and requires both sides to be estimated correctly, and random line timestamps must yield no offset.

### 5.7 Line confidence and display rules

Code: [`neri_lyricalign_song.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_song.cpp).

Dynamic programming returns a path for any input, including lyrics that belong to a different song. The stage described in this section therefore decides which lines are displayed with word-level timing. The complete procedure for one song is given below.

```text
function time_song(P, per_model, lyrics, line_times):
    # P: mean posterior of both models; per_model: each model's own posterior
    # (per_model is empty when only one model is installed)
    draft = align(P, allow_missing_lines, hints = none)
    offset = line_times exist ? estimate_offset(draft) : none
    if offset exists:
        hints = two candidate times per line
        draft = align(P, allow_missing_lines, hints)
    agreed = align each per_model posterior separately with the same rules, compare line starts with draft   # Section 5.10
    if offset exists:
        trusted = judge_by_confidence(draft)
        trusted = check_against_line_times(trusted, agreed)
    else if not lyrics_match_recording(P):
        trusted = none
    else:
        trusted = judge_by_confidence(draft) or compare_with_song_level(draft)
        trusted = trusted and agreed
    remove_out_of_order_lines(trusted)
    reposition_words_in_lines(draft)                                  # Section 5.8
    write start and end times                                          # Section 5.9
```

Line confidence is computed before the posterior re-placement within lines and is not updated afterwards. Section 5.8 therefore changes word times only and never the set of displayed lines.

#### Line confidence

The confidence of a line is the geometric mean, over its symbols, of the highest posterior that each symbol attains within its own frames; optional words are excluded. $T_i$ denotes the frames occupied by symbol $i$ on the best path:

$$c_l=\exp\left(\frac1n\sum_{i=1}^{n}\max\left(-7,\ \max_{t\in T_i}\ln p_t(k_i)\right)\right)$$

The geometric mean is used so that a few symbols without acoustic support lower the score of a line markedly; in an arithmetic mean they would be masked by a few clearly sung symbols. The floor of $-7$ (probability 0.0009) limits the influence of a single word with an incorrect pronunciation. The table gives worked examples (computed, not measured).

| Highest posterior of each symbol | Line confidence |
|---|---|
| 0.9, 0.5, 0.02, 0.6 | 0.271 |
| 0.9, 0.5, 0.00001, 0.6, the third clipped at the floor | 0.125 |
| all four 0.02 | 0.020 |

#### Lyrics–recording match test

Line confidence varies widely between singers and recordings. In an indistinctly sung song, correctly placed lines may reach only 0.03, while in a clearly sung song an arbitrary misaligned line may also reach 0.03. Confidence alone therefore cannot separate wrong lyrics from a difficult recording. An earlier rule based on the share of trusted lines accepted the lyrics of another song in 9 of 120 trials without line times and 14 with line times.

The test requires a control of equal difficulty that is known not to be sung. Reversing the symbol sequence of the entire lyrics yields such a control (the reversed-lyrics control): symbol inventory, symbol count and line lengths are identical, but the order does not correspond to the sung content. Both sequences are aligned with line skips disabled, since otherwise the reversed lyrics could retain a few favourable lines and appear plausible. For each symbol, the highest log posterior within the span of the word to which it belongs is taken, and the mean over all symbols is denoted $R$. The word span is deliberately looser than the per-symbol frames used for line confidence. With the stricter per-symbol frames the score of the reversed lyrics falls further, which makes wrong lyrics easier to accept: the largest ratio for wrong lyrics was 1.90 and the smallest for correct lyrics 1.83, and 20% of wrong songs were accepted. The criterion is

$$R_{\text{forward}}-R_{\text{reversed}}\ \ge\ \ln 1.35=0.300$$

so that the mean symbol posterior of the forward lyrics is at least 1.35 times that of the reversed lyrics. The value 1.35 lies inside the gap observed on the songs used to choose it, where wrong lyrics reached at most 1.28 and correct lyrics at least 1.67.

The test becomes unreliable for very short lyrics. The table reports a simulation with randomly generated songs (8 symbols per line, weak vocal signal); the figures are computed, not measured on recordings.

| Length of lyrics | Pairs | Lowest ratio, correct lyrics | Highest ratio, wrong lyrics | Wrongly accepted |
|---|---|---|---|---|
| 5 lines | 40 | 4.78 | 1.71 | 4 |
| 10 lines | 40 | 7.25 | 1.38 | 1 |
| 20 lines | 24 | 7.58 | 1.09 | 0 |

The real evaluation contains a corresponding case: of 174 mismatched lyrics–recording pairs, 1 was accepted, and those lyrics had only 8 lines.

The test is skipped when a global offset has been found, because agreement of 40% of the lines with the timestamps in the file already establishes that lyrics and recording are related.

#### With an estimated global offset

A line is trusted when at least one of the following conditions holds.

- $c\ge0.08$.
- $0.03\le c<0.08$, within a run of at most 3 such lines that is bounded on both sides by lines with $c\ge0.08$. A line enclosed by two trusted lines cannot lie far from its true position.
- The line lies within 0.4 s of its offset-corrected line timestamp and $c\ge0.015$. The acoustic evidence and the lyrics file are independent sources, so each may be weaker when the two agree.

#### Without an estimated global offset

The reversed-lyrics control is applied first. The first two conditions above remain in force; the third is replaced by a comparison with the song's own level, intended for indistinctly sung songs. In such songs correctly placed lines also have generally low confidence but resemble one another, whereas misaligned lines tend to fall far below the level of the song, to be compressed between their neighbours, or to have an atypical tempo. The resulting conditions are listed in the table.

| Condition | No line times in the lyrics | Line times present, no offset found |
|---|---|---|
| Line confidence at least | max(0.02, 0.4 × song median) | max(0.02, 0.6 × song median) |
| Mean frames per symbol relative to the song's typical value | 0.55 to 2.4 | 0.65 to 2.0 |
| Not compressed by both neighbours at once (gaps of at most 5 frames on both sides) | required | required |

The typical value is the median number of frames per symbol among lines whose confidence is at least the song median. The two columns differ because the consequence of rejection differs. Without line timestamps, a rejected line is still displayed at its aligned position, only without word-level highlighting, so admitting one more misaligned line does not move it further from its true position. With line timestamps, a rejected line reverts to the timestamp in the file, so stronger evidence is required before that timestamp is replaced. On the 58-song held-out set this rule raised the correct-display rate from 87.4% to 89.7%, while the display-error rate rose from 3.06% to 3.41%.

#### Order

Trusted lines must be ordered monotonically in time. The dynamic program guarantees this ordering, but the line-start correction of Section 5.5 can move the first word of a line, so the order is checked again at the end. Lines are scanned from first to last. A line that conflicts with lines already retained is kept, and those lines removed, only if its confidence is not lower than that of every conflicting line; otherwise the line itself is removed.

#### Display mapping

[`LyricAlignment.kt`](../../modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/align/LyricAlignment.kt) merges the alignment result into the lyrics according to the mapping in the table.

| Line status | Lyrics without line times | Lyrics with line times |
|---|---|---|
| Trusted | Word-level display; the line starts at its sung time | Same |
| Not trusted, but placed | Whole-line display at the aligned position | Whole-line display at the written time plus the offset |
| Not placed (absent from the audio, or a credit line) | Distributed evenly between the neighbouring placed lines | Same as left |
| Trusted lines below 10% of all lines | The whole song is displayed unchanged | The whole song is displayed unchanged |

With line timestamps, when the median offset of the three nearest matched lines differs from the global offset by 2 s or more, the local value is used, since that passage most likely belongs to a different segment of an edited recording. Translation and romanisation lines follow their original line and are merged into it when it is displayed word by word. The text of the original lyrics is never modified.

Users frequently configure lyrics to appear slightly early. This lead applies to lines, is limited to 1.5 s, and never moves a line before the previous line has finished, because the focus would otherwise leave a line before its highlight is complete. Individual words are still highlighted at their sung times.

Most parameters were selected on the tuning set. The threshold 0.08 was chosen because no line reaching it in the tuning set was misaligned (source comment). The unit tests verify that a line that is not sung is not trusted; that the lyrics of another song are rejected as a whole; that one misaligned line does not lower the status of the other lines; that very faint singing is rejected as a whole without line times but accepted entirely when matching line times are supplied; that in a song sung indistinctly throughout, with every confidence below 0.08, all correctly placed lines are displayed by comparison with the song's own level while an unsung line is still rejected; and that a line below the song's level is displayed without line times but not when the line times contradict one another.

### 5.8 Posterior re-placement within a line

Code: [`neri_lyricalign_words.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/lyricalign/neri_lyricalign_words.cpp).

The best path represents a single alignment. Under loud accompaniment several alignments have similar probability, and an isolated spike can pull a word away from its true position, displacing the subsequent words as well. Once the position of a line is fixed, a different quantity can be computed: the posterior distribution of each word's start frame, marginalised over all alignments of that line.

Within the range of the line (10 frames before the first word to 25 frames after the last symbol, bounded by the neighbouring lines) a new state chain is built, from which optional words that were not sung are omitted. The weight per frame is $w_t(s)=e^{\mathrm{score}_t(s)}$; when line timestamps exist, entry into the first symbol is additionally multiplied by $e^{-h_t}$. The in-line pause cost is not applied, because the range is already short. The forward and backward recursions sum over all paths that reach and leave a state, respectively:

$$\alpha_t(s)=\bigl[\alpha_{t-1}(s)+A_t(s)\bigr]\thinspace w_t(s),\qquad A_t(s)=\bigl[\alpha_{t-1}(s-1)+\delta_s\thinspace\alpha_{t-1}(s-2)\bigr]\thinspace e^{-h_t(s)}$$

Here $\delta_s=1$ when the preceding state may be skipped. At frame 0 the path may start in any of the first three states, and $A_0(s)$ is set to 1 multiplied by the same discount. Since $A_t(s)$ contains only the mass entering from other states, the posterior probability that word $i$, whose first symbol is state $s_i$, starts exactly at frame $t$ is

$$P_i(t)=\frac{A_t(s_i)\thinspace w_t(s_i)\thinspace\beta_t(s_i)}{\sum_{s}\alpha_t(s)\thinspace\beta_t(s)}$$

At every frame $\alpha$ is normalised to unit sum and $\beta$ to unit maximum to prevent underflow in long products; the normalisation factors cancel between numerator and denominator.

The single frame with the highest $P_i$ is not used, because the probability mass may be spread over a long stretch. Instead, the procedure selects the window of 10 frames on either side of a centre (21 frames, 0.42 s) with the largest sum of $P_i$ and takes the median position of the probability mass inside that window.

```text
function reposition_words_in_lines(posteriors, lyrics, hints, spans):
    for each line placed in the audio:
        begin = first word - 10 frames, not before the last word of the previous line
        end   = last symbol + 1 + 25 frames, not after the first word of the next line
        if frames × states > 2^19: keep the line unchanged; continue
        compute P_i(t); if no path is feasible: keep the line unchanged; continue
        for each word: median of P_i inside its densest 21-frame window
        forward pass: each word starts at least 1 frame after the previous word
        backward pass: push the words back inside the range
        update the start frames; the last symbol never precedes the start frame
```

Worked example (computed, not measured): a line of two symbols A and B spans 45 frames. A has posterior 0.9 in frames 3 and 4. B has an isolated spike of 0.34 in frame 8, 0.30 in every frame from 25 to 34, and 0.02 elsewhere. The best path, which follows a single alignment, selects the spike at frame 8. Summed over all paths, the probability that B starts at frame 8 is only 0.064, whereas the probability that it starts between frames 25 and 34 totals 0.857; the selected position is frame 29 (580 ms). A remains at frame 3.

Section 8.4 reports the effect on the real test sets; the gain increases with the level of the accompaniment. Four unit tests verify that a word sung faintly over 10 frames in one place, with a single slightly stronger frame elsewhere, is placed on the 10 frames; that an indistinct final word is not captured by the same sound at the start of the next line 0.3 s later; that when the same sound is sung twice and the second occurrence is indistinct, the two words are not both assigned to the first occurrence; and that when the first word of a line is later repeated more clearly, the line timestamp keeps it in place, whereas without line timestamps it moves to the clearer occurrence. The branch for lines that exceed the state limit is not tested.

### 5.9 Word end times

The dynamic program yields the start of each word. The end cannot be taken as the position of the last symbol, because CTC-style output produces a brief peak at the onset of a sound, and the frames of a sustained note are dominated by blank.

The models of versions 1 and 2 provide no further information. A word therefore remains highlighted for 300 ms after its last symbol, without crossing the next word or line; on a note held for 3 s, the highlight stops after 0.3 s.

The version 3 models output the voicing logit $v_t$ of Section 5.2, which is accumulated from the word onset $a$:

$$V(t)=\sum_{j=a}^{t} v_j$$

$V(t)$ is the cumulative evidence for "voiced up to frame $t$" relative to "unvoiced". Among all partitions into a voiced part followed by an unvoiced part, the one split at the maximum of $V$ has the highest total score, so the maximum marks the end of singing.

```text
function end_frame(v, first, last, next):
    # first, last: frames of the word's first and last symbol; next: start of the next word
    total = best = 0;  end = first
    for frame = first … next-1, until best - total > 20:
        total += v[frame]
        if total > best or frame == last:      # extend at least to the word's own last symbol
            best = total;  end = frame + 1
    if next - end < 5: return next              # gaps this small are not visible; close them
    return end
```

Accumulation prevents brief dips from truncating a sustained note; the scan stops only when the cumulative sum falls more than 20 below its maximum. The condition "at least up to the last symbol" takes effect only if no such drop has occurred before that frame. The last symbol is occasionally aligned to an unrelated sound several seconds later; by then the scan has already stopped, and the word is not extended.

Worked example (computed, not measured): $v=3,4,4,3,-1,-1,2,3,3,-2,-3,-3,\dots$ accumulates to 3, 7, 11, 14, 13, 12, 14, 17, 20, 18, 15, 12… The maximum of 20 is reached at frame 8, so the word ends 9 frames (180 ms) after its onset; the brief dip at frames 4 and 5 does not truncate it. The sum subsequently falls below 0, the drop exceeds 20, and the scan stops.

When both models provide the column, their $v_t$ are averaged. Optional words that were not sung are highlighted after the preceding word for at most 300 ms; optional words at the start of a line are highlighted together with the first sung word.

The unit tests verify the 300 ms rule when the column is absent; that a sustained note is highlighted until singing stops; that a last symbol aligned far away does not extend the word; that a word does not cross into the next line; and that lines out of order do not act as an upper bound.

### 5.10 Cross-model agreement check

The confidence that a model assigns to its own alignment has a systematic blind spot: misaligned lines often receive high confidence as well, and Section 9.3 records six unsuccessful attempts to correct this. A second model trained on different data rarely makes the same error at the same position, so its independent alignment is more informative than any self-assessed score. Version 3 therefore ships two models of identical architecture, `nla-t-v3` and `nla-c-v3`. The second model was initialised from the weights of the first (`nla-t-v2`) and trained further on different data (Section 5.12), so the two are not independent in origin; Section 8.4 measures how often their errors coincide. Each model runs one inference pass over the whole recording, and both share a single mel spectrogram.

Placement uses the arithmetic mean of the two posteriors:

$$\bar p_t(c)=\tfrac12\bigl(p^{(1)}_t(c)+p^{(2)}_t(c)\bigr)$$

The arithmetic mean prevents a symbol with a high posterior in one model and a low posterior in the other from being suppressed: 0.9 and 0.01 average to 0.455, whereas their geometric mean is only 0.095. Because posteriors are stored as $-\ln p$, the code does not convert them back but looks up a correction indexed by the difference between the two values. In the log domain the mean lies $-\ln\frac{1+e^{-\Delta}}2$ below the larger of the two, where $\Delta$ is the difference of the two log posteriors; for $\Delta$ above 10 the correction is $\ln2$.

The agreement check uses the separate alignment of each model. Each model is aligned on its own with the same rules, including the same offset and hints. The models agree on a line when, in both separate alignments, the first non-optional word of the line starts within 1 s of its position in the averaged alignment. A model that treats the line as absent from the audio counts as disagreeing.

| Case | Models agree | Models disagree |
|---|---|---|
| No usable line times | Judged as in Section 5.7 | No word-level display |
| Line times, placed within 0.4 s | Confidence threshold lowered to 0.005 | Threshold remains 0.015 |
| Line times, placed further away | Judged as in Section 5.7 | No word-level display |

The second row is more permissive because three concordant sources of evidence then point to the same position. The third row is stricter because a placement far from the timestamp amounts to declaring the lyrics file wrong.

Without line timestamps the rule also rejects some correctly placed lines, so fewer lines are displayed on test sets with very loud accompaniment (Section 8.4). The rule further doubles the network computation and the memory for posteriors, and adds about 2.3 MB to the download. The alignment itself increases only from 27 ms to 52 ms (Mac, mean song length 217 s).

Unit tests with two synthetic models verify that a line confidently misaligned by one model is displayed when that model is used alone (confidence above 0.9) but not when both models are used, independently of their order; that a line supported by only one model is not displayed; that opening optional words detected by only one model do not count as disagreement; that an erroneous line timestamp is overridden only when both models place the line elsewhere; that a line too weak to reach 0.015 on its own is still displayed when both models place it at the same position; and that nothing is trusted when both models are given the wrong song. The errors of the synthetic models are constructed by hand; the degree to which the errors of the real models are independent can only be assessed from Section 8.4.

### 5.11 Measuring the global offset of lyrics

Code: [`LyricShift.kt`](../../modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/align/LyricShift.kt).

This is a separate user-facing function. When lyrics carry their own word-level timing but are shifted early or late as a whole, one inference pass over the recording yields the offset value to enter. The vote of Section 5.6 serves line placement and tolerates a spread of 500 ms. The value reported here is directly audible to the user, must be accurate to a few tens of milliseconds, and must be withheld when no single value fits the entire song.

Each trusted line contributes the median of "sung time minus written time". When word times exist the comparison is made word by word, only between units that start at the same character and excluding optional words that were not sung. The result is the median of the densest 500 ms interval over these line values. No result is reported in the following cases.

- Fewer than 3 lines are trusted, or the trusted lines do not span at least half of all lines. When only the opening lines are reliably aligned, the offset of the remainder is unknown.
- Fewer than 60% of the lines fall inside the interval.
- The remaining lines form a second cluster with more than 1 line and at least 15% of all lines, which indicates that the lyrics are broken in the middle.
- For some split point, the medians of the two parts differ by at least 200 ms and by more than $7.4\thinspace m\sqrt{1/n_1+1/n_2}$.

The last condition detects small breaks and gradually accumulating drift. It is evaluated on the lines inside the interval, and each side of a split must contain at least $\max(3,\lceil 0.15\thinspace n\rceil)$ of these $n$ lines. $n_1$ and $n_2$ are the numbers of lines on the two sides, and $m$ is the median absolute deviation of each line from the median of its own side. If the errors are approximately normal with standard deviation $\sigma$, then $m\approx\sigma/1.483$, and the standard error of the median of $n$ values is about $1.253\thinspace\sigma/\sqrt n$. The standard error of the difference of two medians is therefore $1.253\times1.483\thinspace m\sqrt{1/n_1+1/n_2}$, and 4 times this value gives the factor $4\times1.253\times1.483=7.43\approx7.4$.

| Lines on the two sides | $m$ | $7.4\thinspace m\sqrt{1/n_1+1/n_2}$ | Effective threshold |
|---|---|---|---|
| 20 and 20 | 30 ms | 70 ms | 200 ms |
| 20 and 20 | 100 ms | 234 ms | 234 ms |
| 10 and 30 | 60 ms | 162 ms | 200 ms |

Every admissible split point is tested, which increases the probability of a false alarm. The factor of 4 standard errors provides a margin for this, but no formal correction for multiple comparisons is applied. The measured error is reported in Section 8.8.

### 5.12 Training

The training, export and evaluation scripts are public in the repository neri-lyric-alignment [22], and this section describes training on the basis of those scripts and of the original experiment log. The original log is unpublished; the file `docs/experiments.md` in that repository is a digest of it that retains the E×× numbering.

The training recipes of the repository map onto the training rounds of this article as follows. Recipe `t3` is round three and produced `nla-t-v1`. Recipe `t8` is round five and produced `nla-t-v2`, whose weights are also those of `nla-t-v3`. Recipe `t13` is round ten and produced `nla-c-v3`. Recipes `t6` and `t9` are the candidate models of rounds four and six; neither was adopted, and both serve only as the reference models for the consistency term described below. The repository file `docs/training.md` lists the data pack, the number of steps and the training time of each recipe. Throughput is limited by the data-loading processes rather than by the GPU: a batch of 64 windows of 20 s occupies only 2 to 3 GB of GPU memory.

#### Rationale for a teacher

Training a network to operate directly on the mixture requires a large number of songs with accompaniment for which the timing of every phone is known. Phone-level annotations exist only for studio a cappella recordings with few singers. Round one used a single dataset with seven singers; the validation loss stopped decreasing at step 6,000, and the mean error on 14 JamendoLyrics songs was 3.017 s. Commercial songs are plentiful but carry no such annotations.

The approach adopted is distillation. Vocals are separated from real songs offline, the much larger teacher ZIPA (64 million parameters) produces frame-wise phone posteriors from the clean vocals, and the student receives the mixture of the same excerpt and is trained to reproduce those posteriors. Source separation is therefore needed once, at training time, and never on the phone. With distillation added in round two, the mean error fell to 0.346 s. The models of the two rounds are of similar size, but the data and the number of steps also changed, so the whole improvement cannot be attributed to distillation.

The teacher supplies distributions rather than labels. Converting them into frame-wise hard labels was tested: against hand annotations, only about half of the frames agreed. The onset at which the teacher emits a symbol is accurate, whereas the extent over which the symbol is held is not, and the student is therefore trained on the full distribution.

#### Sample synthesis

Each training sample covers 20 s and is synthesised on the fly, so that no two presentations are identical. The procedure is given below; the augmentation parameters follow in the table.

```text
function make_sample():
    choose an a cappella source or a real song according to the configured shares
    a cappella: choose a language, then a singer with probability proportional to sqrt(phrase count)
                place the singer's phrases with random gaps (75%: exponential, mean 0.4 s; otherwise 1 to 8 s)
                with probability 0.5, start in the middle of a phrase
    real song: take an excerpt of separated vocals; keep its own accompaniment with probability 0.7,
               otherwise use a random accompaniment
    change the playback speed (pitch changes with it)
    apply vocal effects: reverberation and the effects listed in the table below
    mix vocals and accompaniment at a random level difference
    set the overall level to -20 ± 4 dB, then normalise as in Section 5.1
    apply a random equaliser and masking to the mel spectrogram
```

| Augmentation | Values |
|---|---|
| Speed | 30% of samples unchanged; the rest log-uniform between 0.84 and 1.19; after fast vocals were added, a further 7% between 1.19 and 1.38 and 3% between 0.72 and 0.84 |
| Vocal level above accompaniment | Normal distribution, mean +1 dB, standard deviation 6 dB, clipped to −9 to 18 dB; 8% of samples have no accompaniment |
| Random equaliser and masking | Equaliser standard deviation 0.25; up to two frequency masks of at most 12 bands each; up to two time masks of at most 20 frames each |
| Slurred singing (from v2) | Vocal spectrum smeared in time by 12 to 64 ms, vowels moved towards a neutral vowel, high frequencies attenuated, consonants weakened |
| Vocal effects (from v2) | Robot voice 6%, voice doubling 10%, clipping 10%, band limiting 12%, echo 18%, sidechain compression 10% |

Singers are sampled in proportion to the square root of their phrase count so that singers with few phrases are not dominated by those with many (comment in the training script).

The validation set holds out 6% of songs, selected by a hash of the song title, so that all versions of a song fall on the same side of the split. Two M4Singer singers are excluded from training entirely.

#### Losses

$$L = L_{\text{phoneme}} + 0.5\thinspace L_{\text{onset}} + \lambda_{\text{kd}}L_{\text{teacher}} + \lambda_{\text{keep}}L_{\text{keep}}$$

$L_{\text{phoneme}}$ is the frame-wise cross entropy of the phoneme head with label smoothing 0.03, computed only on frames with reliable annotations. $L_{\text{onset}}$ is the binary cross entropy of the word-onset score; since onsets are rare, positive frames receive weight 4. These two terms provide the supervision of onset and offset positions.

$L_{\text{teacher}}$ is the cross entropy of the symbol head against the teacher's frame-wise posteriors $p$, $-\frac{\sum_t w_t\sum_c p_t(c)\ln\hat p_t(c)}{\sum_t w_t}$. Only the teacher's 4 most probable symbols per frame are stored, and they are renormalised before use. The frame weight is $w_t=1+3(1-p_t(\text{blank}))$. About eighty percent of frames are blank, and without this weighting a network that predicts blank everywhere would already attain a low loss.

$L_{\text{keep}}$ is used when training continues from an existing model. It is the KL divergence between the frame-wise distributions of the student and of the earlier model, with the same frame weights. The earlier model receives the same mixture without effects while the student receives it with effects, so that the student acquires robustness to the effects without losing its previous behaviour. When several earlier models serve as references, their log-probabilities are averaged and renormalised.

The symbol head is trained **without a CTC loss**. CTC constrains only the order of symbols within an utterance and is indifferent to where the spikes are placed, which in practice tend to occur late. Frame-wise imitation of the teacher's posterior transfers the teacher's onset timing to the student; the CTC topology is used only at inference, for alignment.

Later rounds introduced three further measures, all of which were used for the second model. First, frames annotated only as voiced become usable: for the label "not silence" the loss is $-\ln(1-p_{\text{silence}})$. The term is applied only if the same excerpt also carries silence annotations, since otherwise the network learns that singing is always present; this restriction was introduced after the failure of round seven. Second, for songs with known lyrics that the teacher frequently mistranscribes (Cantonese, real Japanese songs), the teacher's output is first constrained to the symbol sequence of the lyrics with the forward–backward algorithm and only then used as the target. Third, an auxiliary head on block 4 predicts the mel spectrogram of the vocals without accompaniment (smooth L1 loss, weight 0.2). It forces the early layers to separate the vocals from the accompaniment and is removed at export.

#### The three published sets of weights

The weights of `nla-t-v3` are identical to those of `nla-t-v2`; the export adds only the voicing column. Three sets of weights are therefore public:

| | `nla-t-v1` | `nla-t-v2`, also `nla-t-v3` | `nla-c-v3` (second model) |
|---|---|---|---|
| Training round | Three | Five | Ten |
| Initialisation | Random | `nla-t-v1` | `nla-t-v2` |
| Steps / batch size | 40,000 / 64 | 16,000 / 64 | 36,000 / 64 |
| Peak learning rate | $2\times10^{-3}$ | $5\times10^{-4}$ | $5\times10^{-4}$ |
| Share of real songs | 50% | 60% | 65% |
| $\lambda_{\text{kd}}$ / $\lambda_{\text{keep}}$ | 1.0 / 0 | 0.5 / 1.0 | 0.2 / 1.5 |
| Reference models for $L_{\text{keep}}$ | None | Average of `nla-t-v1` and an unadopted candidate of round four | Average of `nla-t-v2` and an unadopted candidate of round six, each receiving both the mixture and the vocals |
| Samples with effects / of these with simulated slurring | None | 60% / 50% | 60% / 40% |
| Samples with accompaniment 4 to 12 dB above the vocals | None | None | 30% |
| Training time | about 50 min | about 67 min (trained concurrently with another candidate) | 2 h 38 min (GPU shared with another training job) |

Common settings: AdamW with $\beta=(0.9,0.98)$, weight decay 0.02, 1,000 warm-up steps followed by cosine decay to 2%, dropout 0.1, gradient clipping at 1.0, bfloat16, and an exponential moving average of the weights, which is the saved checkpoint. All runs used one RTX 5070 Ti (16 GB), in some cases shared with other jobs (Section 7.3).

#### Round ten: the second model

Earlier rounds had produced a candidate second model, and the rules of Section 5.10 were designed with it. That candidate was not published because the terms of use of part of its training data were unsuitable. A candidate from round six was first tested as a substitute. Without line times it reduced the number of wrongly displayed lines from 509 to 366, but it brought no benefit for Cantonese and was weak under loud accompaniment, a condition absent from its training data. A new model was therefore trained on data with suitable terms.

The training data are those of rounds seven to nine without the unsuitable sources, with two additions. The first is English a cappella singing: the English part of CSD, one professional female singer, 50 songs in two keys each, segmented into 1,374 phrases with 2.07 h and 14,378 syllables. A check against the teacher found the annotations of 98.1% of the phrases usable; 1,171 phrases are used for training and 203 for validation. The dataset does not document its phonetic notation. An initial mapping inferred from the spelling assigned one vowel incorrectly, which would have produced 808 wrong training targets; the error was detected by a word-by-word comparison with the lyrics and corrected before training. The second addition is loud accompaniment: 1,202 FMA tracks tagged as rock (47 h), of which the 585 louder tracks are sampled at twice the rate, together with the MUSDB18 training part.

Among complete songs, RWC, songs generated with ACE-Step and MUSDB18 each account for 12%. The acceptance criteria were fixed before training began. The reference is the public version 2, evaluated with the same app code on the eight test sets (8,629 lines):

| Criterion | Requirement | Version 2 | Version 3, two models | Result |
|---|---|---|---|---|
| Wrongly displayed lines, no line times | ≤ 330 | 509 | 290 | Passed |
| Wrongly displayed lines, with line times | ≤ 94 | 94 | 77 | Passed |
| Correct-display rate, without / with line times | neither lower by more than 0.5 | 76.4 / 88.2% | 76.3 / 89.9% | Passed |
| Words within 0.3 s, without / with line times | both higher by at least 1.0, no set lower | 83.9 / 86.6% | 85.5 / 87.8% | Passed |
| Cantonese words within 0.3 s, without / with line times | ≥ 94.0 | 90.5 / 92.2% | 95.5 / 96.3% | Passed |
| Mandarin words within 0.3 s, without / with line times; wrongly displayed lines | not lower by more than 0.2; no increase | 97.8 / 98.2%; 14 / 2 | 98.0 / 98.4%; 8 / 1 | Passed |
| 41,935 lines with wrong or missing lyrics, wrongly displayed lines, without / with line times | no increase | 1,462 / 753 | 787 / 601 | Passed |
| Second model alone: English real-song line ends within 0.3 s; pause recall | at most 3 lower; at most 5 lower | 95.5%; 89.0% | 94.0%; 86.3% | Passed |

A gap to the unpublished earlier candidate remains, chiefly on English songs with very loud accompaniment. Over the three loud-accompaniment test sets, words within 0.3 s reach 82.4% against 83.2% without line times and 85.7% against 86.3% with line times (version 2: 79.7% and 83.5%), and the intervals obtained by resampling songs exclude 0. Version 3 retains about nine tenths of the earlier candidate's reduction in wrongly displayed lines (219 against 243 without line times). The separate contributions of the English a cappella data and of the real-band accompaniment were not measured. These test sets have been used many times, so the result is optimistic.

#### Two engineering issues in training and export

Sample synthesis was first implemented in PyTorch. Each of the 12 data-loading processes loaded its own copy of PyTorch, 16 GB in total; the system paged continuously, and throughput fell from 8.9 to 1.3 steps per second. After synthesis was rewritten without PyTorch, the data were moved to shared memory and the number of processes was reduced to 5, throughput was 10.4 steps per second.

The first exported model produced entirely wrong output, while the export check reported that 91% of frames had the same top-ranked symbol as PyTorch. About 80% of frames are blank, so a model that outputs blank everywhere already agrees on eight frames in ten. The fault was an input tensor stored in non-contiguous memory. Since then the check compares only frames in which a symbol is emitted and requires agreement on at least 95% of them. For the 8-bit file of the second model of version 3, 99.16% of these frames agree with PyTorch.

### 5.13 Export and runtime

On the phone the models run on ExecuTorch 1.5.1 [18] with the XNNPACK backend. According to the public repository, the export uses executorch 1.6.0 and torchao 0.18.0, and with these versions the released checkpoints yield the published files byte for byte [22]. Linear layers use per-channel 8-bit weights with dynamically quantised activations; convolutions remain in floating point. Linear layers hold 95.0% of the parameters, so quantising only these layers achieves most of the attainable compression. Dynamic quantisation derives the scale from the actual activation range at each inference and requires no calibration data.

| File | Size | Input | Output |
|---|---|---|---|
| `nla-t-v2.pte` | 2,317,560 bytes | `[1, 80, 2000]` | `[1, 1000, 127]` |
| `nla-t-v3.pte` | 2,335,712 bytes | same | `[1, 1000, 128]`, column 128 is $v_t$ |
| `nla-c-v3.pte` | 2,335,712 bytes | same | same |

Column 128 is derived from the phoneme head: the voicing logit $v_t$ of Section 5.2 is computed inside the graph and appended to the symbol scores. The symbol head and the phoneme head are merged into a single linear layer, because separate layers quantise the same input twice and split the graph into two partitions. In a check on two songs with the first model, the first 127 columns are identical to those of the version 2 file; $v_t$ differs from the floating-point model by at most 0.17, and its sign agrees in 99.95% and 99.87% of the frames of the two songs.

XNNPACK delegates only the operators it supports; an unsupported operator splits the graph, and every transition between partitions copies data. Rewriting `matmul` in the attention as `bmm` and `chunk` as slicing reduced the graph from 83 partitions to 1. Weights and algorithm are unchanged, the output is bit-identical, and the time per window fell from 15.3–16.2 ms to 12.6–13.1 ms. Relative to floating point, the 8-bit model yields identical word times for 96.7% of words and differences of 0.1 s or more for 0.96%.

The native ExecuTorch library is not part of the APK, which contains only the Java interface; it is downloaded on demand (Section 5.14) and shared with karaoke vocal separation. The stock `libexecutorch.so` of ExecuTorch 1.5.1 from Maven Central executes an unguarded LSE atomic instruction (`ldaddal`), which raises SIGILL on ARM64 processors without the Large System Extensions ([#1046](https://github.com/cwuom/NeriPlayer/issues/1046)). [#1052](https://github.com/cwuom/NeriPlayer/pull/1052), merged on 2026-12-21, therefore added an ARM64 compatibility runtime, `nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip`. Its `libexecutorch.so` is built from v1.5.1 with an upstream fix ([pytorch/executorch#25302](https://github.com/pytorch/executorch/pull/25302)) using NDK r28c, with the LLM extensions and the SME and SME2 kernels of XNNPACK disabled. The app selects this runtime when the CPU features in `/proc/cpuinfo` cannot be read, when any reported core lacks `atomics`, or when a core reports `sme2` without `sme`, a combination observed on virtual CPUs that can trap inside XNNPACK. Models and rules are the same for both runtimes. According to the PR, the trap was reproduced under QEMU emulating a Cortex-A53 with `HWCAP_ATOMICS=0`, and with the compatibility library both lyric-alignment models ran to completion; no physical handset without LSE was tested, and the speed of alignment on such processors has not been measured.

### 5.14 Behaviour in the app

#### Download and installation

The feature is disabled by default. When it is enabled, the app downloads the manifest, the models, the pronunciation table and the runtime archive from the release page, or imports them from an offline package. Models, pronunciation table and runtime archive are verified against the SHA-256 values in the manifest, and imported files are identified by their SHA-256 as well; the native libraries extracted from the runtime archive are additionally verified against SHA-256 values built into the app before they are loaded. The manifest also records its schema version, the number of symbols, and whether $v_t$ and a second model are present. When it encounters a newer schema version, the app asks for an app update instead of attempting to interpret the file. The manifest distinguishes a "standard" and a "light" tier; as of 2026-12-21 both point to `nla-t-v3.pte`.

The ARM64 compatibility runtime (Section 5.13) is published only as an asset of the release `vocal-separation-v3` and is shared by karaoke and lyric alignment. On devices that meet the selection conditions, the installer fetches this archive from the karaoke release even though the lyric-alignment manifest is unchanged and lists only the standard runtime. The archive and its library hashes are pinned in the app, and the runtime is stored in a separate directory (`arm64-v8a-baseline`), so that the standard runtime and the model files remain untouched. For offline import on such devices, the compatibility ZIP has to be selected together with the lyric-alignment package. The manifests and model files of `lyric-alignment-v1` and `lyric-alignment-v3` were not changed by #1052.

The app does not check for newer models. A device on which version 2 is installed continues to use it until the models are deleted and the feature is enabled again. It then downloads version 3, about 9 MB (version 2: about 7 MB), and on the phone measured a song takes about 1.5 times as long to process (Section 8.9). App versions released before #1051 download from `lyric-alignment-v1`, which is why that release is retained.

#### Triggering and scheduling

[`LyricAligner.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lyrics/align/LyricAligner.kt) computes only while a consumer of the result is visible: the playback page, floating lyrics, system-level lyrics, or an offset measurement started by the user. The computation is cancelled when no consumer remains. Across the app only one song is processed at a time; the inference thread pool is shared with karaoke vocal separation, and separation during playback takes precedence.

```text
loop while a consumer is visible:
    playing = audio identity of the current song; if unavailable, retry after 1 s
    key = hash(audio identity, lyric fingerprint, model version, rule revision)
    if the store contains key: publish the stored result and stop
    if the audio is not fully cached:
        on the first encounter, wait one round (1 s) so that quickly skipped songs cause no download
        otherwise, on an unmetered network, fetch a temporary lowest-quality copy:
            songs up to 15 min, files below 40 MB, written to a temporary directory,
            deleted after inference, never added to the playback cache
            abort if the network becomes metered
        if no copy can be obtained: wait until the cache is complete
    wait for a turn; if another consumer has just finished the same song, reuse that result
    build the alignment plan; no readable line -> "Only Chinese, English and Japanese lyrics are supported"
    decode while running inference (Section 5.3), reporting progress; if the decoder is busy, retry after 10 s
    align, store and publish the result
    keep the posteriors in memory for 120 s so that other lyrics can be aligned without new inference
if the audio cannot be read: record the failure and do not retry until the record is released
```

The store is keyed by audio, lyric text and timestamps, model version and rule revision, so a change of lyrics, audio or rules triggers a new computation. It holds up to 2,000 songs and is trimmed to 1,800 when the limit is exceeded; deleting the models also deletes the stored results.

#### User-facing states

| State | Text on screen |
|---|---|
| Song not ready | Starts once the song has loaded |
| Opening the audio | Loading the song, with an indeterminate progress bar |
| Inference running | A progress text with N% |
| Done | N of M lines matched |
| Lyrics do not match the recording | A message that the lyrics do not match the song and remain unchanged |
| No supported language | A message that only Chinese, English and Japanese lyrics are supported |
| Audio cannot be read | A message that the audio could not be read and the lyrics remain unchanged |
| Lyrics carry their own word times | A message stating this, with a button to recalibrate against the vocals; after recalibration the original times can be restored |

Offset measurement has one additional state: when different parts of the lyrics are offset by different amounts and no single value fits, the message states that nothing was changed.

#### Tests

[`LyricAlignerTest.kt`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/lyrics/align/LyricAlignerTest.kt) verifies scheduling with synthetic audio and a mock engine: termination when no consumer is visible, one song at a time, no inference on a store hit, no download on metered networks, retries while the decoder is busy, no repeated inference after a change of lyrics source, no repeated attempts after a read failure, and one pass per model. [`LyricAlignInstallerTest.kt`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/lyrics/align/assets/LyricAlignInstallerTest.kt) covers hash mismatches, interrupted downloads, offline packages, old and new manifests, and, since #1052, an ARM64 device without LSE that obtains the shared compatibility runtime from the karaoke release while the lyric-alignment manifest is unchanged. The interface texts have separate tests. Real download servers, decoding speed and device temperature are outside the scope of the automated tests.

## 6. Data

### 6.1 Training data (public models)

The following table lists the training data shared by both models.

| Data | Use | Amount | Licence |
|---|---|---|---|
| GTSinger [10] | A cappella in Chinese, English and Japanese, 7 singers | 16.6 / 13.1 / 6.4 h | CC BY-NC-SA 4.0 |
| M4Singer [11] | A cappella in Chinese, 2 singers held out from training | 29.7 h | CC BY-NC-SA 4.0 |
| Free Music Archive [12] | Backing tracks and real songs | 30 s clips of 8,289 tracks; from v2 onward also longer parts of 4,082 of them, 7,803 segments, 160.1 h, of which 125.3 h contain vocals | Only CC0, public domain and CC BY |
| Fast vocals (derived from the first two, from v2 onward) | Chinese, English, Japanese | 43,393 clips, 35.1 h (23.5 / 8.0 / 3.6 h) | As the sources |
| ZIPA-CR small, 64 million parameters [3] | Teacher output | Frame-wise soft labels for the vocals above | CC BY 4.0 |
| Mel-Band RoFormer Duality | Separation of the vocals of real songs before training, as teacher input | Run only during data preparation | Apache-2.0 |

The following table lists the data used only by the second model, `nla-c-v3`.

| Data | Use | Licence |
|---|---|---|
| RWC Popular Music with its annotations [20] | 100 real songs, 80 Japanese and 20 English, with hand-labelled vocal onsets and offsets; 20 held out for evaluation only | CC BY-NC 4.0 |
| 御丹宮くるみ歌声データベース, DB制作:おふとんP | Japanese a cappella | Each under its own terms |
| Common Voice Cantonese, 張悅楷講古 | Cantonese speech, 70% converted into singing | CC0 |
| words.hk pronunciation recordings | Same as above | CC BY 4.0 |
| English part of CSD [21] | English a cappella | CC BY-NC-SA 4.0 |
| 722 songs generated with ACE-Step 1.5, lyrics written by the language model GPT-6.3 Astra | Whole songs with lyrics | Generator under MIT |
| 88 tracks of the MUSDB18 training part, with the lyrics extension [13][15] | Real English songs and loud backing | Non-commercial use only |
| Lem singing corpus by wik_wav, 2.7 h of English | English a cappella | CC BY 4.0 |

Because several of these sources require non-commercial use and share-alike terms, both models are distributed under CC BY-NC-SA 4.0. FMA tracks under share-alike, non-commercial or no-derivatives terms were excluded. The release page lists the FMA and MUSDB18 tracks (`nla-v3-training-data.csv`, 8,289 + 88 tracks), and the attribution for each source is given in `nla-NOTICE.txt` on the same page.

No Cantonese singing data was available to the project. Cantonese training samples are derived from speech, 70% of which is converted into singing: the WORLD vocoder rewrites the pitch and duration of each syllable to follow a melody while preserving timbre and articulation. After conversion, syllable onsets differ from the positions recorded during conversion by a median of 0.008 s, and 96.4% lie within 0.1 s. Such samples cannot represent the sustained notes and liaison of real singers.

#### Verification of hand labels

The hand labels of the a cappella data were first verified by re-aligning them with ZIPA. The labels of a phrase are used only if at least 70% of its words lie within 0.25 s of the labels; the remaining phrases are trained on the teacher alone. The pass rates per dataset are given below.

| Data | Share that passed |
|---|---|
| GTSinger Chinese / English / Japanese | 100.0% / 97.7% / 65.3% |
| M4Singer | 98.9% |

GTSinger Japanese has a further problem: pitch is still detected in 40.0% of the time labelled as unvoiced, mostly sustained notes labelled as breaths; the corresponding figure for M4Singer is 3.2%. `nla-t-v1` and `nla-t-v2` were trained on the labels before correction, the second model on the corrected labels.

### 6.2 Evaluation data

| Name | Content | Labels | Role |
|---|---|---|---|
| Tuning set, 40 songs | 6 English songs of JamendoLyrics, 3 songs from the author's own library (not redistributable), 31 songs synthesised from held-out material | By hand | Selection of thresholds and rules |
| Held-out set, 58 songs | 14 English songs of JamendoLyrics, 29 songs by the two held-out M4Singer singers, 15 songs with changed singing style and backing | By hand | Acceptance of rules and models. The last 15 are other versions of songs in the tuning set; only 3 of the 58 are Japanese |
| JamendoLyrics English, 20 songs [17] | The 6 and the 14 above combined | By hand, per word | Comparison with published systems |
| MUSDB18 test part, 45 songs [13][14][15] | Real English songs, additionally with the backing raised by 3, 6 and 9 dB | By hand, per word | Genres and loud backing |
| Simulated slurring, 20 songs | Light and heavy signal processing | Inherited from the originals | Slurred singing |
| The eight test sets, 8,629 lines | The 58 songs unchanged, 44 of them with the vocals lowered by 8 and 11 dB, heavy slurring, and the MUSDB18 test part unchanged and with the backing raised by 3, 6 and 9 dB | By hand | Major changes and regression checks before a release |
| Cantonese, 465 lines | 26 songs, speech converted into singing | Recorded during conversion | The only Cantonese test set |
| Japanese, 57 songs | The author's own library (not redistributable) | See Section 8.6 | Japanese |

The MUSDB18 training part was used to train the second model and to select the in-line pause cost; the test part is used only for evaluation, and the two parts share no songs.

## 7. Experimental setup

### 7.1 Measures

| Measure | Definition |
|---|---|
| Mean and median error | Mean and median of the absolute difference between the onset of each word (each character in Chinese and Japanese) and its label |
| Words within 0.3 s, within 0.1 s | Share of words whose error does not exceed the given value |
| Line misplacement rate | Share of lines whose onset deviates by more than 1 s |
| Correct-display rate | Among lines that have a correct position in the audio, the share displayed word by word with an onset deviation of at most 1 s |
| Display-error rate | Among lines displayed word by word, the share whose onset deviates by more than 1 s or which are absent from the audio |
| Line ends within 0.3 s | Share of lines whose last word ends within 0.3 s of its label |

Table note: the correct-display rate and the display-error rate must be read as a pair and are written "A / B" in the tables. Displaying every line word by word maximises the former and also raises the latter; displaying none makes the latter 0. Lines that were cut from the audio but are still displayed word by word count as display errors. Wrongly displayed lines are lines displayed word by word that are misaligned or absent from the audio, that is, the numerator of the display-error rate; their absolute number is used when systems display different numbers of lines.

### 7.2 Simulating imperfect lyrics

Errors in real lyrics files have no ready-made labels, so four types were constructed on labelled songs.

- Line times generated from the labels: a random global offset within ±3 s, 0.15 s of jitter per line, and 8% of lines displaced by a further 1.5 to 6 s.
- Part of the audio missing: 12 to 35 s removed at random.
- Other lyrics mixed in: 2 to 6 lines from another song inserted.
- Lyrics of another song: lyrics and audio from different songs, 174 pairs.

These proportions were set by design; the frequency of each error type in real lyrics files was not measured.

### 7.3 Hardware and software

Training used one consumer GPU (NVIDIA RTX 5070 Ti, 16 GB). Alignment run times were measured on a Mac with an Apple chip. End-to-end tests in the app used an x86-64 Android emulator on a PC. Speed, memory and output on a phone were measured on a OnePlus 15 (SM8850, Android 17), as described in Section 8.9.

Evaluation calls the app's C++ aligner directly. The two JamendoLyrics tables of Section 8.1 evaluate the acoustic model only, using a Python version of the aligner with whole-song alignment, every word placed, no line skips and no display rules. Confidence intervals are obtained by bootstrapping over songs: songs are drawn at random with replacement, and all lines of a song are always drawn together, because errors within a song are correlated. For most changes the acceptance criteria were fixed before the results were seen. Changes that failed are reported in Section 9, and cases in which criteria or rules were revised afterwards are identified in the text.

### 7.4 Use of language models

GPT-6.3 Astra was used in four roles: to propose changes to algorithms, training and performance, each of which was checked or measured before adoption; as a blind listening judge deciding whether a cut clip contains a given lyric line; to label word times of Japanese songs as an auxiliary check, receiving only short vocal clips without song titles; and to write the lyrics of the 722 training songs generated with ACE-Step, which were used to train the second model. Every result based on its judgement is marked in Section 8. The training of `nla-t-v1` and `nla-t-v2` used none of its output.

According to the public code repository and the Zenodo record [22], most of the code, the experiment scripts, the analysis of results and the documentation were written by Claude (Anthropic) through Claude Code. The author set the goals and limits, decided which data could be used, tested the models on a phone with real songs and reported the failures, and decided what was released. As of 2026-12-21 no independent reproduction outside the project is known.

## 8. Results

The numbers in this section come from code and models of different dates; every table states its versions. Version 3 was measured with code `63d73c363`, whose alignment rules are identical to those of the merged `c20c97121` (revision 10). Every use of an unpublished file is marked. E×× refers to entries of the original experiment log; the log itself is unpublished, and a digest of its main conclusions is in `docs/experiments.md` of the public repository.

### 8.1 English JamendoLyrics

This section compares acoustic models only, using the Python aligner with whole-song alignment, every word placed, no display rules and no line times. The following table gives the results on 14 songs with the mix as input.

| Model | Parameters | Mean error | Within 0.3 s | Line misplacement rate | Within 0.3 s with known line times |
|---|---|---|---|---|---|
| Round one, GTSinger only, stopped early | 4.99 M | 3.017 s | 63.6% | 30.2% | 72.8% |
| Round two, real songs and a teacher added | 5.02 M | 0.346 s | 92.5% | 5.0% | 93.9% |
| `nla-t-v1` | 1.84 M | 0.421 s | 92.7% | 6.5% | 93.9% |
| `nla-t-v2` | 1.84 M | 0.317 s | 93.3% | 4.6% | 94.6% |

The largest improvement comes from learning from real songs through a teacher. Adding a cappella data or enlarging the model 2.7 times afterwards changed little. Mean error and the share within 0.3 s rank the models differently (`nla-t-v1` has a larger mean error than round two but more words within 0.3 s), because the mean is dominated by the few lines that are misaligned as a whole: one word that is 10 s off contributes as much to the mean as several hundred words that are 0.03 s off.

The following table compares the system with published systems on 20 songs without line times.

| System | Mean error | Median error | Within 0.3 s | Separates vocals first | Source of the numbers |
|---|---|---|---|---|---|
| Durand et al., 2023, characters / phonemes [5] | 0.15 / 0.16 s | not given | 92% / 93% | No | Paper |
| Gupta et al., 2020 [7] | 0.22 s | not given | 94% | No | As cited in [5] |
| Cheng et al., 2025 [4] | 0.216 s | 0.041 s | 95.2% | Yes | Paper |
| HCLAS-X, internal data, 2023 [6] | 0.16 s | 0.043 s | 93% | Not verified | As cited in [4] |
| HCLAS-X, DALI data, 2023 [6] | 0.42 s | 0.043 s | 89% | Not verified | As cited in [4] |
| Qwen3-ForcedAligner-0.6B [8] | 23.6 s | 20.1 s | 13.2% | No | Measured here |
| `nla-t-v2`, 20 songs | 0.246 s | 0.045 s | 94.7% | No | Measured here |
| `nla-t-v2`, 14 of them | 0.317 s | 0.046 s | 93.3% | No | Measured here |

The comparison has four limitations. First, 6 of the 20 songs were used for tuning (not for training), so 94.7% is optimistic; the other 14 appeared many times in early baseline experiments and have also been used for tuning since 2026-12-20, and the numbers in the table were measured before that date. Second, the papers may have used different versions of the annotations, and definitions of the onset of a word may differ by tens of milliseconds. Third, the mean error is dominated by a few songs: the worst song reaches 2.22 s, with the errors concentrated in repeated wordless humming, and without it the mean is 0.142 s; other systems may have difficult cases of their own, so this figure does not show that the system is better than 0.15 s. Fourth, the Qwen model targets speech, expects segmented input and was not designed for whole songs without timing information; its row only shows that a general speech forced aligner cannot be applied to this task as it is.

For the two models of version 3 on the same 20 songs, only one result exists, with line times: 8 simulated global offsets per song, processed with the app's full rules. The mean error is 0.138 s with one model and 0.128 s with both (0.197 s with the earlier unpublished candidate model). One song contains two lines placed about 5 s early; both models err by the same amount, consistent with aligning the line to its preceding repetition. Version 3 retains this error, and no rule was changed for these two lines.

### 8.2 From the first version to version 2

The following table gives "correct-display rate / display-error rate" in % for the 58 held-out songs, with the app's full rules and one model.

| Case | v1 model, `912dc4023` | v2 model, `724551ce8` | v2 model, `6d218af28` |
|---|---|---|---|
| Line times | 92.4 / 2.21 | 96.4 / 0.62 | 96.1 / 0.63 |
| Line times, part of the audio missing | 81.9 / 3.90 | 91.9 / 2.93 | 92.6 / 2.36 |
| Line times, other lyrics mixed in | 86.9 / 2.98 | 93.9 / 1.62 | 94.4 / 1.06 |
| No line times | 82.8 / 3.30 | 89.7 / 3.41 | 91.0 / 2.45 |
| No line times, part of the audio missing | 75.9 / 3.56 | 86.5 / 5.06 | 88.1 / 3.67 |
| No line times, other lyrics mixed in | 72.3 / 3.39 | 85.5 / 3.86 | 87.1 / 2.54 |
| Lyrics of another song, wrongly accepted | 0 / 174 pairs | 1 / 174 pairs | not recorded separately |

The page of the first release reports the first two columns and #1038 the third; they differ because the code revision differs, while the model is the same. The commit following the third column, `38ec73e91`, added posterior re-placement within a line. With one public model, in the 20 cases tested, the number of lines displayed word by word changed by at most 2, and the share of words within 0.3 s rose in every case, by 0.3 to 1.8 percentage points.

For clearly sung songs nearly all of the gain comes from the alignment rules; the advantage of `nla-t-v2` over v1 lies in slurred singing. The following table gives results on 40 songs (used for tuning) under one set of early rules.

| Case | v1 | v2 |
|---|---|---|
| Heavily slurred, no line times | 54.3 / 6.8 | 74.1 / 4.5 |
| Heavily slurred, line times | 71.8 / 1.4 | 86.6 / 2.5 |
| Unchanged, line times | 95.5 / 1.7 | 95.4 / 1.7 |
| Unchanged, line times, part of the audio missing | 88.6 / 5.3 | 88.9 / 6.5 |

The last row is the only significant regression of v2: the display-error rate is 1.2 percentage points higher (95% interval 0.4 to 2.0). The cause is that v2 tolerates unclear singing better, so lines that were cut from the audio are also displayed more readily.

The following table gives the effect of individual rules (`nla-t-v2`, 58 songs; unchanged and without line times except in the last row).

| Rule | Before | After |
|---|---|---|
| Looser thresholds without line times | 87.4 / 3.06 | 89.7 / 3.41 |
| In-line pause cost | 89.7 / 3.41 | 91.0 / 2.45 |
| Line times as a soft cost instead of a hard window, with line skips allowed (line times) | 93.1 / 1.91 | 96.4 / 0.62 |

### 8.3 Real English songs and loud backing

Most of the 58 songs are a cappella recordings over a backing track, whereas the MUSDB18 test part consists of fully mixed real songs and is closer to actual use. The following table uses `nla-t-v2` with the rules after the in-line pause cost was added; each cell gives words within 0.3 s, correct-display rate and display-error rate (%).

| Backing | No line times | Line times |
|---|---|---|
| Original mix | 92.1 / 84.1 / 6.3 | 94.2 / 94.3 / 0.5 |
| +3 dB | 88.8 / 78.9 / 9.2 | 91.0 / 92.8 / 0.6 |
| +6 dB | 80.7 / 68.0 / 10.1 | 84.3 / 86.2 / 1.4 |
| +9 dB | 66.4 / 48.1 / 15.2 | 70.7 / 68.0 / 2.8 |

Without line times the display-error rate rises with every 3 dB of backing; with line times fewer lines are displayed word by word, but the display-error rate stays low. The main effect of line times is to prevent whole lines from being placed elsewhere. The in-line pause cost was devised after inspecting the misaligned lines of the original-mix set, so the first row is not fully independent.

By genre (before the in-line pause cost, no line times, words within 0.3 s), pop and rock reach 92.2% on 32 songs, rap 96.6% on 3 songs, heavy metal 78.6% on 4 songs and electronic music 65.8% on 4 songs. The last three groups contain only three or four songs each, so a single song can change the conclusion. The low figure for electronic music comes from songs with chopped or heavily processed vocals; electronic songs with ordinary singing do not show the problem. The display-error rate on these songs is 0 because the system did not display them word by word.

### 8.4 Version 3 against version 2

This is the main result for version 3. Both sides use the same code `63d73c363` and the same 8,629 lines; only the model files differ: a single `nla-t-v2` on the left, `nla-t-v3` plus `nla-c-v3` on the right. Version 2 uses the old pronunciation table and version 3 the new one; the test sets contain only 3 Japanese songs, so the table has little influence.

| | Version 2 | Version 3 |
|---|---|---|
| Line times: correct-display rate | 88.2% | 89.9% |
| Line times: wrongly displayed lines | 94 | 77 |
| Line times: words within 0.3 s | 86.6% | 87.8% |
| No line times: correct-display rate | 76.4% | 76.3% |
| No line times: wrongly displayed lines | 509 | 290 |
| No line times: words within 0.3 s | 83.9% | 85.5% |
| Mismatched or partly missing lyrics (41,935 lines), wrongly displayed lines, with / without line times | 753 / 1,462 | 601 / 787 |

The evaluation script `judge.py` of the public repository uses 8,502 of these lines: the heavy-slurring set lacks 3 commercial recordings that cannot be shared, leaving 37 songs; the tests with damaged lyrics shrink accordingly from 41,935 to 40,594 lines; the other sets are unchanged. On this scope, with line times the correct-display rate goes from 88.5% to 89.8%, wrongly displayed lines from 93 to 75 and words within 0.3 s from 86.6% to 87.8%; without line times the corresponding figures are 77.1% → 77.0%, 508 → 290 and 83.9% → 85.4%. On the heavy-slurring set of 37 songs: with line times 94.3→94.5, 10→8, 91.3→91.3; without 89.7→88.4, 30→24, 89.9→90.4.

The following table gives, set by set, "correct-display rate %, wrongly displayed lines, words within 0.3 s %", version 2 → version 3.

| Test set | Line times | No line times |
|---|---|---|
| 58 songs unchanged | 96.0→97.0, 10→11, 94.0→94.5 | 90.9→90.6, 35→27, 92.9→93.4 |
| Vocals lowered by 8 dB | 91.5→92.2, 9→8, 84.4→85.0 | 81.8→79.1, 50→29, 82.1→82.7 |
| Vocals lowered by 11 dB | 82.4→83.4, 19→8, 75.9→77.0 | 71.1→67.2, 75→31, 72.5→73.7 |
| Heavily slurred | 91.4→94.4, 11→10, 90.3→91.4 | 82.2→81.2, 31→24, 89.0→90.3 |
| MUSDB18 original mix | 94.3→94.7, 5→5, 94.7→95.0 | 84.1→84.6, 60→46, 92.5→93.6 |
| Backing +3 dB | 92.8→93.0, 6→13, 92.0→92.6 | 78.9→80.5, 85→53, 89.5→90.7 |
| Backing +6 dB | 86.2→89.0, 13→13, 86.0→87.8 | 68.0→69.0, 81→39, 81.8→84.1 |
| Backing +9 dB | 68.0→71.8, 21→9, 72.5→76.8 | 48.1→51.9, 92→41, 67.7→72.3 |

The results for the two other languages are as follows.

| Test set | Line times | No line times |
|---|---|---|
| Cantonese, 465 lines, words within 0.3 s | 92.2→96.3 | 90.5→95.5 |
| Cantonese, correct-display rate; wrongly displayed lines | 97.4→99.8; 1→1 | 90.8→92.0; 20→3 |
| Mandarin a cappella, 1,066 lines, words within 0.3 s | 98.2→98.4 | 97.8→98.0 |
| Mandarin a cappella, correct-display rate; wrongly displayed lines | 99.6→99.9; 2→1 | 97.3→96.9; 14→8 |

The largest improvement occurs on songs without line times, where wrongly displayed lines fall by 43%, mostly because of the cross-model agreement check. When the rules were selected (with the earlier candidate model, on songs not used in training), the two components were measured separately: averaging the posteriors without the check removes only 10% of the wrongly displayed lines, and adding the check removes 44%.

Without line times the correct-display rate falls on several sets, by 2.7 percentage points with the vocals lowered by 8 dB (95% interval 1.2 to 4.2) and by 3.9 with the vocals lowered by 11 dB (2.2 to 5.7). Under loud backing the two models often disagree, and correctly placed lines then also lose word-by-word display; these lines are still displayed as whole lines.

With line times the total number of wrongly displayed lines falls, but it rises from 6 to 13 on the set with the backing at +3 dB and from 45 to 57 (of 5,145 lines) on the 58 songs with other lyrics mixed in; both intervals touch or cross 0. When the 58 songs are given the lyrics of other songs (4,230 lines), wrongly displayed lines also increase, from 8 to 15 with line times and from 8 to 16 without.

The principal alternative explanation is selection bias. The misaligned lines of three of the eight test sets were inspected while the rules were being revised, and the sets were also used repeatedly to choose models, so the results are optimistic; the intervals cover sampling error only.

The rules of Section 5.10 were designed and accepted with the earlier, unpublished second model, and the following two evaluations were not repeated with the public `nla-c-v3`. The rule for songs without line times had its acceptance criteria fixed beforehand; on the eight test sets it reduced wrongly displayed lines from 505 to 263 (−48%, 90% interval −54% to −42%), with the correct-display rate up by 0.06 percentage points on average. In addition, on 60 AI-generated English songs not used in training (SONICS [16], 2,384 lines), GPT-6.3 Astra made blind listening judgements on 306 clips: the estimated number of wrongly displayed lines fell from 87 to 40 (90% interval −92% to −31%), and correctly placed lines fell by 1.38 per 100 lines; all 60 deliberately mismatched clips mixed in were identified. Both 87 and 40 include 35 lines extrapolated from a sample. Blind listening cannot detect a line placed on another occurrence of the same words.

The rule for songs with line times passed acceptance only in its third version: wrongly displayed lines went from 93 to 107 in the first version, from 93 to 83 in the second and from 93 to 67 in the third, with words within 0.3 s up by 2.91 percentage points on average. The two changes in the third version were made after inspecting the misaligned lines of three of the test sets, so the results for those three are optimistic; the additional check on 16 Japanese songs failed the criterion fixed beforehand (wrongly displayed lines 0 → 1).

The following table gives the effect of posterior re-placement within a line on its own (posteriors averaged over two models, the second being the earlier unpublished candidate model; only the test sets used for selecting the rules).

| Test set | Within 0.3 s, before → after | Within 0.1 s, before → after |
|---|---|---|
| Real songs, original mix | 99.25% → 99.34% | 97.89% → 98.31% |
| Real songs, backing +6 dB | 96.82% → 96.87% | 93.55% → 94.33% |
| A cappella with backing | 95.42% → 95.45% | 85.95% → 86.36% |
| Same, vocals lowered by 8 dB | 85.64% → 86.80% | 73.86% → 75.61% |
| Same, vocals lowered by 11 dB | 78.50% → 79.53% | 66.23% → 67.51% |

The louder the backing, the larger the gain. The reference times of the two real-song rows come from the teacher model, not from hand labels.

### 8.5 Word end times

The following table compares two end-time rules: "at most 300 ms after the last symbol" (version 2) and "end of singing determined from the voicing logit" (the first model of version 3).

| Test set | Mean line-end error | Line ends within 0.3 s | Pause recall |
|---|---|---|---|
| JamendoLyrics English, 14 songs | 0.337 → 0.155 s | 76.4% → 88.0% | 59.1% → 86.4% |
| M4Singer held-out singers, 29 songs | 0.697 → 0.133 s | 46.7% → 89.8% | not recorded |

The 14 songs were evaluated with a research script and the 29 with the app's native code. A pause is an interval inside a line in which no one sings for more than 0.3 s. M4Singer gains more because it contains many slow songs and sustained notes, for which a fixed 300 ms deviates further.

The second model performs only slightly worse than the first on this measure. Used alone on real English songs, it places 94.0% of line ends within 0.3 s with a pause recall of 86.3%, against 95.5% and 89.0% for the first model on the same songs (these figures come from another group of songs and later code and cannot be compared directly with the table above). On the 420 held-out lines of RWC Japanese songs, line ends within 0.3 s are 92.4% for the first model alone and 95.6% for the second, and line onsets 95.1% and 95.4%; none of the lines displayed word by word was misaligned.

The 3 English songs of Section 8.10 point in the same direction: with line times, the number of line ends within 0.3 s out of 131 lines is 103 for version 2 and 118 for version 3 (output on the OnePlus 15, `63d73c363`).

### 8.6 Japanese and Cantonese

The public data contains only 3 Japanese songs, assembled from GTSinger and with labelling errors, so the early finding that Japanese was the weakest language (about 79% within 0.3 s) was withdrawn. Evaluation instead uses 57 Japanese songs from the author's own library. The word times supplied by music platforms are themselves sometimes wrong, so a second reference was built: the teacher model receives the separated vocals and performs forced alignment using the line times. Only words on which the two references agree within 0.25 s are counted. The songs were split into two halves by title; one half was used to find problems, and the other was run only once, at the end.

The following table gives the half that was run once: 28 songs, 17 singers, 11,012 words. The configuration uses two models, the second being the earlier unpublished candidate model; the pronunciation table belongs to the same generation as the public version 3. The evaluation was not repeated with the public `nla-c-v3` because the songs have since been deleted.

| | Line times | No line times |
|---|---|---|
| Within 0.3 s | 99.4% | 99.0% |
| Within 0.1 s | 83.0% | 82.7% |
| Wrongly displayed lines (1,250 lines in total) | 2 | 2 |

Counting only words on which both references agree favours easy words; counting all words, the share within 0.3 s is 92.0% / 91.3%. Both references may also be wrong at the same place, because the student and the second reference derive from the same teacher.

The other half of the songs provides two pieces of evidence that do not depend on the teacher. First, at 477 moments where pitch reappears in the vocals, the system lies within 0.1 s in 87.2% of cases and the platform's times in 59.5%; the pitch is obtained by signal processing without any alignment model. Second, GPT-6.3 Astra labelled word times. It was first calibrated on 324 hand-labelled words: its own shares within 0.1 / 0.2 / 0.3 s are 54.6 / 75.6 / 89.2%, and two labellings of the same clip differ by a median of 0.125 s, so it is suitable only for judging larger differences. Among 250 words on which the platform and the system differ by more than 0.3 s, its labels were closer to the system for 213 (85%, 95% interval 75% to 92%).

The effect of the change for glosses and numbers (Section 5.4): after 2,593 glosses were added to the lyrics, the share within 0.3 s fell from 99.57% to 98.20% with the old code and is 99.56% with the new code (with line times).

No real Cantonese songs were available for testing. The only data is singing converted from speech, and the Cantonese training samples were constructed the same way, so the Cantonese figures of Section 8.4 only show that the system recognises Cantonese sounds and say nothing about its performance on real Cantonese songs. On 45 Mandarin songs and 26 Cantonese songs (also converted from speech), selecting the reading by acoustic score was correct in every case.

### 8.7 Low-quality copies

When the playback cache is incomplete, the app fetches a separate lowest-quality copy as input. The following table gives the results for 9 songs of the tuning set that were re-encoded and aligned again (`nla-t-v1`, early rules, within 0.3 s).

| | Original | Opus 48 kbps | AAC 64 kbps | MP3 128 kbps |
|---|---|---|---|---|
| Line times | 94.4% | 92.5% | 94.4% | 94.2% |
| No line times | 93.9% | 91.4% | 91.4% | 92.9% |

Most of the drop comes from one song with heavily processed vocals. Low-quality copies carry a further risk that was not measured: the source may return a version of a different length or edit. The app uses the copy only when the identity of the recording is the same.

### 8.8 Error of the offset measurement

For each of the 40 songs of the tuning set, 3 sets of lyrics were constructed that differ only in their global offset. The offset measured with `nla-t-v1` has a median error of 10 ms, 90% of the errors are within 29 ms, and the largest is 44 ms; with `nla-t-v2` the median is 9 ms and the largest 38 ms. For 3 songs whose lyrics were delayed as a whole by 700 ms, version 3 measured offsets between 686 and 711 ms, both on an emulator and on a phone.

Among the cases in which no result should be returned, 2% of the lyrics with a break of 0.2 to 0.5 s in the middle still received one, as did 22% of the lyrics drifting by 0.4 s from start to end. In the second case the two halves differ by only about 0.2 s, close to the minimum threshold of Section 5.11.

### 8.9 Speed, memory and file size

The following table gives the time of each step on a Mac with Apple silicon, in ms, excluding decoding.

| Step | Value |
|---|---|
| Resampling and mel spectrogram, 240 s of audio | 62–65 |
| Network, per 20 s window, `nla-t-v1` export → single-graph export | 15.3 / 15.7 / 16.2 → 13.1 / 12.8 / 12.6 (medians of three rounds) |
| Alignment, line times, 20 songs averaging 217 s, one model / two models | 27 / 52 |
| Alignment, no line times, two models | 60 |
| Alignment of a 14.6 min song, full backtracking table / limited to 12 MB | 583–596 / 1,099–1,112 |

A 240 s song has 15 windows. At 12.6–13.1 ms per window with the single graph, inference takes about 0.2 s for one model and about 0.4 s for two; with the front end and alignment the total on this Mac is about 0.5 s. This value is an estimate obtained by adding the entries of the table; the whole pipeline was not timed.

The extra memory of the network at run time fell from about 30 MB to about 17 MB with the single graph. The memory peak of alignment is 8.4 MB on average and 12.1 MB at most; for long songs the 12 MB limit on the backtracking table lowered the peak increase from 157 MB to 25 MB.

#### Measurements on a phone

The public files of versions 2 and 3 were measured on a OnePlus 15 (SM8850, Android 17) with app code `63d73c363`. Total time, memory peak and line-end results are also published on the [version 3 release page](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3); the breakdown by stage is taken from the raw records of experiment log E87 (unpublished).

The material consisted of 3 English songs of JamendoLyrics, 653 s in total, with line times. Each run performs decoding, the mel spectrogram, one inference pass over the whole recording per model, and alignment of the lyrics. Each process runs each of the 3 songs 5 times. Versions 2 and 3 alternate, with one round in forward and one in reverse order, so each combination has 30 values, 10 per song. The median of each song is taken, the 3 medians are added, and the sum is scaled by 240/653 to a four-minute song.

The measurement program uses the alignment code of the app but is started from the command line with `app_process` and does not run inside the installed app. The Kotlin code was not compiled to machine code in advance, so the times are slightly high. During the measurement the phone was in normal use, with the screen on and music playing, at a total processor load of 24% to 35% (including the measurement program) and a battery temperature of 23.1 to 23.6 °C.

The second setting imitates a weaker chip: the SME and i8mm instruction groups are hidden, only cores 0 to 5 are used, and 2 threads run.

| Version 2 → version 3 | Setting chosen by the app, 1 thread | Limited setting, 2 threads |
|---|---|---|
| Total time, scaled to a four-minute song | 0.89 → 1.31 s | 1.56 → 2.36 s |
| Processor time of the inference stage (including decoding) | 0.83 → 1.18 s | 2.03 → 3.33 s |
| One network inference for one window (16 s kept) | 22 ms | 42 ms |
| Lyric alignment, per song, line times | 48–68 → 91–129 ms | 87–128 → 173–249 ms |
| Lyric alignment, per song, no line times | 64–93 → 105–151 ms | 120–176 → 199–292 ms |
| Extra memory at the peak | 22 → 28 MB | 23 → 28 MB |

The next table splits the total time into stages (line times, scaled to four minutes, in ms).

| Stage | App's setting, version 2 | App's setting, version 3 | Limited setting, version 2 | Limited setting, version 3 |
|---|---|---|---|---|
| Decoding and mel spectrogram | 473 | 473 | 762 | 770 |
| Network inference | 346 | 698 | 659 | 1,322 |
| Rest (storing probabilities and similar) | 11 | 20 | 19 | 32 |
| Lyric alignment | 63 | 120 | 117 | 230 |
| Total, median taken directly | 893 | 1,313 | 1,565 | 2,357 |

The network row is the product of the number of windows, the number of models and the median time of one window. The 3 songs have 43 windows, $43\times21.9\times240/653=346$ ms, doubled for two models. Each row is a separate median, so the sum of the rows differs from the total by a few milliseconds at most.

Version 3 takes $1313/893=1.47$ times as long as version 2, and $2357/1565=1.51$ times in the limited setting; both factors are below two. Decoding and the mel spectrogram are computed once, and only network inference and lyric alignment double with the number of models. In the app's setting, the part of version 2 that doubles is $346+11+63=420$ ms, and adding it once more gives $893+420=1313$ ms, equal to the measured value. Decoding accounts for more than half of the total time of version 2, so a faster network would reduce the total only slightly.

The medians of the forward and reverse rounds differ by less than 1% in the app's setting and by at most 2.6% in the limited setting.

These numbers do not generalise to every phone. The cores of the limited setting still run at 3.63 GHz, faster than a real mid-range phone. Battery use was not measured, no timing was taken inside the installed app or with the app in the background, and the time to download a copy of the audio is not included.

An earlier test on the same phone measured inference speed alone with a floating-point T model with random weights. The measurements above supersede it, but it still gives the reason for hiding SME in the limited setting: on one thread of the big core, 12 windows take 0.241 s with SME and 0.698 s without it, so chips without these instructions are considerably slower.

#### Effect of listening while decoding

The app code before and after the change was compared on 2026-12-29. The models, the pronunciation table and the alignment rules are unchanged.

Android was measured on an emulator, so the numbers show only the relative change and cannot be converted into the time on a particular phone. The host is an i7-14700KF; the emulator was pinned to 4 efficiency cores to approximate a weaker processor, and inference used 2 threads. The material is 3 English songs from JamendoLyrics with 3 runs each; the time runs from the start of decoding to the end of alignment.

| Song | Before, ms | After, ms | Change of the median |
|---|---|---|---|
| a | 2,763 / 2,588 / 2,658 | 2,028 / 2,230 / 1,991 | −24% |
| b | 2,384 / 2,288 / 2,324 | 1,684 / 1,876 / 1,651 | −28% |
| c | 2,911 / 2,619 / 2,761 | 2,092 / 2,081 / 1,972 | −25% |

Both versions are equally accurate: the median error of the word starts is 0.033, 0.032 and 0.040 s, and 96%, 99% and 99% of the words lie within 0.3 s. The offsets measured after shifting the lyrics by 700 ms and the rejection of the lyrics of another song are also the same.

iOS and Android share one implementation of the session. The most probable symbol before and after the change is the same in 99.7% of the frames. Apart from the overlap, iOS now schedules this work with the priority for work the user is waiting for (userInitiated) instead of the background priority (utility), because the user is usually looking at the lyrics. The iOS listening code was compiled on its own and timed on a Mac (M5), so these numbers also show the relative change only. One song of 284 s was stored as four kinds of file, and the programs before and after the change ran in turns, 15 runs per cell. The Mac had other work at the time, so the table gives the median and the minimum.

| File | Before, s (median / minimum) | After, s (median / minimum) | Change |
|---|---|---|---|
| MP3 | 0.620 / 0.431 | 0.340 / 0.321 | −45% / −26% |
| M4A (AAC) | 0.352 / 0.295 | 0.207 / 0.185 | −41% / −37% |
| FLAC, 16 bit | 0.598 / 0.462 | 0.421 / 0.362 | −30% / −22% |
| FLAC, 24 bit | 0.794 / 0.626 | 0.583 / 0.511 | −27% / −18% |

Both versions execute the same number of instructions (less than 1% apart), so the change saves waiting time, not computation. The peak memory of the process rises from about 33 MB to about 40 MB.

No timing was made on a low-end phone or an iPhone. Decoding takes a larger share of the time on slower phones, and the gain from the overlap depends on the number of idle cores; with only one available core, the time does not become shorter.

### 8.10 End-to-end check in the app

The check ran on an x86-64 Android emulator with 3 English songs of JamendoLyrics and the same model and pronunciation files as on the release page. These 3 songs took part in tuning, so this section only demonstrates that the whole processing chain works and is not evidence of accuracy. The format of each cell is "lines displayed word by word, words within 0.3 s".

| Song | Version 2, with / without line times | Version 3, with / without line times |
|---|---|---|
| Wrong Concept – Moon I Mean | 43/43, 97% / 39/43, 96% | 43/43, 96% / 39/43, 97% |
| Explosive Ear Candy – Like The Sun | 46/46, 98% / 45/46, 100% | 46/46, 99% / 45/46, 99% |
| Cortez – Feel (Stripped) | 42/42, 99% / 42/42, 99% | 42/42, 99% / 42/42, 98% |

Version 2 ran with code `724551ce8`, version 3 with code identical to the merge of #1038. When a song was paired with the lyrics of the next song, both versions rejected those lyrics entirely. When #1051 changed the download address, the 292 alignment and karaoke tests of `:playback:runtime` were also run on a PC and all passed.

The check was repeated with the same files on a OnePlus 15. The output of version 3 equals that of the emulator and is identical in both settings of Section 8.9: with line times all 131 lines are displayed word by word, without them 126, 96% to 99% of the words are within 0.3 s, and the lyrics of other songs are all rejected. Version 2 also passed every check. Word accuracy does not differ between the versions on these 3 songs; the difference appears on the harder test sets of Section 8.4.

## 9. Negative results

### 9.1 Teacher and data

- Converting the teacher output into frame-wise hard labels was motivated by the expectation that sharper labels are learned faster. Compared with hand labels, about half of the frames disagreed (at threshold 0.5 the agreement was 51.5%, 49.0% and 60.1% for Chinese, English and Japanese). The onset times given by the teacher are accurate, but the extent of each phone is not, so the full probability distribution is learned instead.
- HubertFA was tried as the teacher because it is designed for singing annotation and was expected to be more accurate. Only the probabilities of HubertFA were used and decoded with the aligner of this project; ZIPA was more accurate in all ten comparisons, for example a mean error of 0.316 s (HubertFA) against 0.146 s (ZIPA) on the separated vocals of 14 JamendoLyrics songs with known line times. This is not a score of the official HubertFA pipeline, whose own decoder was not used.
- Training on the a cappella recordings of only 7 singers, the validation loss stopped falling at step 6,000 and training was stopped early at step 11,100. The learning rate had not yet decayed, so this is not the limit of that data.
- Increasing the a cappella data from 30.7 h to 65.8 h did not consistently improve the model with 5.02 M parameters; for unseen singers the share within 0.3 s changed from 94.5% to 94.7%. The conjecture drawn from this is that the bottleneck from then on lay in backing and singing style, not in the number of singers.
- Increasing the number of parameters by a factor of 2.7 changed the results on the same data by only zero to one percentage point, which does not justify maintaining a second model size.

### 9.2 The ten training rounds

Round three produced `nla-t-v1`, round five `nla-t-v2` and round ten `nla-c-v3` (Section 5.12); the results of rounds one and two are in Section 8.1. All other rounds were compared with the public model of the time and did not meet the criteria fixed beforehand. All candidates in the following table were rejected and not published.

| Round | Change | Improvement | Reason for rejection |
|---|---|---|---|
| Four | Whole songs, fast vocals, slurred singing and electronic effects, trained from random initialisation | Heavily slurred test set, words within 0.3 s: 79.8% → 85.3% | Correct-display rate on ordinary songs 95.5% → 93.8% |
| Six | A more accurate teacher: targets combined from ZIPA and v2, each run on vocals and mix | Line times with part of the audio missing: display-error rate 0.68 percentage points lower | No line times: 87.4 / 3.06 → 87.3 / 3.28; 14 JamendoLyrics songs 93.3% → 93.1%. The teacher became more accurate, the student did not |
| Seven | Cantonese, Japanese a cappella, real Japanese songs, AI-generated songs | Cantonese 88.6% → 94.9% | English line ends within 0.3 s 88.2% → 60.3%, pause recall 86.4% → 22.7%. The new data marked only "voice present" and never "no voice", and the model learned that someone is always singing |
| Eight | Backing 4 to 12 dB louder than the vocals in 30% of the samples; labels of the previous round corrected | Backing +6 dB, words within 0.3 s: 80.7% → 84.1%; word accuracy higher on every test set | Display-error rate rises, for example 6.13% → 7.54% with vocals 8 dB lower |
| Nine | A new loss against confident misalignment (Section 9.3); the trained model was no better than round eight, and the candidate submitted for acceptance was the equal-weight average of `nla-t-v2` and round eight | Correct-display rate +1.41 percentage points on average | Misaligned lines 598 → 610; only three of eight criteria passed |

Round five continued training from the existing model and required it to keep its former output on audio without effects (the term $L_{\text{keep}}$ of Section 5.12); this procedure was derived from the result of round four. Round five thereby obtained most of the gain on slurred singing without degrading ordinary songs.

The cause of the failure of round seven is reasonably well understood. In the new Cantonese and Japanese data the teacher could only confirm that someone was singing, and silent passages were not labelled, so the model learned that someone is almost always singing. The remedy is the rule of Section 5.12: when a segment has no labels of silence, its labels of "voice present" are not used either. Rounds eight, nine and ten all apply this rule.

Rounds eight and nine show the same effect: words can be placed more accurately, but the confidence of misaligned lines rises at the same time, and with fixed thresholds more errors are displayed. No solution was found with a single model scoring itself, so the design moved to the cross-model agreement check; a model that fails the acceptance criteria on its own can still serve for checking.

Interpolated averages of the weights of different rounds were also tried several times, and no average passed acceptance. Averaging the weights of round six with v2 gave a small improvement when part of the audio was missing and no change on ordinary songs.

Before round ten, the candidate of round six was used directly as the second model. Misaligned lines went from 509 to 366 without line times and from 94 to 72 with them; Cantonese did not benefit, and on English songs with loud backing it was clearly weaker than the earlier, unpublished candidate. Its training data contained neither loud backing nor Cantonese, so this result underestimates what a second model can contribute; it also indicates that the training data of the second model needs strengths of its own.

### 9.3 Attempts against confident misalignment

The numbers in this section come from two groups of test sets, one used to choose rules and one used for acceptance. Several times the first group improved while the second did not.

- A penalty on the confidence of wrong positions placed the lyrics at random wrong positions and required their confidence not to exceed that of the correct position. Misaligned lines went from 677 to 678, with no effect. Searching for the most similar wrong position inside a window instead reduced misaligned lines, but lowered the correct-display rate by 2.11 percentage points on average, which shows that the method only lowered confidence as a whole.
- A line-level loss requires, on the same state chain, that the total probability of "every symbol near its correct time" exceed that of all other arrangements; the gradient is the difference of two forward–backward occupancies. After short training misaligned lines fell by 15.6%, but the whole reduction came from songs seen in training; on 40 unseen songs the count went from 90 to 84 (interval −16 to +4). A full round of 24,000 steps trained with this loss showed about as many wrongly displayed lines as round eight.
- Humming samples were built by concatenating single syllables of a cappella recordings into repeated humming. The first result suggested 10.5% fewer misaligned lines, again only on songs seen in training.
- Whether a voice starts near the beginning of the line separates correct from wrong placements better (AUC 0.85) than line confidence (0.75), but used as a correction factor it removed only 2.3% of the misaligned lines, below the 5% required beforehand.
- A new position score re-judged each line with quantities such as the drop of the total score when the line is forced to move by more than 1 s. The first acceptance test reduced misaligned lines by 15.2%, with 30% required; after new parameters were chosen, the second test showed an increase of 6.2%, and the approach was abandoned. The second test already used a relaxed requirement and still failed. One reason is that the songs used for choosing parameters had only section labels, and section starts were treated as line times, unlike real lyrics.
- Adjusting the cost of the off-lyric vocal state by the uncertainty of the posterior of each frame reduced misaligned lines by 2.5% with the best of four coefficients, with 8% required.
- The first version of the two-model rules took positions from the first model only and used the second only for checking. Without line times misaligned lines went from 505 to 308, but with line times from 93 to 108, because two models given the same wrong line times are misled together. Positions were then taken from the averaged probabilities, with separate rules for songs with and without line times (Section 5.10).

The ability to separate correct from wrong placements on repeated humming (AUC) later improved with the second model: 0.828 for `nla-t-v2` alone and 0.874 for `nla-c-v3`.

### 9.4 Alignment and display rules

- The hard-window approach aligned each line on its own inside a window near its line time and kept the better result. When the line time is wrong, a correct result is replaced, so the approach was replaced by the soft cost of Section 5.5.
- Judging only by the share of trusted lines, without a control, accepted the lyrics of another song 9 times out of 120 without times and 14 times with times; it was replaced by the comparison with the reversed-lyrics control.
- Further confidence formulas brought no gain: none of 8 scores was better in every group, and a score combining 15 features gave nothing on ordinary songs.
- Scoring by phonetic confusion increased the number of displayed lines in slurred songs, but simply lowering the threshold has the same effect.
- Constraining the whole-song alignment by whether someone is singing reduced the mean error on the 40 tuning songs from 0.255 s to 0.23 s, but on 94 real songs the share of correctly placed lines fell from 82.0% to 80.7%–81.5%. Real songs contain many backing vocals and ad-libs that the lyrics do not include.
- Lowering the thresholds next to confirmed lines raised the correct-display rate by 0.7 percentage points and the display-error rate from 0.63% to 0.83%.
- A constant correction for a general earliness or lateness of the model is not viable, because the median deviation differs in sign between groups and a single constant would only degrade some songs.

### 9.5 Vocal enhancement before inference

- An enhancement without a neural network attenuated the components that differ between the left and right channels. On 94 songs of the MUSDB18 training part, the median improvement of the vocal-to-backing ratio was 0.0 dB, and the correct-display rate fell from 85.2% to 83.8%. The model input is already the mono sum, in which opposite-phase components cancel, and guitar and bass panned to the centre with the lead vocal cannot be separated this way. Removing drums with a median filter also degraded the results.
- Separating the vocals at run time raised the share of words within 0.3 s on one Japanese rock song with very loud backing from 86.0% to 96.0% (separation with the model of the karaoke Ultra tier; reference times from the teacher run on the separated vocals). The method works but costs too much computation and was not adopted. Even if only uncertain passages were separated, more than half of this song would have to be processed before the effect became clear.

### 9.6 Engineering

- Storing probabilities in 8 bits degraded several measures by 0.1 to 0.3 percentage points with all three scales, so 16 bits were kept.
- Replacing a single model by the averaged probabilities of several models improved slurred songs but lowered the correct-display rate on ordinary songs by about 1 percentage point; the average was therefore used as a training target instead, which produced `nla-t-v2`. Version 3 uses probability averaging again, with the cross-model agreement check added.

## 10. Limitations

1. The evaluation sets were used repeatedly. The 14 JamendoLyrics songs had been examined at the baseline stage and later became tuning data; the eight test sets were examined many times during the acceptance of models and rules; the two-model rule with line times was modified after the errors of three of these sets had been examined. The confidence intervals reflect sampling error only, not this selection bias.
2. The held-out set consists mostly of synthetic mixes. 44 of the 58 songs are studio a cappella recordings over other backing tracks, and 15 of them are different versions of songs in the tuning set. The release page and #1038 describe them as "not used for training or tuning", which refers to these recordings, not to the songs themselves.
3. The languages are unbalanced. The only real songs available for public verification are English. Chinese is covered mainly by a cappella recordings with backing; the 57 Japanese songs cannot be redistributed, their reference times are not hand labels, and they were not re-evaluated with the public second model; Cantonese exists only as singing converted from speech.
4. There is no test set of real Chinese rap or slurred singing. Slurring is simulated by signal processing and does not include swallowed syllables, linking or altered sounds. MUSDB18 contains only 3 rap songs.
5. The errors in line times are simulated; the distribution of errors in real LRC files was not measured.
6. Repeated lines are prone to alignment with the wrong repetition. When a chorus is sung three times and written once, or the reverse, both models may choose wrongly together. One English song is known to have two lines about 5 s early. Without line times most errors are of this kind; with line times, the line time usually identifies the intended repetition.
7. When the backing masks the vocals, the system tends not to display word-level timing. Without line times and with vocals 8 to 11 dB lower, version 3 displays 3 to 4 percentage points fewer lines word by word than version 2. Repeated wordless humming, chopped vocals and screamed vocals also often remain displayed as whole lines.
8. Consecutive lines are separated by at least 1 frame. When two lines are sung back to back, the end of the first or the start of the second loses 20 ms.
9. The teacher and some of the references come from the same model. The agreement of two references in the Japanese evaluation and the real-song references in the last table of Section 8.4 rely on ZIPA, from which the student also learned, so these results may be optimistic.
10. The evidence on phones is limited. Only one flagship phone was measured; the setting that imitates a weaker chip still runs at 3.63 GHz, and a real mid-range phone will be slower. Battery use was not measured, no timing was taken inside the installed app or with the app in the background, and the times exclude downloading a copy of the audio. The ARM64 compatibility runtime added by [#1052](https://github.com/cwuom/NeriPlayer/pull/1052) for processors without LSE was, according to that PR, verified only on an emulated Cortex-A53 under QEMU (both lyric models completed inference) and not on a physical phone; alignment speed on such processors was not measured.
11. GPT-6.3 Astra is not a human listener, and no human listening test was conducted.
12. Pronunciation has inherent limits. Mandarin uses one reading per character, Japanese is not fully tokenised, and Cantonese characters with several readings rely on a small word list. Some words are read incorrectly, which lowers accuracy and confidence only near those characters.
13. The changes of round ten were not measured separately; the individual contributions of the English a cappella data, the loud backing of real bands and the generated songs are unknown.

## 11. Reproducibility

| Item | Public? |
|---|---|
| Source of the aligner, the pronunciation lookup and the app integration | Yes, see the code links at the top. The project's own native code is also offered under an [alternative licence](../../modules/native/src/main/cpp/README.md) with an attribution condition |
| Models `nla-t-v3.pte` and `nla-c-v3.pte`, pronunciation table `nla-pron-v3.bin`, manifest and SHA-256 | Yes, [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3). Models under CC BY-NC-SA 4.0, no commercial use |
| Models `nla-t-v1.pte` and `nla-t-v2.pte` with the old pronunciation table | Yes, [`lyric-alignment-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v1), same licence |
| List of FMA and MUSDB18 training tracks, credits and licences of every source | Yes, `nla-v3-training-data.csv` and `nla-NOTICE.txt` on the version 3 release page |
| Training, export and evaluation scripts | Yes, [neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment), GPL-3.0; version 3.0.0 archived on Zenodo, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416). Its `native/` is taken from this repository, unchanged except for English comments, plus a small C interface. No training data, separated vocals or checkpoints |
| Experiment log | The original log is not public; a digest is in `docs/experiments.md` of that repository and keeps the E×× numbers. Section 12 lists the experiment numbers cited here |
| Candidates of other rounds, including the earlier second-model candidate | Not public |
| Songs from the author's own library | Cannot be redistributed |

The native tests need neither a model nor an Android device and are run with the following commands.

```bash
cmake -S modules/native/src/main/cpp/tests/dsp -B build/lyricalign-tests
cmake --build build/lyricalign-tests --target neri_lyricalign_test
ctest --test-dir build/lyricalign-tests -R neri_lyricalign_test --output-on-failure
```

Adding `-DDSP_TEST_SANITIZER=asan-ubsan` also checks for memory errors. There are 60 tests, in [`neri_lyricalign_test.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/tests/dsp/neri_lyricalign_test.cpp). To assess the tests themselves, 11 rules were deliberately broken during development and the tests detected 10; the undetected one was the omission of the line-time discount in the backward pass of the posterior re-placement within a line, which affects only normalisation. The Kotlin tests are in the `align` packages of `:lyrics` and `:playback:runtime`. The end-to-end test is [`LyricAlignDeviceTest.kt`](../../modules/playback/runtime/src/androidTest/java/moe/ouom/neriplayer/core/player/lyrics/align/LyricAlignDeviceTest.kt); it requires songs, annotations and the release files supplied by the user, and without them it skips itself without reporting an error.

Public material alone suffices to verify all inference steps of Section 5 and the example of Section 5.5, which can be verified by hand. Provided that the MUSDB18 and JamendoLyrics datasets and their word-level annotations are obtained, the evaluation scripts of the public repository and the public models also reproduce the English numbers on these two datasets in Sections 8.1 and 8.4. The checks that need no data run with `python -m pytest`.

The documentation of the public repository records three completed verifications. Exporting the released checkpoints with its code yields `.pte` files that are byte-for-byte identical to the published ones; the evaluation scripts reproduce the published numbers from the stored model outputs; and forty training steps each of `t3`, `t8` and `t13` differ from the original code by no more than two runs of the original code differ from each other.

The whole training has not been repeated from scratch with the tidied code. Retraining yields a model of similar quality, not identical numbers, because the sampling order depends on the timing of the data processes. Training was performed on one Windows PC and export and inference on macOS; Linux has not been tested. Most training sources must be requested from their owners or downloaded, and the vocal separation must be carried out by the user (`docs/data.md` of the repository).

## 12. Timeline

Dates and times are in UTC+8.

| Date | Event |
|---|---|
| 2026-12-17 | Collection of material and planning of the approach |
| 2026-12-18 | Preliminary speed test on a phone, baselines with existing models, training rounds one and two (experiment log E1–E16, unpublished) |
| 2026-12-19 | Round three produced `nla-t-v1` (E22); first commit of the aligner `912dc4023`; release page published; round four rejected (E35); round five produced `nla-t-v2` (E41); soft cost and line skips `d0c0d00a8` (E42); #1038 opened; release page switched to `nla-t-v2`; word end determined by the end of voicing `71efe0246` (E47) |
| 2026-12-20 | In-line pause cost `2221e27ee` (E56); rounds seven to nine rejected (E62, E64, E73); cross-model agreement check `811a264bc` (E77); checking also with line times, and posterior re-placement within a line `38ec73e91` (E80); Japanese glosses and number readings `63d73c363` (E82, E83); #1038 merged; round ten trained and accepted (E86) |
| 2026-12-21 | 01:22, [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) published; 01:28, [#1051](https://github.com/cwuom/NeriPlayer/pull/1051) merged, the app downloads version 3 |
| 2026-12-21 | 02:24, [#1052](https://github.com/cwuom/NeriPlayer/pull/1052) merged: ARM64 compatibility ExecuTorch runtime (built from 1.5.1 with an upstream fix, SME/SME2 disabled), shared with karaoke and selected when CPU features are unreadable, a core lacks `atomics`, or SME2 is reported without SME |
| 2026-12-21 | Time, memory and output of the public versions 2 and 3 measured on a OnePlus 15 (E87) |
| 2026-12-21 | Training, evaluation and export code published under GPL-3.0 as [neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment); version 3.0.0 archived on Zenodo ([doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416); the record is dated 2026-12-20) |
| 2026-12-29 | Inference now runs while the song is being decoded; rules and models unchanged ([#1318](https://github.com/cwuom/NeriPlayer/pull/1318)) |

## 13. References

1. A. Graves, S. Fernández, F. Gomez, J. Schmidhuber. Connectionist Temporal Classification: Labelling Unsegmented Sequence Data with Recurrent Neural Networks. ICML 2006.
2. PyTorch. CTC Forced Alignment API Tutorial (the `<star>` token). https://pytorch.org/audio
3. J. Zhu, F. Samir, E. Chodroff, D. R. Mortensen. ZIPA: A family of efficient models for multilingual phone recognition. ACL 2025. [arXiv:2505.23170](https://arxiv.org/abs/2505.23170)
4. T. Cheng, T. Nakano, M. Goto. Improving Lyrics-to-Audio Alignment Using Frame-wise Phoneme Labels with Masked Cross Entropy Loss. DAFx25, 2025. [PDF](https://staff.aist.go.jp/m.goto/PAPER/DAFX2025cheng.pdf)
5. S. Durand, D. Stoller, S. Ewert. Contrastive Learning-Based Audio to Lyrics Alignment for Multiple Languages. ICASSP 2023. [arXiv:2306.07744](https://arxiv.org/abs/2306.07744)
6. M. Kang, S. Park, K. Choi. HCLAS-X: Hierarchical and Cascaded Lyrics Alignment System Using Multimodal Cross-Correlation. 2023. [arXiv:2307.04377](https://arxiv.org/abs/2307.04377)
7. C. Gupta, E. Yılmaz, H. Li. Automatic Lyrics Alignment and Transcription in Polyphonic Music: Does Background Music Help? ICASSP 2020.
8. X. Shi et al. Qwen3-ASR Technical Report. 2026. [arXiv:2601.21337](https://arxiv.org/abs/2601.21337)
9. HubertFA. https://github.com/wolfgitpr/HubertFA
10. Y. Zhang et al. GTSinger: A Global Multi-Technique Singing Corpus with Realistic Music Scores for All Singing Tasks. NeurIPS 2024. [arXiv:2409.13832](https://arxiv.org/abs/2409.13832)
11. L. Zhang et al. M4Singer: A Multi-Style, Multi-Singer and Musical Score Provided Mandarin Singing Corpus. NeurIPS 2022.
12. M. Defferrard, K. Benzi, P. Vandergheynst, X. Bresson. FMA: A Dataset For Music Analysis. ISMIR 2017. [arXiv:1612.01840](https://arxiv.org/abs/1612.01840)
13. Z. Rafii, A. Liutkus, F.-R. Stöter, S. I. Mimilakis, R. Bittner. The MUSDB18 corpus for music separation. 2017. https://doi.org/10.5281/zenodo.1117372
14. J. Huang, E. Benetos. Word-Level Lyrics Alignment Annotations for the MUSDB18 Test Set. https://zenodo.org/records/15547046
15. K. Schulze-Forster, C. S. J. Doire, G. Richard, R. Badeau. MUSDB18 lyrics extension. https://doi.org/10.5281/zenodo.3989267
16. M. A. Rahman et al. SONICS: Synthetic Or Not – Identifying Counterfeit Songs. ICLR 2025. [arXiv:2408.14080](https://arxiv.org/abs/2408.14080)
17. JamendoLyrics dataset. https://huggingface.co/datasets/jamendolyrics/jamendolyrics
18. ExecuTorch. https://github.com/pytorch/executorch
19. Pronunciation sources: [pypinyin](https://github.com/mozillazg/python-pinyin), [pinyin-data](https://github.com/mozillazg/pinyin-data), [CMUdict](https://github.com/cmusphinx/cmudict), [UniDic](https://clrd.ninjal.ac.jp/unidic/), [ToJyutping](https://github.com/CanCLID/ToJyutping), [rime-cantonese](https://github.com/rime/rime-cantonese)
20. M. Goto, H. Hashiguchi, T. Nishimura, R. Oka. RWC Music Database: Popular, Classical, and Jazz Music Databases. ISMIR 2002. https://zenodo.org/records/18656623
21. S. Choi, W. Kim, S. Park, S. Yong, J. Nam. Children's Song Dataset for Singing Voice Research. ISMIR 2020. https://doi.org/10.5281/zenodo.4916302
22. cwuom. Neri Lyric Alignment: On-Device Word-Level Lyrics-to-Audio Alignment for Mandarin, Cantonese, Japanese and English. Version 3.0.0, software, Zenodo, 2026. https://doi.org/10.5281/zenodo.25461416
