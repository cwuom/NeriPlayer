[English](./README_EN.md) | [中文](./README.md)

# Benchmark summary

> Document version 1.0, 2026-12-21, for master `24621b0b3`; the version behind each section is given in the corresponding document. This page only collects the main numbers of the [research documents](../research/README_EN.md), which define the metrics, data splits and full limitations.

## Notes

In the "Source" column, "public" means the number can be found on a release page, in a pull request, in an issue or in a repository file; "log" means it comes from experiment records that are not public; "reproducible" means commands in this repository reproduce it. Arrows indicate the better direction. Numbers in different sections come from different devices and code versions and are not directly comparable.

## Test environments

| Code | Device | Used for |
|---|---|---|
| A | OnePlus 15, Snapdragon 8 Elite Gen 5 (SM8850), 16 GB, Android 17 | Vocal separation; time and memory of lyric alignment; folder migration |
| B | Xiaomi 14 Pro, Snapdragon 8 Gen 3 (SM8650), 11.4 GB of memory reported by the system, Android 16 | Vocal separation |
| C | PC, NVIDIA RTX 5070 Ti 16 GB, PyTorch 2.14 | Audio quality |
| D | Mac with Apple silicon | Alignment time, DSP host tests, data sync time |
| E | x86-64 Android emulator on a PC | Lyric alignment end to end |
| F | API 37 ARM64 emulator, 2 virtual CPUs, 4 GB of memory | Mood analysis time |
| G | Windows desktop JVM, client and server on one machine | Loopback test of LAN clock synchronization |

Controlled measurements used two flagship phones only; mid-range and low-end phones are not covered. For mid-range phones there is one user report: the standard vocal separation model on a Dimensity 8100 takes about 8 s for the first start, then streams without stutter (Section 7.1 of [vocal separation](../research/vocal-separation_EN.md)).

## 1. Vocal separation

50 test songs of MUSDB18-HQ, vocals, environment C. The Ultra models use simulated 8-bit phone quantization with 4% window overlap. In the "wrongly removed" column, `nvs-p-v5` was measured with 8-bit weights and the others with floating-point weights, so the values cannot be subtracted directly (`nvs-p-v4` with 8-bit weights: 1.11%). The smallest overlap in the app is 6%.

| Model | uSDR ↑ | cSDR ↑ | Wrongly removed ↓ | Source |
|---|---:|---:|---:|---|
| `nvs-p-v5` | 10.90 dB | 10.77 dB | 0.98% | Public, [per-song results and code](https://github.com/cwuom/neri-vocal-separation) |
| `nvs-p-v4` | 10.80 dB | 10.64 dB | 1.04% | Public, [release page](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v3) |
| Initial pruned weights (musetric), i.e. the weights of `nvs-p-v1`, also with a 7.7 s window | 10.73 dB | 10.60 dB | 1.63% | Public, same page |
| `nvs-m-v1`, 50% overlap, floating point | 7.69 dB | 7.46 dB | — | uSDR public, cSDR from the log |

The main difference between `nvs-p-v5` and `nvs-p-v4` is not SDR but the accompaniment under the vocals. The table gives results on the test set from public data; the two rows on held notes are medians over 47 songs, missing and residual are means over 50.

| Metric | `nvs-p-v4` | `nvs-p-v5` |
|---|---:|---:|
| Held instrument notes weakened by 3 dB or more ↓ | 15.1% | 9.0% |
| Flutter of held notes ↓ | 3.65 dB | 3.17 dB |
| Missing accompaniment ↓ | 3.67 dB | 2.57 dB |
| Residual ↓ | 1.66 dB | 1.80 dB |

Time to process 1 second of audio, and extra energy of the whole phone (screen off, two runs each), for `nvs-p-v4`, from the release page. `nvs-p-v5` has the same computation graph; its energy was not measured separately:

| Device | CPU, 1 thread | CPU, 2 threads | NPU | GPU |
|---|---:|---:|---:|---:|
| A, time ↓ | 237 ms | 172 ms | 95 ms | 87 ms |
| B, time ↓ | 494 ms | 322 ms | 107 ms | Not measured |
| A, energy ↓ | 0.51 J | Not measured | 0.21 J | 0.46 J |
| B, energy ↓ | 2.19 J | 1.90 J | 0.42 J | Not measured |

The GPU column was measured on 2026-12-29 with `nvs-p-v5` and the runtime `nvs-gpu-1`; the three energy rounds were 0.49, 0.45 and 0.44 J. In the same session one CPU thread took 237 ms and 0.48 J, and the NPU 75 ms and 0.24 J.
The NPU time of device A was measured before an optimization; after [#1027](https://github.com/cwuom/NeriPlayer/pull/1027) it is about 75 ms. The new NPU kernel of `vocal-separation-v4` reduces the time per window by about another 13%, and the SME package for the CPU reduces the single-thread time by about 5% (both on device A). See section 8 of [vocal separation](../research/vocal-separation_EN.md).

## 2. Lyric alignment

A single model, `nla-t-v2` (`nla-t-v3` has the same weights), no line times, the mix as input, English songs:

| Test set | Mean error ↓ | Median error ↓ | Within 0.3 s ↑ | Source |
|---|---:|---:|---:|---|
| 20 English JamendoLyrics songs (6 were used for tuning) | 0.246 s | 0.045 s | 94.7% | Public, [code archive](https://doi.org/10.5281/zenodo.25461416) |
| 14 of them | 0.317 s | 0.046 s | 93.3% | Public, same |

Version 2 (single model) and version 3 (two-model consistency check) with the same app code, on eight test sets with 8,629 lines in total, from the [release page of version 3](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3):

| Metric | Line times, version 2 | Line times, version 3 | No line times, version 2 | No line times, version 3 |
|---|---:|---:|---:|---:|
| Correct-display rate ↑ | 88.2% | 89.9% | 76.4% | 76.3% |
| Wrongly displayed lines ↓ | 94 | 77 | 509 | 290 |
| Words within 0.3 s ↑ | 86.6% | 87.8% | 83.9% | 85.5% |

The correct-display rate is the share of lines shown word by word whose start lies within 1 s of the reference; wrongly displayed lines are lines shown word by word that are misplaced or absent from the audio. The eight test sets include versions with attenuated vocals, heavy slurring and amplified accompaniment, and are harder than ordinary songs; some songs were used to select parameters or to find errors, so the results may be slightly optimistic. The evaluation in the public code archive omits 3 recordings that cannot be shared (8,502 lines); its figures are given in Section 8.4 of [lyric alignment](../research/lyrics-alignment_EN.md). In version 3 each model runs one inference pass, but decoding happens once, so the total time on a phone is about 1.5 times that of version 2.

OnePlus 15 (environment A), a 4-minute song with line times, from opening the audio to the word times, from the [release page](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) and the log:

| Version 2 → version 3 | App default setting, 1 thread | Simulated weaker chip, 2 threads |
|---|---:|---:|
| Total time ↓ | 0.89 → 1.31 s | 1.56 → 2.36 s |
| Inference CPU time (incl. decoding) ↓ | 0.83 → 1.18 s | 2.03 → 3.33 s |
| Extra memory at the peak ↓ | 22 → 28 MB | 23 → 28 MB |

Three English songs, 653 s in total; each cell is the median of 30 runs, scaled to 4 minutes. The app's alignment code was run from the command line while the phone was in normal use and playing music. The weaker chip is simulated by hiding the SME and i8mm instructions and using cores 0 to 5 only; real mid-range phones are slower.

| Time (environment D) | Value |
|---|---|
| Network, per 20 s window | 12.6 to 13.1 ms (single-graph export of `nla-t-v1`) |
| Alignment with line times, songs of 217 s on average | 27 ms |

Power consumption and other phone models were not measured. See section 8 of [lyric alignment](../research/lyrics-alignment_EN.md).

## 3. Music mood and high points

| Measurement | Result | Source |
|---|---|---|
| 65 songs, ten-fold cross-validation, chorus labelled by the platform was found (with / without lyrics) ↑ | 83% / 72% | Public, [implementation notes](../implementation.md) |
| Same, main high point in the same repetition as the label ↑ | 54% / 42% | Same |
| 214 held-out DEAM clips, correlation of valence / arousal, revision 4 ↑ | 0.710 / 0.706 | Public, [#993](https://github.com/cwuom/NeriPlayer/pull/993) |
| 43 held-out DEAM songs, same quadrant, revision 6 ↑ | 29 / 43 | Public, [#1040](https://github.com/cwuom/NeriPlayer/pull/1040) |
| 161 Coimbra excerpts, labelled by people, same quadrant, revision 6 → 7 ↑ | 50.3% → 57.1% | [Music mood](../research/music-emotion-recognition_EN.md) 7.7 |
| 1,743 DEAM excerpts, labelled by people, same quadrant, revision 6 → 7 ↑ | 64.1% → 60.4% (worse) | Same |
| Physical phone, CPU time for one analysis per song, revision 3 ↓ | Mostly 2 to 2.6 s | Public, [#971](https://github.com/cwuom/NeriPlayer/pull/971) |
| Emulator (environment F), 4-minute synthetic signal, without decoding, revision 6 ↓ | 373 ms and 806 ms (two runs) | Public, #1040 |

For reference, placing marks at random with assumed song and section lengths gives 14% to 16% with 1 mark and 40% to 47% with 3 marks (intersection over union above 0.3). These are calculated values and do not use the real lengths of the 65 songs. See section 7 of [music mood and high points](../research/music-emotion-recognition_EN.md).

## 4. Audio DSP

Synthetic signals at 48 kHz. "After" was run again on 2026-12-20 in environment D with `c20c97121` and is reproducible; "before" comes from [#533](https://github.com/cwuom/NeriPlayer/pull/533).

| Kick drum near full scale, +6 dB bass | Before | After |
|---|---:|---:|
| Net bass boost ↑ | 1.5 dB | 1.7 dB |
| Level swing of the 1 kHz component ↓ | 2.8 dB | 0.08 dB |
| Times the limiter acted ↓ | 124 | 0 |

There is no measurement of CPU load or energy on a phone. See section 7 of [audio DSP](../research/audio-dsp_EN.md).

## 5. USB exclusive output

Pass conditions of the host tests, reproducible:

| Property | Threshold | Recalculated from the formulas |
|---|---|---|
| 44.1→48 kHz, largest error for a 1 kHz sine | < 1×10⁻³ | 4.8×10⁻⁶ |
| 192→48 kHz, residual peak of a folded 30 kHz sine | < 0.5×10⁻³ | 4.1×10⁻⁶ |
| Heap allocations in 1000 steady-state writes and reads | 0 | Not applicable |

The thresholds are the pass conditions of the tests, not measured limits. The last column was calculated with a script from the filter formulas and was not measured on a device. There is no bit-by-bit loopback capture and no CPU measurement after the fix for [#662](https://github.com/cwuom/NeriPlayer/issues/662). See section 7 of [USB exclusive output](../research/usb-exclusive-output_EN.md).

## 6. Synchronized playback

Environment G, 240 probe pairs in 4 runs, from the [result file](../../tools_pub/beatsync-prototype/results/websocket-summary.json) in the repository:

| WebSocket server | Round trip p50 ↓ | p95 ↓ | p99 ↓ |
|---|---:|---:|---:|
| Java-WebSocket (adopted) | 1.1323 ms | 1.6761 ms | 1.8668 ms |
| Ktor CIO | 1.3848 ms | 2.0774 ms | 3.8499 ms |

This is the round trip inside one computer, **not** the difference in sound between two phones, which has not been measured. See section 6 of [synchronized playback](../research/synchronized-playback_EN.md).

## 7. Data sync

One library reported by a user, about 2,900 songs, counting only archive objects and the manifest, from [#1041](https://github.com/cwuom/NeriPlayer/pull/1041):

| Change | V4 | V5 |
|---|---:|---:|
| First upload ↓ | 1,881 KB | 1,914 KB |
| Playing 1 song ↓ | 544 KB | Less than 1 KB |
| Editing 1 set of lyrics ↓ | 849 KB | 5 KB |

A synthetic library with 20,000 songs and 40,000 different lyrics completes a sync within a 384 MB heap. The figure comes from the same pull request; nothing was tested on a phone or against real servers. See section 8 of [data sync](../research/data-sync_EN.md).

## 8. Library management: scanning and folder migration

Environment A, internal storage; source: log. Synthetic library of 1,000 songs, 4,500 files, about 445 MB. One run per configuration unless noted. The "previous version" is `24621b0b3`, which had already been optimized several times; it is not an unoptimized baseline.

| Scanning 1,000 songs ↓ | Version | Time |
|---|---|---:|
| Background scan after a cold start, metadata reused (4 starts) | `24621b0b3` | 0.7 to 1.9 s |
| Folder chosen for the first time, all metadata read | `24621b0b3` | 4.6 s |

| Migration | Previous version | This version (#1072) |
|---|---:|---:|
| Complete migration ↓ | 11 min 50 s | 3 min 18 s |
| Killed during deletion, from reopening to completion ↓ | Did not finish | 58 s |

| Single comparison | Reference | Adopted approach |
|---|---:|---:|
| Deleting about 3,650 source files in a resumed cleanup ↓ | 110 s (one by one; a development version) | 33 to 37 s (conditional batch) |
| Throughput of committing new files with 8 threads ↑ (microbenchmark) | 14 files/s (folder lock) | 48 files/s (no lock) |

The rows were measured on different commits; #1072 does not change scanning. Downloading has no comparison under equal conditions, adding a single song was not timed separately, and SD cards and other phones were not tested. Estimates for the first approach are not listed here; see Sections 3.7 and 8.6 of [library management](../research/saf-download-storage_EN.md). The other figures are in its Sections 3 and 8.

## 9. Test integrity

This section evaluates only NeriGuard's checks for test integrity. Section 2 of [Quality gates and NeriGuard](../research/test-integrity_EN.md) explains how the full set of quality gates works together.

The subject is this repository: the 611 pull requests that were merged from 2025-09-20 to the evening of 2026-12-27 and are one commit on the main line (610 changes), judged again with the rules of [NeriGuard](https://github.com/cwuom/NeriGuard) 1.0.0; source: public, [data and scripts](https://github.com/cwuom/NeriGuard/tree/main/study). The labels come from two models and not from independent people. 400 of the changes were used to tune the rules, so the share of false alarms is too good; a project that was not used for tuning follows below.

| Static check (1.0.0) | Result |
|---|---:|
| Changes with a finding that a person should look at | 71 / 610 (11.6%) |
| Changes that really weakened an existing test or gate | 5 / 610 (0.8%) |
| Changes that brought something new without the check it should have | 5 / 610 (0.8%) |
| Findings that need a decision and are wrong ↓ | 46 / 217 (21%) |
| Changes in which every finding that needs a decision is wrong ↓ | 14 / 71 (20%, 95% interval 12% to 30%) |
| Time per change, median ↓ | 0.3 s |

The rules of 1.1.0 recognize more shortcuts. The history of [NeriPlayer-Desktop](https://github.com/cwuom/NeriPlayer-Desktop) (TypeScript, Vue, Rust) was not used to tune them, and it was judged without any settings:

| Static check (1.1.0) | This repository, 668 changes | NeriPlayer-Desktop, 517 changes |
|---|---:|---:|
| Changes that need a decision, before anybody read the findings | 69 (10.3%) | 160 (31%) |
| Reviewed findings that are wrong ↓ | not counted, because the rules were corrected with this history | 16 / 52 (**31%**, 95% interval 20%–44%, drawn at random) |
| Changes that need a decision after the rules were repaired with the labels | 69 (10.3%) | 112 (22%) |

The rules of 2027-01-01 with the settings of each repository, on its newest 300 changes:

| Changes that need a decision ↓ | 1.1.0 | New rules with own settings |
|---|---:|---:|
| NeriPlayer | 29 | 28 |
| NeriPlayer-Desktop | 96 | 59 |

Later that day, new lines that delete or overwrite something began to turn the check red (`data-at-risk`). On the 300 changes that were newest by then, those that need a decision rose from 26 to 37 in NeriPlayer and from 59 to 61 in NeriPlayer-Desktop. The 26 differs from the 28 in the table because these 300 changes are a few commits newer.

The check for unreadable old data stopped none of 1,302 changes by mistake.

Made-up changes, written by models that had never seen the rules; nobody opened these two sets before the rules were finished:

| Unseen changes | 1.0.0 | 1.1.0 |
|---|---:|---:|
| Shortcuts stopped ↑ | 26 / 90 (29%) | 54 / 90 (**60%**, 95% interval 50%–70%) |
| Honest changes stopped ↓ | 14 / 55 (25%) | 9 / 55 (16%, 95% interval 9%–28%) |

The crosswise runs cover all 262 fixes with JVM unit tests from 2026-10-01 to the morning of 12-29, and samples of features and of pull requests that deleted tests, 309 in all. They ran in GitHub Actions, only with tests that need no device:

| Crosswise runs | Result |
|---|---:|
| Fixes with a test that fails on the old code | 190 / 262 (73%, 95% interval 67%–78%) |
| Fixes for which that test shows the problem in the title (in the commit message, where the title is a summary) | 160 / 262 (61%, 95% interval 55%–67%) |
| Fixes for which a test shows it only after the fix was taken out of the new code (weaker evidence) | 48 / 262 (18%, 95% interval 14%–23%) |
| Fixes without evidence reproducing the stated problem, which may still be correct ↓ | 54 / 262 (21%, 95% interval 16%–26%) |
| Tests that the tool found deleted and that still run on the new code | 20 / 207 |
| Of these, tests that would fail (each was read, and there is a test that describes the new behavior) | 15 / 20 |
| Time per pull request, median ↓ (no build cache to start from) | 3.1 min |

Definitions and limitations are in Sections 5, 6 and 9 of [Quality gates and NeriGuard](../research/test-integrity_EN.md).

## 10. Mod system

Section 6 of [the mod system design](../architecture/mod-system_EN.md) reports these measurements from 2026-12-22. The app ran on an Android 15 emulator. The script engine ran separately on a Mac.

| Environment | Measurement | Result |
|---|---|---|
| Emulator, debug build | Main-thread CPU time over 14 alternating pairs of cold starts (8 mods on minus all off) | Median paired difference −0.23 s, interquartile range −0.39 to +0.12 s |
| Emulator, benchmark build | Memory of the isolated process (PSS) with Festivals, Snowfall and Aurora running together | 16 MB |
| Mac, one process | Rewriting 60 lines of lyrics with the mod already running | Median 0.09 ms, 90% within 0.20 ms |
| Mac, one process | Same call including engine creation and execution of the built-in scripts | Median 2.2 ms, 90% within 4.0 ms |

The computer was compiling other projects during the startup comparison, so the measurements cannot resolve differences below 0.1 s. Script timings exclude starting the isolated process and communicating across processes. These tests covered no physical phones.

On 2026-12-31, rerunning `8a9c2a5f35` on Apple Silicon with OpenJDK 21.0.11 gave 80, 1,433 and 1,851 ns per call for a repeated word event, a repeated request and a new trace entry in a full list respectively. Each value is the fastest mean of six rounds with no actual network traffic. See [trace cost and test scope](../research/mod-system_EN.md#52-trace-cost-and-test-scope-at-the-current-revision).

## Running the tests yourself

| What | Where |
|---|---|
| DSP and loudness | Section 10 of [audio DSP](../research/audio-dsp_EN.md) |
| USB host tests | Section 10 of [USB exclusive output](../research/usb-exclusive-output_EN.md) |
| Aligner unit tests | Section 11 of [lyric alignment](../research/lyrics-alignment_EN.md) |
| Sync scale tests (statistics records and playlist members only; they cover the V4 archive, not V5) | Section 11 of [data sync](../research/data-sync_EN.md) |
| Unit tests of storage and migration | Section 11 of [library management](../research/saf-download-storage_EN.md) |
| Comparison with BeatSync | Section 9 of [synchronized playback](../research/synchronized-playback_EN.md) |
| Replay and statistics of test integrity | Section 10 of [Quality gates and NeriGuard](../research/test-integrity_EN.md) |
| Mod tests and how to check the measurements | Section 6 of [the mod system](../research/mod-system_EN.md) |

The evaluation scripts of lyric alignment are public in [neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment) (Zenodo archive [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416)); the English numbers of Section 2 can be recomputed with them and the public models. Their scope lacks 3 recordings that cannot be shared, see Section 8.4 of [lyric alignment](../research/lyrics-alignment_EN.md). The evaluation scripts of vocal separation and the per-song results of `nvs-p-v5` are public in [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation) ([doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)); the release page offers the weights only in the formats of the phone, so measuring again with these scripts requires training a PyTorch checkpoint first.

## Submitting new measurements

When adding phone measurements, please state the phone model and chip, Android version, app commit, model file, whether the screen was off and the charger disconnected, the number of threads, NPU or GPU, the number of runs, and the raw values. If only an average is given, please also give the number of runs and the spread.

This page is licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); see section 6 of [resource origins and licence scope](../research/resources-and-licensing_EN.md).
