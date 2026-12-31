[English](./README_EN.md) | [中文](./README.md)

# NeriPlayer 研究文档

> 文档版本 1.2，2026-12-31。初版（2026-12-21）对应 master `24621b0b3`。曲库管理一篇增补于 2026-12-22，所述迁移代码见 [#1072](https://github.com/cwuom/NeriPlayer/pull/1072)。测试可信度一篇增补于 2026-12-28，空间音频一篇增补于 2026-12-31。质量门禁与 NeriGuard 合篇依据 `43d20f5af4`，Android 模组系统的架构与实验增补依据 `8a9c2a5f35`。文中依据已合并的代码与已发布的模型，待做的实验另行标明。各篇单独注明实验所用的代码与模型版本。

本组文档面向需要了解、核对或引用 NeriPlayer 技术工作的研究人员和开发者。每篇文档说明对应功能所解决的问题、所沿用的已有方法、本项目自行设计的部分、测量方法与结果，以及未能成功的尝试。使用说明见[使用手册](../user-guide.md)，模块与代码结构见[架构速查](../architecture/README.md)。

## 文档

前三篇介绍有独立公开代码的项目，包括歌词对齐、人声分离和 NeriGuard。接着从 Android 模组系统看应用怎样接入扩展，再按数据管理、同步播放和音频处理等主题阅读。

| 主题 | 内容 | 首次实现 | 验证依据与局限 |
|---|---|---|---|
| [歌词对齐](./lyrics-alignment.md) | 已知歌词与音频的逐字（逐词）对齐；普通话、粤语、英语、日语 | 2026-12-19 | 公开数据集、留出集；一部手机的耗时和内存 |
| [人声分离](./vocal-separation.md) | 播放过程中的人声与伴奏分离，CPU、NPU 与 GPU 推理 | 2026-12-17 | MUSDB18-HQ；两部手机的速度、内存和能耗；一次单人盲听 |
| [质量门禁与 NeriGuard](./test-integrity.md) | 检查代码结构、依赖和测试覆盖，比较门禁与断言是否放宽，用新旧代码和测试交叉验证修复 | 2026-09-28（CRAP 与行数） / 2026-12-27（测试可信度） | NeriGuard 重放 669 个 PR，核对了 1.1 版规则首次冻结时的 248 条发现。262 个修复中，160 个（61%）的测试在旧代码上复现了标题所述问题。桌面版项目上约三成待判断的发现有误，未测其他维护者的项目和不同模型的差别 |
| [Android 模组系统（MOD）](./mod-system.md) · [案例](./mod-case-studies.md) | 用批量下载、暂停按钮和逐字歌词追踪运行时 Hook、跨进程调用、权限复查与功耗优化 | 2026-12-22 | 模拟器冷启动、主机引擎和轨迹开销，另附 973 项测试的复查方法与真机能耗实验设计 |
| [数据同步](./data-sync.md) | 经由 GitHub 或 WebDAV 合并多设备数据 | 2026-01-08 | 规模测试；V4 在本机部署的三种 WebDAV 服务上通过 9 项测试（#495），V5 未在真实服务器上测试 |
| [曲库管理：下载、添加歌曲、扫描与目录迁移](./saf-download-storage.md) | 在 Android 存储访问框架上怎样下载、添加和扫描歌曲，以及可恢复的目录迁移 | 2026-03-24 | 一部手机的内部存储：操作开销、1,000 首歌扫描和迁移的耗时、强制停止后的恢复；下载没有前后对比，未测 SD 卡和其他机型 |
| [同步播放](./synchronized-playback.md) | 局域网定时起播与在线“一起听” | 2026-03-27 / 2026-10-29 | 与上游算法对照、回环网络测试；未测声学误差 |
| [USB 独占输出](./usb-exclusive-output.md) | 用户空间的 UAC1 / UAC2 驱动 | 2026-07-10 | 主机测试；少量实体 DAC 检查 |
| [音乐情绪与高潮点](./music-emotion-recognition.md) | 手写声学线索、754 个参数的小网络与歌词词表 | 2026-12-16 | 平台标注、DEAM 等公开数据；一部手机的 CPU 时间 |
| [音频 DSP](./audio-dsp.md) | 音效引擎、响度均衡、高解析输出 | 2026-07-14 / 2026-10-07 | 主机测试；未做听音测试和功耗测量 |
| [空间音频](./spatial-audio.md) | 提前算出每首歌的摆位，播放时把立体声铺成 5.1，再由系统的混音器算成耳机里的声音 | 2027-01-01 | 量表对比 10 首歌、数据大小，以及大小两种人声模型的差别；三次单人盲听没有证明更好听，iPhone 的新做法未在真机听过 |
| [资源来源与许可范围](./resources-and-licensing.md) | 代码、模型、数据、品牌的归属和许可 | — | — |

各项测量结果及测试环境汇总于[基准汇总](../benchmarks/README.md)。“首次实现”指包含该功能的第一个提交的作者日期，提交号与 PR 见各文档。

## 阅读说明

各篇摘要区分沿用的已有方法与本项目的工作。本组文档未做系统的新颖性检索，因此不声称任何做法为首创或达到最佳水平。

文中数字分为三类：本项目实测、论文或第三方公布、估算或计算。表格与正文注明类别及对应的模型与代码版本。来自发布页、PR、源码和测试的数字可公开查证；标注“实验日志”的数字来自未公开的原始记录，其中歌词对齐的主要实验另有公开摘要（见该文第 11 节）。

部分评测集在调参和规则修改中被多次使用，各文档的局限一节列出了受影响的歌曲。本项目没有进行多人参与的听感评测；涉及音质的主观判断来自维护者本人或语言模型，正文逐处注明。

## 时间线

日期为 UTC+8 下的提交或合并日期。

| 日期 | 事件 |
|---|---|
| 2025-08-09 | 仓库首次提交 |
| 2026-01-08 | 基于 GitHub 的歌单与历史同步 |
| 2026-03-24 | 基于存储访问框架的自定义下载目录与目录迁移 |
| 2026-03-27 | 在线一起听、WebDAV 同步（TheSmallHanCat，[#85](https://github.com/cwuom/NeriPlayer/pull/85)） |
| 2026-07-10 至 07-20 | USB 独占输出：UAC1、UAC2、显式反馈 |
| 2026-07-14 | 逐曲响度均衡；歌单同步改用因果标记 |
| 2026-09-28 | 引入 CRAP 和代码行数门禁（[#450](https://github.com/cwuom/NeriPlayer/pull/450)） |
| 2026-10-03 | 归档格式的同步协议（[#475](https://github.com/cwuom/NeriPlayer/pull/475)） |
| 2026-10-08 | 原生 DSP 引擎（[#502](https://github.com/cwuom/NeriPlayer/pull/502)） |
| 2026-11-21 | 局域网一起听（Lollipop2233，[#632](https://github.com/cwuom/NeriPlayer/pull/632)） |
| 2026-12-17 | 高潮点与情绪识别（[#971](https://github.com/cwuom/NeriPlayer/pull/971)）、卡拉 OK 人声分离（[#973](https://github.com/cwuom/NeriPlayer/pull/973)）合并；模型 `nvs-m-v1`、`nvs-p-v1` 公开 |
| 2026-12-18 | 模型 `nvs-p-v4` 公开，NPU 推理合并（[#1027](https://github.com/cwuom/NeriPlayer/pull/1027)） |
| 2026-12-19 | 歌词对齐模型 `nla-t-v1`、`nla-t-v2` 公开 |
| 2026-12-20 | 歌词对齐（[#1038](https://github.com/cwuom/NeriPlayer/pull/1038)）、第 5 版同步归档（[#1041](https://github.com/cwuom/NeriPlayer/pull/1041)）合并 |
| 2026-12-21 | 歌词对齐第 3 版公开：两个模型互相核对，加入粤语读音（[`lyric-alignment-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3)）；应用改为下载这一版（[#1051](https://github.com/cwuom/NeriPlayer/pull/1051)） |
| 2026-12-21 | 歌词对齐的训练、评测和导出代码公开（[neri-lyric-alignment](https://github.com/cwuom/neri-lyric-alignment)，GPL-3.0），版本 3.0.0 存档于 Zenodo，[doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416) |
| 2026-12-21 | 卡拉 OK 的 CPU 版与 NPU 版可单独安装，NPU 可用时默认只下载 NPU 版（[#1039](https://github.com/cwuom/NeriPlayer/pull/1039)） |
| 2026-12-21 | 不支持 LSE 的 ARM64 设备改用兼容的 ExecuTorch 运行库，卡拉 OK 与歌词对齐共用（[#1052](https://github.com/cwuom/NeriPlayer/pull/1052)） |
| 2026-12-22 | 极致模型 `nvs-p-v5` 公开，压低和发颤的乐器长音减少（[`vocal-separation-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4)） |
| 2026-12-22 | 人声分离的训练、评测、导出和运行库代码公开（[neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)，GPL-3.0），版本 5.0.0 存档于 Zenodo，[doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511) |
| 2026-12-22 | Android 模组引擎和内置模组首次提交（[`2575584d92`](https://github.com/cwuom/NeriPlayer/commit/2575584d92c01a187f8a7ba994740ccb24a35b07)） |
| 2026-12-23 | Android 模组系统合并（[#1087](https://github.com/cwuom/NeriPlayer/pull/1087)） |
| 2026-12-27 | 检查测试是否变弱、修复是否有证据的门禁合并（[#1224](https://github.com/cwuom/NeriPlayer/pull/1224)、[#1227](https://github.com/cwuom/NeriPlayer/pull/1227)） |
| 2026-12-28 | 其中通用的部分独立为 [NeriGuard](https://github.com/cwuom/NeriGuard) 1.0.0，GPL-3.0；本仓库的 CI 改用它（[#1280](https://github.com/cwuom/NeriPlayer/pull/1280)） |
| 2026-12-29 | NeriGuard 1.1.0：找出从一开始就没用的测试和迎合测试的代码，让代码故意答错来考新测试；全部带单元测试的修复做完交叉运行，并在桌面版项目上核对误报 |
| 2026-12-30 | 本仓库的 CI 升级到 NeriGuard 1.1.0（[#1355](https://github.com/cwuom/NeriPlayer/pull/1355)） |

## 作者与贡献

项目由 cwuom 发起和维护，git 历史中的 `cwuom`、`INTENTION` 和 `Oxide` 为同一位维护者。与本组文档直接相关的外部贡献如下表。

| 贡献者 | 工作 |
|---|---|
| TheSmallHanCat | 在线一起听及其服务端、WebDAV 同步的首个版本（#85） |
| Lollipop2233 | 局域网同步播放的首个版本（#632） |
| jijiayi0626 | USB 采样率显示精度（#870） |
| WhiteZeek | 按输出设备切换音效（#860） |

完整名单见 [GitHub 贡献者页面](https://github.com/cwuom/NeriPlayer/graphs/contributors)。报告问题和提供诊断数据的用户在各文档中以议题编号注明。

## 使用 AI 工具的说明

本项目使用 AI 编程助手编写代码、设计和运行实验、整理记录，并撰写和翻译本组文档。自 2026-11-29 起，PR 模板要求注明是否使用 AI 及所用模型（[#768](https://github.com/cwuom/NeriPlayer/pull/768)）；相关 PR 中列出的模型有 Claude Opus 5.5、Claude Opus 5.6、Claude Fable 5.2 和 GPT-6 系列。部分盲听判断和标注由 GPT-6.3 Astra 完成，并非人类听众的结果，正文逐处注明。歌词对齐的公开代码存档另行说明：其大部分代码、实验脚本、结果分析和文档由 Claude（Anthropic）经 Claude Code 编写，研究目标、数据选择、真机试用和发布决定由维护者负责。Claude 编写了测试可信度检查工具与原始研究文档。Claude Opus 5.6 和 GPT-6.3 Astra 各自标注了历史发现，没有独立的人参与标注。2026-12-31 的质量门禁增补和 Android 模组系统一篇由 GPT-6 辅助撰写和翻译。AI 工具不列为作者，内容由维护者负责。

## 引用方式

请使用仓库根目录的 [`CITATION.cff`](../../CITATION.cff)；GitHub 页面的 “Cite this repository” 据此生成 APA 和 BibTeX 格式。引用具体方法或数字时，请同时注明以下各项。

1. 文档名称，以及所用的提交号或访问日期；
2. 模型文件名，例如 `nla-t-v3.pte` 与 `nla-c-v3.pte`，或 `nvs-p-v5.pte`；
3. 歌词对齐的方法或模型，请同时引用代码存档：cwuom, *Neri Lyric Alignment*, 版本 3.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416)；人声分离的方法或模型，请同时引用 cwuom, *Neri Vocal Separation*, 版本 5.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)；测试可信度的方法、规则或数据，请同时引用 cwuom, *NeriGuard: Automated Test Integrity Verification for AI-Assisted Software Development*, 版本 1.0.0, 2026, <https://github.com/cwuom/NeriGuard>；
4. 上游工作。极致分离模型请一并引用 Mel-Band RoFormer Duality 和 musetric 的剪枝模型，局域网校时请一并引用 BeatSync。

示例：

```text
cwuom and NeriPlayer contributors. "On-device word-level lyric alignment."
NeriPlayer research documents, commit <hash>, 2026.
https://github.com/cwuom/NeriPlayer/blob/<hash>/docs/research/lyrics-alignment_EN.md
```

BibTeX 条目：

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

## 许可

本组文档和[基准汇总](../benchmarks/README.md)采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)，署名 cwuom 与 NeriPlayer 后可转载和改写。摘自源码的代码片段仍按源码许可；模型、数据和程序代码的许可见[资源来源与许可范围](./resources-and-licensing.md)。

## 未覆盖的测量

截至 2026-12-28，以下测量尚无数据：歌词对齐在手机上的功耗、在其他机型上的耗时，以及真实粤语歌曲上的评测；同步播放的声学误差；USB 输出的数字回采；中低端手机上的实测；多人参与的听感评测；SD 卡和其他机型上的目录迁移；不同模型在同一任务上走捷径的差别；空间音频播放时的处理器占用和耗电，以及 iPhone 新做法的真机试听（截至 2027-01-01）。`nvs-p-v5` 只有其前身做过一次单人盲听。两项模型工作的原始实验日志未公开，公开仓库中有各实验的摘要。

勘误和补充引用请提交 [Issue](https://github.com/cwuom/NeriPlayer/issues)。
