[English](./README_EN.md) | [中文](./README.md)

# NeriPlayer research documents

> Document version 1.2, 2026-12-31. The first edition (2026-12-21) covered master `24621b0b3`. The article on library management followed on 2026-12-22, with migration code in [#1072](https://github.com/cwuom/NeriPlayer/pull/1072). The article on test integrity followed on 2026-12-28, and the one on spatial audio on 2026-12-31. The combined article on quality gates and NeriGuard uses `43d20f5af4`. The expanded Android mod architecture and experiments refer to `8a9c2a5f35`. The articles use merged code and released models. Proposed experiments are labeled separately. Each article identifies the code and model versions used in its experiments.

These documents are intended for researchers and developers who need to understand, verify or cite the technical work in NeriPlayer. Each document states the problem addressed, the existing methods adopted, the parts designed in this project, the measurement method and results, and the attempts that did not succeed. For using the app, see the [user guide](../user-guide_EN.md); for modules and code structure, see the [architecture quick reference](../architecture/README_EN.md).

## Documents

The first three articles cover projects with their own public repositories, including lyric alignment, vocal separation and NeriGuard. The Android mod system follows, showing how the app supports extensions. The remaining articles cover data management, synchronized playback, audio processing and licensing.

| Topic | Content | First implemented | Evidence and limitations |
|---|---|---|---|
| [Lyric alignment](./lyrics-alignment_EN.md) | Word-level alignment of known lyrics to audio; Mandarin, Cantonese, English, Japanese | 2026-12-19 | Public dataset and held-out set; time and memory on one phone |
| [Vocal separation](./vocal-separation_EN.md) | Separation of vocals and accompaniment during playback, with CPU, NPU and GPU inference | 2026-12-17 | MUSDB18-HQ; speed, memory and energy on two phones; one blind test with a single listener |
| [Quality gates and NeriGuard](./test-integrity_EN.md) | Checking structure, dependencies and test coverage, detecting weaker gates and assertions, and running tests against both versions of the code | 2026-09-28 (CRAP and line counts) / 2026-12-27 (test integrity) | NeriGuard replayed 669 pull requests. The review covered 248 findings from the first frozen 1.1 rule set. Tests reproduced the stated problem on the old code for 160 of 262 fixes (61%). About three in ten findings requiring a decision were wrong in the desktop project. The study did not cover other maintainers or differences between models |
| [Android mod system (MOD)](./mod-system_EN.md) · [Case studies](./mod-case-studies_EN.md) | Batch downloads, a pause button and word timing illustrate runtime hooks, IPC, permission checks and efforts to reduce energy use | 2026-12-22 | Emulator startup, host engine and tracing costs, replication of 973 tests and a proposed device energy study |
| [Data sync](./data-sync_EN.md) | Merging data from several devices through GitHub or WebDAV | 2026-01-08 | Scale tests; V4 passed 9 tests against three locally deployed WebDAV servers (#495), V5 not tested against real servers |
| [Library management: downloading, adding songs, scanning and folder migration](./saf-download-storage_EN.md) | Downloading, adding and scanning songs, and resumable folder migration on Android's Storage Access Framework | 2026-03-24 | Internal storage of one phone: cost of operations, time to scan and migrate 1,000 songs, recovery after forced stops; no before-and-after comparison for downloads, no SD card or other phone |
| [Synchronized playback](./synchronized-playback_EN.md) | Scheduled start on a LAN and online Listen Together | 2026-03-27 / 2026-10-29 | Comparison with the upstream algorithm, loopback network tests; acoustic error not measured |
| [USB exclusive output](./usb-exclusive-output_EN.md) | A UAC1 / UAC2 driver in user space | 2026-07-10 | Host tests; a few checks with physical DACs |
| [Music mood and high points](./music-emotion-recognition_EN.md) | Handwritten acoustic cues, a network of 754 parameters and a lyric lexicon | 2026-12-16 | Platform labels, DEAM and other public data; CPU time on one phone |
| [Audio DSP](./audio-dsp_EN.md) | Effects engine, loudness normalization, high-resolution output | 2026-07-14 / 2026-10-07 | Host tests; no listening test or power measurement |
| [Spatial audio](./spatial-audio_EN.md) | Tells the instruments of each song apart ahead of time, works out their placement and spreads stereo into 5.1, which the system’s mixer turns into sound for headphones | 2027-01-01 | Placement, tone and reflections measured on 50 songs with real stems; three single-listener blind tests of the first version did not show better sound, the second version has not been in a blind test |
| [Resource origins and licence scope](./resources-and-licensing_EN.md) | Ownership and licences of code, models, data and brand | — | — |

Measurements and their test environments are collected in the [benchmark summary](../benchmarks/README_EN.md). "First implemented" is the author date of the first commit containing the feature; commits and pull requests are given in each document.

## Reading notes

Each abstract separates adopted methods from the work of this project. No systematic prior-art search was carried out, so no method is claimed to be the first of its kind or the best available.

Numbers fall into three classes: measured by this project, published in papers or by third parties, and estimated or calculated. Tables and text state the class together with the model and code version. Numbers taken from release pages, pull requests, source code and tests can be checked publicly; numbers marked "experiment log" come from original records that are not public, although the main lyric alignment experiments are summarised in a public digest (Section 11 of that document).

Some evaluation sets were used repeatedly for tuning and rule changes; the limitations section of each document lists the songs concerned. No listening test with a panel was conducted; subjective judgements of sound quality come from the maintainer or from a language model and are marked where they occur.

## Timeline

Commit or merge dates in UTC+8.

| Date | Event |
|---|---|
| 2025-08-09 | First commit of the repository |
| 2026-01-08 | Playlist and history sync through GitHub |
| 2026-03-24 | Download folder of the user's choice through the Storage Access Framework, with folder migration |
| 2026-03-27 | Listening together online and WebDAV sync (TheSmallHanCat, [#85](https://github.com/cwuom/NeriPlayer/pull/85)) |
| 2026-07-10 to 07-20 | USB exclusive output: UAC1, UAC2, explicit feedback |
| 2026-07-14 | Per-track loudness normalization; playlist sync switched to causal tokens |
| 2026-09-28 | CRAP and line count gates introduced ([#450](https://github.com/cwuom/NeriPlayer/pull/450)) |
| 2026-10-03 | Archive-based sync protocol ([#475](https://github.com/cwuom/NeriPlayer/pull/475)) |
| 2026-10-08 | Native DSP engine ([#502](https://github.com/cwuom/NeriPlayer/pull/502)) |
| 2026-11-21 | Listening together on a LAN (Lollipop2233, [#632](https://github.com/cwuom/NeriPlayer/pull/632)) |
| 2026-12-17 | High points and mood recognition ([#971](https://github.com/cwuom/NeriPlayer/pull/971)) and karaoke vocal separation ([#973](https://github.com/cwuom/NeriPlayer/pull/973)) merged; models `nvs-m-v1` and `nvs-p-v1` published |
| 2026-12-18 | Model `nvs-p-v4` published; NPU inference merged ([#1027](https://github.com/cwuom/NeriPlayer/pull/1027)) |
| 2026-12-19 | Lyric alignment models `nla-t-v1` and `nla-t-v2` published |
| 2026-12-20 | Lyric alignment ([#1038](https://github.com/cwuom/NeriPlayer/pull/1038)) and version 5 of the sync archive ([#1041](https://github.com/cwuom/NeriPlayer/pull/1041)) merged |
| 2026-12-21 | Version 3 of the lyric alignment files published: two models check each other, Cantonese readings added ([`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3)); the app now downloads this version ([#1051](https://github.com/cwuom/NeriPlayer/pull/1051)) |
| 2026-12-21 | Training, evaluation and export code of lyric alignment published ([neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment), GPL-3.0); version 3.0.0 archived on Zenodo, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416) |
| 2026-12-21 | The CPU and NPU versions of karaoke can be installed separately; where the NPU is usable, only the NPU version is downloaded by default ([#1039](https://github.com/cwuom/NeriPlayer/pull/1039)) |
| 2026-12-21 | ARM64 devices without LSE use a compatible ExecuTorch runtime, shared by karaoke and lyric alignment ([#1052](https://github.com/cwuom/NeriPlayer/pull/1052)) |
| 2026-12-22 | Ultra model `nvs-p-v5` published, with fewer weakened and fluttering sustained notes ([`vocal-separation-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4)) |
| 2026-12-22 | Training, evaluation, export and runtime code of vocal separation published ([neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation), GPL-3.0); version 5.0.0 archived on Zenodo, [doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511) |
| 2026-12-22 | First commit of the Android mod engine and bundled mods ([`2575584d92`](https://github.com/cwuom/NeriPlayer/commit/2575584d92c01a187f8a7ba994740ccb24a35b07)) |
| 2026-12-23 | Android mod system merged ([#1087](https://github.com/cwuom/NeriPlayer/pull/1087)) |
| 2026-12-27 | Checks for weakened tests and unproven fixes merged ([#1224](https://github.com/cwuom/NeriPlayer/pull/1224), [#1227](https://github.com/cwuom/NeriPlayer/pull/1227)) |
| 2026-12-28 | Their general part published as [NeriGuard](https://github.com/cwuom/NeriGuard) 1.0.0, GPL-3.0; the CI of this repository changed to it ([#1280](https://github.com/cwuom/NeriPlayer/pull/1280)) |
| 2026-12-29 | NeriGuard 1.1.0: finds tests that were useless from the start and code that was fitted to its tests, and lets the code answer wrongly on purpose to examine new tests; crosswise runs for all fixes with unit tests, and a review of false alarms in the desktop project |
| 2026-12-30 | CI switched to NeriGuard 1.1.0 ([#1355](https://github.com/cwuom/NeriPlayer/pull/1355)) |

## Authors and contributions

The project was started and is maintained by cwuom; `cwuom`, `INTENTION` and `Oxide` in the git history are the same maintainer. Outside contributions directly related to these documents are listed below.

| Contributor | Work |
|---|---|
| TheSmallHanCat | First version of listening together online, its server, and WebDAV sync (#85) |
| Lollipop2233 | First version of synchronized playback on a LAN (#632) |
| jijiayi0626 | Precision of the displayed USB sample rate (#870) |
| WhiteZeek | Switching effects by output device (#860) |

The full list is on the [GitHub contributors page](https://github.com/cwuom/NeriPlayer/graphs/contributors). Users who reported problems and provided diagnostic data are credited by issue number in the documents.

## Use of AI tools

This project uses AI coding assistants to write code, design and run experiments, keep records, and write and translate these documents. Since 2026-11-29 the pull request template has required a statement on AI use and the models involved ([#768](https://github.com/cwuom/NeriPlayer/pull/768)); the related pull requests name Claude Opus 5.5, Claude Opus 5.6, Claude Fable 5.2 and the GPT-6 series. Part of the blind listening and annotation was performed by GPT-6.3 Astra rather than human listeners, and these results are marked in the text. The public code archive of lyric alignment further states that most of its code, experiment scripts, analysis and documentation were written by Claude (Anthropic) through Claude Code, while the research goals, data selection, on-device trials and release decisions were the maintainer's. Claude wrote the test integrity tool and the original article. Claude Opus 5.6 and GPT-6.3 Astra each labelled the historical findings. No independent human reviewer took part in the labelling. GPT-6 assisted with writing and translating the quality gate additions and the Android mod system article on 2026-12-31. The maintainer is responsible for the content. AI tools are excluded from the author list.

## How to cite

Please use [`CITATION.cff`](../../CITATION.cff) in the repository root; "Cite this repository" on GitHub generates APA and BibTeX from it. When citing a specific method or number, please also state the following.

1. the document, and the commit or access date;
2. the model file, for example `nla-t-v3.pte` with `nla-c-v3.pte`, or `nvs-p-v5.pte`;
3. for the lyric alignment method or models, also the code archive: cwuom, *Neri Lyric Alignment*, version 3.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416); for the vocal separation method or models, cwuom, *Neri Vocal Separation*, version 5.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511); for the methods, rules or data of test integrity, cwuom, *NeriGuard: Automated Test Integrity Verification for AI-Assisted Software Development*, version 1.0.0, 2026, <https://github.com/cwuom/NeriGuard>;
4. the upstream work. For the Ultra separation model, also cite Mel-Band RoFormer Duality and musetric's pruned model; for clock synchronization on a LAN, also cite BeatSync.

Example:

```text
cwuom and NeriPlayer contributors. "On-device word-level lyric alignment."
NeriPlayer research documents, commit <hash>, 2026.
https://github.com/cwuom/NeriPlayer/blob/<hash>/docs/research/lyrics-alignment_EN.md
```

BibTeX entries:

```bibtex
@software{neri_lyric_alignment_2026,
  author    = {cwuom},
  title     = {Neri Lyric Alignment: On-Device Word-Level Lyrics-to-Audio Alignment for Mandarin, Cantonese, Japanese and English},
  version   = {3.0.0},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.25461416},
  url       = {https://doi.org/10.5281/zenodo.25461416}
}

@software{neri_vocal_separation_2026,
  author    = {cwuom},
  title     = {Neri Vocal Separation: On-Device Separation of Vocals and Accompaniment},
  version   = {5.0.0},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.25507511},
  url       = {https://doi.org/10.5281/zenodo.25507511}
}

@software{neriguard_2026,
  author  = {cwuom},
  title   = {{NeriGuard: Automated Test Integrity Verification for AI-Assisted Software Development}},
  version = {1.0.0},
  year    = {2026},
  url     = {https://github.com/cwuom/NeriGuard}
}

@software{neriplayer_2026,
  author  = {cwuom and {NeriPlayer contributors}},
  title   = {NeriPlayer: a native Android audio player with on-device music analysis},
  version = {3a1efb048.12210310},
  year    = {2026},
  url     = {https://github.com/cwuom/NeriPlayer}
}
```

## Licence

These documents and the [benchmark summary](../benchmarks/README_EN.md) are licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); they may be reused and adapted with credit to cwuom and NeriPlayer. Code snippets quoted from the source keep the source licence; for models, data and program code see [resource origins and licence scope](./resources-and-licensing_EN.md).

## Measurements not covered

As of 2026-12-28 there are no data on the following: power consumption of lyric alignment on a phone, its run time on other models, and an evaluation on real Cantonese songs; the acoustic error of synchronized playback; a digital loopback of the USB output; measurements on mid-range and low-end phones; a listening test with a panel; folder migration on SD cards and other phones; how often different models take shortcuts on the same task; processor load and energy use of spatial audio during playback, and listening to the new method on a real iPhone (as of 2027-01-01). For `nvs-p-v5`, only its predecessor has been in a blind test, with one listener. The original experiment logs of both model projects are not public; the public repositories contain a digest of each experiment.

Corrections and missing references can be reported as [issues](https://github.com/cwuom/NeriPlayer/issues).
