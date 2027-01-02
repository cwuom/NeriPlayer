[English](./resources-and-licensing_EN.md) | [中文](./resources-and-licensing.md)

# 资源来源与许可范围

> 文档版本 1.0，2026-12-21，依据 master `24621b0b3` 和当日的公开发布页整理。本文说明各类资源的来源和现行许可，不构成法律意见，也不授予任何新的权利。与许可证原文、文件头或发布页 NOTICE 不一致之处，以后者为准。

仓库根目录的 `LICENSE` 为 GPL-3.0，但其范围不覆盖用户可下载的全部文件：模型权重、读音表、品牌和第三方素材各有来源和使用条件。引用、复现或再分发之前，应先确认所用资源属于哪一类。

## 1. 总览

| 类别 | 权利归属 | 许可 | 可否商用 |
|---|---|---|---|
| Kotlin / Java 程序代码、构建脚本 | cwuom 与各贡献者，第三方文件除外 | GPL-3.0 | 可以，须遵守 GPL-3.0 |
| 自有 native 代码（对齐、分离前后处理、DSP、USB） | cwuom，以及明确同意双授权的贡献者 | GPL-3.0，或附署名条件的替代授权 | 可以，按所选许可 |
| 人声分离标准模型 `nvs-m-v1` | cwuom（训练者） | 仅限非商业用途；发布页未附单独的许可证 | 否 |
| 人声分离极致模型 `nvs-p-v5` | 上游作者与 cwuom，受训练数据条款约束 | CC BY-NC-SA 4.0 | 否 |
| 人声分离旧版极致模型 `nvs-p-v4` | 上游作者与 cwuom | 标注为 Apache-2.0；训练数据含 MUSDB18-HQ，发布说明限定非商用 | 否 |
| 人声分离旧版极致模型 `nvs-p-v1` | 上游作者；NeriPlayer 只做转换和量化 | Apache-2.0 | 可以，按 Apache-2.0 |
| 歌词对齐模型 `nla-t-v3`、`nla-c-v3`，以及旧版 `nla-t-v1`、`nla-t-v2` | cwuom（训练者），受训练数据条款约束 | CC BY-NC-SA 4.0 | 否 |
| 读音表 `nla-pron-v3`，以及旧版 `nla-pron-v1` | 各词典作者 | MIT、BSD 类、BSD-3-Clause；`v3` 另有 BSD-2-Clause 和 CC BY 4.0 | 可以，保留声明和署名 |
| 项目名称、图标、插画 | 见第 5 节 | 没有单独授权 | 不应视为已授权 |
| 歌词对齐的训练、评测和导出代码（neri-lyric-alignment） | cwuom | GPL-3.0；其中 `native/` 来自本仓库，也可按自有 native 代码的替代授权使用 | 可以，须遵守 GPL-3.0 |
| 研究文档（`docs/research/`、`docs/benchmarks/`）及其中的实验数字 | cwuom | CC BY 4.0；摘自源码的代码和第三方内容除外 | 可以，须署名，见第 6 节 |

## 2. 程序代码

### 2.1 应用代码

除带有独立声明的文件外，仓库代码按 [GPL-3.0](../../LICENSE) 发布。贡献者没有签署版权转让协议，各自保留自己代码的版权，并以同一许可提供。提交历史是判断作者的依据；其中 `cwuom`、`INTENTION`、`Oxide` 是同一位维护者使用过的 git 署名。

### 2.2 自有 native 代码

[`modules/native/src/main/cpp/README.md`](../../modules/native/src/main/cpp/README.md) 列出的目录另有一份附署名条件的替代授权：在最终用户容易看到的位置标明项目名称、链接和原作者，就可以用于闭源或商业项目。与研究内容有关的目录：

| 目录 | 内容 | 说明文档 |
|---|---|---|
| `lyricalign/` | 歌词对齐算法与 JNI，不含模型 | [歌词对齐](./lyrics-alignment.md) |
| `vocalsep/` | 分离模型的输入输出变换与 JNI，不含模型 | [人声分离](./vocal-separation.md) |
| `dsp/` | 音效引擎 | [音频 DSP](./audio-dsp.md) |
| `usb/` 下列出的子目录 | USB 音频驱动 | [USB 独占输出](./usb-exclusive-output.md) |

这份替代授权不包括 `third_party/`、模型文件、读音表，也不包括没有明确同意双授权的外部贡献。情绪与高潮分析、局域网同步播放和数据同步是 Kotlin 代码，只适用 GPL-3.0。

歌词对齐的数据准备、训练、评测和导出代码单独发布在 [neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment)，采用 GPL-3.0，版本 3.0.0 存档于 Zenodo（[doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416)）。仓库不含训练数据、分出的人声和检查点。按其说明，用这些配方训练出的模型同样受训练数据约束，为 CC BY-NC-SA 4.0，不可商用；该仓库的 `THIRD_PARTY.md` 列出每份资料的许可。

人声分离的对应代码发布在 [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)，采用 GPL-3.0，版本 5.0.0 存档于 Zenodo（[doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)），包括 `nvs-p-v5` 的训练、评测和导出代码、NPU 计算图与内核、SME 打包函数，以及逐首结果和训练清单。其中不含音频、权重和检查点；第三方来源见该仓库的 `THIRD_PARTY.md`。

### 2.3 引入或改写的第三方代码

| 来源 | 用途 | 许可 |
|---|---|---|
| [BeatSync](https://github.com/freeman-jiang/beatsync) | 局域网一起听的时钟同步与调度 | MIT |
| [libusb](https://github.com/libusb/libusb) | USB 设备访问 | LGPL-2.1-or-later |
| [FFmpeg](https://ffmpeg.org/)（以预编译 AAR 随应用分发） | FLAC、ALAC 等格式解码 | LGPL-2.1-or-later；启用 GPL 组件时为 GPL |
| [Capsulyric](https://github.com/FrancoGiudans/Capsulyric) | 超级岛歌词的 Shizuku 适配 | GPL-3.0-or-later |
| [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived) | 同上，上游实现 | GPL-3.0-only |
| [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) | 底栏折射着色器 | Apache-2.0 |
| [Miuix](https://github.com/compose-miuix-ui/miuix) | 连续曲率圆角、底栏交互动效（子模块与改写） | Apache-2.0 |
| [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) | 播放页初版流体背景着色器的参考 | AGPL-3.0 |
| [accompanist-lyrics-core](https://github.com/6xingyv/accompanist-lyrics-core)、[accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui) | 歌词解析与显示（子模块，使用维护者的分支） | Apache-2.0 |
| [ejs](https://github.com/yt-dlp/ejs) 及其打包的 meriyah 等库 | YouTube 播放地址求解 | Unlicense；打包的库见文件头 |
| [ExecuTorch](https://github.com/pytorch/executorch) 1.5.1 | 模型推理，原生库按需下载。默认包为 Maven Central 原件；不支持 LSE 的 ARM64 设备使用[兼容包](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip)，其 `libexecutorch.so` 由 v1.5.1 加上游修复 [pytorch/executorch#25302](https://github.com/pytorch/executorch/pull/25302) 以 NDK r28c 构建，关闭 SME 与 SME2，包内附构建脚本与许可文件；有 SME、没有 SME2 的设备使用[加速包](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/nvs-runtime-executorch-1.5.1-arm64-v8a-sme.zip)，由 v1.5.1 修改 XNNPACK 后以 NDK r30 构建，包内附补丁（[#1052](https://github.com/cwuom/NeriPlayer/pull/1052)） | BSD-3-Clause |
| [llama.cpp](https://github.com/ggml-org/llama.cpp)（ggml Hexagon 与 OpenCL 后端） | NPU 与 GPU 运行库，按需下载 | MIT |
| [OpenCL-Headers](https://github.com/KhronosGroup/OpenCL-Headers) | 编译 GPU 运行库时使用；驱动由手机自带，不随应用分发 | Apache-2.0 |
| [fbjni](https://github.com/facebookincubator/fbjni)、[nativeloader](https://github.com/facebook/soloader) | ExecuTorch 的依赖 | Apache-2.0 |
| [QuickJS-ng](https://github.com/quickjs-ng/quickjs) 0.18.0 | 运行模组脚本的 JavaScript 引擎 | MIT |

[`THIRD_PARTY_LICENSES.md`](../../THIRD_PARTY_LICENSES.md) 给出部分引入源码的具体文件和声明；Gradle 依赖见[依赖清单](../../gradle/libs.versions.toml)。“一起听”服务端 [NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW) 是 TheSmallHanCat 的独立仓库，以子模块引用，截至 2026-12-21，该仓库没有许可证文件。

## 3. 自研算法实现

此处“自研”仅指代码由本项目编写，不表示方法没有先例。各篇文档的摘要区分了沿用的方法与本项目的工作。

| 实现 | 本项目编写的部分 | 沿用的方法或上游 |
|---|---|---|
| 歌词对齐 | 网络、整首对齐器、跳过与可信度规则、C++ 实现 | CTC、Viterbi 强制对齐、梅尔谱、以 ZIPA 为教师的蒸馏 |
| 人声分离 | 标准模型的网络与训练、极致模型的等价改写与微调、流式调度、C++ 变换 | 频带切分 U-Net、RoPE 注意力、Mel-Band RoFormer；极致模型的结构和剪枝来自上游 |
| 空间音频 | 乐器识别网络与损失函数、摆位与音色补偿、调平的反射、数据格式、渲染器 | 时频遮罩、蒸馏、深度可分离卷积、velvet noise、区间编码；听感量表沿用公开的双耳听觉模型 |
| 情绪与高潮 | 特征、规则、词表、多来源合成 | 音乐信息检索中的常规声学特征与情绪平面 |
| 音频 DSP | 效果链与参数 | 双二阶滤波器、动态处理、混响等经典方法 |
| USB 独占 | UAC1 / UAC2 解析、反馈与调度、恢复策略 | USB 音频规范、libusb |
| 局域网同步播放 | AudioTrack 时间戳校正等后续部分 | BeatSync 的时钟同步与调度 |
| 数据同步 | 归档格式、发布流程、合并规则 | 因果标记与 observed-remove 等已有概念 |

## 4. 模型与训练数据

模型权重既不适用仓库的 GPL-3.0，也不适用 native 替代授权。除下面两个小网络外，模型都不在安装包中，由应用按需下载或由用户导入。

空间音频的乐器识别网络 `nsa-stems-v1.bin` 有 909 KB，不在安装包里，打开空间音频后第一次用到时从[发布页](https://github.com/cwuom/NeriPlayer/releases/tag/spatial-audio-v1)下载，采用 CC BY-SA 4.0。它从零训练，用了 FMA 中 CC0、公有领域、CC BY 与 CC BY-SA 的 10,662 首曲目，训练目标由 Demucs 的六轨模型和 Mel-Band RoFormer Duality 生成；逐首署名见发布页的 `nsa-training-data.csv`，也就是共享仓库的 `spatial/credits.csv`。

情绪识别的小网络只有 754 个参数，写在 Kotlin 源码中，按 GPL-3.0 提供。它由 1,663 首 CC0、公有领域、CC BY 与 CC BY-SA 的 FMA 曲目训练，标签由 GPT-6.3 Astra 听出，逐首署名见[训练歌曲表](./mood-training-data.csv)。

### 4.1 已公开的文件

| 文件 | 发布页 | 来历 | 训练数据 | 使用条件 |
|---|---|---|---|---|
| `nvs-m-v1.pte` | [`vocal-separation-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v1)，v2 至 v5 沿用 | 从零训练，教师为 Mel-Band RoFormer Duality | FMA 中允许商用和演绎的 10,756 首，646 小时 | 仅限非商业用途 |
| `nvs-p-v1.pte` | [`vocal-separation-v2`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v2) | musetric 剪枝模型的等价改写，没有再训练 | 沿用上游；更早的上游没有说明训练数据 | Apache-2.0 |
| `nvs-p-v4.pte`、`nvs-p-v4-f16.gguf` | [`vocal-separation-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v3) | 在上述模型上微调，再与原权重各半平均 | 同一批 FMA 曲目（CC0、公有领域、CC BY、CC BY-SA）和 MUSDB18-HQ 训练部分 | NOTICE 标 Apache-2.0，并因 MUSDB18-HQ 限定非商用 |
| `nvs-p-v5.pte`、`nvs-p-v5-f16.gguf` | [`vocal-separation-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4) | 从 musetric 剪枝模型重新微调，未使用 `nvs-p-v4` 的权重 | FMA 中 CC0 / 公有领域 / CC BY 的 8,014 首、MUSDB18-HQ 训练部分、GTSinger、M4Singer | CC BY-NC-SA 4.0 |
| `nvs-m-v1-f16.gguf` | `vocal-separation-v5` | 权重与 `nvs-m-v1.pte` 相同，改存为 16 位浮点，供 NPU 和 GPU 使用 | 与 `nvs-m-v1.pte` 相同 | 仅限非商业用途 |
| `nla-t-v1.pte`、`nla-t-v2.pte` | [`lyric-alignment-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v1) | 本项目训练，真实歌曲的目标由 ZIPA 生成 | GTSinger、M4Singer、FMA 中 CC0 / 公有领域 / CC BY 的 8,289 首 | CC BY-NC-SA 4.0 |
| `nla-pron-v1.bin` | 同上 | 由现成词典整理 | pypinyin、pinyin-data、CMUdict、UniDic | 各来源许可 |
| `nla-t-v3.pte` | [`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) | 权重与 `nla-t-v2` 相同，导出时多输出一列“是否有人在唱” | 与 `nla-t-v2` 相同 | CC BY-NC-SA 4.0 |
| `nla-c-v3.pte` | 同上 | 用来核对前一个模型；结构和大小相同，在前一个模型的基础上继续训练 | 前一个模型的全部数据，另加 RWC 流行音乐、御丹宮くるみ与おふとんP 的歌声库、Common Voice 粤语、張悅楷講古、words.hk 粤语语音、CSD 英文部分、722 首 ACE-Step 1.5 生成的歌、MUSDB18 训练部分的 88 首及其歌词标注、Lem 歌声库英文部分 | CC BY-NC-SA 4.0 |
| `nla-pron-v3.bin` | 同上 | 由现成词典整理 | `nla-pron-v1` 的来源，另加 ToJyutping 和 rime-cantonese 词表 | 各来源许可 |
| `nvs-npu-2-v*.zip`、`nvs-npu-3-v*.zip` | `vocal-separation-v3`、`vocal-separation-v4` | 由 llama.cpp 源码（提交 `3c7ab9a`）编译并修改，使用高通 Hexagon SDK 6.7 编译器 | — | llama.cpp 部分为 MIT；SDK 工具受高通条款约束 |
| `nvs-gpu-1-arm64-v8a.zip` | `vocal-separation-v4` | 由同一份 llama.cpp 源码编译，修改了 OpenCL 后端；不含高通的文件 | — | llama.cpp 部分为 MIT |
| `nvs-mtk-1-arm64-v8a.zip` | `vocal-separation-v4` | 由本项目的代码和 llama.cpp 的 ggml 编译，调用手机自带的 Neuron Adapter；不含联发科的文件 | — | llama.cpp 部分为 MIT |
| `nvs-npu-4-v*.zip`、`nvs-gpu-2-arm64-v8a.zip`、`nvs-mtk-2-arm64-v8a.zip` | `vocal-separation-v5` | 来历与上面三行相同，增加标准模型 | — | 同上 |

两类模型使用的 FMA 曲目都有逐首署名表，随发布页提供：`nvs-p-v4-training-data.csv`、`nvs-p-v5-training-data.csv`、`nla-t-v2-training-data.csv` 和 `nla-v3-training-data.csv`，最后一份还列出所用的 MUSDB18 曲目。对齐模型的完整署名见第 3 版的 [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt)。

### 4.2 数据集与教师模型

| 名称 | 用途 | 许可或条件 |
|---|---|---|
| [FMA](https://github.com/mdeff/fma) | 分离、对齐与情绪识别的训练音频 | 逐首不同，只选用表中列出的类别 |
| [MUSDB18-HQ](https://doi.org/10.5281/zenodo.3338373) | 训练部分用于微调极致模型，测试部分只用于评测 | 非商业用途 |
| [MUSDB18](https://doi.org/10.5281/zenodo.1117372) 及其[歌词标注](https://zenodo.org/records/3989267) | 训练部分 88 首用于 `nla-c-v3`，测试部分用于对齐评测 | 音频限非商业与教育用途；标注为 CC BY-NC-SA 4.0，供研究使用 |
| [GTSinger](https://github.com/AaronZ345/GTSinger)、[M4Singer](https://github.com/M4Singer/M4Singer) | 对齐训练；微调极致模型 `nvs-p-v5` | CC BY-NC-SA 4.0，另有使用条款 |
| [RWC Popular Music](https://zenodo.org/records/18656623) 及其[标注](https://github.com/rwc-music/rwc-annotations-archive) | `nla-c-v3` 训练；100 首中留出 20 首只用于评测 | CC BY-NC 4.0 |
| [御丹宮くるみ歌声データベース](https://onikuru.info/db-download/)、[DB制作:おふとんP](https://sites.google.com/view/oftn-utagoedb/) | `nla-c-v3` 训练，日语 | 各自的使用条款，以其页面为准 |
| [Common Voice](https://commonvoice.mozilla.org/) 粤语、[張悅楷講古語音數據集](https://huggingface.co/datasets/CanCLID/zoengjyutgaai) | `nla-c-v3` 训练；粤语语音经过变调和拉伸，模拟演唱 | CC0 1.0 |
| [words.hk 粤语语音](https://huggingface.co/datasets/AlienKevin/wordshk_cantonese_speech) | 同上 | CC BY 4.0 |
| [CSD](https://doi.org/10.5281/zenodo.4916302) | 英文部分用于 `nla-c-v3` 训练 | CC BY-NC-SA 4.0 |
| [ACE-Step 1.5](https://github.com/ace-step/ACE-Step-1.5) | 生成 722 首训练用的歌，歌词由语言模型编写 | MIT（软件） |
| [Lem the Shapeshifter singing corpus](https://huggingface.co/datasets/wik-wav/lem-singing-corpus) | 英文部分用于 `nla-c-v3` 训练 | CC BY 4.0 |
| [JamendoLyrics](https://huggingface.co/datasets/jamendolyrics/jamendolyrics) | 对齐评测 | 以数据集页面为准，逐首许可不同 |
| [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality) | 分离的教师；也用来给对齐训练用的歌分出人声 | Apache-2.0；其训练数据没有公开说明 |
| BS-RoFormer ViperX 1297（[UVR](https://github.com/Anjok07/ultimatevocalremovergui) 模型清单） | `nvs-p-v5` 的第二个分离教师 | 下载页没有该文件的许可声明，训练数据没有公开说明；权重未随本项目发布 |
| [Demucs](https://github.com/facebookresearch/demucs) 的 `htdemucs_6s` | 空间音频乐器识别网络的教师 | 代码为 MIT；权重没有单独的许可声明，六轨模型的训练数据没有公开说明；权重未随本项目发布 |
| [ZIPA](https://github.com/lingjzhu/zipa) | 对齐的教师 | CC BY 4.0（所用版本） |

### 4.3 来历上的限制

分离模型的上游没有完整公开训练数据，因此无法确认其来历中的每一环节均获许可。以不同许可的数据训练的权重若相互混合，须同时满足双方的条件；本项目不发布将含 CC BY-NC-SA 数据的权重与含 CC BY-SA 曲目的权重混合而成的模型。训练数据的许可对所得权重的约束，各法域尚无统一结论，本项目按较严格的解释标注。

## 5. 名称、图标与插画

项目名称和默认图标的灵感来自《星空鉄道とシロの旅》中的角色「风又音理」，[README](../../README.md) 对此有说明。该作品和角色的权利属于其权利人。

本项目不主张对原作角色、名称或形象拥有权利，GPL-3.0 亦不能授予此类权利；仓库中包含默认图标文件，并不意味着第三方获得使用该角色形象的许可。分发修改版时，建议更换名称和图标，以免被误认为官方版本。2026-12-17 加入的可选图标中，除「经典」和「樱花」外，均为以应用自身元素绘制的扁平图形（[#976](https://github.com/cwuom/NeriPlayer/pull/976)）。README 横幅中的字形来自 Nunito，采用 SIL OFL 1.1。

[`docs/images/`](../images/) 中的界面截图可能出现歌曲封面、歌手照片和平台标识，这些内容归各自权利人，不随仓库许可授权。

## 6. 实验数据与技术文档

- `docs/research/` 和 `docs/benchmarks/` 中的文字、表格、图、公式、伪代码和汇总数字采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)：可以复制、改写和用于商业用途，须署名 cwuom 与 NeriPlayer，附上原文和许可的链接，并说明是否改动过。署名写法见[索引页](./README.md#引用方式)。
- 例外：直接摘自仓库源码的代码片段和命令，仍按源码的许可（GPL-3.0，或自有 native 代码的替代授权）；文中引用的第三方数字、图表、数据集和名称归各自权利人，不随 CC BY 4.0 授权。仓库其余部分仍为 GPL-3.0。
- 歌词对齐与人声分离的训练、评测和导出脚本已经公开（[neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment)、[neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)），实验另有公开摘要。两项模型工作的原始实验日志、开发日志和其余中间结果截至 2026-12-22 未公开；文档中标注“实验日志 E××”的数字，只有写进公开摘要的那部分可以对照。
- 评测用到的作者个人曲库中的歌曲不能再分发，只公布汇总数字，不公布曲名。
- 歌词文本、音频和封面来自各平台或用户本地文件，仓库不提供，也不授予任何权利。

## 7. 使用前的核对

| 用途 | 需核对的内容 |
|---|---|
| 引用方法或结果 | [`CITATION.cff`](../../CITATION.cff) 和对应研究文档；极致模型同时引用其上游 |
| 在 GPL-3.0 项目里用代码 | GPL-3.0，以及文件头里的第三方声明 |
| 在闭源项目里用 native 代码 | [native 替代授权](../../modules/native/src/main/cpp/README.md)的范围和署名条件；libusb 另按 LGPL 处理 |
| 在商业产品里用模型 | `nla-t-*`、`nla-c-v3`、`nvs-p-v4` 与 `nvs-p-v5` 不可以；`nvs-m-v1` 亦仅限非商业用途 |
| 复现训练 | 自行从原始来源取得数据，并接受各自的条款 |
| 发布修改版应用 | 保留声明、提供源码，并更换名称和图标 |
