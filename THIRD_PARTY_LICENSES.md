[English](#english) | [中文](#中文)

# 第三方许可引用 / Third-Party License References

## 中文

NeriPlayer 按根目录的 [GPL-3.0 许可证](LICENSE) 发布。

本文列出部分引入或改编的源码及模型。依赖、子模块、字体和其他素材遵循各自的版权和许可证声明。

### 来源与许可

- [BeatSync](https://github.com/freeman-jiang/beatsync)
  - freeman-jiang 的 NTP 算法已移植到 [Kotlin 校时器](modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimator.kt)。提交 `94c38ab16ec861835ce0b4bc3a7db82dabbb9b88` 的调度代码、传输辅助和测试见[原型源码](tools_pub/beatsync-prototype/js/upstream/)。项目也保留了用于对照测试的 [JavaScript 校时实现](tools_pub/beatsync-prototype/js/reference/)和 [Web Audio 资源](modules/ltwlan/src/main/assets/lan-audio/)。
  - 许可：MIT，保留[原始许可声明](tools_pub/beatsync-prototype/js/upstream/LICENSE)
- [Capsulyric](https://github.com/FrancoGiudans/Capsulyric)
  - 引用：直接移植 `ShizukuHook`、`FirewallCompat`、`ShizukuXmsfNetworkHelper`，以及超级岛歌词桥使用的激进隔离状态处理
  - 许可：GPL-3.0-or-later，以改编源码头部声明为准
- [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived)
  - 引用：Capsulyric 移植所沿用的上游 Shizuku hooked-binder 技术
  - 许可：GPL-3.0-only
- libusb
  - 引用：[`modules/native/src/main/cpp/third_party/libusb/`](modules/native/src/main/cpp/third_party/libusb/) 中的源码和头文件，用于 USB 独占输出
  - 许可：LGPL-2.1-or-later，以导入源码头部声明为准
- [QuickJS-ng](https://github.com/quickjs-ng/quickjs) 0.18.0
  - 引用：[`modules/mod/src/main/cpp/third_party/quickjs/`](modules/mod/src/main/cpp/third_party/quickjs/) 中的引擎源码，用于在隔离进程里运行模组脚本，未作修改
  - 许可：MIT，保留[原始许可声明](modules/mod/src/main/cpp/third_party/quickjs/LICENSE)
- [OpenCC](https://github.com/BYVoid/OpenCC) 1.4.2
  - 引用：[`modules/lyrics/src/main/resources/chinese-script/`](modules/lyrics/src/main/resources/chinese-script/) 中的歌词简繁转换表，由[生成脚本](tools_pub/lyrics/chinese_script_tables.py)从它的词典精简得到，另外补充了少量歌词里常见的字；挑选常用词时参考了 [jieba](https://github.com/fxsjy/jieba)（MIT）的词频，词频本身不在安装包内
  - 许可：Apache-2.0，保留[原始许可声明](modules/lyrics/src/main/resources/chinese-script/LICENSE)
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（经 `np-submodule/miuix` 示例中的移植版本改写）
  - 引用：简洁风格增强底栏透镜使用的圆角矩形折射与色散着色器，位于 [`CleanTabLensShader.kt`](app/src/main/java/moe/ouom/neriplayer/ui/component/navigation/CleanTabLensShader.kt)
  - 许可：Apache-2.0
- [ExecuTorch](https://github.com/pytorch/executorch) 1.5.1
  - 引用：卡拉 OK 人声分离和歌词逐词对齐的推理运行时。安装包内只有 Java 接口，原生库按需下载。默认包使用 Maven Central 原件。[ARM64 兼容包](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) 中的 `libexecutorch.so` 基于 v1.5.1 和[上游修复](https://github.com/pytorch/executorch/pull/25302)，用 NDK r28c 构建，关闭 LLM 扩展和 XNNPACK 的 SME 与 SME2，包内附构建脚本、检查脚本及许可文件。[SME 加速包](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-sme.zip) 供有 SME、没有 SME2 的设备使用，基于 v1.5.1 用 NDK r30 构建，给 XNNPACK 增加了用 SME 打包输入的一步，输出与原件逐字节相同，不含 LLM 扩展，包内附补丁、构建脚本及许可文件
  - 许可：BSD-3-Clause
- 空间音频的乐器识别网络 `nsa-stems-v1.bin`，第一次用到时下载
  - 由 NeriPlayer 从零训练，随安装包提供，权重采用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)
  - 训练数据：[Free Music Archive](https://github.com/mdeff/fma) 中采用 CC0、公有领域、CC BY 或 CC BY-SA 的 10,662 首曲目，逐首署名见共享仓库的 `spatial/credits.csv`。训练目标由 [Demucs](https://github.com/facebookresearch/demucs)（MIT）的六轨模型和 [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality)（Apache-2.0）生成，这两个模型不在安装包内
- 卡拉 OK 极致模型 `nvs-p-v5.pte` 和 `nvs-p-v5-f16.gguf`
  - 在 [musetric/mel-band-roformer-duality-student](https://huggingface.co/musetric/mel-band-roformer-duality-student)（Apache-2.0）的基础上由 NeriPlayer 微调、量化和导出，由应用按需从 [`vocal-separation-v5`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5) 下载，不在安装包内。权重采用 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/)，不可商用
  - 训练数据：[Free Music Archive](https://github.com/mdeff/fma) 中采用 CC0、公有领域或 CC BY 的 8,014 首曲目、[MUSDB18-HQ](https://doi.org/10.5281/zenodo.3338373) 训练部分（仅限非商业与教育用途）、[GTSinger](https://github.com/AaronZ345/GTSinger) 与 [M4Singer](https://github.com/M4Singer/M4Singer)（CC BY-NC-SA 4.0）
  - 模型代码基于 [musetric/lab](https://github.com/musetric/lab) 和 [lucidrains/BS-RoFormer](https://github.com/lucidrains/BS-RoFormer)（MIT）。上游版本、版权、教师模型及修改说明见 [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-p-v5-NOTICE.txt)
- [llama.cpp](https://github.com/ggml-org/llama.cpp)
  - 引用：卡拉 OK 的 NPU 和 GPU 运行库，由提交 `3c7ab9a` 修改后编译，按需下载，不在安装包内
  - 许可：[MIT](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/LICENSE-llama.cpp-MIT.txt)
- 歌词对齐模型 `nla-t-v3.pte` 和 `nla-c-v3.pte`
  - NeriPlayer 自行训练，由应用按需从 [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) 下载，不在安装包内。权重采用 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/)，不可商用
  - 两个模型的训练数据：[GTSinger](https://github.com/AaronZ345/GTSinger) 与 [M4Singer](https://github.com/M4Singer/M4Singer)（CC BY-NC-SA 4.0），以及 [Free Music Archive](https://github.com/mdeff/fma) 中采用 CC0、公有领域或 CC BY 的部分曲目；真实歌曲的训练目标由 [ZIPA](https://github.com/lingjzhu/zipa)（CC BY 4.0）生成
  - `nla-c-v3.pte` 另外使用：[RWC Popular Music](https://zenodo.org/records/18656623) 及其[标注](https://github.com/rwc-music/rwc-annotations-archive)（CC BY-NC 4.0）、[御丹宮くるみ歌声データベース](https://onikuru.info/db-download/)、[DB制作:おふとんP](https://sites.google.com/view/oftn-utagoedb/)、[Common Voice](https://commonvoice.mozilla.org/) 粤语与[張悅楷講古語音數據集](https://huggingface.co/datasets/CanCLID/zoengjyutgaai)（CC0 1.0）、[words.hk 粤语语音](https://huggingface.co/datasets/AlienKevin/wordshk_cantonese_speech)（CC BY 4.0）、[CSD: Children's Song Dataset](https://doi.org/10.5281/zenodo.4916302) 的英文部分（CC BY-NC-SA 4.0）、用 [ACE-Step 1.5](https://github.com/ace-step/ACE-Step-1.5)（MIT）生成的歌曲、[MUSDB18](https://sigsep.github.io/datasets/musdb.html)（仅限非商业与教育用途）及其[歌词标注](https://zenodo.org/records/3989267)（CC BY-NC-SA 4.0）、[Lem the Shapeshifter - singing corpus by wik_wav](https://huggingface.co/datasets/wik-wav/lem-singing-corpus) 的英文部分（CC BY 4.0）
  - 完整的署名、引用和修改说明见 [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt)
- 歌词读音表 `nla-pron-v3.bin`
  - 随歌词对齐模型下载，由 [pypinyin](https://github.com/mozillazg/python-pinyin) 与 [pinyin-data](https://github.com/mozillazg/pinyin-data)（MIT）、[CMUdict](https://github.com/cmusphinx/cmudict)（BSD 类许可）、[UniDic](https://clrd.ninjal.ac.jp/unidic/)（BSD-3-Clause）、[ToJyutping](https://github.com/CanCLID/ToJyutping)（BSD-2-Clause）和 [rime-cantonese](https://github.com/rime/rime-cantonese) 的词表（CC BY 4.0，经删减和转换）整理而来
- [fbjni](https://github.com/facebookincubator/fbjni) 0.7.0 与 [SoLoader nativeloader](https://github.com/facebook/soloader) 0.13.0
  - 引用：ExecuTorch Android 接口的依赖，fbjni 的原生库随上述运行库一起下载
  - 许可：Apache-2.0
- [NeteaseCloudMusic-Audio-Recognize-Reverse](https://github.com/XiaoMengXinX/NeteaseCloudMusic-Audio-Recognize-Reverse)
  - 引用：听歌识曲的声音指纹算法。[`recognition/fingerprint/`](modules/platform/src/main/java/moe/ouom/neriplayer/platform/recognition/fingerprint/) 参照它用 Kotlin 重新实现，不含网易云音乐的二进制文件
  - 许可：GPL-3.0
- libc++
  - 引用：随上述运行库一起下载的 `libc++_shared.so`
  - 许可：Apache-2.0 WITH LLVM-exception

### 超级岛改编与 Native 授权

- 超级岛相关改编位于 [`shizuku/`](modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/shizuku/) 与 [`service/lyrics/`](modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/service/lyrics/)
- 具体以文件声明为准
- NeriPlayer 的 Native 替代授权仅覆盖 [Native 授权说明](modules/native/src/main/cpp/README.md) 中列出的自有部分
- 该授权不替代第三方许可证

## English

NeriPlayer is distributed under the repository-root [GPL-3.0 license](LICENSE).

This document covers selected source code and models. Dependencies, submodules, fonts and other assets retain their own copyright and license notices.

### Sources and licenses

- [BeatSync](https://github.com/freeman-jiang/beatsync)
  - The [Kotlin clock estimator](modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimator.kt) adapts freeman-jiang’s NTP algorithm. The [prototype sources](tools_pub/beatsync-prototype/js/upstream/) include scheduling code, transport helpers, and tests from commit `94c38ab16ec861835ce0b4bc3a7db82dabbb9b88`. The project retains the [JavaScript clock reference](tools_pub/beatsync-prototype/js/reference/) for comparison tests and the [Web Audio assets](modules/ltwlan/src/main/assets/lan-audio/).
  - License: MIT, with the [original notice](tools_pub/beatsync-prototype/js/upstream/LICENSE) retained
- [Capsulyric](https://github.com/FrancoGiudans/Capsulyric)
  - Contribution: directly ported `ShizukuHook`, `FirewallCompat`, `ShizukuXmsfNetworkHelper`, and the aggressive-isolation state handling used by the Super Island lyric bridge
  - License: GPL-3.0-or-later, as declared in the adapted source headers
- [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived)
  - Contribution: the upstream Shizuku hooked-binder technique retained by the Capsulyric port
  - License: GPL-3.0-only
- libusb
  - Contribution: sources and headers in [`modules/native/src/main/cpp/third_party/libusb/`](modules/native/src/main/cpp/third_party/libusb/), used by USB exclusive output
  - License: LGPL-2.1-or-later, as declared in the imported source headers
- [QuickJS-ng](https://github.com/quickjs-ng/quickjs) 0.18.0
  - Contribution: the engine sources in [`modules/mod/src/main/cpp/third_party/quickjs/`](modules/mod/src/main/cpp/third_party/quickjs/), used unmodified to run mod scripts in an isolated process
  - License: MIT, with the [original notice](modules/mod/src/main/cpp/third_party/quickjs/LICENSE) retained
- [OpenCC](https://github.com/BYVoid/OpenCC) 1.4.2
  - Contribution: the Simplified/Traditional lyric tables in [`modules/lyrics/src/main/resources/chinese-script/`](modules/lyrics/src/main/resources/chinese-script/), condensed from its dictionaries by a [generator script](tools_pub/lyrics/chinese_script_tables.py) with a few characters common in lyrics added; word frequencies from [jieba](https://github.com/fxsjy/jieba) (MIT) guide which common words are kept and are not shipped
  - License: Apache-2.0, with the [original notice](modules/lyrics/src/main/resources/chinese-script/LICENSE) retained
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) (adapted from the port in the `np-submodule/miuix` example)
  - Contribution: the rounded-rect refraction and dispersion shader used by the enhanced clean-style tab bar lens, in [`CleanTabLensShader.kt`](app/src/main/java/moe/ouom/neriplayer/ui/component/navigation/CleanTabLensShader.kt)
  - License: Apache-2.0
- [ExecuTorch](https://github.com/pytorch/executorch) 1.5.1
  - Contribution: the inference runtime for karaoke vocal separation and lyric alignment. The APK contains only its Java interface. The default on-demand packages use the unmodified Maven Central binaries. The [ARM64 compatibility package](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) builds `libexecutorch.so` from v1.5.1 with the [upstream fix](https://github.com/pytorch/executorch/pull/25302) using NDK r28c, with LLM extensions and XNNPACK SME and SME2 disabled. It includes build and verification scripts and licenses. The [SME package](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-sme.zip) is for devices with SME and without SME2. It is built from v1.5.1 with NDK r30 and adds an XNNPACK step that packs the input with SME. Its output is byte-identical to the original binaries. It leaves out the LLM extensions and includes the patch, build script and licenses.
  - License: BSD-3-Clause
- Instrument network of spatial audio, `nsa-stems-v1.bin`, downloaded when it is first needed
  - Trained from scratch by NeriPlayer and included in the app. The weights are licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)
  - Training data: 10,662 CC0, public domain, CC BY and CC BY-SA tracks from [Free Music Archive](https://github.com/mdeff/fma), credited one by one in `spatial/credits.csv` of the shared repository. The training targets were generated with the six-stem model of [Demucs](https://github.com/facebookresearch/demucs) (MIT) and with [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality) (Apache-2.0); neither model is part of the app
- Karaoke Ultra model `nvs-p-v5.pte` and `nvs-p-v5-f16.gguf`
  - Fine-tuned, quantized and exported by NeriPlayer from [musetric/mel-band-roformer-duality-student](https://huggingface.co/musetric/mel-band-roformer-duality-student) (Apache-2.0), and downloaded on demand from [`vocal-separation-v5`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5); it is not part of the APK. The weights are licensed under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) and may not be used commercially
  - Training data: 8,014 CC0, public domain and CC BY tracks from [Free Music Archive](https://github.com/mdeff/fma), the training part of [MUSDB18-HQ](https://doi.org/10.5281/zenodo.3338373) (non-commercial, educational use), [GTSinger](https://github.com/AaronZ345/GTSinger) and [M4Singer](https://github.com/M4Singer/M4Singer) (CC BY-NC-SA 4.0)
  - The model code is based on [musetric/lab](https://github.com/musetric/lab) and [lucidrains/BS-RoFormer](https://github.com/lucidrains/BS-RoFormer) (MIT). The [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-p-v5-NOTICE.txt) lists the upstream revision, copyright, teacher models and modifications
- [llama.cpp](https://github.com/ggml-org/llama.cpp)
  - Contribution: the karaoke NPU and GPU runtimes, built from commit `3c7ab9a` with changes, downloaded on demand and not part of the APK
  - License: [MIT](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/LICENSE-llama.cpp-MIT.txt)
- Lyric alignment models `nla-t-v3.pte` and `nla-c-v3.pte`
  - Trained by NeriPlayer and downloaded on demand from [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3); they are not part of the APK. The weights are licensed under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) and may not be used commercially
  - Training data of both models: [GTSinger](https://github.com/AaronZ345/GTSinger) and [M4Singer](https://github.com/M4Singer/M4Singer) (CC BY-NC-SA 4.0), and selected CC0, public domain and CC BY tracks from [Free Music Archive](https://github.com/mdeff/fma); training targets for real songs were generated by [ZIPA](https://github.com/lingjzhu/zipa) (CC BY 4.0)
  - `nla-c-v3.pte` also uses [RWC Popular Music](https://zenodo.org/records/18656623) and its [annotations](https://github.com/rwc-music/rwc-annotations-archive) (CC BY-NC 4.0), [御丹宮くるみ歌声データベース](https://onikuru.info/db-download/), [DB制作:おふとんP](https://sites.google.com/view/oftn-utagoedb/), [Common Voice](https://commonvoice.mozilla.org/) Cantonese and the [Zoeng Jyut Gaai Story-telling Speech Dataset](https://huggingface.co/datasets/CanCLID/zoengjyutgaai) (CC0 1.0), [words.hk Cantonese speech](https://huggingface.co/datasets/AlienKevin/wordshk_cantonese_speech) (CC BY 4.0), the English part of [CSD: Children's Song Dataset](https://doi.org/10.5281/zenodo.4916302) (CC BY-NC-SA 4.0), songs generated with [ACE-Step 1.5](https://github.com/ace-step/ACE-Step-1.5) (MIT), [MUSDB18](https://sigsep.github.io/datasets/musdb.html) (non-commercial, educational use) with its [lyrics annotations](https://zenodo.org/records/3989267) (CC BY-NC-SA 4.0), and the English part of [Lem the Shapeshifter - singing corpus by wik_wav](https://huggingface.co/datasets/wik-wav/lem-singing-corpus) (CC BY 4.0)
  - The [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt) has the full credits, citations and modifications
- Lyric pronunciation table `nla-pron-v3.bin`
  - Downloaded with the alignment models. Compiled from [pypinyin](https://github.com/mozillazg/python-pinyin) and [pinyin-data](https://github.com/mozillazg/pinyin-data) (MIT), [CMUdict](https://github.com/cmusphinx/cmudict) (BSD-style license), [UniDic](https://clrd.ninjal.ac.jp/unidic/) (BSD-3-Clause), [ToJyutping](https://github.com/CanCLID/ToJyutping) (BSD-2-Clause), and the word list of [rime-cantonese](https://github.com/rime/rime-cantonese) (CC BY 4.0, shortened and converted)
- [fbjni](https://github.com/facebookincubator/fbjni) 0.7.0 and [SoLoader nativeloader](https://github.com/facebook/soloader) 0.13.0
  - Contribution: dependencies of the ExecuTorch Android interface. The native fbjni library is downloaded with the runtime above
  - License: Apache-2.0
- [NeteaseCloudMusic-Audio-Recognize-Reverse](https://github.com/XiaoMengXinX/NeteaseCloudMusic-Audio-Recognize-Reverse)
  - Contribution: the audio fingerprint algorithm for song recognition. [`recognition/fingerprint/`](modules/platform/src/main/java/moe/ouom/neriplayer/platform/recognition/fingerprint/) reimplements it in Kotlin and contains no NetEase binaries
  - License: GPL-3.0
- libc++
  - Contribution: `libc++_shared.so`, downloaded with the runtime above
  - License: Apache-2.0 WITH LLVM-exception

### Super Island adaptations and native licensing

- The Super Island adaptations are in [`shizuku/`](modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/shizuku/) and [`service/lyrics/`](modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/service/lyrics/)
- File-specific notices are authoritative
- NeriPlayer's native alternative license covers only the owned portions listed in the [native license document](modules/native/src/main/cpp/README.md)
- It does not replace any third-party license
