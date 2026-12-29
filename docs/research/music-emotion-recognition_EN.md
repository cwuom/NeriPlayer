[English](./music-emotion-recognition_EN.md) | [中文](./music-emotion-recognition.md)

# On-Device Music Mood Recognition and High-Point Detection

> **Summary** This document describes two on-device analyses: the mood composition of a song and its high points. Both share one decoding pass and one set of per-cell features. The mood part averages handwritten acoustic cues with a network of 754 parameters to obtain valence and arousal, corrects them with a lexicon of 1,390 entries in Chinese, Japanese, English and Korean, and maps them to 17 moods that may coexist; the high-point part scores candidate passages, finds their renditions through melodic recurrence and usually marks about 3 places. Against NetEase annotations, at least one mark overlaps the chorus in 60 of 65 songs with lyrics and 55 without, but the weights were largely fitted on the same songs, and 3 randomly placed marks would overlap with a probability of about two thirds to three quarters. For mood, the first-ranked mood appears among the platform tags for only about 26% of songs, which has not been shown to be clearly above chance.

| Item | Details |
|---|---|
| Document version | 1.1, 2026-12-29 |
| First implemented | 2026-12-16, commit `5521c96dc`, [PR #971](https://github.com/cwuom/NeriPlayer/pull/971), merged at 2026-12-16T23:47:35Z (merge commit `768954b0d`) |
| Public versions | [NeriPlayer-29bc2168b.12181817](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-29bc2168b.12181817) (2026-12-18) contains local revision 4; [NeriPlayer-3a1efb048.12210310](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-3a1efb048.12210310) (published at 2026-12-20T20:36:55Z) contains local revision 6 ([PR #1040](https://github.com/cwuom/NeriPlayer/pull/1040)) |
| Main code | [`audio/analysis`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis), [`model/insight`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/insight), [`player/insight`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/insight), [`platform/netease/insight`](../../modules/platform/src/main/java/moe/ouom/neriplayer/platform/netease/insight) |
| Author | `cwuom` |
| Algorithm version described | Local revision 7 and NetEase tag revision 2. Revision 7 only adds the small network of 4.7.2 to the mood part; everything else is identical to revision 6 at master `24621b0b3` |

## 1. Abstract

This document describes two audio analyses that NeriPlayer performs entirely on the phone: the mood composition of a song, and its high points, that is, the chorus and other passages a listener is most likely to jump to. Both analyses share one decoding pass and one set of per-cell features, and neither uploads any audio. The mood analysis computes valence and arousal from acoustic cues (spectrum, onsets, beat, and major and minor triads), averages them with the judgement of a very small neural network, corrects them with a lexicon of 1,390 Chinese, Japanese, English and Korean entries, and maps the result by distance on the plane to 17 moods that may coexist. The high-point analysis scores every candidate passage, uses melodic recurrence to locate the other renditions of the same passage, and then adds passages with similar evidence, usually marking about 3 places. When annotations from NetEase Cloud Music are available, the two results are merged when they are read.

Against NetEase annotations, on 65 songs whose chorus annotations are precise to the millisecond, at least one mark overlaps the annotation in 60 songs with lyrics and in 55 songs without lyrics. The weights were fitted largely on the same songs, and according to the simulation in Section 7.1, three randomly placed marks also overlap the annotation with a probability of about two thirds to three quarters. Agreement with platform mood tags is considerably weaker: of 65 songs with mood tags, 44 share at least one local mood with the tags, and in only 17 (about 26%) is the top mood among the tags. Because neither the number of tags per song nor the tag distribution was kept, it cannot be determined whether 26% is clearly above chance; the comparison applies only to revision 3, and later revisions changed the algorithm without repeating it.

With the small network added in revision 7, quadrant agreement on the 161 human-labelled Coimbra excerpts rises from 50.3% to 57.1% and the valence correlation from 0.224 to 0.366. On the 1,743 DEAM excerpts, also labelled by people, results become worse: quadrant agreement falls from 64.1% to 60.4% and the valence correlation from 0.662 to 0.591 (7.7). The change is therefore a trade-off and not an improvement in every respect. Section 7 discusses how far these numbers lie from chance, and Section 9 lists the corresponding limitations.

### 1.1 Established methods and contributions of this project

This work adopts the following established methods: the valence–arousal plane [1]; the detection of repeated sections with self-similarity matrices and chroma (the spectrum folded into the twelve pitch classes) [2][3][4]; the novelty approach, which represents section boundaries by the difference between features on either side [5]; spectral-flux onset detection [6]; tempo estimation by autocorrelation with a log-Gaussian preference [12]; lexicon-based sentiment analysis with negation handling [14]; and mood classification that combines lyrics and audio [15]. The frequency weighting of loudness follows the K-weighting of ITU-R BS.1770 [7], but only approximately.

The contributions of this project are the specific combination of features and all weights; the input design and training of the small network; the four-language lexicon and its negation rules; the criteria for withholding a mood when the musical variation is insufficient; the rules for recognising and merging coarse platform annotations; the aggregation of moods by listening time; and a Kotlin implementation that runs as a single-threaded stream on a phone. No systematic literature or patent search was carried out, and no claim is therefore made about the novelty of these combinations.

## 2. Problem and constraints

The input is a complete audio track, possibly accompanied by time-stamped lyrics and a title. There are two outputs, either of which may be absent.

- High points: one main high point and several secondary ones, each with a start, end, peak and confidence.
- Mood: 1 to 4 moods with shares summing to 1, plus an optional BPM (beats per minute).

The player draws high points as swells on the progress bar, and selecting one starts playback at the beginning of that passage. Moods determine the colouring of the progress bar and are aggregated by listening time on the statistics page. These uses determine the cost of an error. A high point that starts two or three seconds off makes playback begin in the middle of a lyric line, whereas a wrong mood distorts the statistics without affecting playback.

The implementation is subject to five constraints. First, audio is processed only on the device, and the input is restricted to local files or fully cached songs; no audio is downloaded for analysis. Second, the complete PCM signal is never held in memory, and decoded samples are processed as they arrive: four minutes of 44.1 kHz stereo floating-point PCM occupy about 85 MB, whereas the per-cell features used here take about 0.24 MB (calculated in 4.3.5). Third, lyrics are often missing or carry only artificial, evenly spread timestamps, so the algorithm must work from the audio alone. Fourth, pure tones, noise, silence and notification sounds must not receive a mood. Fifth, analysis runs concurrently with playback; it therefore occupies a single low-priority thread and stops in power-save mode.

PR #971 describes the original implementation as a rule-based algorithm with no model and no new native code. Since revision 7 the mood part contains a small network, but it consists of a few multiplications and additions in Kotlin with its weights written in the source code; it still needs neither a model file nor an inference framework.

## 3. Related work

### 3.1 Planar representation of emotion

Russell's circumplex model [1] describes affect along two axes: valence, the degree of pleasantness, and arousal, the degree of activation. Research on music emotion recognition falls broadly into two groups, one classifying among discrete categories and the other regressing the values on the two axes. Eerola and Vuoskoski [11] compared the discrete and dimensional models on the same music excerpts and found close correspondence in valence and arousal, with the discrete categories performing worse on emotionally ambiguous excerpts. Yang et al. [10] were among the first to formulate the task as regression and reported an $R^2$ of 58.3% for arousal and 28.1% for valence. That valence is harder to estimate than arousal is a recurring finding in the field.

This work first computes coordinates on the plane and then maps them to named moods by distance. The approach yields several neighbouring moods at once and keeps every step inspectable; its weakness is that the positions of the moods on the plane are assigned by hand.

DEAM [8] is a widely used public dataset of 1,802 pieces with two-dimensional annotations, 1,744 of them 45 s excerpts. It also exposes the ceiling set by the reference annotations themselves: in Table 2 of the paper, Cronbach's α for the moment-by-moment annotations (a coefficient of agreement among annotators, where 1 denotes complete agreement) is 0.28, 0.31 and 0.66 by year for arousal and 0.28, 0.20 and 0.51 for valence. MERGE [9] provides audio, lyrics and bimodal datasets with quadrant labels; the best results reported in the paper are an F1 of 81.74% in the bimodal setting and 75.05% with lyrics only, both from supervised models trained on that dataset.

### 3.2 Section structure and high points

Chroma-based audio thumbnailing [2] and the chorus detector RefraiD [3] both treat repetition as the primary cue for a chorus. A self-similarity matrix [4] compares every moment of a song with every other moment, and repeated sections appear as line segments parallel to the main diagonal. Foote's novelty method [5] searches for section boundaries along the main diagonal of the matrix. The main difference in the present work is that melodic recurrence plays no part in deciding which passage is the chorus; it is used only to establish where else that passage occurs. Section 8.1 gives the reason.

### 3.3 Tempo estimation and octave errors

An octave error is a tempo estimate that is exactly twice or half the true value. A signal with period $T$ is equally self-similar at $2T$ and $4T$, so autocorrelation alone cannot distinguish these levels. In a comparison of tempo estimation algorithms, Gouyon et al. [13] found that accuracy on music with constant tempo can exceed 80% when a specific metrical level is not required, which locates the main difficulty in the choice of level. Ellis [12] weights the autocorrelation with a Gaussian on a logarithmic time axis, centred at 120 BPM with a width of 1.4 octaves, and proposes summing the values at two adjacent metrical levels before choosing. Equation (8) follows the same approach with a different centre and width, and adds a preference term for the number of onsets per beat.

## 4. Method

### 4.1 Overall pipeline

```mermaid
flowchart TD
    A[Local file or complete cache] --> B[Decode to PCM]
    B --> C[Mid and side channels, decimated to 22.05 or 24 kHz]
    C --> D[Per-cell features]
    L[Lyrics and title] --> G
    L --> K
    D --> E[Musical variation check]
    E -- insufficient --> X[No mood]
    E -- passed --> F[Handwritten cues for the whole song]
    E -- passed --> W[Small network, part by part, then averaged]
    F --> U[Arousal, valence, BPM]
    W --> U
    U --> G[Lexicon evidence and classification]
    G --> M[Local mood]
    D --> H[Intensity and novelty curves]
    D --> I[Chroma and melodic recurrence]
    H --> K[Candidate passage scoring]
    I --> J[Repeated-rendition search]
    K --> J
    J --> N[Local high points]
    P[NetEase annotations, optional] --> Q[Merge on read]
    M --> Q
    N --> Q
    Q --> R[Progress bar and listening statistics]
```

The entry point is [`TrackInsightAnalyzer`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TrackInsightAnalyzer.kt). With fewer than 48 cells of features (about 17.8 s at 22.05 kHz) or more than 900 s of audio, neither analysis runs and an empty result is returned. The lower limit excludes previews and notification sounds. The rationale for the upper limit is given in a code comment: longer audio is mostly podcasts or medleys, and the memory of the self-similarity matrix grows with the square of the duration.

### 4.2 Decoding and downsampling

#### 4.2.1 Obtaining PCM

Demultiplexing uses the same Media3 extractors as the player. Codecs supported by the bundled FFmpeg are decoded by it, formats such as WAV that already contain PCM are read directly, and all others are passed to the system `MediaCodec`. Integer PCM of 8, 16, 24 and 32 bits and floating-point PCM are supported. Only the first two channels are analysed; for mono input the left channel is copied to the right. The two channels are folded into half-sum and half-difference:

$$m=\frac{L+R}{2},\qquad s=\frac{L-R}{2} \tag{1}$$

Centred vocals, bass and kick drum fall mainly into the mid component $m$, while wide harmonies and reverberation fall mainly into the side component $s$. Since $m^2+s^2=(L^2+R^2)/2$, the sum of the two powers equals the mean power of the left and right channels and is not cancelled by antiphase content. Loudness, band energies and centroid below all use this power sum.

Analysis is abandoned in four cases: a decoded timestamp exceeds 900 s; the sample rate changes midway, which would misalign the time axis; the decoder produces no frame at all; or the system decoder makes no progress for about 5 s.

#### 4.2.2 Rationale and implementation of downsampling

The information used for mood and structure analysis lies below 10 kHz, whereas high-resolution files may be sampled at up to 192 kHz. Downsampling first reduces the subsequent FFT workload to a fraction. The rule is to keep halving the rate as long as the result does not fall below 20 kHz.

| Input sample rate | Halvings | Output | Cell duration |
|---|---|---|---|
| 44.1, 88.2, 176.4 kHz | 1, 2, 3 | 22.05 kHz | 0.3715 s |
| 48, 96, 192 kHz | 1, 2, 3 | 24 kHz | 0.3413 s |
| 32 kHz | 0 | 32 kHz | 0.2560 s |

The 44.1 kHz and 48 kHz families are not converted to a common rate. All frequency mappings use the actual output rate, which avoids resampling by a non-integer factor.

Plain decimation would fold components above the new Nyquist frequency down into spurious low-frequency components, so each decimation is preceded by low-pass filtering. The last stage uses a 25-tap windowed-sinc filter:

$$h[n]\propto\frac{\sin\left(2\pi\cdot0.22\thinspace(n-12)\right)}{\pi(n-12)}\left(0.42-0.5\cos\frac{2\pi n}{24}+0.08\cos\frac{4\pi n}{24}\right),\quad n=0,\dots,24 \tag{2}$$

The bracketed factor is a Blackman window, 0.22 is the ratio of the cut-off frequency to the input rate of this stage, the limit value at $n=12$ is 0.44, and the coefficients are finally normalised to sum to 1. Earlier stages are far from the folding frequency and use an 11-tap maximally flat half-band filter with coefficients $\frac{1}{512}(3,0,-25,0,150,256,150,0,-25,0,3)$. Apart from the centre, every other coefficient is zero, so each output requires only 4 multiplications.

The following table gives the magnitude response of the last stage calculated from these coefficients; it was not measured separately.

| Frequency | 44.1 kHz input | 48 kHz input |
|---|---|---|
| 6 kHz | −0.09 dB | −0.03 dB |
| 8 kHz | −1.52 dB | −0.74 dB |
| 9 kHz | −3.65 dB | −1.97 dB |
| 10 kHz | −7.29 dB | −4.21 dB |
| New Nyquist frequency (11.025 / 12 kHz) | −13.07 dB | −13.07 dB |
| 13 kHz | −33.28 dB | −20.60 dB |
| 16 kHz | −92.07 dB | −71.96 dB |

Two limitations follow. First, the passband already rolls off above 8 kHz, so the highest band and the centroid are slightly underestimated, more so for 44.1 kHz sources than for 48 kHz sources. Second, alias rejection immediately next to the new Nyquist frequency is only between ten and twenty decibels: in a 44.1 kHz input, a component at 12.05 kHz folds to 10 kHz at −21.65 dB. Music usually carries little energy in this region, so trading filter length for speed is acceptable here, although the filter is not transparent. For 88.2 kHz and 96 kHz input, the first half-band stage attenuates images that would fold onto 10 kHz by 36.56 dB and 40.55 dB respectively.

The filter keeps the last 24 (or 10) samples of the previous block in a line buffer and stores the decimation phase, so the output is bit-identical regardless of how the input is split into blocks; `RealFftTest` asserts this.

### 4.3 Frames, cells and features

#### 4.3.1 Two analysis windows

Pitch and timbre analysis requires a long window to resolve adjacent semitones, whereas onset analysis requires a short window to locate drum hits in time. The same signal is therefore analysed once with each window.

| Window | Length and hop | Duration and bin spacing at 22.05 kHz | Used for |
|---|---|---|---|
| Long | 4096, hop 2048 | 186 ms, 5.38 Hz | Loudness, bands, centroid, pitch classes, vocal band |
| Short | 1024, hop 512 | 46 ms, 21.5 Hz, 43.07 frames per second | Onsets |

After a Hann window and a real FFT, power is normalised as

$$P_k=\frac{2\thinspace\lvert X_k\rvert^2}{0.375\thinspace N^2}\quad(0\lt k\lt N/2) \tag{3}$$

where 0.375 is the mean of the squared Hann window and the factor 2 accounts for negative frequencies. After normalisation, the sum over all bins approximates the mean square of the frame, about 0.5 for a full-scale sine.

Four long frames form one cell, about 0.37 s at 22.05 kHz. This length is sufficient to resolve phrases while keeping a four-minute song at 645 cells, so the self-similarity matrix remains a few hundred cells per side. An incomplete cell at the end is discarded. Because long frames overlap by half, cell $c$ covers samples $8192c$ to $8192c+10240$, and the centre of its windows lies 1024 samples (about 46 ms) after the nominal centre; onsets assigned to the cell lie a further 0.1 s later. Compared with sections lasting several seconds these fixed offsets are negligible, and the code does not compensate for them.

#### 4.3.2 Per-cell features

| Feature | Dimension | Calculation | Musical meaning |
|---|---|---|---|
| Loudness | 1 | $10\log_{10}$ of weighted power (mid plus side), averaged over 4 frames, floor −100 dB | Perceived loudness |
| Bands | 20 | Geometric bands from 40 to 10,000 Hz, power of each in dB | Occupancy of the registers |
| Fine chroma | 36 | Local spectral peaks from 110 to 2,100 Hz, accumulated as power to the 1/4 into 3 bins per semitone, divided by the cell maximum | Pitches used by harmony and melody |
| Centroid | 1 | Magnitude-weighted mean frequency (spectral centroid) in Hz | Brightness of timbre |
| Centre ratio | 1 | Mid energy as a share of mid plus side energy between 300 and 3,400 Hz; unknown if the side energy of the whole song is at most $10^{-5}$ of the mid energy | Vocals are usually centred |
| Harmonicity | 1 | Within the vocal band, energy of all spectral peaks and their two neighbouring bins divided by the total energy of the band | Pitched versus noise-like sound |

The edges of the 20 bands are 40, 53, 69, 92, 121, 159, 210, 276, 364, 480, 632, 834, 1,099, 1,448, 1,908, 2,515, 3,314, 4,368, 5,757, 7,588 and 10,000 Hz. Adjacent edges have the ratio $250^{1/20}\approx1.318$, about 0.4 octave. The lowest 5 bands, up to about 159 Hz, give the bass share.

Fine chroma accumulates only spectral peaks, because the broadband energy of drums and noise would raise all pitch classes together. The 1/4 power compresses level differences so that quieter harmony notes still contribute. Three bins per semitone accommodate live or pitch-shifted recordings that deviate as a whole from A=440 Hz, which 4.3.4 exploits.

Harmonicity has a deficiency that must be stated. Over 200 calculations on 4096-point white noise it has a mean of 0.92 and a range of 0.86 to 0.96, while a chord of five sinusoids gives 0.99. The reason is that a noise spectrum is also dense with local peaks, each of which brings its two neighbouring bins into the sum. The useful range of the feature is therefore narrow: the rough cue in 4.6 is centred at 0.91 with a radius of 0.06, only 0.01 from the typical value for noise. A bin shared by adjacent peaks is counted twice, so the value can in principle slightly exceed 1. A code comment gives the unit of this quantity as dB, whereas the stored value is a ratio; this document follows the code.

The frequency weighting of loudness approximates K-weighting:

$$w(f)=\frac{(f/38)^4}{1+(f/38)^4}\left(1+\frac{1.51}{1+(1500/f)^4}\right) \tag{4}$$

$f$ is in Hz and $w$ applies to power. The first factor is a second-order high-pass at 38 Hz that removes very low frequencies which carry energy but contribute little to perceived loudness. The second factor is a high shelf whose gain tends to 2.51, or 4.0 dB. The calculated response is −3.01 dB at 38 Hz, 0.97 dB at 1 kHz and 4.00 dB at 10 kHz. The weighting is neither calibrated to the absolute level of the standard nor gated, and it is used only for comparisons within a song.

#### 4.3.3 Two onset envelopes

An onset is the instant at which a note begins; drum hits, plucked strings and syllable changes all produce onsets. The spectrum from 60 to 9,000 Hz is divided into 12 bands, and the energy increase of each band relative to the previous short frame is computed, counting increases only. Two envelopes are computed for each song and serve different stages.

The envelope used for high-point detection takes $\ln(1+10^6P)$ for each band and averages the positive increments. The envelope used for mood and beat is

$$o_t=\frac{1}{12}\sum_{b=1}^{12}\max\left(0,\ \ln\frac{P_{b,t}+10^{-4}q_t}{P_{b,t-1}+10^{-4}q_t}\right),\qquad q_t=\max\left(q_{t-1}e^{-\Delta/2\thinspace\mathrm{s}},\ \max_b P_{b,t}\right) \tag{5}$$

where $P_{b,t}$ is the power of band $b$ in short frame $t$, $\Delta$ is the short-frame interval, and $q_t$ is a peak decaying with a time constant of 2 s and shared by all 12 bands. The first frame has no predecessor and is set to 0.

The second envelope was introduced in revision 4 because the first varies with playback level. The following calculated values refer to a band whose power rises from $10^{-4}$ to $8\times10^{-4}$.

| Overall power gain | 0 dB | −20 dB | −30 dB | −40 dB |
|---|---|---|---|---|
| Increment of $\ln(1+10^6P)$ | 2.071 | 1.504 | 0.492 | 0.067 |
| Increment in equation (5) ($q=2\times10^{-3}$) | 2.078 | 2.078 | 2.078 | 2.078 |

When $10^6P$ is much larger than 1, the added 1 is negligible and the two envelopes almost coincide; as the signal becomes small, the 1 acts as a fixed noise floor and flattens the onsets. In equation (5) the floor follows the peak within the song, so the gain cancels between numerator and denominator.

Finally, both envelopes subtract the local mean over 21 frames on either side (about 0.49 s) and clip negative values to 0; at the ends the mean uses only the available frames. High-point detection continues to use the first envelope because its weights were fitted on that envelope.

#### 4.3.4 Folding to 12 pitch classes

The 36-bin fine chroma first determines one tuning offset for the whole song: the bins are grouped by index modulo 3, each group is summed, and the group with the largest sum supplies the centre bin of each pitch class, $c_p=3p+\mathrm{offset}$. Then

$$x_p=y_{c_p}+0.5\thinspace(y_{c_p-1}+y_{c_p+1}) \tag{6}$$

where $y$ is the 36-bin chroma with indices modulo 36 and $x$ is the 12-dimensional pitch-class vector. High-point detection additionally subtracts half of the song's mean pitch-class vector from each cell, removes the mean, and normalises to unit length. The rationale given in a code comment is that in songs that loop a single chord progression throughout, the discriminative information lies in the melody, and a direct comparison would find every position similar. The major/minor triad cue used for mood takes the unnormalised $x$.

#### 4.3.5 Storage and complexity

Each cell stores $1+20+36+1+1+1=60$ floating-point values plus 16 values for each of the two onset envelopes, 92 values or 368 bytes in total. At 22.05 kHz a 240 s song has 645 cells, about 0.24 MB; 900 s gives 2,422 cells, about 0.89 MB. Working buffers are allocated once at construction, and no objects are created per frame.

#### 4.3.6 Parameters

| Parameter | Value | Defined in | Remarks |
|---|---|---|---|
| Minimum output sample rate | 20 kHz | [PcmDecimator](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/PcmDecimator.kt) | |
| Last-stage taps, cut-off | 25, 0.22 | Same | Comment: steep roll-off required at the edge of the retained band |
| Long window, short window, frames per cell | 4096, 1024, 4 | [TrackFeatureExtractor](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TrackFeatureExtractor.kt) | Long window for pitch and timbre, short window for onsets; cell length balances phrase resolution against matrix size |
| Pitch range, vocal range | 110–2,100 Hz, 300–3,400 Hz | Same | |
| Mono criterion | Side at most $10^{-5}$ of mid | Same | |
| Onset bands, local-mean radius | 12, 21 frames | Same | |
| Peak time constant, floor ratio | 2 s, $10^{-4}$ | Same | Comment: lets the overall gain cancel in the ratio |

### 4.4 Tempo estimation

#### 4.4.1 Principle

For a song with a steady beat, the onset envelope shifted by one beat coincides with itself, and the autocorrelation peaks at the beat length. Shifts of two or four beats coincide as well, so further cues are needed to identify the metrical level that listeners follow. [`TempoEstimator`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TempoEstimator.kt) uses three cues: the correct beat length should be self-similar at half a beat and at one, two, four and eight beats; tempi cluster around 102 BPM; and a beat usually contains two or three onsets.

#### 4.4.2 Algorithm

```text
# Section 4.4.2: TempoEstimator.estimate
input: onset envelope o[0..n), frame rate R (Hz)
1. if n < 12R, or R invalid, or mean μ not finite, or μ < 1e-4:
       return (bpm 0, clarity 0, density 0)
2. count onsets: for t = 1 .. n-2
       accept t if o[t] ≥ 2.2μ, o[t] ≥ both neighbours,
       and t − (last accepted onset) ≥ max(2, round(0.07R)) frames
   d1 = count · R / n                      # onsets per second
   if count == 0: return (0, 0, 0)
3. one-onset-per-beat shortcut:
   if count ≥ 12
      and (longest gap − shortest gap) ≤ 2 frames
      and |sum of odd strengths − sum of even strengths| ≤ 0.15 · total strength:
       B = 60R · (count − 1) / (last position − first position)
       if 55 ≤ B ≤ 144 and r[round(60R/B)] ≥ 0.35:
           return (B, r[round(60R/B)], d1)
4. for every integer beat length ℓ in ⌊60R/200⌋ .. ⌊60R/55⌋:
       evaluate S(ℓ) by equation (8); ℓ* = argmax S(ℓ)
5. if r[ℓ*] ≤ 0: return (0, 0, d1)
6. δ = parabolic offset around ℓ*          # Section 4.4.3
   return (60R / (ℓ* + δ), clip(r[ℓ*], 0, 1), d1)
```

$r$ is the normalised autocorrelation of the mean-removed envelope:

$$r_\ell=\frac{\sum_{t=0}^{n-\ell-1}(o_t-\mu)(o_{t+\ell}-\mu)}{\sum_{t=0}^{n-1}(o_t-\mu)^2} \tag{7}$$

The numerator has $\ell$ fewer terms than the denominator, so values at long lags shrink naturally, which introduces a slight bias towards short beat lengths. Each candidate beat length is scored as

$$S(\ell)=\max\left(0,\ \hat r_{\lfloor\ell/2\rfloor}+r_{\ell}+\hat r_{2\ell}+\hat r_{4\ell}+\hat r_{8\ell}\right)\cdot e^{-\frac12\left(\frac{\log_2(B/102)}{0.8}\right)^2}\cdot e^{-\frac12\left(\frac{\log_2(d/2.2)}{0.9}\right)^2} \tag{8}$$

where $B=60R/\ell$ is the BPM of the beat length; $d=60\thinspace d_1/B$ is the number of onsets per beat, with $d_1$ onsets per second; and $\hat r$ denotes the maximum within 1, 2, 2 and 3 frames on either side (for half a beat, two, four and eight beats respectively). The tolerance is required because multiples of a rounded beat length drift away from the true peak. The last two factors express the tempo and density preferences as Gaussians in octave distance.

The half-beat term rejects dotted rhythms. A dotted rhythm produces a spurious peak at three quarters of the beat length; this peak resembles the correct beat length at one beat, but its half-beat position falls into a gap without notes, where the correlation is negative.

#### 4.4.3 Quantisation error of integer beat lengths

At a frame rate of 43.07 Hz, the beat length at 120 BPM is 21.53 frames, of which only 21 or 22 are available, corresponding to 123.05 and 117.45 BPM. Differentiating $B=60R/\ell$ shows that an error of 1 frame in beat length changes the tempo by approximately

$$\lvert\Delta B\rvert\approx\frac{B^2}{60R} \tag{9}$$

This error is about 5.6 at 120 BPM and about 1.4 at 60 BPM, so the resolution coarsens as tempo increases. Step 6 fits a parabola through the peak and its two neighbours, $\delta=\frac{r_{\ell-1}-r_{\ell+1}}{2(r_{\ell-1}-2r_\ell+r_{\ell+1})}$, limited to ±0.5 frame, to recover the fractional part of the beat length.

#### 4.4.4 Worked example: halving of a uniform pulse train

Consider 60 s of a 120 BPM sequence with one pulse of equal strength per beat, evaluated by a script that ports the Kotlin rules. The sequence contains 119 onsets, 1.98 per second. Skipping the shortcut of step 3 and evaluating equation (8) directly gives the following values.

| Term | $\ell=22$ (117.45 BPM) | $\ell=43$ (60.09 BPM) |
|---|---|---|
| Half beat | −0.049 | 0.503 |
| One beat | 0.503 | 0.922 |
| Two, four, eight beats | 0.922, 0.844, 0.200 | 0.844, 0.689, 0.439 |
| Sum of the five terms | 2.420 | 3.397 |
| Tempo preference | 0.968 | 0.634 |
| Onsets per beat $d$ and density preference | 1.01, 0.462 | 1.98, 0.986 |
| $S$ | 1.083 | 2.124 |

The 60 BPM candidate wins with nearly twice the score, giving 60.07 after interpolation. Three factors combine to produce this outcome: a pulse falls exactly at its half-beat position; 43 frames are almost an integer number of periods, whereas 21.5 frames are split across two integer beat lengths and retain only half the correlation; and about two onsets per beat match the density preference. The tempo preference favours 120 BPM but does not outweigh the other three factors.

The shortcut in step 3 was introduced for signals of this kind. For the sequence above it computes $B=119.996$ and finds $r_{22}=0.503\ge0.35$, so this value is accepted directly. If the even-numbered pulses are weakened to 0.45, the odd–even difference is 37% of the total strength, above the 15% limit; the shortcut no longer applies and the full search returns 60.07 BPM, which agrees with the perception of alternating strong and weak hits as one beat per two hits.

#### 4.4.5 Conditions for reporting a BPM, and parameters

A BPM is reported only when the clarity $c=r_{\ell^*}\ge0.08$ and there are at least 0.5 onsets per second. When no BPM is reported, $c$ and the onset density still enter the formulas of 4.6.

| Parameter | Value | Remarks (all defined in `TempoEstimator`) |
|---|---|---|
| Search range | 55–200 BPM | |
| Tempo preference, centre and width | 102 BPM, 0.8 octave | Ellis [12] uses 120 BPM with 1.4 or 0.9 octaves |
| Onsets per beat, centre and width | 2.2, 0.9 octave | Comment: a beat usually has two or three onsets, and clearly fewer indicates a beat counted twice as fast |
| Upper tempo limit of the shortcut | 144 BPM | |
| Count, gap, accent and clarity limits of the shortcut | 12, 2 frames, 0.15, 0.35 | |

The autocorrelation is computed up to $8(\lfloor60R/55\rfloor+1)+3=379$ frames, or 8.8 s. The envelope of a 240 s song has just over ten thousand frames, so this requires about 3.9 million multiply-accumulate operations; a cancellation check follows each lag.

### 4.5 Conditions for withholding a mood

Revision 3 produced a mood for any input. In PR #992, 50 sustained pure tones yielded 50 mood results and 21 BPM values. Small periodicities caused by quantisation error appear highly regular after normalised autocorrelation, and the constant terms of the formulas always fall near some mood. [`MoodCueReader`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/MoodCues.kt) therefore first tests whether the sound exhibits musical variation, and neither lyrics nor a title can bypass this test.

```text
# Section 4.5: MoodCueReader, musical variation gate
1. audible range = first .. last cell with
       loudness > max(−100 dB, median loudness of non-silent cells − 22 dB)
   if none: return empty
2. active cells = cells in the audible range with
       loudness > (90th percentile of the range − 24 dB) and centroid > 0
   if loudness or centroid of any cell in the audible range is not finite: return empty
   if total duration of active cells < 8 s: return empty
3. D = 90th − 10th percentile of active-cell loudness (dB)
   W = mean number of occupied bands per active cell
       (a band is occupied if it holds ≥ 2% of the cell's power)
4. variation check:
       if W ≥ 4 and D ≥ 1 dB: pass
       if 90th percentile of centroid ≤ 1.06 × 10th percentile: return empty
       if D ≥ 0.3 dB or mean onset envelope ≥ 0.003: pass
       else: return empty
5. if computed arousal or valence is not finite: return empty
```

Step 2 excludes fades and long pauses that would inflate $D$. The first rule of step 4 addresses wideband arrangements, in which the centroid may be very stable while the level still varies. The second requires the timbre to vary by at least 6%, which excludes sustained tones and stationary noise. The third covers the remaining case: a code comment states that floating-point phase error can raise high-frequency noise and make the centroid drift, so measurable dynamics or onsets are also required.

PR #992 reports the effect of these thresholds (1.06, 0.3 dB and 0.003): the original 50 pure tones and another 50 at two other sample rates no longer produce a result. A side effect of the criterion is that very steady music, such as ambient music built on a sustained drone, may receive no label.

### 4.6 From features to cues

Features with different units cannot be added directly. Each feature has a neutral value subtracted, is divided by a radius and is clipped to −1 to 1, which yields a cue expressing the direction and degree of deviation. Let $\sigma(v,c,r)=\mathrm{clip}((v-c)/r,-1,1)$.

| Cue | Definition | Meaning |
|---|---|---|
| attack | $\sigma$(90th percentile of the onset envelope, 0.30, 0.30) | Prominence of accents |
| regularity | $\sigma(c, 0.25, 0.25)$ | Stability of the beat |
| speed | $\sigma(\mathrm{BPM}, 100, 45)\cdot\mathrm{clip}(c/0.25,0,1)$ | Tempo, attenuated when the beat is unclear |
| density | $\sigma$(onsets per second, 4, 2) | Note density |
| bright | $\sigma$(median centroid, 1800 Hz, 1200 Hz) | Brightness of timbre |
| rough | $\sigma$(0.91 − median harmonicity, 0, 0.06) | Distortion, breathiness and percussive content |
| bass | $\sigma$(mean energy share of the lowest 5 bands, 0.30, 0.30) | Low-frequency weight |
| width | $\sigma(W, 9, 5)$ | Breadth of register occupancy |
| compression | $\sigma(6-D, 0, 6)$ | Smallness of the dynamic range |
| mode | $\sigma$(triad difference, 0, 0.05) | Inclination towards major or minor |

Centroid, harmonicity, bass share, $W$ and $D$ are computed over active cells only; the onset percentile and the beat use the whole song. None of these quantities changes with the overall playback level; the centroid additionally depends on the sample rate (see 9.2).

The triad difference is computed as follows. For the 12-dimensional vector $x$ of each cell, the support for a major and for a minor triad is evaluated on all 12 roots $p$, the maximum of each is taken, and the difference is divided by the total:

$$\mathrm{triad}=\frac{\max_p(x_p+x_{p+4}+x_{p+7})-\max_p(x_p+x_{p+3}+x_{p+7})}{\sum_p x_p} \tag{10}$$

Indices are taken modulo 12, and the result is averaged over active cells. With only the notes C, E and G, the major triad accounts for the entire total while a minor triad can collect at most two notes, so the difference is $1-2/3=0.333$. Adding small amounts of D and A (1, 0.15, 0.8, 0.9, 0.2 for C, D, E, G, A) changes it to 0.230; replacing E with E flat gives −0.262. With A, C, E and G equally strong, both Am and C are complete and the difference is 0. Real songs contain many overlaps of this kind, and positive and negative cells largely cancel, which is why the radius is only 0.05. The cue measures the balance of chord types and does not determine the key of the song.

### 4.7 Arousal and valence

Arousal uses nine of the ten cues, all except mode:

$$A=0.47+0.15\thinspace bright+0.06(width+compression+rough)+0.04\thinspace bass+0.05(speed+density)+0.04\thinspace regularity+0.02\thinspace attack \tag{11}$$

Valence is computed from a base value $T$, to which a beat term is added and from which a tension term is subtracted:

$$\begin{aligned}
T&=0.46+0.13\thinspace attack+0.09\thinspace width+0.06\thinspace compression+0.06\thinspace bright+0.10\thinspace mode\cr
K&=bright^+\cdot density^+\cdot\left(1-\max(attack,regularity,mode)^+\right)\cr
V&=0.5+0.90(T-0.5)+0.09\thinspace regularity\cdot\mathrm{clip}(c/0.08,0,1)-0.20K
\end{aligned} \tag{12}$$

A superscript + denotes clipping of negative values to zero. $A$ and $V$ are finally limited to the range 0 to 1.

Several design decisions require explanation. Speed and density enter only arousal; a code comment states that this prevents intense minor-key songs from being pushed towards happiness. In revision 4, speed still entered valence with a weight of 0.05. The beat term is multiplied by $\mathrm{clip}(c/0.08,0,1)$ because regularity equals −1 when no beat can be detected, and the absence of a beat does not imply a negative mood. $K$ represents tension: bright timbre and dense onsets without the support of accents, a steady beat or major harmony. The strongest of these three determines how much of the tension term is cancelled.

Driving every cue to its extremes gives the range before clipping: $A$ spans $0.47\pm0.53$, and without the tension term $V$ spans 0.007 to 0.95. With all cues at 0, $A=0.47$ and $V=0.464$, which lies between dreamy, longing, romantic and healing. All weights are empirical values set by hand and do not represent label probabilities. The coefficients of revision 3 had been fitted on labelled songs; since revision 4 they have been set by hand (see 8.4).

#### 4.7.1 Worked example: an invented slow song

The following feature values are invented to illustrate the calculation: onset-envelope 90th percentile 0.24, clarity 0.20, 78 BPM, 2.6 onsets per second, median centroid 1,350 Hz, harmonicity 0.925, bass share 0.27, $W=7.5$, $D=8.4$ dB, triad difference −0.012.

| Cue | Value | Contribution to $A$ | Contribution to $V$ |
|---|---|---|---|
| Constant | | 0.4700 | 0.4640 |
| attack | −0.200 | −0.0040 | −0.0234 |
| regularity | −0.200 | −0.0080 | −0.0180 |
| speed | −0.391 | −0.0196 | |
| density | −0.700 | −0.0350 | |
| bright | −0.375 | −0.0562 | −0.0203 |
| rough | −0.250 | −0.0150 | |
| bass | −0.100 | −0.0040 | |
| width | −0.300 | −0.0180 | −0.0243 |
| compression | −0.400 | −0.0240 | −0.0216 |
| mode | −0.240 | | −0.0216 |
| Tension $K$ | 0 | | 0 |
| Total | | 0.2862 | 0.3349 |

The valence constant 0.464 is $0.5+0.9\times(0.46-0.5)$, and the valence column already includes the factor 0.9. The speed row is $(78-100)/45\times0.20/0.25=-0.391$. Section 4.9 continues the calculation with these coordinates, without the small network of the next section.

#### 4.7.2 The small network

The handwritten cues have one weakness that adjusting weights hardly corrects: bright, full songs with strong drums are always pushed towards happiness, and dark, sparse ones towards sadness (8.8). Each cue can only be added or subtracted on its own, whereas the difference between loud and angry and loud and happy lies in a combination of cues. Revision 7 therefore adds a very small network, [`MoodNetwork`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/mood/MoodNetwork.kt), and uses it together with the cues.

The network has 44 inputs, all taken from the per-cell features already computed in 4.3, so no further FFT is needed.

| Input | Count | Notes |
|---|---|---|
| Shares of the twelve pitch classes | 12 | Counted from the strongest pitch class, so these 12 numbers do not depend on the key |
| Results of equations (11) and (12) for this part | 2 | The network only has to learn where the rules are wrong |
| $\mathrm{BPM}\cdot c$, $c$ and onsets per second | 3 | $c$ is the beat clarity |
| 90th percentile and mean of the onset envelope | 2 | |
| Median of the centroid, and its 90th minus 10th percentile | 2 | |
| Harmonicity, $D$ and the triad difference | 3 | Defined in 4.6 |
| Mean level of the 20 bands | 20 | Minus the mean over all bands; levels more than 70 dB below the loudest point count as 70 dB below it |

Absolute loudness is not among them. The network has 16 hidden nodes and 2 outputs:

$$\begin{aligned}
h_j&=\tanh\Bigl(b_j+\sum_{i=1}^{44}w_{ji}x_i\Bigr),\quad j=1,\dots,16\cr
(V_n,A_n)&=d+Uh
\end{aligned} \tag{12a}$$

It has $44\times16+16+16\times2+2=754$ parameters. The training samples are excerpts of about 30 s, so the app also divides a song, without its leading and trailing silence, into equal parts of about 30 s, evaluates each part and averages the parts that yield a result; a part that fails the criteria of 4.5 is skipped. The final coordinates weight both sides equally:

$$V=\mathrm{clip}\left(\frac{V_r+\overline{V_n}}{2},0,1\right),\qquad A=\mathrm{clip}\left(\frac{A_r+\overline{A_n}}{2},0,1\right) \tag{12b}$$

$V_r$ and $A_r$ are the results of equations (11) and (12) for the whole song. Whether a mood is given at all is still decided only by the criteria for the whole song, and BPM is unaffected. The network receives half the weight rather than all of it because on its own it reaches a valence correlation of only 0.429 on DEAM, against 0.591 when mixed with the rules; the rules are steadier on unfamiliar sounds and limit how far the network can go wrong.

**Training.** The samples come from songs in the Free Music Archive [18] released under CC BY, CC BY-SA, CC0 or into the public domain, about 30 s from each, 1,663 excerpts by about 1,100 artists, credited one by one in the [list of training songs](./mood-training-data.csv). Each excerpt was first normalised to −20 LUFS. The multimodal model GPT-6.3 Astra then listened to it and gave valence and arousal from 0 to 100 and 1 to 3 moods; the question stated that angry, frightening or oppressive intense music has low valence. For 95 excerpts the labelling was repeated independently: the two runs correlate at 0.91 for valence and 0.96 for arousal, and the first mood is the same in 70 of them. **These labels are the judgement of one model, not the result of a listening test with people.**

Training a small network directly on 1,663 excerpts easily overfits. Two larger models (support vector regression and gradient-boosted trees, averaged) are therefore trained first as a teacher; 24,000 new inputs are created by random interpolation between pairs of samples, the teacher answers them, and the small network learns a target made of 70% teacher answer and 30% original label. All FMA scores come from five-fold cross-validation grouped by artist, so no artist appears in both training and test. DEAM and Coimbra serve only as tests and no excerpt of theirs was used for training; both are licensed for non-commercial use, and weights trained on them would not be suitable for GPL source code.

### 4.8 Lexicon evidence

#### 4.8.1 Rationale for using lyrics

Acoustic cues reflect activation reasonably well but hardly separate calm happiness from calm sadness. Lyrics can supply this distinction, but naive word counting is error-prone: the Chinese for "not sad" (不难过) contains "sad" (难过), a single chorus line may be repeated more than ten times, and the English word gladiator contains glad. The rules of [`LyricMoodLexicon`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/LyricMoodLexicon.kt) are designed for these cases.

#### 4.8.2 Composition of the lexicon

The lexicon has 1,390 entries: 1,098 phrases matched as substrings and 292 English words matched as whole words. The table counts them by script. The Han-only column consists mainly of Simplified and Traditional Chinese, with a few forms shared by Chinese and Japanese.

| Mood | Han only | With kana | Korean | English phrases | English words | Total |
|---|---|---|---|---|---|---|
| Happy | 48 | 9 | 7 | 0 | 19 | 83 |
| Energetic | 32 | 8 | 6 | 4 | 10 | 60 |
| Euphoric | 27 | 5 | 4 | 2 | 11 | 49 |
| Passionate | 56 | 7 | 4 | 4 | 13 | 84 |
| Confident | 34 | 2 | 5 | 3 | 13 | 57 |
| Sweet | 32 | 7 | 4 | 0 | 13 | 56 |
| Romantic | 51 | 11 | 7 | 7 | 11 | 87 |
| Healing | 45 | 11 | 6 | 9 | 17 | 88 |
| Relaxed | 39 | 8 | 5 | 6 | 11 | 69 |
| Calm | 33 | 6 | 5 | 0 | 17 | 61 |
| Dreamy | 41 | 6 | 5 | 0 | 15 | 67 |
| Longing | 62 | 8 | 8 | 4 | 11 | 93 |
| Lonely | 44 | 11 | 4 | 6 | 8 | 73 |
| Sad | 76 | 13 | 6 | 0 | 24 | 119 |
| Heartbroken | 52 | 6 | 3 | 9 | 10 | 80 |
| Melancholy | 50 | 7 | 5 | 1 | 15 | 78 |
| Tense | 89 | 11 | 11 | 1 | 74 | 186 |
| Total | 811 | 136 | 95 | 56 | 292 | 1,390 |

Simplified and Traditional forms are separate entries, so the number of distinct Chinese concepts is roughly half the entry count. Japanese and Korean have far fewer entries and presumably lower coverage, which was not measured. When each of the 1,098 phrases is fed to the ported script as a line of its own, every phrase casts exactly one vote for its own mood and triggers no other entry.

#### 4.8.3 Matching and negation

```text
# Section 4.8.3: LyricMoodLexicon, matching and negation
normalise: NFKC (full-width to half-width, compatibility characters) → lower case
           → curly quotes to straight quotes → drop apostrophes not inside an English word
           → collapse spaces → trim
identical lines are counted together; line weight w = min(occurrences, 2)
for each distinct line:
    phrases: scan the occurrences of each phrase in the line;
             the first valid occurrence adds 1 to its mood (at most 1 per phrase)
        valid = (English phrase: no letter or digit on either side;
                 Chinese phrase: does not start with the "别" of "离别", "告别" or "特别")
                and the number of preceding negations is even
                and not directly followed by a Japanese negative ending
                    (19 forms such as "ない", "ません", "じゃない")
    English words: whole-word match, even number of preceding negations,
                   each word counted at most once per line
    hits(line, m) = min(sum for mood m, 2) · w

preceding negations:
    walk left from the match, at most 4 steps:
        skip spaces (never across a line break)
        token directly to the left is a negator → count += 1, continue
        token directly to the left is a modifier ("很", "太", "那么", "really", "at", "all", ...) → continue
        anything else, including punctuation → stop
```

These rules have several consequences that are easily overlooked. Punctuation terminates a negation, so 不开心，但今天很开心 ("not happy, but very happy today") still counts one happy vote. Negations are counted by parity, so the double negative 不是不开心 restores the hit, as does 不得不微笑 ("cannot help smiling"). Cancelling a hit never scores the opposite mood, because "not happy" admits many readings. 不放弃 ("don't give up"), 没有人懂 ("nobody understands") and 别难过 ("don't be sad") are entries in their own right; the negator lies inside the entry and does not cancel it. 别难过 belongs to healing, and the 难过 within it is cancelled by the preceding 别, so it does not also vote for sad. In 离别难过 ("sad at parting") the 别 belongs to 离别, so 难过 counts as sad. Korean negation is recognised only for the separate words 안 and 못; postposed negation such as 사랑하지 않아 is not handled explicitly and fails to match only because the lexicon contains inflected forms such as 사랑해.

In the Japanese 寂しくない、でも寂しい ("not lonely, but lonely"), the first occurrence is cancelled by its negative ending and the second is valid, giving one lonely vote.

#### 4.8.4 From hits to evidence

If a mood has $h$ hits in total, its evidence is

$$e=1-e^{-h/3.2} \tag{13}$$

| $h$ | 1 | 2 | 3 | 4 | 6 | 8 | 10 |
|---|---|---|---|---|---|---|---|
| $e$ | 0.268 | 0.465 | 0.608 | 0.713 | 0.847 | 0.918 | 0.956 |

The first hit has the largest effect and the evidence then saturates, so long lyrics do not prevail by length alone. Only moods with at least one hit have evidence.

The title is used only when there is no non-blank lyric line. Annotations inside matched brackets are removed first (nesting and both Chinese and English brackets are supported, and text with a missing closing bracket is kept), and the resulting evidence is multiplied by 0.5, so a single hit gives 0.134. Whenever lyrics exist, the title is ignored even if no entry matched, so that it cannot override a negation in the lyrics. Credit lines such as lyricist and composer are removed before lexicon matching.

### 4.9 Mapping to 17 moods

#### 4.9.1 Mood coordinates

Each mood has a fixed coordinate (valence, arousal) on the plane, defined in [`TrackInsight.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/insight/TrackInsight.kt).

| Mood | Coordinate | Mood | Coordinate | Mood | Coordinate |
|---|---|---|---|---|---|
| Happy | 0.80, 0.62 | Romantic | 0.60, 0.42 | Lonely | 0.24, 0.26 |
| Energetic | 0.64, 0.78 | Healing | 0.60, 0.34 | Sad | 0.20, 0.34 |
| Euphoric | 0.66, 0.90 | Relaxed | 0.64, 0.28 | Heartbroken | 0.20, 0.46 |
| Passionate | 0.50, 0.80 | Calm | 0.50, 0.14 | Melancholy | 0.15, 0.26 |
| Confident | 0.55, 0.70 | Dreamy | 0.46, 0.32 | Tense | 0.22, 0.78 |
| Sweet | 0.76, 0.46 | Longing | 0.34, 0.36 | | |

These coordinates were assigned by hand. Dividing the plane at 0.5 into four quadrants, tense is the only mood in the high-arousal, low-valence quadrant, while the low-arousal, low-valence quadrant holds 6 (dreamy, longing, lonely, sad, heartbroken, melancholy); passionate and calm lie exactly on the valence boundary of 0.5. The closest pairs are less than 0.1 apart: healing and relaxed 0.072, romantic and healing 0.080, lonely and sad 0.089, lonely and melancholy 0.090, sad and melancholy 0.094. A small error in the estimated coordinate therefore replaces the top mood with a neighbour, which is one cause of the instability of the top mood.

#### 4.9.2 Scoring

Lyrics act in two ways. They first shift valence as a whole:

$$V'=V+0.44\cdot\frac{\sum_m (v_m-0.5)\thinspace e_m}{\max(1,\sum_m e_m)} \tag{14}$$

Each mood is then scored separately:

$$s_m=u_m\exp\left(-\frac12\left[\left(\frac{V'-v_m}{0.2}(1-e_m)\right)^2+\left(\frac{A-a_m}{0.2}\right)^2\right]\right) \tag{15}$$

where $(v_m,a_m)$ are the coordinates of mood $m$ and $e_m$ is its evidence, 0 if there is none. With evidence, $u_m=1+3e_m$; without evidence, $u_m$ is 0.85 for romantic and confident and 1 for all other moods. $V'$ is clipped to 0 to 1 before substitution.

The width 0.2 sets the distance scale: a difference of 0.2 reduces the score to 0.61, and a difference of 0.4 to 0.14. The factor $(1-e_m)$ reduces the reliance on timbre for the polarity of the mood as the lyric evidence becomes clearer. Arousal receives no such relaxation, so a few sad words cannot make a fast song sad. The denominator $\max(1,\sum e)$ prevents the shifts of several related moods from accumulating: even if five low moods occur together, valence moves by at most $0.44\times0.35=0.154$. The discount for romantic and confident is explained in a code comment: both lie near the neutral region, where timbre alone can hardly confirm such a theme.

```text
# Section 4.9.2: MoodClassifier, selection of moods
sort the 17 moods by score s_m, descending; ties keep enum order (Happy first, Tense last)
keep the first 4, then drop every mood whose score is below 0.5 × the top score
share_m = s_m / (sum of kept scores)
```

There is no abstention for being too far from every mood; whether a mood is withheld is decided solely by the criterion of 4.5.

#### 4.9.3 Worked example, continued

Continuing from 4.7.1 with $V=0.3349$ and $A=0.2862$, the scores without lyrics are as follows.

| Mood | Longing | Lonely | Dreamy | Sad | Melancholy | Heartbroken | Calm |
|---|---|---|---|---|---|---|---|
| $s_m$ | 0.934 | 0.886 | 0.811 | 0.768 | 0.647 | 0.546 | 0.544 |

The first 4 all exceed half of the top score; after normalisation they are longing 27.5%, lonely 26.1%, dreamy 23.8% and sad 22.6%. Melancholy also exceeds half of the top score but ranks fifth and is removed by the count limit. The four shares are nearly equal, which shows that the acoustic cues alone only identify a region of the plane.

Seven invented lyric lines are now added: 我很想念你 ("I miss you so much") repeated three times, together with 眼泪落下来 ("tears fall"), 回忆里的那年 ("that year in my memory"), 我不再难过 ("I am no longer sad") and 谢谢你的陪伴 ("thank you for staying with me"). The line containing 想念 occurs three times and counts twice; 回忆 and 那年 occur in the same line and count twice; 难过 is cancelled by 不再. Longing therefore has $h=4$, sad 1 and healing 1, with evidence 0.7135, 0.2684 and 0.2684.

$$V'=0.3349+0.44\times\frac{(0.34-0.5)\times0.7135+(0.20-0.5)\times0.2684+(0.60-0.5)\times0.2684}{1.2503}=0.2758 \tag{16}$$

| Mood | Valence term $\frac{V'-v}{0.2}(1-e)$ | Arousal term | $u$ | $s$ |
|---|---|---|---|---|
| Longing | −0.092 | −0.369 | 3.140 | 2.921 |
| Sad | 0.277 | −0.269 | 1.805 | 1.675 |
| Lonely | 0.179 | 0.131 | 1 | 0.976 |
| Healing | −1.186 | −0.269 | 1.805 | 0.862 |
| Melancholy | 0.629 | 0.131 | 1 | 0.814 |

Half of the top score is 1.461, so only longing and sad are retained, with shares of 63.6% and 36.4%.

#### 4.9.4 Parameters

| Parameter | Value | Defined in | Remarks |
|---|---|---|---|
| Width | 0.2 | [MoodClassifier](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/MoodClassifier.kt) | |
| Maximum moods, retention ratio | 4, 0.5 | Same | |
| Lyric gain, valence shift | 3, 0.44 | Same | |
| Discount for unsupported themes | 0.85 | Same | Rationale in the comment cited in 4.9.2 |
| Saturation constant | 3.2 | [LyricMoodLexicon](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/LyricMoodLexicon.kt) | |
| Maximum modifiers | 3 | Same | Restricts negation to nearby words |
| Limit for repeated lines, hits per mood and line | 2, 2 | Same | Prevents a single chorus line from determining the mood |
| Title weight | 0.5 | [TrackInsightAnalyzer](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TrackInsightAnalyzer.kt) | The title serves only as weak evidence |

### 4.10 High-point detection

#### 4.10.1 Overview

Detection proceeds in three steps: identify the passage most similar to a chorus, decide which rendition of it becomes the main high point, and add other passages with similar evidence. Songs shorter than 45 s, songs without candidate passages, and sounds whose novelty curve is 0 throughout (a code comment cites silence and white noise) yield no result. The implementation is in [`ChorusDetector`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/ChorusDetector.kt) and the files beside it.

#### 4.10.2 Intensity curve

A chorus is usually louder, fuller and brighter than its surroundings, with denser drums and more prominent vocals. Five components are first scaled by their distribution within the song, so that a quiet folk song and heavily compressed electronic music can be measured on the same scale:

$$z(x)=\mathrm{clip}\left(0.5+0.5\thinspace\frac{x-Q_{50}}{\max(Q_{85}-Q_{15},\ \mathrm{floor})},0,1\right) \tag{17}$$

where $Q_p$ is the $p$-th percentile within the song. The floor prevents an almost constant component from amplifying noise to full scale.

| Component | Definition | Weight | Floor |
|---|---|---|---|
| Loudness | dB after the weighting of equation (4) | 0.40 | 2.5 dB |
| Band density | Mean over bands of $\mathrm{clip}(1-(\text{95th percentile of the band}-\text{current value})/24,0,1)$ | 0.20 | 0.08 |
| Onset | Mean of the onset envelope (high-point version) within the cell | 0.14 | 0.02 |
| Centroid | Hz | 0.12 | 180 Hz |
| Vocal prominence | Harmonicity times centre ratio; harmonicity alone if the centre ratio is unknown | 0.14 | 0.05 |

The weighted sum is smoothed by a moving average to give the intensity $E$ in the range 0 to 1. The smoothing parameter is 1.6 s, which after rounding covers 2 cells on either side, 5 cells or about 1.9 s in total.

#### 4.10.3 Novelty curve

Each cell compares the means over 6 s on either side; a large difference indicates a possible section boundary. The resulting curve is the novelty curve:

$$N_c\propto1.2\thinspace\Delta E+\frac{0.6}{6}\thinspace\Delta_{\mathrm{bands}}+0.5\thinspace\Delta_{\mathrm{chroma}} \tag{18}$$

$\Delta$ is the difference between the two means; for the bands (in dB) and the 12-dimensional chroma it is the root mean square over dimensions. The result is divided by the 98th percentile of the song and clipped to 1. Cells less than about 2 s from either end of the audible range are set to 0, because a transition from silence into sound does not constitute a section boundary however abrupt it is. Prefix sums make the cost per cell independent of the window length.

#### 4.10.4 Candidate passages

When the lyrics have a genuine time axis, candidate boundaries are restricted to lyric lines and lengths range from 11 to 62 s. A code comment states that manually marked high points almost always begin at a lyric line. The end is normally the start of the next line. If the next line is more than 2.2 typical line lengths away, two ends are evaluated: 1.6 line lengths after the start of the current line, and an end that includes a short instrumental tail of at most 9 s.

A time axis is regarded as genuine if there are 8 to 500 lines and the timestamps are not evenly spread. The player spreads lyrics without timestamps evenly over the whole song; such lyrics are recognised when at least 90% of line gaps lie within 20 ms of the median gap and the last line plus one gap falls between 80% and 120% of the song's duration. Gaps of at most 20 ms are also treated as evenly spread, a case that arises when the song duration is unknown. Evenly spread lyrics are used only for mood analysis.

Without usable lyrics, seven window lengths of 14, 18, 23, 28, 34, 42 and 50 s slide in steps of 2 cells, with no window longer than half the song. A 240 s song yields 1,981 candidates.

#### 4.10.5 Scoring

$$\begin{aligned}
Q=\thinspace&16.5\thinspace lift+1.85\thinspace standing+5.2\thinspace bright+4.45\thinspace edge-1.85\thinspace straddle\cr
&-4.5\ln^2(len/28)-3.9\thinspace\mathrm{clip}\left(\frac{pos-0.6}{0.4},0,1\right)+lyric
\end{aligned} \tag{19}$$

| Term | Definition | Role |
|---|---|---|
| $lift$ | Intensity of the first 7 s minus that of the preceding 7 s, limited to 0 to 0.5 and multiplied by $\mathrm{clip}((standing-0.4)/0.3,0,1)$; 0 for a passage starting at 0 s | Measures a steep rise at the start |
| $standing$ | Rank of the opening intensity among all cells, 0 to 1 | Measures the absolute level reached after the rise |
| $bright$ | Mean scaled centroid within the passage | Measures brightening of the timbre |
| $edge$ | Largest novelty value within 2 cells of the end | Measures whether a section change occurs at the end |
| $straddle$ | Maximum over the passage interior (5 s excluded at each end) of novelty times the intensity rise, the rise counting fully from 0.12 | Penalises candidates that span the end of a verse and the start of a chorus |
| $len$ | Length in s | Penalty by logarithmic distance from the typical 28 s |
| $pos$ | Relative position of the start within the song | Penalty for late candidates |
| $lyric$ | See below | Support from the lyric structure |

$lift$ is gated by $standing$ because the transition from an intro into a verse also produces a sudden increase in fullness, but only to a moderate level. The length term corresponds to penalties of 2.16 at 14 s, 0.88 at 18 s, 0.74 at 42 s and 2.84 at 62 s.

$lyric$ is the sum of four parts: up to 4.1 if a repeated lyric block starts here (start difference below 0.6 s), in proportion to the number of lines in the block divided by 4; up to 1 for an intersection over union (IoU) with a repeated block above 0.3; 1.5 for each line containing the title, counted for at most 2 lines; and up to 2 for a pause after the passage, measured in typical line lengths. A repeated block is a run of two or more consecutive lines that recurs elsewhere in the song in the same order. Two lines are treated as the same if their character-bigram Dice coefficient (twice the common part divided by the sum of both) is at least 0.72 and they are at least 12 s apart. The 12 s requirement excludes lines echoed within a single passage.

The weights were fitted on 95 songs with platform annotations; the fitting procedure and objective function are not published.

#### 4.10.6 Detection of repeated renditions

The first 15 s of the best passage (endings of renditions often vary, and the last rendition may be truncated) are compared with the whole song at every lag. The similarity of two cells is

$$g(i,i+\ell)=0.7\cdot\max_k\left[\mathrm{smooth}\left(\gamma_k\thinspace\langle x_i,\ \mathrm{rot}_k\thinspace x_{i+\ell}\rangle\right)-\kappa_k\right]+0.3\thinspace\langle t_i,t_{i+\ell}\rangle \tag{20}$$

where $x$ is the chroma smoothed over neighbouring cells with weights 0.25, 0.5 and 0.25, and $t$ is the band shape after subtraction of each band's median and normalisation. $k$ takes 0, +1, +2, +3 and −1 semitones to tolerate a key change in the last rendition; $\gamma_k$ is 1, 0.94, 0.94, 0.9 and 0.9 respectively, and for $k\ne0$ a further $\kappa=0.08$ is subtracted. Each transposition is smoothed over about 25 cells along the lag before the maximum is taken, which prevents cell-by-cell switching between transpositions from producing an inflated similarity.

Each lag stores a prefix sum, so the mean similarity between any passage and its shifted copy requires a single subtraction. A 48-cell window sampled over all lags gives the background mean $\bar g$ and standard deviation $s_g$ (lower bound 0.02), and the passage value is converted to

$$z=\frac{g-\bar g}{s_g},\qquad strength=\mathrm{clip}\left(\frac{z-1.1}{2.2},0,1\right) \tag{21}$$

```text
# Section 4.10.6: RefrainMatrix.recurrences and ChorusDetector.passesOf
for every lag ℓ with |ℓ| ≥ 0.85 × passage length:
    compute z(ℓ) by equation (21); lags out of range get −∞
repeat at most 4 times:
    ℓ_max = argmax z(ℓ); if z(ℓ_max) < 1.1: stop
    record (ℓ_max, strength); set z to −∞ within 0.85 × passage length of ℓ_max
for every recorded ℓ with strength ≥ 0.3:
    among candidates starting within ±3 s of (best start + ℓ)
        whose length differs from the best passage by at most 25%,
        take the one with the largest Q − 0.2 × start distance (s)
    if its IoU with every chosen rendition < 0.05: add it
```

For example, with a background mean of 0.18, a standard deviation of 0.16 and a passage similarity of 0.62, $z=2.75$ and the strength is 0.75. A strength of 0.3 corresponds to $z=1.76$.

The triangular storage holds about $n^2/2$ elements: about 0.84 MB for 240 s and 11.7 MB for 900 s. The computation also grows with the square of the duration, which is a further reason for the 900 s limit.

#### 4.10.7 Selection of the main high point and additional marks

```text
# Section 4.10.7: ChorusDetector.detect
best       = candidate with the largest Q
renditions = [best] + renditions found                      # at most 5
main       = rendition with the largest Q − 15 × |pos − 0.37|
marks      = renditions
for other candidates with Q ≥ Q_max − 3, in descending Q:
    if len(marks) ≥ 4: stop
    if overlap with any mark > 15% of the shorter passage: skip
    else: add to marks
if no lyrics: move start and end within ±3 s to the maximum of
              (novelty + size of the level change − 0.25 × normalised distance)
peak       = cell with the largest intensity E inside the passage
confidence = Σ exp(Q_i − Q_max) over candidates with IoU ≥ 0.5 against best
             ÷ the same sum over all candidates
             renditions share this value; other marks are further multiplied by exp(Q − Q_best)
```

The rationale for 0.37 is recorded in a code comment: a rendition that comes too early is often only a preview, while a repetition at the very end comes after the moment listeners regard as the high point, so with equal evidence the rendition closest to four tenths of the song is chosen. The limit of 4 constrains only the added passages; if the chorus itself has 5 renditions, all are retained and the total reaches 5 marks.

#### 4.10.8 Worked example

Consider an invented 240 s song without lyrics and six candidates with invented components; the scores were calculated by a script. "Rise" is the intensity difference before clipping and gating.

| Candidate | Start, length (s) | Rise | standing | bright | edge | straddle | $Q$ | After position term |
|---|---|---|---|---|---|---|---|---|
| Verse | 24, 28 | 0.06 | 0.48 | 0.45 | 0.30 | 0.10 | 4.64 | 0.59 |
| Verse end plus chorus start | 45, 34 | 0.05 | 0.52 | 0.58 | 0.55 | 0.85 | 5.01 | 2.28 |
| First chorus | 52, 28 | 0.22 | 0.82 | 0.72 | 0.80 | 0.10 | 12.27 | 9.97 |
| Second chorus | 124, 28 | 0.19 | 0.86 | 0.74 | 0.78 | 0.10 | 11.86 | 9.66 |
| Instrumental solo | 152, 23 | 0.04 | 0.90 | 0.80 | 0.45 | 0.15 | 7.71 | 3.76 |
| Last chorus | 196, 34 | 0.15 | 0.90 | 0.76 | 0.60 | 0.10 | 8.29 | 1.59 |

The 12.27 of the first chorus consists of 3.63 (lift), 1.52 (standing), 3.74 (bright), 3.56 (edge) and −0.19 (straddle); its length is exactly 28 s and incurs no penalty. The candidate in the second row also contains chorus material, but a strong boundary inside it costs 1.57, and its opening is not prominent.

The main high point is selected among the three chorus renditions. The first lies at 0.217 and is penalised by 2.30, the second at 0.517 by 2.20, and the last at 0.817 by 6.70. The first prevails by 9.97 to 9.66, a margin of only 0.31, which shows that the choice of main rendition is unstable when two renditions have similar evidence. The three renditions occupy 3 places, and all remaining candidates score more than 3 below the maximum, so none is added. Computed over these six candidates only, the confidence is 0.59, because the second chorus takes a large share.

#### 4.10.9 Parameters

| Parameter | Value | Defined in | Remarks |
|---|---|---|---|
| Shortest song | 45 s | [ChorusDetector](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/ChorusDetector.kt) | |
| Weights of equation (19) | See equation (19) | Same | Fitted on annotated songs |
| Typical position and position cost | 0.37, 15 | Same | See 4.10.7 |
| Score margin and limit for added passages | 3, 4 places | Same | Comment: marking all comparable passages and leaving the choice to the listener is preferable to committing to one |
| Smoothing, novelty window | 1.6 s, 6 s | [IntensityCurve](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/IntensityCurve.kt) | |
| Candidate lengths | 11–62 s, seven on the grid | [ChorusWindows](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/ChorusWindows.kt) | |
| Recurrence threshold and span | 1.1, 2.2 | [RefrainMatrix](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/RefrainMatrix.kt) | |
| Same-line Dice coefficient, spacing | 0.72, 12 s | [LyricRefrain](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/LyricRefrain.kt) | The spacing excludes echoed lines |

### 4.11 Merging with NetEase annotations

The two results are stored in separate rows and combined by [`InsightFusion`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/insight/InsightFusion.kt) on read, so switching the source requires no new analysis.

#### 4.11.1 High points

Platform chorus annotations fall into two classes. Annotations of the first class are precise to the millisecond; in the second class both start and end are multiples of 500 ms, and these are mostly estimates. Of the 95 songs compared, 30 belong to the second class, and 17 of these are marked within the first 15% of the song, against only 2% of the 65 precise annotations. The two classes are therefore handled differently.

```text
# Section 4.11.1: InsightFusion.chorus
if no platform annotation: use local
if no local result: use platform; a coarse annotation is marked tentative
                    and drawn only as a secondary high point
if source is set to local: use local only
twin = local mark with the largest IoU against the platform main annotation,
       provided (start difference ≤ 3 s or IoU ≥ 0.3); otherwise none
main high point:
    platform precise                                  → platform start and end,
                                                        twin's peak if it lies inside
    coarse, start < 15% of the track                  → local main
    coarse, twin exists, twin confidence ≥ 0.5 × local main confidence → twin's start and end
    otherwise                                         → local main
other marks: platform secondary marks, then local marks, then the platform main annotation;
    add each one that overlaps no existing mark by more than 15% of the shorter passage,
    up to 5 marks in total
```

#### 4.11.2 Moods

NetEase returns moods, scenes and genres mixed together as tags. [`NeteaseMoodTags`](../../modules/platform/src/main/java/moe/ouom/neriplayer/platform/netease/insight/NeteaseMoodTags.kt) maps 140 tags by exact match to the 17 moods; tags such as KTV (karaoke) or 助眠 (sleep aid) are not converted and remain tags. The platform orders tags by relevance without giving scores, so the $k$-th mood (counting from 0, synonyms counted once) receives the weight $1/(1+0.35k)$ before normalisation: 0.574 and 0.426 for two moods, and 0.429, 0.318 and 0.253 for three.

A local mood is compatible only if it lies within 0.5 of some platform mood on the plane. With platform weights $p_m$ and compatible local weights $l_m$ summing to $g\le1$,

$$w_m=(1-0.35g)\thinspace p_m+0.35\thinspace l_m \tag{22}$$

The largest 4 are kept and renormalised. The share of incompatible moods is returned to the platform instead of being distributed among the remaining local moods, which would otherwise inflate a single remaining weak cue to 35%. Without platform moods the local result is used directly; when the user sets the source to local analysis, the priority is reversed and platform moods are ignored whenever local moods exist. Genre tags and BPM are each taken from the first source that provides them.

The earlier example continues here. Suppose the platform returns 怀旧, KTV, 欢快 (nostalgic, karaoke, happy), that is, longing 0.574 and happy 0.426. Local longing lies at distance 0 from platform longing, and sad lies 0.141 from longing; both are compatible, $g=1$, and the result is longing 59.6%, happy 27.7% and sad 12.8%. In a conflicting example, the platform returns only melancholy and the local result is longing 0.4, sad 0.3 and energetic 0.3. Energetic lies 0.714 from melancholy and is excluded, so $g=0.7$ and the result is melancholy 75.5%, longing 14.0% and sad 10.5%.

Of the 136 pairs formed from the 17 moods, 43 are more than 0.5 apart. The condition therefore mainly excludes clearly opposed combinations such as sad against euphoric and has practically no effect between neighbouring regions.

### 4.12 Aggregation in listening statistics

The listening time of a song is distributed according to its mood shares, so the times of all moods sum to the total listening time of recognised songs, and a song with 4 moods is not counted 4 times:

$$L_m=\sum_{\text{song }i} t_i\thinspace w_{i,m},\qquad share_m=\frac{L_m}{\sum_{m'}L_{m'}} \tag{23}$$

where $t_i$ is the listening time of song $i$ in the selected period and $w_{i,m}$ its merged share. For example, if the song merged in the previous section was played for 40 minutes and another song with sad 70% and lonely 30% for 20 minutes, the result is longing 23.8 minutes (39.7%), sad 19.1 minutes (31.9%), happy 11.1 minutes (18.4%) and lonely 6 minutes (10.0%), 60 minutes in total.

Songs without a result are excluded from the denominator, and the interface separately reports the number of recognised songs. Moods with a share of at least 1% are listed individually (PR #977) and the remainder are combined; if only one mood falls below 1%, it is still shown by name. Expanding a mood lists songs ordered by the time attributed to that mood, at most 30. Aggregation is computed on read and is not stored.

### 4.13 Execution, versions and privacy

#### 4.13.1 Scheduling during playback

```text
# Section 4.13.1: TrackInsightOwner
on change of song, matched platform track, settings or recording duration:
    cancel the previous run and start again
1. if the matched platform track changed: delete the old platform record (also while paused)
2. wait for 2.5 s of continuous playback (a pause restarts the timer)
3. in parallel:
   a. source is NetEase: query only the missing items; failures are not stored
   b. local:
        look up the database; if a result of the current revision exists: done
        wait for usable audio (complete cache checked every 6 s;
                               not in power-save mode or while paused)
        decode and extract features, checking for cancellation about once per packet
        if |decoded duration − playing duration| > max(6 s, 3%):
            give up; this audio is not retried in the current process
        look up the database again; compute only the items still missing;
        write in one transaction
```

Power-save mode stops decoding and analysis midway, and both restart from the beginning later. Reclamation of the decoder by the system is not counted as a failure and is retried at the next playback. Analysis runs on a single thread at background priority and processes one song at a time.

#### 4.13.2 Background job while charging

[`DownloadedInsightWorker`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/insight/DownloadedInsightWorker.kt) runs every 12 hours, requires the device to be charging with a battery that is not low, and first runs after a delay of 15 minutes. Each run lasts at most 8 minutes, because the system grants a single background job about 10 minutes; unfinished work continues with a linear back-off of 1 minute. The job reads only downloaded files and lyrics on the device and does not access the network. If a downloaded file is a different recording from the one that was played, the result computed from the played audio is kept.

#### 4.13.3 Storage and re-analysis

Results are stored in the table `track_insight` of the on-device database, with the primary key (song, source).

| Column | Contents |
|---|---|
| `chorus` | `start,end,peak,confidence` in milliseconds and thousandths, passages separated by semicolons, main high point first |
| `moods` | `mood,share in thousandths`, separated by semicolons, renormalised on read |
| `tags`, `bpm` | Genre and other tags; integer BPM |
| `subject`, `audio_ms` | Platform track number; duration of the recording to which the result belongs |
| `revision`, `updated_at` | Algorithm or parser revision; time written |

NULL in `chorus` or `moods` means that the item has not been queried, and an empty string means that it was queried without a result. The distinction is necessary; otherwise a song for which no mood can be determined would be analysed again at every playback. Unknown mood names are skipped individually, so an older version reading newly added moods does not discard the whole row. Moods, tags and tempo take part in cloud sync together with the listening statistics (`SyncTrackStat.moods`); chorus positions stay on the device. A merge keeps one entry per source, prefers the newer analysis revision and breaks ties in a fixed order, so every device arrives at the same result. Older versions skip the field, and the desktop edition does not read it yet and performs its own recognition.

| Existing record | Handling in revision 7 |
|---|---|
| Local revision 3 to 6 with matching recording duration | Keep high points, recompute only mood and BPM |
| Older revision, or a different recording | Analyse again; the background job defers to the result from playback when the recordings differ |
| Newer revision | Left unchanged, so that a downgrade does not overwrite it |
| Platform revision 1 whose plain tags match the new dictionary | Query the song wiki again; high points are not queried again |
| Platform confirmed that it has no result | Queried again after 14 days |

Recomputation takes place only at the next playback or while charging, and the old result is displayed until then. Lyrics that arrive after a result has been stored do not trigger recomputation either.

#### 4.13.4 Privacy

| Source setting | Network behaviour |
|---|---|
| NetEase (default) | Sends the song number to NetEase's chorus endpoint `/api/song/chorus` and to its song wiki, and queries the song duration when versions need to be checked. For songs from other platforms, platform results are used only if a NetEase track is matched and the durations differ by at most 1.5 s |
| Local analysis | Issues no network request for recognition; lyrics are limited to those already on the device |

Under both settings audio never leaves the device. The switches for high points and mood are both enabled by default and can be disabled separately; a disabled item is neither queried nor computed.

## 5. Data

The app ships with no corpus and no annotations. Its source code does contain fitted parameters: the weights of the high-point score and the 754 parameters of the small network in 4.7.2. The data below were used only for development and evaluation. FMA songs were selected by their individual licences; the licence terms of the other data were not verified for this document.

| Data | Use | Amount |
|---|---|---|
| Songs with NetEase chorus annotations (list not published, audio not redistributable) | Fitting the high-point weights | 95 songs, of which 65 are precise to the millisecond and 30 coarse |
| Songs with NetEase mood tags (overlap with the previous row not recorded) | Fitting the mood coefficients of revision 3, assessing agreement | 65 songs for comparison |
| DEAM [8] | Development and held-out sets for the cues of revision 4 | 120 excerpts reported, 546 exploratory, 214 held out |
| DEAM, a second selection | Revision 6 | 72 excerpts for development, 43 songs held out by track |
| University of Coimbra data [16] | Development of revision 6 | 161 excerpts |
| Pairs whose audio and lyric quadrants agree | Development of revision 6 | 119 pairs, excluding any overlap with the word-selection corpora |
| MERGE [9] validation set | Lyrics-only quadrant comparison | 356 songs |
| FMA [18] | Training the small network of revision 7 | 1,663 excerpts labelled by GPT-6.3 Astra; only CC BY, CC BY-SA, CC0 and public domain |
| DEAM [8] | Testing revision 7, not used for training | 1,743 excerpts |
| University of Coimbra data [16] | Testing revision 7, not used for training | 161 excerpts |
| ChineseLyrics, Spotify Million Song, Japanese Lyric, Kpop Lyric Datasets [17] | Selection of lexicon entries | 115,983 after filtering and deduplication |

NetEase chorus annotations and mood tags are both returned by the platform interface. The platform does not state whether they are produced by people or by an algorithm, nor how many annotators were involved. This document treats them as a reference, not as the outcome of a listening test. Neither the number of mood tags per song nor the frequency of each tag was kept, which limits the analysis possible in 7.2.

## 6. Experimental setup

The metrics are defined in the following table.

| Metric | Definition |
|---|---|
| At least one hit | Any high point produced by the algorithm overlaps the platform chorus annotation; the PR does not state the required amount of overlap |
| Intersection over union (IoU) | Overlap duration of two passages divided by the duration of their union; in cross-validation, at least 0.3 counts as found |
| Same rendition for the main high point | The main high point and the annotation fall on the same occurrence |
| Pearson correlation coefficient | Linear agreement between two series; 1 is perfect agreement, 0 no linear relation |
| Mean absolute error (MAE) | Mean absolute difference between prediction and annotation, on coordinates from 0 to 1 |
| Quadrant agreement | The coordinate weighted by mood shares, split at 0.5 into four quadrants, falls into the same quadrant as the annotation; the metric does not show whether the 17 labels are correct |

Cross-validation of high points is ten-fold on the 65 precisely annotated songs: each fold is held out in turn and the weights are fitted on the remaining songs. The step that adds similar passages was not cross-validated. The 214 held-out excerpts of revision 4 share no normalised artist name and no file hash with the development set; they were decoded as 44.1 kHz PCM16 without title, lyrics or platform tags. The 43 songs of revision 6 are held out by track only, and some artists also occur in earlier experiments.

Timings come from three environments: one physical phone (PR #971, model not recorded); an API 37 ARM64 emulator with 2 virtual CPUs, 4 GB of memory and a 96 MiB heap (PR #1040); and a JVM on a desktop computer, timing only the reading of cues (PR #1040).

The 95% intervals given in brackets are Wilson intervals computed separately from the original counts, and intervals for correlation coefficients use the Fisher transformation. They reflect sampling error only and exclude the optimistic bias of fitting and evaluating on the same songs.

## 7. Results

### 7.1 High points

The numbers below come from revision 3. Revisions 4 to 6 did not change the high-point algorithm, which a comparison of the sources confirms: the files for scoring, candidates, intensity, recurrence and lyric structure are identical.

| 65 precisely annotated songs | With lyrics | Without lyrics |
|---|---|---|
| Ten-fold cross-validation, annotated chorus found (IoU at least 0.3) | 83% | 72% |
| Ten-fold cross-validation, main high point on the annotated rendition | 54% | 42% |
| Same songs, at least one hit before adding similar passages | 85% | 77% |
| Same songs, at least one hit after adding them | 92% (60 songs) | 85% (55 songs) |
| Same songs, main high point on the annotated rendition | 38 songs | 28 songs |

The last three rows were obtained on the songs used to fit the weights and should be lower on other songs.

About 3 places are marked per song on average, and more marks make a hit more likely, so a random reference is required. Assuming a 240 s song in which the annotation and every mark last 28 s, and placing the marks at random with practically no mutual overlap, 40,000 simulated trials give the table below. This reference is calculated, with assumed song and passage lengths; the real lengths of the 65 songs were not used.

| Random placement | 240 s song | 210 s song |
|---|---|---|
| 1 mark, IoU above 0.3 | 14% | 16% |
| 3 marks, at least one with IoU above 0.3 | 40% | 47% |
| 3 marks, at least one with any overlap | 66% | 74% |

By this comparison, 92% is clearly above 66% to 74%, but far less striking than when viewed in isolation. The cross-validated 83% is more informative, since it applies the stricter IoU criterion, for which the random level lies between 14% and 47% depending on the number of marks. The 54% for the main high point corresponds to about 35 songs, with an interval of about 42% to 65%; without lyrics it is 42%, with an interval of about 30% to 54%. Choosing which rendition becomes the main high point remains largely unsolved, and the rendition chosen by the platform annotation is not necessarily the only correct answer.

### 7.2 Mood against platform tags

On 65 songs with mood tags, revision 3 shared at least one local mood with the tags in 44 songs (68%, interval 56% to 78%), and its top mood was among the tags in 17 songs (26%, interval 17% to 38%). For about three quarters of the songs, therefore, the top mood does not match the platform tags.

The distance of 26% from chance depends on the number of mood tags $k$ per song. If the top mood is drawn uniformly from the 17, the hit rate is $k/17$; if 4 different moods are drawn at random, the probability that at least one matches is $1-\binom{17-k}{4}/\binom{17}{4}$.

| Tags per song $k$ | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| Random hit rate of the top mood | 5.9% | 11.8% | 17.6% | 23.5% | 29.4% |
| Equivalent number of the 65 songs | 3.8 | 7.6 | 11.5 | 15.3 | 19.1 |
| At least one of 4 moods matches | 23.5% | 42.6% | 57.9% | 70.0% | 79.2% |

At an average of about 4.4 tags, uniform random choice would already reach 17 songs. Since the average was not recorded, the only conclusion available is that the result is above uniform chance with fewer than 3 tags and indistinguishable from it at about 4 tags.

A more important reference is the majority-class baseline, which always answers with the most frequent tag. The distribution of platform tags was not recorded, so this baseline cannot be calculated. If 17 of the 65 songs carry the same mood, sad for example, a constant answer would equal the top-mood result, and the available material cannot exclude this possibility. The top-mood agreement of 26% has therefore not been shown to be clearly above chance.

Two further points call for caution in interpreting these numbers. A comment in the revision 3 code states that the mood coefficients were fitted on real songs with mood labels, and the PR states that fitting and evaluation used largely the same songs, so the 17 songs are an optimistic estimate. Revisions 4 and 6 changed the formulas without repeating this comparison, and the agreement of the current version with platform tags is unknown.

Several explanations for the mismatch are possible, and the available data cannot separate them: the acoustic cues may be unable to distinguish neighbouring moods; the mood coordinates are set by hand; platform tags may reflect the lyrical theme, the artist's image and listeners' impressions more than the sound; and neighbouring labels (sad, melancholy, lonely) are partly interchangeable. The gap between 44 and 17 supports part of this account: the region is often correct, while the mood ranked first frequently is not.

### 7.3 Revision 4: relative cues (PR #993)

| Measurement | Before | After |
|---|---|---|
| 120 excerpts, number whose top mood changes after lowering the level by 6 dB | 35 | 0 |
| 120 excerpts, number whose top mood changes after lowering the level by 12 dB | 51 | 0 |
| 214 held-out excerpts, valence correlation | 0.512 | 0.710 |
| 214 held-out excerpts, arousal correlation | 0.639 | 0.706 |

213 of the held-out excerpts received a mood, and the correlations are computed over those pairs. The intervals are about 0.64 to 0.77 for valence and 0.63 to 0.77 for arousal.

The first two rows are stability checks: they show that the algorithm no longer depends on mastering level, but they say nothing about correctness. The last two rows are the most reliable external evidence in this document, because both artists and files are disjoint from the development set. Squared, they are about 0.50, so the coordinates explain about half of the variance of the annotations.

The rise of the valence correlation to the level of arousal should be interpreted with care. Equations (12) and (11) share cues such as bright, width, compression and attack, and the DEAM paper reports that the valence and arousal annotations of the 2013 and 2014 excerpts are highly correlated. A valence estimate that mainly reflects activation could also correlate well on such data, and the years to which the excerpts used here belong were not recorded. Because no partial correlation controlling for arousal was reported, the independent contribution of the valence cues cannot be determined.

Comparison with the literature can only be approximate. The $R^2$ values of Yang et al. [10], 58.3% and 28.1%, were obtained on different data. In Table 6 of the DEAM paper, the 2015 entries reach moment-by-moment correlations of 0.52 to 0.66 for arousal and at most 0.15 for valence; that evaluation concerns variation within a song, uses full songs and different music, and is a different task from the single value per excerpt computed here.

### 7.4 Revision 6: lexicon and tension cue (PR #1040)

In the table, "Before" refers to the previous build within the same PR, not to the previous formal release.

| Measurement | Before | After |
|---|---|---|
| Coimbra, 161 excerpts, sound only, quadrant agreement (development) | 73 | 79 |
| DEAM, 72 excerpts, sound only, quadrant agreement (development) | 43 | 45 |
| DEAM, 43 songs, quadrant agreement | 29 | 29 |
| DEAM, 43 songs, weighted valence MAE | 0.1127 | 0.1078 |
| DEAM, 43 songs, weighted arousal MAE | 0.1052 | 0.1095 |
| DEAM, 43 songs, raw acoustic valence MAE | 0.0990 | 0.0940 |
| 119 pairs, sound only, quadrant agreement (development) | 57 | 63 |
| 119 pairs, sound plus lyrics, quadrant agreement (development) | 80 | 82 |
| MERGE, 356 songs, lyrics only, quadrant agreement | 125 | 167 |
| 5,894 Chinese lyrics not used for word selection, at least one entry found | 4,754 (647 entries) | 5,344 (1,390 entries) |

Coimbra rises from 45% to 49%, the 72 DEAM excerpts from 60% to 63%, and MERGE from 35% to 47%. Uniform random choice over four quadrants gives 25%. The quadrant composition of these subsets was not recorded, so the majority-class baseline cannot be calculated; in the complete MERGE lyrics set the largest quadrant holds 710/2,568, or 27.6%, which serves as an approximate reference for the lyrics-only row. The best trained lyrics model in the same paper reaches an F1 of 75.05%, far above the lexicon approach, whose advantages are that it requires no training data and can identify the entries that contributed. The splits and metrics differ, so the comparison is one of magnitude only.

The 119 pairs show that lyrics are useful: 63 pairs agree with sound only and 82 with lyrics added. These data were, however, selected for agreement between the quadrants of sound and lyrics, which favours the lyrics.

Results on the 43 held-out songs are mixed: the valence error decreases, the arousal error increases, and the quadrant agreement is unchanged. The error of the weighted coordinate (0.1078) exceeds that of the raw acoustic coordinate (0.0940), because the weighted average of at most 4 moods pulls the coordinate towards the centre of those moods; mapping to named moods costs this amount of precision. The last row measures coverage, not accuracy.

### 7.5 Run time and cross-platform consistency

| Measurement | Result |
|---|---|
| Physical phone, CPU time for one analysis per song (revision 3) | Mostly 2 to 2.6 s |
| Emulator, 4-minute synthetic signal, feature extraction included, decoding excluded (revision 6, median after two warm-up rounds) | 373 ms, 806 ms |
| JVM, reading acoustic cues from existing features, median over 276 excerpts | 0.349 ms to 0.340 ms |
| Desktop Rust port, per song (desktop PR #150, release build) | 0.2 to 0.4 s |
| Desktop lexicon matching, 80 / 2,000 lines of mixed-language lyrics, Apple M5 (desktop PR #163) | 301 to 67 µs / 7.69 to 1.77 ms |

The two emulator runs differ by more than a factor of two, and the PR notes that host load fluctuated. Power consumption was not measured. The speed-up of lexicon matching comes from indexing phrases by their first character, so that each line checks only the first characters it contains.

The desktop edition ports only the mood analysis, without high-point detection, and uses the same constants and formulas. With identical decoded input, Kotlin and Rust agree in top mood and BPM on all 276 audio-only excerpts and 131 audio-plus-lyrics items, and the weighted coordinates differ by less than 0.000004, which shows that the port reproduces the original implementation on identical input. The decoders on the two platforms differ, so the same song may still yield slightly different results on two devices. On the desktop, online songs can be analysed only after they are fully cached, and there is no background job while charging.

### 7.6 Automated tests

The JVM tests of the analyser are located in [`analysis` under `src/test`](../../modules/playback/logic/src/test/java/moe/ouom/neriplayer/core/player/audio/analysis), 81 in total. They use songs synthesised by a script in which chords, melody, dynamics and drums are specified as parameters, so the true position of the chorus is known.

| Test class | Assertions |
|---|---|
| `TrackInsightAnalyzerTest` (26) | A repeated strong section becomes the main high point with a start error of at most 2.5 s; the transition from intro to verse is not a high point; a loud solo that does not recur loses to the chorus; with lyrics the start aligns to the corresponding line within 0.05 s; pure tones and noise receive no mood or BPM; reducing the gain to 0.06 leaves ranking and BPM unchanged and shares within 0.001; for a slow minor-key song without lyrics the first mood has low arousal and low valence; 76, 100 and 128 BPM are neither doubled nor halved; sample rates from 1 to 8 kHz stay in bounds; analysis can be aborted midway |
| `TempoEstimatorTest` (7) | Uniform pulses from 72 to 140 BPM are within 1; 120 BPM with alternating accents gives 60; flat, invalid and too-short envelopes yield no tempo |
| `RealFftTest` (4) | The FFT agrees with direct computation; low frequencies are retained and the specified high frequencies removed; block splitting does not affect the result |
| `LyricEvidenceTest`, `LyricVocabularyTest` (12, 13) | Negation, double negation, fixed phrases, quotation marks and full-width characters in four languages; repeated lines count at most twice; lyrics cannot make a fast song sad |
| [`MoodNetworkTest`](../../modules/playback/logic/src/test/java/moe/ouom/neriplayer/core/player/audio/analysis/mood/MoodNetworkTest.kt) (8) | The features of four real recordings give the same outputs as the training script; raising the volume does not change the result, and the shares of the pitch classes do not depend on the key; the rules decide alone when measurements are missing; parts are about 30 s long; silence yields no result; rules and network have equal weight |
| `ChorusWindowsTest`, `LyricSheetTest` (6, 6) | Candidate passages fall on lyric lines; evenly spread lyrics are not treated as a time axis; echoed lines are not treated as repeated renditions |

The merge rules have a further 15 tests (`InsightFusionTest`); playback scheduling, cache revisions and reading and writing have their own test classes; and an instrumented test checks that 96 kHz FLAC inside an MP4 container can be decoded.

Synthetic signals can only verify that the rules execute as designed, not that the results agree with perception. No automated test measures accuracy on real songs or the effect of mobile codecs on the features.

### 7.7 Revision 7: the small network

"Before" denotes the handwritten cues of revision 6 and "after" the equal mixture the app uses, both from audio alone. The intervals are 95% intervals of the difference from a paired bootstrap with 1,000 resamples.

| Data | Measure | Before | After | Interval of the difference |
|---|---|---|---|---|
| Coimbra, 161 excerpts, labelled by people | Valence correlation | 0.224 | 0.366 | +0.082 to +0.197 |
| | Arousal correlation | 0.855 | 0.888 | +0.019 to +0.048 |
| | Quadrant agreement | 50.3% | 57.1% | +2.5 to +12.4 |
| DEAM, 1,743 excerpts, labelled by people | Valence correlation | 0.662 | 0.591 | −0.088 to −0.053 |
| | Arousal correlation | 0.693 | 0.706 | +0.003 to +0.022 |
| | Quadrant agreement | 64.1% | 60.4% | −5.4 to −2.0 |
| | Mean of the agreement within each quadrant | 47.1% | 46.4% | −2.5 to +1.1 |
| FMA, 1,663 excerpts, labelled by GPT, cross-validated | Valence correlation | 0.375 | 0.636 | +0.236 to +0.288 |
| | Arousal correlation | 0.703 | 0.779 | +0.067 to +0.086 |
| | Quadrant agreement | 52.8% | 60.6% | +5.8 to +9.6 |

The three datasets do not agree, and each needs its own comment.

The gain is largest on FMA, but its labels come from the annotator used for training. It shows only that the network has learned GPT's judgement and is not by itself evidence of higher accuracy.

Coimbra was labelled by people and selected by quadrant, and its valence and arousal are almost unrelated (correlation −0.07). An improvement here therefore cannot come from equating intense with happy. Most of it comes from the 45 excerpts with high arousal and low valence, where the share classified correctly rises from 18% to 31%. The dataset is small, however, and had already been used while developing the rules of revision 6.

The lower valence score on DEAM is a real loss. Valence and arousal correlate at 0.59 there, and 1,305 of the 1,743 excerpts lie in the quadrants "quiet and low" or "intense and happy", which suits rules that follow activation. The network no longer treats every quiet song as sad, and agreement within "quiet and low" falls from 83% to 69%. The cues of revisions 4 and 6 had also been adjusted with part of DEAM in view.

What the user sees are the names of moods, so the result after mapping to the 17 moods was counted as well. "Far off" means a distance of more than 0.4 between the coordinates of the mood and the label, about that from relaxed to lonely.

| Measurement | Before | After |
|---|---|---|
| FMA, first mood among the moods heard | 37.5% | 43.0% |
| FMA, first mood heard is listed | 41.3% | 50.8% |
| FMA, at least one mood in common | 71.0% | 79.7% |
| Coimbra, first mood far off | 37.9% | 32.3% |
| Coimbra, every listed mood far off | 11.2% | 8.1% |
| DEAM, first mood far off | 2.8% | 4.3% |
| DEAM, every listed mood far off | 0.8% | 0.7% |

For reference, the mood heard most often in FMA is energetic, which occurs in 47.0% of the excerpts; always answering energetic would score 47.0% in the first row, more than the present 43.0%. The first mood remains unreliable, and it is more appropriate to read the listed moods as a group.

Reading the mood from existing features now takes about 6.2 ms per song instead of about 3.4 ms (JVM on an Apple M5, a four-minute song in 8 parts). Most of the increase comes from estimating the tempo again for each part; the network itself needs fewer than 10,000 multiplications. Feature extraction is unchanged and takes several hundred milliseconds to more than two seconds on a phone (7.5), so the total grows by an amount of the order of one per cent. The outputs of the Kotlin code and the training script differ by at most $8.2\times10^{-7}$ over 1,668 excerpts.

## 8. Negative results and abandoned approaches

### 8.1 Identifying the chorus by repetition

The classic approach regards the most repeated section as the chorus. The rationale recorded in a code comment is that verses recur as well: recurrence can establish where else a passage occurs but not whether it is the chorus, so recurrence is not part of equation (19) and serves only to locate repeated renditions. No comparison figures from a version including such a term were kept, so the size of the loss cannot be assessed.

### 8.2 Marking a single place

In cross-validation the main high point falls on the annotated rendition in only 54% and 42% of songs. A code comment notes that some songs have two high points of different character and that in others verse and chorus are hard to rank, so committing to a single place often misses; the implementation therefore marks several places with similar evidence. The rate of at least one hit rose from 85% to 92% (55 to 60 songs), and from 77% to 85% without lyrics (50 to 55 songs). A larger number of marks raises this metric by itself, and the contributions of better judgement and of quantity were not measured separately.

### 8.3 Adopting platform annotations directly

The initial implementation used platform annotations directly as the main high point. Of the 30 coarse annotations, 17 lie in the first 15% of the song, which places the drawn main high point in the intro or the verse. Coarse annotations now require confirmation by the local result. The classification rule can misjudge as well: a precise annotation that happens to fall on whole half seconds is treated as coarse. If milliseconds were uniformly distributed, the probability that both ends are multiples of 500 would be only $1/500^2$, which is negligible.

### 8.4 Absolute loudness as a cue

Arousal in revision 3 was $0.12+0.28\thinspace loud+0.36\thinspace bright+0.26\thinspace drive-0.15\thinspace consonant$, where loud mapped the 70th percentile of weighted loudness linearly from −20 to −6 dB onto 0 to 1. Lowering a recording by 6 dB therefore reduced loud by $6/14=0.43$ and arousal by 0.12; lowering it by 12 dB reduced arousal by 0.24, enough to cross several moods. The old onset envelope also flattened as the level decreased, so that even the BPM changed. The top mood changed in 35 and 51 of 120 excerpts respectively; with quantities relative to the song, both numbers are 0.

The old valence was $0.56+0.27\thinspace punch-0.29\thinspace swell$, with a minimum of 0.27. Melancholy has a valence of 0.15 and lonely 0.24 at the same arousal, so from sound alone lonely was always closer than melancholy, and melancholy could never rank first.

A comment in revision 3 also records that, on the songs used at that time, mode and tempo were almost uncorrelated with the polarity of the mood and were therefore left out of the formula. Revision 4 reintroduced the major/minor triad cue. The only evidence supporting this change is the overall result in 7.3; no ablation of individual cues was performed.

### 8.5 Producing a mood for every input

Revision 3 produced 50 mood results and 21 BPM values for 50 sustained pure tones. With the variation check, neither these 50 tones nor another 50 at two other sample rates produce a result. A side effect is that very steady music may receive no label; the rate of such false rejections on real songs was not counted, and in the DEAM held-out set it is 1 of 214 excerpts.

### 8.6 Word-count lyric matching

The original lexicon did not handle negation, so 不难过 ("not sad") was counted as sad; #991 added local negation. #1040 further distinguished 离别难过 ("sad at parting") from the consoling 别难过 ("don't be sad"). In #1040 the lexicon grew from 226 to 1,390 entries, with an intermediate version of 647. Among Chinese lyrics not used for word selection, the share with at least one entry found was 81% with 647 entries and 91% with 1,390 entries; the remaining 9% still have no lexical evidence.

### 8.7 The assumption of two onsets per beat

The old tempo estimator reported 60 BPM for an equally spaced, unaccented 120 BPM signal, for the reasons given in 4.4.4. Revision 6 first checks for one onset per beat, and all 60 runs on three kinds of four-minute synthetic signals gave 120 BPM. The BPM of 276 real recordings did not change at all, which indicates that such uniform signals are rare in real music; the correction is verified only on controlled signals. The octave-error rate on real songs has not been measured.

### 8.8 Negative songs with high arousal

All 8 additional quadrant agreements of revision 6 on the development sets belong to this category, yet only 6 of the 45 such excerpts in the Coimbra data are classified correctly, 13%; for the other 116 excerpts of the same data the figure is 73, or 63%.

The formulas explain part of this. Angry and intense music is usually bright, broad in register, dynamically flat and strongly accented, and in equation (12) all of these properties raise valence. Consider an invented heavy track with an onset-envelope 90th percentile of 0.55, clarity 0.18, 150 BPM, 6.5 onsets per second, centroid 3,000 Hz, harmonicity 0.85, bass share 0.40, $W=14$, $D=2$ dB and a triad difference of −0.03. The pronounced drums give an attack of 0.83, leaving only 0.17 of the tension term, so $V=0.62$; euphoric ranks first and tense sixth. Weakening the drums to 0.28 and the clarity to 0.12, with all else unchanged, lowers $V$ to 0.33, and only then does tense rank first. The tension cue therefore captures only music without clear accents. In addition, tense is the only mood in the high-arousal, low-valence quadrant, so no closer target exists.

The small network of revision 7 targets this problem. In the same 45 Coimbra excerpts the share classified correctly rises from 18% (8 excerpts) to 31% (14 excerpts), so most are still wrong. The starting point differs from the 6 excerpts above because that count uses the coordinates weighted by the listed moods, and this one the raw acoustic coordinates.

### 8.9 The system extractor

The system `MediaExtractor` cannot read 96 kHz FLAC inside an MP4 container, so high-resolution downloads never received a result. The Media3 extractors replaced it, and one such file is kept in the repository for an instrumented test.

## 9. Limitations and threats to validity

### 9.1 Evaluation

- The high-point weights were fitted on 95 songs, and the 65 songs used for evaluation are a subset of them. Cross-validation covers only the scoring step, and there is no independent test set.
- The reference annotations come from the platform. There was no listening panel, and agreement between listeners was not measured. The origin and quality of platform tags are unknown, and their distribution was not kept, so the majority-class baseline cannot be calculated.
- The top-mood agreement of about 26% with platform tags (17 of 65 songs) has not been shown to be clearly above chance: the number and distribution of tags per song were not recorded, uniform random choice reaches the same level at about 4 tags per song, and the majority-class baseline cannot be calculated. The comparison applies only to revision 3 and was made on the songs used to fit its coefficients; revisions 4 and 6 changed the formulas without repeating it, so the agreement of the current version with platform tags is unknown.
- The 17 mood coordinates, the cue weights and the lexicon evidence constants are all set by hand. Quadrant agreement, correlations and MAE cannot show that the 17 labels are reliable.
- Most improvements of revision 6 appear on development sets that were used to tune the rules. The held-out set of 43 songs is too small and shares artists with earlier experiments.
- There is no evaluation by language or genre and no ablation of individual cues.
- The small network of revision 7 was trained on labels heard by GPT-6.3 Astra and inherits its biases. FMA consists mainly of independent artists and of electronic, rock and experimental music with very few Chinese, Japanese or Korean pop songs, so the genres most common in the app are under-represented. On DEAM it is worse than the rules (7.7).
- CPU time was measured on only one physical phone, and power consumption was not measured. PR #1040 records that revision 6 was not tested on a physical device, and as of 2026-12-21 there is no other record of testing on a physical device.
- AI assistance was used in development: PR #971 declares Claude Opus 5.5 for development and GPT-6.3 Astra for review, and PRs #991, #992, #993 and #1040 declare OpenAI Codex (GPT-6). There is no record of a systematic review of the lexicon entries by native speakers.

### 9.2 Known failure cases

- Angry or oppressive songs with heavy drums lean towards euphoric and energetic, for the reason given in 8.8.
- Triple metre and dotted rhythms: equation (8) sums over binary levels, and a code comment states the assumption that popular music is almost always in binary metre. The tempo of waltz-like songs easily falls on the wrong level.
- A song that changes tempo midway receives a single BPM, and its clarity is low, which in turn lowers regularity.
- A chorus that is quieter than its surroundings: $lift$, $standing$ and $bright$ all work against it, leaving only lyrics and boundaries; without lyrics it is likely to be missed.
- If the chorus starts at second 0 of the song, $lift$ is fixed at 0.
- Recordings at 32 kHz are not decimated, so a cell lasts only 0.256 s; smoothing and local means defined in frames become shorter, the centroid can reach higher frequencies, and the values are not fully comparable with other sample rates. The same kind of difference exists between 44.1 kHz and 48 kHz on a much smaller scale.
- If the decoder outputs more than two channels, only the first two are used. When a 5.1 mix places the vocals in the centre channel, they may be absent from the analysis altogether.
- The lexicon matches surface forms and does not model irony, quotation, narrative perspective or meaning across lines; 我曾经很快乐 ("I used to be happy") still counts as happy.
- When a song is transposed, its centroid and bands move with it. The network hears a version in a higher key as slightly brighter, and the leading mood may change.
- Band levels have a floor of −100 dB. When a recording is far quieter than usual, the weakest bands reach the floor first, and the output of the network shifts slightly.
- Mood is a single conclusion for the whole song and does not describe change over time. A song that begins subdued and ends uplifting falls into the middle region, where dreamy, longing and romantic are located.

## 10. Reproduction

All algorithms, the lexicon, the tests and the synthetic song generator are public under GPL-3.0. The tests are run with the following commands.

```bash
./gradlew :playback:logic:testDebugUnitTest --tests '*audio.analysis*'
./gradlew :model:testDebugUnitTest --tests '*InsightFusionTest*'
```

The worked examples use only the formulas and tables in this document and can be verified by hand or with a script of a few dozen lines; the lexicon statistics in 4.8.2 can be counted directly from the source.

The following are not public: the list and audio of the 95 songs, the fitting scripts, and the evaluation scripts and itemised outputs for the public datasets. The public datasets listed in Section 5 can be obtained from their home pages, but the repository alone does not allow the tables in Section 7 to be reproduced exactly. For the desktop implementation, see [NeriPlayer-Desktop #150](https://github.com/cwuom/NeriPlayer-Desktop/pull/150) and [#163](https://github.com/cwuom/NeriPlayer-Desktop/pull/163).

## 11. Version history

Merge and release times are in UTC.

| Date | Change | Source |
|---|---|---|
| 2026-12-16 | First commit; PR #971 merged the same day, local revision 3, database raised to version 25 | `5521c96dc`, #971 |
| 2026-12-17 | Listening statistics list every mood with a share of at least 1% | #977 |
| 2026-12-17 | Mood analysis ported to the desktop edition | Desktop #150 |
| 2026-12-18 | Local negation | #991 |
| 2026-12-18 | No mood or BPM when variation is insufficient | #992 |
| 2026-12-18 | Cues relative to the song | #993 |
| 2026-12-18 | Local revision 4, recomputing only mood and keeping high points; followed by a fix to the cached recording duration | #994, #1001 |
| 2026-12-18 | Formal release NeriPlayer-29bc2168b.12181817, containing local revision 4 | Release page |
| 2026-12-20 | Lexicon expanded from 226 to 1,390 entries, platform tags from 30 to 140, one-onset-per-beat check and tension cue added, local revision 6; revision 5 existed only during development of this PR | #1040, desktop #163 |
| 2026-12-20 | Formal release NeriPlayer-3a1efb048.12210310, containing local revision 6 | Release page |
| 2026-12-21 | Version 1.0 of this document, code checked against master `24621b0b3` | This document |
| 2026-12-29 | Small network added to the mood part with the same weight as the rules, local revision 7; version 1.1 of this document | [#1313](https://github.com/cwuom/NeriPlayer/pull/1313) |

## 12. References

1. J. A. Russell. A circumplex model of affect. *Journal of Personality and Social Psychology*, 39(6), 1980. [doi:10.1037/h0077714](https://doi.org/10.1037/h0077714)
2. M. A. Bartsch, G. H. Wakefield. Audio thumbnailing of popular music using chroma-based representations. *IEEE Transactions on Multimedia*, 7(1), 2005. [doi:10.1109/TMM.2004.840597](https://doi.org/10.1109/TMM.2004.840597)
3. M. Goto. A chorus section detection method for musical audio signals and its application to a music listening station. *IEEE Transactions on Audio, Speech, and Language Processing*, 14(5), 1783–1794, 2006. [doi:10.1109/TSA.2005.863204](https://doi.org/10.1109/TSA.2005.863204)
4. J. Foote. Visualizing music and audio using self-similarity. *ACM Multimedia*, 1999. [doi:10.1145/319463.319472](https://doi.org/10.1145/319463.319472)
5. J. Foote. Automatic audio segmentation using a measure of audio novelty. *IEEE ICME*, 2000. [doi:10.1109/ICME.2000.869637](https://doi.org/10.1109/ICME.2000.869637)
6. J. P. Bello et al. A tutorial on onset detection in music signals. *IEEE Transactions on Speech and Audio Processing*, 13(5), 2005. [doi:10.1109/TSA.2005.851998](https://doi.org/10.1109/TSA.2005.851998)
7. ITU-R BS.1770-5. Algorithms to measure audio programme loudness and true-peak audio level, 2023. [itu.int](https://www.itu.int/rec/R-REC-BS.1770)
8. A. Aljanaki, Y.-H. Yang, M. Soleymani. Developing a benchmark for emotional analysis of music. *PLOS ONE*, 12(3), 2017. [doi:10.1371/journal.pone.0173392](https://doi.org/10.1371/journal.pone.0173392), [DEAM home page](https://cvml.unige.ch/databases/DEAM/)
9. P. L. Louro et al. MERGE: A bimodal audio-lyrics dataset for static music emotion recognition. [arXiv:2407.06060](https://arxiv.org/abs/2407.06060), [Zenodo 13939205](https://zenodo.org/records/13939205)
10. Y.-H. Yang, Y.-C. Lin, Y.-F. Su, H. H. Chen. A regression approach to music emotion recognition. *IEEE Transactions on Audio, Speech, and Language Processing*, 16(2), 448–457, 2008. [doi:10.1109/TASL.2007.911513](https://doi.org/10.1109/TASL.2007.911513)
11. T. Eerola, J. K. Vuoskoski. A comparison of the discrete and dimensional models of emotion in music. *Psychology of Music*, 39(1), 18–49, 2011. [doi:10.1177/0305735610362821](https://doi.org/10.1177/0305735610362821)
12. D. P. W. Ellis. Beat tracking by dynamic programming. *Journal of New Music Research*, 36(1), 51–60, 2007. [doi:10.1080/09298210701653344](https://doi.org/10.1080/09298210701653344)
13. F. Gouyon et al. An experimental comparison of audio tempo induction algorithms. *IEEE Transactions on Audio, Speech, and Language Processing*, 14(5), 1832–1844, 2006. [doi:10.1109/TSA.2005.858509](https://doi.org/10.1109/TSA.2005.858509)
14. M. Taboada et al. Lexicon-based methods for sentiment analysis. *Computational Linguistics*, 37(2), 267–307, 2011. [doi:10.1162/COLI_a_00049](https://doi.org/10.1162/COLI_a_00049)
15. X. Hu, J. S. Downie. Improving mood classification in music digital libraries by combining lyrics and audio. *JCDL*, 159–168, 2010. [doi:10.1145/1816123.1816146](https://doi.org/10.1145/1816123.1816146)
16. University of Coimbra MIR group, dataset downloads: [mir.dei.uc.pt](https://mir.dei.uc.pt/downloads.html)
17. Lyric corpora: [ChineseLyrics](https://github.com/dengxiuqi/ChineseLyrics), [Spotify Million Song](https://huggingface.co/datasets/sebastiandizon/spotify-million-song), [Japanese Lyric](https://huggingface.co/datasets/skytnt/japanese-lyric), [Kpop Lyric Datasets](https://github.com/EX3exp/Kpop-lyric-datasets)
18. M. Defferrard, K. Benzi, P. Vandergheynst, X. Bresson. FMA: A dataset for music analysis. *ISMIR*, 2017. [arXiv:1612.01840](https://arxiv.org/abs/1612.01840)
