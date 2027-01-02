[English](./resources-and-licensing_EN.md) | [中文](./resources-and-licensing.md)

# Resource origins and licence scope

> Document version 1.0, 2026-12-21, based on master `24621b0b3` and the public release pages of that day. This page describes the origin and current licence of each kind of resource. It is not legal advice and grants no new rights. Where it differs from a licence text, a file header or the NOTICE on a release page, those take precedence.

The `LICENSE` in the repository root is GPL-3.0, but its scope does not extend to every file a user can download: model weights, pronunciation tables, the brand and third-party material each have their own origin and conditions. Before citing, reproducing or redistributing a resource, its category should be established.

## 1. Overview

| Category | Rights holder | Licence | Commercial use |
|---|---|---|---|
| Kotlin / Java application code and build scripts | cwuom and the contributors, except third-party files | GPL-3.0 | Yes, under GPL-3.0 |
| Own native code (alignment, separation pre/post-processing, DSP, USB) | cwuom, and contributors who explicitly agreed to dual licensing | GPL-3.0, or an alternative licence with an attribution condition | Yes, under the licence you choose |
| Standard separation model `nvs-m-v1` | cwuom (trained it) | Non-commercial use only; the release page carries no separate licence file | No |
| Ultra separation model `nvs-p-v5` | Upstream authors and cwuom, bound by the terms of the training data | CC BY-NC-SA 4.0 | No |
| Previous Ultra model `nvs-p-v4` | Upstream authors and cwuom | Labelled Apache-2.0; trained with MUSDB18-HQ, and the release notes limit it to non-commercial use | No |
| Earlier Ultra model `nvs-p-v1` | Upstream authors; NeriPlayer only converted and quantized it | Apache-2.0 | Yes, under Apache-2.0 |
| Lyric alignment models `nla-t-v3` and `nla-c-v3`, and the older `nla-t-v1` and `nla-t-v2` | cwuom (trained them), bound by the terms of the training data | CC BY-NC-SA 4.0 | No |
| Pronunciation table `nla-pron-v3`, and the older `nla-pron-v1` | The dictionary authors | MIT, BSD-style, BSD-3-Clause; `v3` adds BSD-2-Clause and CC BY 4.0 | Yes, keeping the notices and credits |
| Project name, icons and illustrations | See section 5 | No separate licence | Do not assume permission |
| Training, evaluation and export code of lyric alignment (neri-lyric-alignment) | cwuom | GPL-3.0; its `native/` comes from this repository and may also be used under the alternative licence of the own native code | Yes, under GPL-3.0 |
| Research documents (`docs/research/`, `docs/benchmarks/`) and the experimental figures in them | cwuom | CC BY 4.0; code quoted from the source and third-party content excluded | Yes, with attribution; see section 6 |

## 2. Program code

### 2.1 Application code

Repository code is released under [GPL-3.0](../../LICENSE), except files with their own notice. Contributors have not signed a copyright assignment. They keep the copyright in their code and provide it under the same licence. The commit history is the record of authorship; `cwuom`, `INTENTION` and `Oxide` are git names used by the same maintainer.

### 2.2 Own native code

The directories listed in [`modules/native/src/main/cpp/README.md`](../../modules/native/src/main/cpp/README.md) carry an additional alternative licence with an attribution condition: show the project name, link and original author where end users can easily see them, and the code may be used in closed-source or commercial projects. The directories relevant to the research topics are:

| Directory | Content | Document |
|---|---|---|
| `lyricalign/` | Lyric alignment algorithm and JNI, without the model | [Lyric alignment](./lyrics-alignment_EN.md) |
| `vocalsep/` | Input and output transforms of the separation models and JNI, without the models | [Vocal separation](./vocal-separation_EN.md) |
| `dsp/` | Audio effects engine | [Audio DSP](./audio-dsp_EN.md) |
| The listed subdirectories of `usb/` | USB audio driver | [USB exclusive output](./usb-exclusive-output_EN.md) |

The alternative licence does not cover `third_party/`, model files, the pronunciation table, or outside contributions without explicit consent to dual licensing. Mood and high-point analysis, synchronized playback on the local network and data sync are Kotlin code and are available under GPL-3.0 only.

The data preparation, training, evaluation and export code of lyric alignment is published separately as [neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment) under GPL-3.0; version 3.0.0 is archived on Zenodo ([doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416)). It contains no training data, separated vocals or checkpoints. As it states, models trained with these recipes are likewise bound by the training data and are CC BY-NC-SA 4.0, not for commercial use; its `THIRD_PARTY.md` lists the licence of every source.

The corresponding code of vocal separation is published as [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation) under GPL-3.0; version 5.0.0 is archived on Zenodo ([doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)). It contains the training, evaluation and export code of `nvs-p-v5`, the NPU graph and kernel, the SME packing function, per-song results and training lists. It contains no audio, weights or checkpoints; its `THIRD_PARTY.md` lists the third-party sources.

### 2.3 Imported or adapted third-party code

| Source | Used for | Licence |
|---|---|---|
| [BeatSync](https://github.com/freeman-jiang/beatsync) | Clock synchronization and scheduling for listening together on a LAN | MIT |
| [libusb](https://github.com/libusb/libusb) | USB device access | LGPL-2.1-or-later |
| [FFmpeg](https://ffmpeg.org/) (shipped with the app as a prebuilt AAR) | Decoding FLAC, ALAC and other formats | LGPL-2.1-or-later, or GPL when GPL components are enabled |
| [Capsulyric](https://github.com/FrancoGiudans/Capsulyric) | Shizuku adaptation for Super Island lyrics | GPL-3.0-or-later |
| [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived) | Upstream implementation of the same | GPL-3.0-only |
| [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) | Refraction shader of the bottom bar | Apache-2.0 |
| [Miuix](https://github.com/compose-miuix-ui/miuix) | Continuous-curvature corners and bottom bar interaction (submodule and adapted code) | Apache-2.0 |
| [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) | Reference for the first fluid background shader of the player page | AGPL-3.0 |
| [accompanist-lyrics-core](https://github.com/6xingyv/accompanist-lyrics-core), [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui) | Lyric parsing and display (submodules, from the maintainer's forks) | Apache-2.0 |
| [ejs](https://github.com/yt-dlp/ejs) and the libraries it bundles, such as meriyah | Solving YouTube playback addresses | Unlicense; see the file header for the bundled libraries |
| [ExecuTorch](https://github.com/pytorch/executorch) 1.5.1 | Model inference; the native library is downloaded on demand. The default package contains the unmodified Maven Central binaries; ARM64 devices without LSE use a [compatibility package](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) whose `libexecutorch.so` is built from v1.5.1 with the upstream fix [pytorch/executorch#25302](https://github.com/pytorch/executorch/pull/25302) using NDK r28c, with SME and SME2 disabled; build scripts and licences are included; devices with SME and without SME2 use an [accelerated package](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-sme.zip) built from v1.5.1 with a modified XNNPACK and NDK r30, with the patch included ([#1052](https://github.com/cwuom/NeriPlayer/pull/1052)) | BSD-3-Clause |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) (ggml Hexagon and OpenCL backends) | NPU and GPU runtimes, downloaded on demand | MIT |
| [OpenCL-Headers](https://github.com/KhronosGroup/OpenCL-Headers) | Used to compile the GPU runtime; the driver is part of the phone and not distributed with the app | Apache-2.0 |
| [fbjni](https://github.com/facebookincubator/fbjni), [nativeloader](https://github.com/facebook/soloader) | Dependencies of ExecuTorch | Apache-2.0 |
| [QuickJS-ng](https://github.com/quickjs-ng/quickjs) 0.18.0 | JavaScript engine that runs mod scripts | MIT |

[`THIRD_PARTY_LICENSES.md`](../../THIRD_PARTY_LICENSES.md) names the files and notices for part of the imported source. Gradle dependencies are in the [version catalog](../../gradle/libs.versions.toml). The Listen Together server [NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW) is a separate repository by TheSmallHanCat, referenced as a submodule; as of 2026-12-21 it has no licence file.

## 3. Own implementations of algorithms

"Own" means only that the code was written by this project, not that the method has no precedent. The abstract of each document separates adopted methods from the work of this project.

| Implementation | Written by this project | Adopted methods or upstream work |
|---|---|---|
| Lyric alignment | Network, whole-song aligner, skip and confidence rules, C++ implementation | CTC, Viterbi forced alignment, mel spectrogram, distillation with ZIPA as teacher |
| Vocal separation | Network and training of the Standard model, equivalent rewrite and fine-tuning of the Ultra model, streaming scheduler, C++ transforms | Band-split U-Net, RoPE attention, Mel-Band RoFormer; the structure and pruning of the Ultra model come from upstream |
| Spatial audio | Instrument network and its loss function, placement and tone correction, reflections made flat, data format, renderer | Time-frequency masking, distillation, depthwise separable convolutions, velvet noise, range coding; the listening measures follow public models of binaural hearing |
| Mood and high points | Features, rules, word lists, fusion of several sources | Common acoustic features of music information retrieval and the emotion plane |
| Audio DSP | Effect chain and parameters | Classic methods such as biquad filters, dynamics processing and reverberation |
| USB exclusive output | UAC1 / UAC2 parsing, feedback and scheduling, recovery policy | USB audio specifications, libusb |
| Synchronized playback on a LAN | Later parts such as correction with AudioTrack timestamps | Clock synchronization and scheduling of BeatSync |
| Data sync | Archive format, publication procedure, merge rules | Existing concepts such as causal tokens and observed-remove |

## 4. Models and training data

The weights are covered neither by the repository's GPL-3.0 nor by the alternative native licence. Except for the two small networks below, models are not included in the APK; the app downloads them on demand or the user imports them.

The instrument network of spatial audio, `nsa-stems-v1.bin`, has 909 KB and is licensed under CC BY-SA 4.0. It is not part of the package: the app downloads it from its [release page](https://github.com/cwuom/NeriPlayer/releases/tag/spatial-audio-v1) when spatial audio first needs it. It was trained from scratch on 10,662 FMA tracks under CC0, public domain, CC BY and CC BY-SA, with targets from the six-stem model of Demucs and from Mel-Band RoFormer Duality. Every track is credited in `nsa-training-data.csv` on the release page, which is `spatial/credits.csv` of the shared repository.

The small network for moods has just 754 parameters, is written in the Kotlin source and is provided under GPL-3.0. It was trained on 1,663 FMA tracks under CC0, public domain, CC BY and CC BY-SA with labels heard by GPT-6.3 Astra; every track is credited in the [list of training songs](./mood-training-data.csv).

### 4.1 Public files

| File | Release page | Origin | Training data | Conditions |
|---|---|---|---|---|
| `nvs-m-v1.pte` | [`vocal-separation-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v1), reused in v2 to v5 | Trained from scratch with Mel-Band RoFormer Duality as teacher | 10,756 FMA tracks whose licences allow commercial use and derivatives, 646 hours | Non-commercial use only |
| `nvs-p-v1.pte` | [`vocal-separation-v2`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v2) | Equivalent rewrite of the pruned musetric model, no further training | As upstream; earlier upstream models do not document their data | Apache-2.0 |
| `nvs-p-v4.pte`, `nvs-p-v4-f16.gguf` | [`vocal-separation-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v3) | Fine-tuned from the model above, then averaged half and half with the original weights | The same FMA tracks (CC0, public domain, CC BY, CC BY-SA) and the training part of MUSDB18-HQ | NOTICE says Apache-2.0 and, because of MUSDB18-HQ, non-commercial use only |
| `nvs-p-v5.pte`, `nvs-p-v5-f16.gguf` | [`vocal-separation-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4) | Fine-tuned again from the pruned musetric model; no weights of `nvs-p-v4` were used | 8,014 FMA tracks under CC0 / public domain / CC BY, the training part of MUSDB18-HQ, GTSinger, M4Singer | CC BY-NC-SA 4.0 |
| `nvs-m-v1-f16.gguf` | `vocal-separation-v5` | Same weights as `nvs-m-v1.pte`, stored in 16-bit floating point for the NPU and GPU | Same as `nvs-m-v1.pte` | Non-commercial use only |
| `nla-t-v1.pte`, `nla-t-v2.pte` | [`lyric-alignment-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v1) | Trained by this project; targets for real songs were generated with ZIPA | GTSinger, M4Singer and 8,289 FMA tracks under CC0 / public domain / CC BY | CC BY-NC-SA 4.0 |
| `nla-pron-v1.bin` | Same | Compiled from existing dictionaries | pypinyin, pinyin-data, CMUdict, UniDic | The licence of each source |
| `nla-t-v3.pte` | [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) | Same weights as `nla-t-v2`; the exported file has one more output column, whether someone is singing | Same as `nla-t-v2` | CC BY-NC-SA 4.0 |
| `nla-c-v3.pte` | Same | Checks the first model; same architecture and size, trained further from it | Everything used for the first model, plus RWC Popular Music, the singing databases of 御丹宮くるみ and おふとんP, Common Voice Cantonese, 張悅楷講古, words.hk Cantonese speech, the English part of CSD, 722 songs generated with ACE-Step 1.5, 88 tracks from the training part of MUSDB18 with their lyrics annotations, and the English part of the Lem singing corpus | CC BY-NC-SA 4.0 |
| `nla-pron-v3.bin` | Same | Compiled from existing dictionaries | The sources of `nla-pron-v1`, plus ToJyutping and the word list of rime-cantonese | The licence of each source |
| `nvs-npu-2-v*.zip`, `nvs-npu-3-v*.zip` | `vocal-separation-v3`, `vocal-separation-v4` | Built from llama.cpp source (commit `3c7ab9a`) with changes, using the compiler of Qualcomm's Hexagon SDK 6.7 | — | MIT for the llama.cpp part; the SDK tools are subject to Qualcomm's terms |
| `nvs-gpu-1-arm64-v8a.zip` | `vocal-separation-v4` | Built from the same llama.cpp source with a changed OpenCL backend; contains no files from Qualcomm | — | MIT for the llama.cpp part |
| `nvs-mtk-1-arm64-v8a.zip` | `vocal-separation-v4` | Built from code of this project and the ggml part of llama.cpp; calls the Neuron Adapter that is part of the phone and contains no files from MediaTek | — | MIT for the llama.cpp part |
| `nvs-npu-4-v*.zip`, `nvs-gpu-2-arm64-v8a.zip`, `nvs-mtk-2-arm64-v8a.zip` | `vocal-separation-v5` | Same origin as the three rows above, with the Standard model added | — | As above |

The FMA tracks behind both kinds of models are credited one by one in files on the release pages: `nvs-p-v4-training-data.csv`, `nvs-p-v5-training-data.csv`, `nla-t-v2-training-data.csv` and `nla-v3-training-data.csv`. The last one also lists the MUSDB18 tracks used. The full credits of the alignment models are in the [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt) of version 3.

### 4.2 Datasets and teacher models

| Name | Used for | Licence or conditions |
|---|---|---|
| [FMA](https://github.com/mdeff/fma) | Training audio for separation, alignment and moods | Differs per track; only the categories listed above were used |
| [MUSDB18-HQ](https://doi.org/10.5281/zenodo.3338373) | The training part for fine-tuning the Ultra model, the test part for evaluation only | Non-commercial use |
| [MUSDB18](https://doi.org/10.5281/zenodo.1117372) and its [lyrics annotations](https://zenodo.org/records/3989267) | 88 tracks of the training part for `nla-c-v3`, the test part for evaluating the aligner | Audio for non-commercial and educational use; annotations CC BY-NC-SA 4.0, for research |
| [GTSinger](https://github.com/AaronZ345/GTSinger), [M4Singer](https://github.com/M4Singer/M4Singer) | Training the aligner; fine-tuning the Ultra model `nvs-p-v5` | CC BY-NC-SA 4.0, with additional terms of use |
| [RWC Popular Music](https://zenodo.org/records/18656623) and its [annotations](https://github.com/rwc-music/rwc-annotations-archive) | Training `nla-c-v3`; 20 of the 100 songs were held out for evaluation only | CC BY-NC 4.0 |
| [御丹宮くるみ歌声データベース](https://onikuru.info/db-download/), [DB制作:おふとんP](https://sites.google.com/view/oftn-utagoedb/) | Training `nla-c-v3`, Japanese | Their own terms of use; see their pages |
| [Common Voice](https://commonvoice.mozilla.org/) Cantonese, [張悅楷講古語音數據集](https://huggingface.co/datasets/CanCLID/zoengjyutgaai) | Training `nla-c-v3`; the Cantonese speech was changed in pitch and length to resemble singing | CC0 1.0 |
| [words.hk Cantonese speech](https://huggingface.co/datasets/AlienKevin/wordshk_cantonese_speech) | Same | CC BY 4.0 |
| [CSD](https://doi.org/10.5281/zenodo.4916302) | English part, for training `nla-c-v3` | CC BY-NC-SA 4.0 |
| [ACE-Step 1.5](https://github.com/ace-step/ACE-Step-1.5) | Generated 722 training songs; a language model wrote their lyrics | MIT (software) |
| [Lem the Shapeshifter singing corpus](https://huggingface.co/datasets/wik-wav/lem-singing-corpus) | English part, for training `nla-c-v3` | CC BY 4.0 |
| [JamendoLyrics](https://huggingface.co/datasets/jamendolyrics/jamendolyrics) | Evaluating the aligner | See the dataset page; licences differ per song |
| [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality) | Teacher for separation; also used to separate the vocals of the songs used to train alignment | Apache-2.0; its training data is not documented publicly |
| BS-RoFormer ViperX 1297 (from the [UVR](https://github.com/Anjok07/ultimatevocalremovergui) model list) | Second separation teacher for `nvs-p-v5` | Its download page has no licence for this file and its training data is not documented; the weights are not published by this project |
| `htdemucs_6s` of [Demucs](https://github.com/facebookresearch/demucs) | Teacher of the instrument network of spatial audio | The code is MIT; the weights have no licence statement of their own, and the training data of the six-stem model is not documented publicly. The weights are not distributed by this project |
| [ZIPA](https://github.com/lingjzhu/zipa) | Teacher for alignment | CC BY 4.0 (the version used) |

### 4.3 Limits of the provenance

The upstream separation models do not fully document their training data, so it cannot be confirmed that every step of their lineage was permitted. When weights trained on data under different licences are mixed, the conditions of both apply; this project does not release mixtures of weights involving CC BY-NC-SA data with weights involving CC BY-SA tracks. How the licence of training data constrains the resulting weights is not settled across jurisdictions, and this project labels weights according to the stricter reading.

## 5. Name, icons and illustrations

The project name and the default icon are inspired by 风又音理, a character from 星空鉄道とシロの旅, as stated in the [README](../../README.md). The rights in that work and character belong to their owners.

This project claims no rights in the original character, its name or its likeness, and GPL-3.0 cannot grant such rights; the presence of the default icon files in the repository does not give third parties permission to use the character's likeness. Distributors of modified versions are advised to change the name and icon so that their builds are not mistaken for official ones. Of the optional icons added on 2026-12-17, all except "Classic" and "Sakura" are flat drawings based on the app's own motifs ([#976](https://github.com/cwuom/NeriPlayer/pull/976)). The lettering in the README banner comes from Nunito, under SIL OFL 1.1.

Screenshots in [`docs/images/`](../images/) may show cover art, artist photos and platform logos. These belong to their owners and are not licensed with the repository.

## 6. Experimental data and technical documents

- The text, tables, figures, formulas, pseudocode and aggregate numbers in `docs/research/` and `docs/benchmarks/` are licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/): they may be copied, adapted and used commercially, provided cwuom and NeriPlayer are credited, the original and the licence are linked, and changes are indicated. For the form of attribution see [how to cite](./README_EN.md#how-to-cite).
- Exceptions: code snippets and commands quoted directly from the repository source keep the source licence (GPL-3.0, or the alternative licence of the own native code); third-party numbers, figures, datasets and names quoted in the text belong to their owners and are not licensed under CC BY 4.0. The rest of the repository remains GPL-3.0.
- The training, evaluation and export scripts of lyric alignment and vocal separation are public ([neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment), [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)), together with digests of their experiments. The original experiment logs of both model projects, the development logs and the remaining intermediate results are not public as of 2026-12-22; of the numbers marked "experiment log E××", only those in the public digests can be compared with a public source.
- Songs from the author's personal library that were used for evaluation cannot be redistributed. Only aggregate numbers are published, without titles.
- Lyrics, audio and cover art come from the platforms or from users' local files. The repository does not provide them and grants no rights in them.

## 7. Checks before use

| Purpose | What to check |
|---|---|
| Cite a method or result | [`CITATION.cff`](../../CITATION.cff) and the matching research document; for the Ultra model also cite its upstream |
| Use code in a GPL-3.0 project | GPL-3.0 and the third-party notices in file headers |
| Use native code in a closed-source project | Scope and attribution condition of the [alternative native licence](../../modules/native/src/main/cpp/README.md); libusb separately follows the LGPL |
| Use a model in a commercial product | Not possible with `nla-t-*`, `nla-c-v3`, `nvs-p-v4` and `nvs-p-v5`; `nvs-m-v1` is likewise for non-commercial use only |
| Reproduce the training | Obtain the data from the original sources and accept their terms |
| Publish a modified app | Keep the notices, provide the source, and change the name and icon |
