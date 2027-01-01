[English](./vocal-separation_EN.md) | [中文](./vocal-separation.md)

# 端侧实时人声分离：卡拉 OK 模式的模型、流式调度与实测

> **概要**　本系统在手机上把正在播放的歌曲分离为人声与伴奏，供卡拉 OK 模式分别调节两路音量，音频不离开设备。系统利用播放器的预读，对固定窗口做离线推理并交叉淡化，模型只估计人声的复数掩码，伴奏由原曲减去人声得到。在 MUSDB18-HQ 的 50 首测试曲上，标准模型 `nvs-m-v1` 与极致模型 `nvs-p-v5` 的整曲人声 SDR 均值分别为 7.64 dB（12% 重叠）和 10.90 dB（8 位、4% 重叠）。`nvs-p-v5` 与上一版 `nvs-p-v4` 的结构、大小和计算量相同，主要改善人声下的伴奏：被压低 3 dB 以上的乐器长音由 15.1% 降至 9.0%（47 首测试曲的中位数），代价是 2 kHz 以上残留的能量增加约 3 dB。在一加 15 上，极致模型每秒音频的额外能耗为 0.51 J（CPU 单线程）和 0.21 J（NPU）。音质不及多个参数更少的已发表模型，且速度与能耗只在两部旗舰手机上测量过；中端机仅有一份用户反馈（天玑 8100，标准模型，首次启动约 8 s，之后流式推理播放不卡顿）。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.4，2027-01-01：标准模型也可使用 NPU 和 GPU；1.3 版（2026-12-29）加入天玑 NPU；1.2 版（2026-12-29）加入 GPU 模式及其真机测量；1.1 版（2026-12-22）加入 `nvs-p-v5` 的训练与评测；1.0 版发布于 2026-12-21 |
| 首次实现 | 首个提交写于 2026-12-17 04:47（UTC+8），同日 13:38 以 `f1d501204` 合并，[#973](https://github.com/cwuom/NeriPlayer/pull/973) |
| 公开发布 | [`vocal-separation-v1`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v1)、[`-v2`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v2)、[`-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v3)、[`-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4)、[`-v5`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5) |
| 训练与评测代码 | [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)，GPL-3.0，版本 5.0.0 存档于 Zenodo，[doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)（所有版本：[10.5281/zenodo.25507510](https://doi.org/10.5281/zenodo.25507510)） |
| 主要代码 | [`vocalsep/`](https://github.com/cwuom/NeriPlayer/tree/24621b0b3/modules/native/src/main/cpp/vocalsep)、[`core/player/karaoke/`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke) |
| 作者 | cwuom；极致模型的网络结构与剪枝来自 musetric，见第 5.4 节 |
| 覆盖范围 | 标准模型 `nvs-m-v1`，极致模型 `nvs-p-v1`、`nvs-p-v4`、`nvs-p-v5`，NPU 运行库 `nvs-npu-2` 至 `nvs-npu-4`，天玑 NPU 运行库 `nvs-mtk-1`、`nvs-mtk-2`，GPU 运行库 `nvs-gpu-1`、`nvs-gpu-2`，ExecuTorch 1.5.1 运行库（Maven Central 原版、ARM64 兼容包与 SME 加速包）；应用代码以 master `24621b0b3` 为准，应用改用 `nvs-p-v5` 及新运行库的改动见 [#1071](https://github.com/cwuom/NeriPlayer/pull/1071)（2026-12-22 合并） |

## 1. 摘要

本文描述 NeriPlayer 卡拉 OK 模式所用的端侧人声分离系统。该系统在手机上把正在播放的歌曲分离为人声与伴奏，两路音量可分别调节，音频不离开设备。播放器能够预读后续音频，因此系统不采用因果模型，而是对约 6 s 或 7.7 s 的固定窗口做离线推理，再对相邻窗口作交叉淡化。模型只估计人声，伴奏由原曲减去人声得到。系统提供两个模型。标准模型（Standard）`nvs-m-v1` 含 661 万参数，由本项目设计，并以教师模型生成的训练目标从零训练；极致模型（Ultra）约含 1.05 亿参数，由一个公开的剪枝模型经计算图等价改写和微调得到，现行版本为 `nvs-p-v5`，上一版为 `nvs-p-v4`。在 MUSDB18-HQ 的 50 首测试曲上，标准模型与 `nvs-p-v5` 的整曲人声 SDR 均值分别为 7.64 dB（12% 重叠）和 10.90 dB（8 位、4% 重叠），`nvs-p-v4` 为 10.80 dB。`nvs-p-v5` 的改进主要不在 SDR，而在人声下的伴奏：过轻处的平均误差由 3.67 dB 降至 2.57 dB，50 首全部改善；相应地，残留的能量有所增加（第 8.6 节）。在一加 15 上，极致模型以 CPU 单线程处理 1 s 音频耗时 237 ms，额外能耗 0.51 J；改用 NPU 时额外能耗为 0.21 J。本文给出方法、数据、实测结果以及未获成功的实验。

本项目完成的工作与沿用的已有工作划分如下表。

| 本项目完成 | 沿用自他人 |
|---|---|
| 标准模型的网络配置、损失组合、训练与导出 | 频带切分、U-Net、RoPE 注意力、时间与频带双路 Transformer、知识蒸馏 |
| 极致模型计算图的等价改写、窗口改为 768 帧、微调、误删片段挖掘、权重平均、8 位导出；`nvs-p-v5` 的双教师标注、泛音与电平损失、分阶段训练 | 极致模型的网络结构、剪枝和初始权重（musetric），其教师 Mel-Band RoFormer Duality，第二个教师 BS-RoFormer ViperX 1297，以及更早的上游模型 |
| C++ 实现的 STFT / iSTFT、48 kHz 频谱布局换算、流式调度、结果缓存、温控与自动降级 | Cooley–Tukey FFT、重叠相加（overlap-add）、Kaiser 窗 sinc 重采样 |
| 将极致模型写成 ggml 计算图并降低其临时内存；小型注意力的 Hexagon 内核；XNNPACK 量化打包的 SME 实现 | ExecuTorch、XNNPACK、llama.cpp 的 ggml Hexagon 后端 |

本项目没有完成系统的查新。若干次简单检索未发现同时涉及手机端部署、RoFormer、模型裁剪与能耗测量的论文，但这不足以证明不存在先例。音质方面本系统亦不占优：多个参数量更少的已发表模型报告了更高的分数，见第 8.2 节。

## 2. 术语

| 术语 | 定义 |
|---|---|
| 窗口 | 一次推理处理的一段音频 |
| 重叠（overlap） | 相邻窗口共有部分占窗口长度的比例，用于交叉淡化 |
| 教师、学生 | 教师是为歌曲生成训练目标的大模型，学生是以这些目标训练的较小模型 |
| 残留（residual） | 未被减除、留在伴奏估计中的人声 |
| 误删（false removal） | 无人声时乐器被判为人声并从伴奏中减除 |
| 实时倍数（real-time factor） | 音频时长与计算时间之比，大于 1 才能跟上播放 |
| GMAC/s | 处理 1 s 音频所需的乘加运算次数，以十亿计 |
| 前瞻（look-ahead） | 播放器先于实际发声读取的音频长度 |
| 人声余量 | 已计算完成但尚未播放的人声长度 |
| 发颤（flutter） | 乐器长音在有人声时的快速电平起伏，定义见第 7.2 节 |
| 干声（dry vocals） | 录音棚中单独录制、不含伴奏和混响的人声 |
| 步进（step） | 相邻两个窗口起点之间的距离，等于窗口长度减去重叠长度 |
| 泄漏（leakage） | 无人声时模型仍输出的人声，以其与伴奏的功率比表示 |
| SME | Arm 的可伸缩矩阵扩展（Scalable Matrix Extension），仅部分新近的旗舰芯片具备 |
| LSE | Armv8.1 的大型系统扩展（Large System Extensions），提供单条原子读写指令；Linux 的 `/proc/cpuinfo` 以 `atomics` 标识 |

## 3. 问题与约束

输入为播放器解码后的立体声 PCM $x[n]$，目标是估计人声 $\hat v[n]$，并按用户设定的两个音量 $g_v,g_a\in[0,1.5]$ 输出混音。设计受以下五项约束。

1. 边播放边计算。开始播放或跳转后的等待时间须足够短，计算落后时播放不得中断。
2. 可长时间使用。能耗、发热和内存都须受控，仅满足计算速度并不充分。
3. 安装包不得明显增大。模型与推理运行库按需下载，或由用户从文件导入；APK 只包含 Java 接口。
4. 应用以 GPL-3.0 发布，链接和分发的运行库须与之相容。
5. 音源格式多样，采样率从 44.1 kHz 到 192 kHz 不等，而模型只以 44.1 kHz 训练。

伴奏由减法得到，模型的误差因此直接表现为两类听感：漏判的人声成为残留，被误判为人声的乐器成为误删或伴奏缺损。两类误差通常此消彼长，第 9.4 节的大多数实验均受此制约。

## 4. 相关工作

BS-RoFormer [1] 将复数频谱切分为频带，并在时间和频带两个方向上交替施加带旋转位置编码（RoPE）[2] 的注意力。Mel-Band RoFormer [3] 改用相互重叠的梅尔频带，Mel-RoFormer [4] 给出了较小的配置。SCNet [5]、DTTNet [6] 和 Moises-Light [7] 面向较小的参数量。HT Demucs [8] 同时处理波形和频谱。

本项目直接使用两个公开模型。Mel-Band RoFormer Duality [9]（Apache-2.0）用作教师，本项目测得其在 MUSDB18-HQ 测试集上的人声 SDR 均值为 11.89 dB（50% 重叠），计算量约 205 GMAC/s。`musetric/mel-band-roformer-duality-student` [10]（Apache-2.0）由 musetric 从 Duality 蒸馏得到，是极致模型的起点。

以教师生成训练目标属于知识蒸馏 [11]；微调使用 Muon 优化器 [12]；权重平均与 model soup [13] 的做法相同。本项目不主张这些方法的新颖性。

## 5. 方法

### 5.1 总体流程

```mermaid
flowchart LR
    A[解码器输出 PCM] --> B[KaraokeStream<br/>输入缓冲]
    B -->|取一个窗口| C{命中缓存？}
    C -->|否| D[降采样至 44.1 或 48 kHz<br/>响度归一化]
    D --> E[C++ STFT]
    E --> F[网络<br/>CPU：ExecuTorch + XNNPACK<br/>NPU：ggml Hexagon，天玑为 Neuron Adapter<br/>GPU：ggml OpenCL]
    F --> G[复数掩码乘以频谱]
    G --> H[C++ iSTFT<br/>恢复响度]
    H --> I[交叉淡化与拼接]
    C -->|是| I
    I --> J[人声缓冲]
    B --> K[两级混音器<br/>软削波]
    J --> K
    K --> L[音效与音频输出]
```

[`KaraokeAudioSink`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/sink/KaraokeAudioSink.kt) 位于音效与音频输出之前，功能关闭时音频原样通过。它先将解码结果收入输入缓冲，使播放器比实际发声提前十余秒取得音频，这段提前量即推理可用的时间。推理在一个独立线程上进行，计算期间不持有锁，播放线程因此不必等待推理。模型只输出人声，混音位于最后一步，故调节音量无需重新推理。

该路径上有三项固定的设计选择，后续各节均以此为前提。

1. 整窗离线推理。播放器可以预读，因此每次推理都向模型提供一整段音频，其中包括当前播放位置之后的部分。相应的开销是开始播放和跳转后须先凑满一个窗口。
2. 输出掩码。网络输出复数掩码 $M$，人声频谱为 $\hat V=M\odot X$，其中 $X$ 为混音频谱， $\odot$ 为逐格复数乘法。混音在某一时频格中没有能量时，输出在该格中也必然没有能量；反之，若人声与伴奏在某一格中恰好相互抵消，掩码无法恢复人声。两个模型均采用这一形式，本项目未与直接输出频谱的形式做过对照。
3. 伴奏由减法得到。设 $x=v+a$，模型误差为 $e=\hat v-v$，则伴奏估计为 $\hat a=x-\hat v=a-e$。两路输出的误差大小相等、符号相反，二者之和严格等于原曲。由此可得

$$\mathrm{SDR}_a-\mathrm{SDR}_v=10\log_{10}\frac{\sum a^2}{\sum v^2}$$

即同一首歌伴奏分数高出人声分数的量只取决于两者原有的能量比，与模型无关。第 8.1 节中标准模型的伴奏均值比人声均值高 6.62 dB，反映的正是这一比值，不应解读为伴奏分离得更好。减法还有一项实际效果：模型顶端舍弃的频率，以及高采样率文件中超出模型频宽的内容，都保留在伴奏中而不被截除。

### 5.2 窗口前后处理

#### 响度归一化

模型在响度统一的片段上训练，直接输入很轻或很响的音频会偏离训练分布。对窗口内的有效采样求均方根 $r$（两个声道合并计算，满幅为 1），增益为

$$g=\frac{0.1}{\max(r,10^{-3})}$$

模型输出再除以同一个 $g$。下限 $10^{-3}$ 对应 −60 dBFS，用于避免放大底噪。曲尾窗口的后半部分为补零， $r$ 只在有效采样上计算；否则补零越多，前面的真实信号被放大得越多。窗口内没有有效采样时，增益直接取上限 100。

计算示例（非实测）：−18 dBFS 的音乐 $r=0.1259$，增益为 0.794；−66 dBFS 的底噪在不设下限时增益为 199.5，设下限后为 100。

#### STFT 与重叠相加

网络的输入是短时傅里叶变换（STFT）的结果：波形被切成相互重叠的短帧，每帧乘以两端渐变为零的窗函数，再经傅里叶变换得到“时间 × 频率”的复数表。本系统使用周期 Hann 窗

$$w[n]=0.5-0.5\cos\frac{2\pi n}{N},\qquad 0\le n\lt N$$

其中 $N$ 为 FFT 长度， $H$ 为相邻两帧的间隔（帧移，hop），单位均为采样点。一个窗口含 $T$ 帧，对应 $L=(T-1)H$ 个采样。帧以中心对齐，因此先在两端各反射填充 $N/2$ 个采样，第 $t$ 帧从填充后信号的 $tH$ 处开始。送入网络的张量为

$$X\in\mathbb R^{4\times F\times T}$$

四个平面依次为左声道实部、右声道实部、左声道虚部和右声道虚部，内存中按“平面、频点、帧”的顺序排列，共 $4FT$ 个单精度浮点数：标准模型为 2,097,152 个（8.39 MB），极致模型为 3,145,728 个（12.58 MB）。正变换不归一化，反变换带 $1/N$。实信号的 FFT 有 $N/2+1$ 个频点，最高的奈奎斯特频点不送入模型，合成时置零。

合成时对每帧做反变换，再乘以同一窗函数，重叠相加后除以窗函数平方之和：

$$\hat v[n]=\frac{1}{g}\cdot\frac{\sum_t w[n-tH]\thinspace\hat v_t[n-tH]}{\sum_t w^2[n-tH]}$$

若网络不做任何修改（ $\hat V=X$），则 $\hat v_t[m]=w[m]\thinspace x[m+tH]\thinspace g$，分子等于 $g\thinspace x[n]\sum_t w^2[n-tH]$，与分母相约后恰好还原 $x[n]$。因此完美重建只需一个条件：分母在窗口内处处远离零。对 Hann 窗，当 $N/H$ 为不小于 3 的整数时，分母恒为 $\frac{3N}{8H}$； $N/H$ 非整数时分母略有起伏； $H=N/2$ 时其最小值降至 0.5。代码要求 $H\le N/2$，即为保证分母不低于 0.5。四种布局的分母由脚本算出，如下表（计算值）。

| 布局 | $N$ / $H$ | $N/H$ | 分母，窗口内部 | 分母，窗口两端最小值 |
|---|---:|---:|---:|---:|
| 标准模型，44.1 kHz | 4096 / 1024 | 4.000 | 1.5000 | 1.2500 |
| 标准模型，48 kHz | 4480 / 1115 | 4.018 | 1.5064 到 1.5070 | 1.2535 |
| 极致模型，44.1 kHz | 2048 / 441 | 4.644 | 1.7391 到 1.7438 | 1.3719 |
| 极致模型，48 kHz | 2240 / 480 | 4.667 | 1.7477 到 1.7522 | 1.3761 |

窗口两端被较少的帧覆盖，分母因而较小。实现以双精度预先计算分母的倒数，每个窗口直接与之相乘。分析与合成的步骤如下。

```text
analysis(stereo, g):                      synthesis(spectrum, scale):
  for each channel:                         for each channel:
    reflect N/2 samples at both ends          clear an accumulator of length L + N
    for each batch of 16 frames:              for each frame t:
      take frame, apply window, times g         read F bins, zero the Nyquist bin and above
      real FFT                                  inverse FFT (includes 1/N), apply window
      keep real and imaginary parts             add at t*H
    transpose the batch into bin x frame      skip the first N/2, times scale and reciprocal
```

以 16 帧为一批再转置，是为了沿缓存行写入内存：频谱按频点连续存放，逐帧写入会使每写一个数都跨越一行。布局不可用时拒绝创建，条件为 $N<16$、 $H$ 为 0 或大于 $N/2$、 $T<2$、 $F$ 为 0 或大于 $N/2$，或 $L\le N/2$（反射填充取不到足够的采样）。实现见 [`neri_vocalsep_stft.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/vocalsep/neri_vocalsep_stft.cpp)。

| 参数 | 标准模型 | 极致模型 `nvs-p-v4` |
|---|---:|---:|
| FFT 长度 $N$ | 4096 | 2048 |
| 帧移 $H$ | 1024 | 441 |
| 频点数 $F$ | 2048 | 1024 |
| 帧数 $T$ | 256 | 768 |
| 频点间隔，44.1 kHz | 10.77 Hz | 21.53 Hz |
| 窗口采样数 $L$，44.1 kHz | 261,120 | 338,247 |
| 窗口时长 | 5.92 s | 7.67 s |

`nvs-p-v1` 的频谱参数与 `nvs-p-v4` 相同，但只有 512 帧，即 225,351 个采样，约 5.1 s。标准模型的布局由本项目在配置中选定，未对 $N$ 和 $H$ 做过对照；极致模型的布局来自上游。

#### FFT

实数 FFT 先把长度为 $N$ 的实信号视为长度 $N/2$ 的复信号做一次复数 FFT，再从结果中分离出实信号的频谱。复数 FFT 依次使用基 5、基 7 和基 2 的级，最后两个基 2 级合并为一个不含乘法的 4 点蝶形。支持的长度为 $2^k$（不小于 16）和 $35\cdot2^k$（不小于 280）。反变换交换实部与虚部后复用正变换。`vocalsep` 核心库在 Debug 构建中同样以 `-O3` 编译。

Kotlin 与 C++ 之间以复制方式传递 PCM，约 2 MB。实现没有使用直接锁定 Java 数组的接口，因为锁定会在数十毫秒的 FFT 期间阻塞垃圾回收。频谱存放在直接缓冲区（direct buffer）中，C++ 写入后由推理库直接读取，不再复制。

#### 48 kHz 音频的频谱布局换算

模型学到的是每个频点对应的频率与相邻两帧之间的时间间隔。第 $k$ 个频点的频率为 $k f_s/N$， $f_s$ 为采样率。若将 48 kHz 音频直接按 2048 点送入，频点间隔由 21.53 Hz 变为 23.44 Hz，3000 Hz 的成分会从第 139.3 个频点移至第 128.0 个，整个频谱偏移 8.8%，网络会将其当作另一音高的声音处理。应用最初即采用直接送入的做法，伴奏质量因此下降，直到 [#978](https://github.com/cwuom/NeriPlayer/pull/978) 才得到修正（第 8.3 节）。

保持频点间隔不变需要 $N'=\frac{48000}{44100}N$。对 2048 点，理想值为 2229.1，无法分解为小因数，FFT 会很慢。应用因此取

$$N'=\frac{35}{32}N,\qquad H'=\mathrm{round}\left(\frac{48000}{44100}H\right)$$

$35/32$ 与 $48/44.1$ 仅相差 0.49%，且 $35\cdot2^k$ 只需在 FFT 中增加基 5 和基 7 的级。

| 量 | 44.1 kHz | 48 kHz 直接送入 | 48 kHz 换算布局 |
|---|---:|---:|---:|
| 极致模型 $N$ / $H$ | 2048 / 441 | 2048 / 441 | 2240 / 480 |
| 极致模型频点间隔 | 21.533 Hz | 23.438 Hz | 21.429 Hz |
| 3000 Hz 所在频点（计算值） | 139.3 | 128.0 | 140.0 |
| 标准模型 $N$ / $H$ | 4096 / 1024 | 4096 / 1024 | 4480 / 1115 |
| 3000 Hz 所在频点（计算值） | 278.6 | 256.0 | 280.0 |

FFT 变长后，同一声音的频谱幅度按 $N'/N$ 增大（0.78 dB），因此输入在送入模型前另乘 $N/N'$，输出时再除回。 $F$ 与 $T$ 保持不变，网络所见张量的形状与 44.1 kHz 时相同，既不需要重采样，也不需要更换模型。换算后模型覆盖到 21,943 Hz，更高的内容保留在伴奏中。布局换算见 [`KaraokeRuntimeState.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/KaraokeRuntimeState.kt)；若换算结果不满足上一小节的条件，则保留原布局。

其他长度的试验表明换算误差不能过大：2230 点时伴奏 SDR 为 16.87 dB，2240 点为 16.78 dB，2304 点（偏差 3.4%）降至 15.52 dB，低于直接送入的 16.16 dB（实验日志 E22，未公开；16 首测试曲，原权重）。2304 点时帧移仍按精确比例换算；损失来自频点间隔与帧移之间的不一致，还是仅来自频点间隔偏差，未分开测量。

#### 更高采样率

88.2 kHz 和 96 kHz 的音频降采样至一半，176.4 kHz 和 192 kHz 的音频降采样至四分之一，再送入模型，所得人声随后升采样回原采样率。其他采样率不做分离，音频原样通过。滤波器为 Kaiser 窗 sinc， $\beta=7.86$，对应约 80 dB 的阻带衰减，每侧覆盖 24 个模型采样率下的点。滤波器关于中心对称，没有延迟，因为任何时间偏移都会使减法留下残差。例如，1 kHz 正弦在 48 kHz 下错开一个采样（约 20.8 µs）时，相减后的残差仅比原信号低 17.7 dB（计算值）。

升采样时，每个相位的系数之和归一化为 1，以避免直流分量出现周期性起伏。人声以模型采样率保存，混音时才插值到输出采样率，以减小缓冲。缓冲末尾尚无后续采样时，暂不输出最后 24 个点，待下一个窗口到达后补齐。原曲的高频不经过滤波器，保持不变。实现见 [`KaraokeResampler.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/engine/KaraokeResampler.kt)。

### 5.3 标准模型 `nvs-m-v1`

标准模型的设计目标是在手机 CPU 上保留充足余量。初期估计表明，手机 CPU 要达到约 10 倍实时，计算量须控制在 3 到 6 GMAC/s。试算的三种宽度中，330 万参数对应 0.90 GMAC/s，661 万对应 4.61 GMAC/s，1708 万对应 14.30 GMAC/s，故采用中间一档；最大的一档后因训练不稳定且收益不足而放弃（第 9.1 节）。

#### 网络结构

标准模型是作用于复数频谱的频带切分 U-Net，瓶颈为双路 Transformer。U-Net 先逐级降低分辨率，再逐级恢复，并将每次降低之前的特征直接连接到恢复一侧；双路 Transformer 交替在时间和频带两个方向上做注意力，从而避免在整张时频表上做两两比较。网络由以下四部分组成。

1. 频带切分。2048 个频点被切成 84 个互不重叠的频带，低频窄、高频宽，每个频带各自映射到 64 维。

   | 截止频点 | 截止频率，约 | 每带频点数 | 频带数 |
   |---:|---:|---:|---:|
   | 96 | 1034 Hz | 4 | 24 |
   | 224 | 2412 Hz | 8 | 16 |
   | 480 | 5168 Hz | 16 | 16 |
   | 992 | 10,680 Hz | 32 | 16 |
   | 1504 | 16,193 Hz | 64 | 8 |
   | 2048 | 22,050 Hz | 136 | 4 |

2. 编码器与解码器。两者各有两级，每级 2 个卷积块；宽度由 64 增至 128，瓶颈为 192。卷积块计算 $x+\mathrm{PW_2}(\mathrm{GELU}(\mathrm{PW_1}(\mathrm{BN}(\mathrm{DW_{3\times3}}(x)))))$，其中 DW 为逐通道卷积，PW 为 $1\times1$ 卷积，扩展倍数为 3。第一次下采样在频带和时间两个方向上各减半，第二次只增加通道。跳跃连接经拼接后以 $1\times1$ 卷积融合。
3. 瓶颈。在 42 个频带 × 128 帧的网格上做 5 层双路 Transformer，每层先沿时间、再沿频带做自注意力；4 个头，每头 48 维，前馈层扩展 3 倍，RoPE 底数为 10000。
4. 掩码头。每个频带用一个两层感知机输出复数掩码 $M$，其隐藏宽度为该频带输入宽度的 4 倍，并限制在 64 到 192 之间。掩码在图内与输入做复数乘法 $\hat V=M\odot X$。

各部分的张量形状、参数量和计算量见下表。形状记为“通道 × 频带 × 帧”，批量为 1。参数量和计算量按结构逐层计算，总数与训练记录一致；计算量只计卷积、线性层和注意力中的矩阵乘法。

| 部分 | 输出形状 | 参数量 | 参数占比 | GMAC/窗 | 计算占比 |
|---|---|---:|---:|---:|---:|
| 输入频谱 | 4 × 2048 × 256 | | | | |
| 频带切分 | 64 × 84 × 256 | 529,664 | 8.0% | 0.134 | 0.5% |
| 编码器第一级 | 64 × 84 × 256 | 51,072 | 0.8% | 1.082 | 3.9% |
| 下采样 1 | 128 × 42 × 128 | 32,896 | 0.5% | 0.176 | 0.6% |
| 编码器第二级 | 128 × 42 × 128 | 200,448 | 3.0% | 1.069 | 3.9% |
| 下采样 2 | 192 × 42 × 128 | 24,768 | 0.4% | 0.132 | 0.5% |
| 双路 Transformer，5 层 | 192 × 42 × 128 | 3,703,680 | 56.0% | 21.573 | 78.7% |
| 解码器第二级，含上采样与融合 | 128 × 42 × 128 | 258,048 | 3.9% | 1.377 | 5.0% |
| 解码器第一级，含上采样与融合 | 64 × 84 × 256 | 92,160 | 1.4% | 1.434 | 5.2% |
| 掩码头 | 4 × 2048 × 256 | 1,720,064 | 26.0% | 0.436 | 1.6% |
| 合计 | | 6,612,800 | 100% | 27.41 | 100% |

27.41 GMAC 对应一个 256 帧的窗口，折合 4.61 GMAC/s。频带切分之后，全分辨率的卷积开销很小，计算集中于瓶颈，因此调整瓶颈的网格、宽度和层数是改变计算量最有效的途径。掩码头的情形相反：它占四分之一的参数，却只占不到 2% 的计算。

#### 训练损失

训练损失在响度归一化后的波形上计算：

$$L=\lVert\hat v-v\rVert_1+10\cdot\frac15\sum_{W\in\lbrace4096,2048,1024,512,256\rbrace}\lVert S_W(\hat v)-S_W(v)\rVert_1$$

其中 $\hat v$、 $v$ 为估计人声与目标人声， $S_W$ 为窗长 $W$、帧移 $W/4$ 的归一化复数 STFT，范数取所有元素绝对值的平均。波形项约束整体信号，五种窗长分别兼顾音高（长窗）与起音（短窗）。由于比较的是复数，相位误差同样受到惩罚。权重 10 与五个窗长未与其他取值做过对照。

#### 训练设置

| 参数 | 值 | 说明 |
|---|---|---|
| 步数、批量 | 290,000 步、8 | 共 232 万个窗口；原计划 400,000 步，在第 80,850 步时缩短 |
| 优化器 | AdamW，权重衰减 0.01 | |
| 学习率 | $4\times10^{-4}$，预热 2000 步后余弦衰减 | 加倍后变差，见第 9.1 节 |
| 梯度裁剪 | 5 | |
| 权重滑动平均系数 | 0.9995 | 验证与发布均使用平均后的权重 |
| 含人声样本 | 85% 的样本按“有人声的秒数”加权抽取人声来源 | 见下文 |
| 混搭（remix） | 50% 的样本将不同歌曲的人声与伴奏混合 | 增加组合数 |
| 纯伴奏 | 8% | 使模型学会在无人声时不输出 |
| 随机增益 | 混搭时人声 −6 到 +3 dB，同曲时 ±3 dB | |

验证集为 175 首歌的 397 个窗口。其中位数由第 10,000 步的 3.69 dB 升至第 280,000 步的 8.65 dB，第 290,000 步为 8.61 dB；发布的是第 280,000 步的权重。

采样方式对结果的影响大于学习率和批量。FMA 中纯音乐占比很高，按曲目时长抽样时只有 45% 的样本含人声，人声与混音响度相差 10 dB 以内的样本只占 32%。此时模型把输出压到接近零即可得到较低的损失，2000 步后验证 SDR 仅为 0.20 dB。改为按有人声的秒数加权后，两个比例分别升至 86% 和 63%，同样 2000 步后为 3.75 dB。完整对照见第 9.1 节。

### 5.4 极致模型 `nvs-p-v4` 与 `nvs-p-v5`

#### 来历

极致模型的网络既非本项目设计，也非本项目剪枝。其来历如下图所示。`nvs-p-v4` 与 `nvs-p-v5` 使用同一个网络，只有权重不同；本节先说明网络和 `nvs-p-v4` 的微调，`nvs-p-v5` 的训练从“重新训练的目标”起说明。

```mermaid
flowchart TD
    K[KimberleyJSN/melbandroformer<br/>MIT] --> S[SYHFTBeta1 合并<br/>MIT]
    S --> D[Mel-Band RoFormer Duality<br/>Apache-2.0]
    D --> M[musetric duality-student<br/>剪枝与蒸馏，Apache-2.0]
    M -->|等价改写，512 帧，8 位| P1[nvs-p-v1]
    M -->|三阶段微调| FT[微调后的权重]
    M --> AVG[逐参数取平均]
    FT --> AVG
    AVG -->|768 帧，8 位| P4[nvs-p-v4]
    M -->|重新训练，768 帧，8 位| P5[nvs-p-v5]
```

#### 网络结构

网络结构来自上游。1025 个频点（含奈奎斯特频点；应用在送入前将其补零，输出时丢弃）映射为 60 个相互重叠的梅尔频带，最窄的覆盖 7 个频点，最宽的覆盖 130 个。每个频带先归一化，再线性映射到 384 维。自第 44 带起，相邻两带取平均，得到 52 个频带序列，半差值另行保存。其后是 6 对时间层与频带层：

| 层 | 时间分辨率 | 时间注意力 | 频带方向 |
|---|---|---|---|
| 1、2 | 全速率，768 帧 | 4 头，仅关注前后 32 帧，前馈 2 倍 | 线性映射，不跨频带 |
| 3、4 | 1/4，192 帧 | 8 头，全窗口，前馈 4 倍 | 8 头注意力，前馈 4 倍 |
| 5、6 | 1/2，384 帧 | 8 头，全窗口，前馈 4 倍 | 8 头注意力，前馈 4 倍 |

每头 64 维。每个注意力头另有一个门控：输入经线性映射后取 sigmoid，乘在该头的输出上。归一化为 $x/\mathrm{rms}(x)\cdot\gamma$。设某频带含 $n$ 个频点，各部分的权重形状如下。

| 部分 | 形状 |
|---|---|
| 频带输入 | $4n\to384$ |
| 第 1、2 层注意力 | Q、K、V 各 $384\to256$，输出 $256\to384$，门控 $384\to4$ |
| 第 1、2 层前馈 | $384\to768\to384$ |
| 第 3 到 6 层注意力 | Q、K、V 各 $384\to512$，输出 $512\to384$，门控 $384\to8$ |
| 第 3 到 6 层前馈 | $384\to1536\to384$ |
| 掩码头，每频带一个 | $384\to1536\to128\to1536\to8n$ |

掩码头最后输出的 $8n$ 个数中，一半为数值 $u$，一半为门控 $z$，输出 $u\cdot\mathrm{sigmoid}(z)$ 共 $4n$ 个数，对应 $n$ 个频点、两个声道的实部与虚部。掩码头每两帧计算一次，结果在两帧上重复使用；多个频带覆盖同一频点时，掩码取平均。

参数量按发布的 16 位文件统计，计算量按改写后的图、768 帧窗口计算，只计线性层和注意力中的矩阵乘法：

| 部分 | 参数量 | 参数占比 | GMAC/窗 | 计算占比 |
|---|---:|---:|---:|---:|
| 频带输入 | 3,070,700 | 2.9% | 2.3 | 0.6% |
| 第 1、2 层 | 1,974,536 | 1.9% | 83.9 | 21.2% |
| 第 1、2 层的频带方向映射 | 295,680 | 0.3% | 11.8 | 3.0% |
| 第 3、4 层，时间 | 3,944,464 | 3.8% | 43.2 | 10.9% |
| 第 3、4 层，频带 | 3,944,464 | 3.8% | 40.4 | 10.2% |
| 第 5、6 层，时间 | 3,944,464 | 3.8% | 94.3 | 23.9% |
| 第 5、6 层，频带 | 3,944,464 | 3.8% | 80.8 | 20.4% |
| 粗粒度与细节映射 | 443,136 | 0.4% | 6.3 | 1.6% |
| 掩码头 | 83,416,024 | 79.5% | 32.0 | 8.1% |
| 合计 | 104,977,932 | 100% | 395.1 | 100% |

395.1 GMAC 对应 7.67 s 音频，约合 51.5 GMAC/s。发布清单和 v2 发布页给出的是 50.7 GMAC/s，与此处的 51.5 GMAC/s 不一致。50.7 GMAC/s 对应 512 帧窗口；窗口为 768 帧时，全窗口注意力需比较的帧更多，每秒计算量因此略高。八成参数位于掩码头，却只占 8% 的计算，因此仅裁剪掩码头可以缩小文件，但节省的时间有限。

#### 计算图的等价改写

按上游写法直接导出时，所有中间结果都以全速率存在，内存占用大，注意力还会生成完整的 $T\times T$ 分数矩阵。改写以不改变输出为前提，共包含六项。

##### (1) 低速率与细节分离

设 $P$ 为相邻帧取平均， $U$ 为将一帧重复为多帧。上游第 3 到 6 层先将特征降至低速率，在低速率上计算变化量，再加回全速率：

$$x'=x+U\bigl(f(Px)-Px\bigr)$$

将 $x$ 分解为粗粒度部分 $p=Px$ 与细节 $d=x-UPx$。先重复再平均等于恒等变换，即 $PU=I$，代入可得

$$Px'=Px+f(Px)-Px=f(p),\qquad x'-UPx'=x+Uf(p)-Up-Uf(p)=d$$

粗粒度部分只由 $f$ 更新，细节原样通过。因此连续几层均可只在低速率上计算，最后一次性加回细节。以两帧取值 1 和 3 为例， $p=2$， $d=(-1,+1)$；若 $f(2)=5$，新值为 4 和 6，与逐层计算的结果相同。

上游在第 3、4 层还为细节增加了一条线性支路 $d'=d(I+W_i)$，粗粒度部分另加 $pC_i+b_i$。两层的细节映射可合并为一个矩阵 $(I+W_3)(I+W_4)$，只需乘一次。第 5、6 层之后，掩码头每两帧取平均，比两帧更细的细节对输出没有贡献，可以省略。第 44 带以后的频带合并同理：平均值参与计算，半差值经细节通道传递，最后以“平均值加减半差值”还原两个频带。

##### (2) 局部注意力分块

前两层只关注前后 32 帧。将 768 帧切成 12 块，每块 64 帧作为查询，键覆盖该块及其前后各 32 帧，共 128 帧；距离超过 32 帧的位置加上 $-10^4$，经 softmax 后为零。每个头所需的分数由 $768^2=589{,}824$ 个降至 $12\times64\times128=98{,}304$ 个，为原来的六分之一。

##### (3) 合并线性映射

Q、K、V 三次映射的输入相同，合并为一次。归一化中的增益 $\gamma$ 为逐维乘法，可并入下一层的权重。

##### (4) 以线性层计算均方根

归一化需要对最后一维求平均，写成权重为 $1/d$ 的线性层后才能由 XNNPACK 接管（第 5.8 节）。

##### (5) 分批计算

前两层中各频带互不影响，每批计算 2 个频带，算完立即降至半速率，全速率的中间结果不会同时存在。其余层也按序列分批，目的是使数据驻留在缓存中并降低内存峰值。

##### (6) 重叠频带的拼接

隔一个取出的频带互不重叠，奇数带和偶数带各自拼成一整张掩码，两者相加后乘以“每个频点被几个频带覆盖”的倒数，从而避免逐点散射。

改写后的前向计算如下。

```text
forward(X):                                      # X: [768 frames, 4, 1025]
  for each batch of bands (full rate):
    y = linear(normalise(the 4n numbers of X in this band))   # from band 44: mean of two bands, half difference at half rate goes to fine
    twice: y = local time layer(y); y = y + map(y)
    m2 += mean of neighbouring frames(y)            # [384, 52, 384]
  m4 = mean of neighbouring frames(m2); rest = m2 - repeat(m4)
  layers 3, 4: m4 = band layer(time layer(m4)) + coarse map(m4)
  h = repeat(m4) + detail map(rest)
  layers 5, 6: h = band layer(time layer(h))
  for each band i:
    y = h[i]; from band 44 the merged band of h ± detail map(fine)
    mask_i = mask head_i(y)
  M = repeat((joined even bands + joined odd bands) × reciprocal)   # [768, 4, 1025]
  return the complex product of M and X without the Nyquist bin
```

改写后的浮点图与原网络之差为 −117.1 dB（768 帧），接近单精度的舍入误差，整张图由 XNNPACK 作为一个子图接管。合并映射、并入增益和分批计算三项使一加 15 单线程处理一个 5.1 s 窗口的时间由 1285 ms 降至 1165 ms，内存增量由 289 MB 降至 264 MB（实验日志 E21）。将批次再减半只能再加快 3%，内存却增加 25 MB，因此未采用。

#### 窗口由 5.1 s 改为 7.7 s

同一套权重只改变窗口长度时，14 首验证曲上的结果（浮点）如下。

| 窗口 | uSDR | 残留 |
|---|---:|---:|
| 256 帧，2.6 s | 10.611 | 1.797 |
| 512 帧，5.1 s | 11.082 | 1.696 |
| 768 帧，7.7 s | 11.337 | 1.589 |
| 1024 帧，10.2 s | 11.391 | 1.630 |

768 帧时残留最低；1024 帧的 SDR 仅再高 0.05 dB，开始播放前却需多等待 2.5 s，内存也更大，因此选用 768 帧。相应的开销是开始播放和跳转后须先凑满 7.67 s 的输入，单线程每窗耗时由 1157 ms 增至 1819 ms。测试集上的确认见第 8.1 节。

#### `nvs-p-v4`：三阶段微调

微调在 FMA 教师标注数据和 MUSDB18-HQ 训练部分上进行。基础损失与标准模型相同，窗口为 768 帧，每累积 4 个窗口更新一次，使用 bfloat16 混合精度。真实分轨（stems）的抽样权重放大 25 倍，混搭概率为 60%；混搭样本的伴奏只取自全程无人声的曲目或真实分轨，因为“混音减教师人声”得到的伴奏中仍含残留。30% 的批次使用 2058 点 FFT，以模拟 48 kHz 布局约 0.5% 的频点偏差。

| 阶段 | 步数 | Muon 学习率 | AdamW 学习率 | 起点 | 目的 |
|---|---:|---:|---:|---|---|
| 1 | 3000 | $1\times10^{-4}$ | $1\times10^{-5}$ | 上游权重 | 加入真实分轨和 7.7 s 训练窗口 |
| 2 | 2000 | $5\times10^{-5}$ | $5\times10^{-6}$ | 阶段 1 | 加入静音惩罚，权重 0.05；20% 的样本为纯伴奏 |
| 3 | 500（计划 2000） | $5\times10^{-5}$ | $5\times10^{-6}$ | 阶段 2 | 30% 的样本取自挖掘出的误删片段，静音惩罚权重 0.1 |

学习率先线性预热，再按余弦衰减至初值的 2%；阶段 2、3 预热 100 步，权重滑动平均系数为 0.998。阶段 3 在第 500 步未达到预设的片段分数门槛，训练自动停止，发布所用即为此时的权重。该门槛位于学习率仍较高的阶段，此时分数通常先降后升，故停止本身不表明训练失败；停止时的权重随后按第 7.3 节的条件验收。

二维权重使用 Muon [12]，其余参数使用 AdamW。Muon 先累积动量，再将更新矩阵近似正交化，使各方向的步长相近，步长大小由学习率单独决定。设 $G$ 为梯度， $B$ 为动量：

$$B\leftarrow0.95B+0.05G,\qquad Y_0=\frac{0.05G+0.95B}{\lVert0.05G+0.95B\rVert_F}$$

$$Y_{k+1}=3.4445\thinspace Y_k-4.7750\thinspace Y_kY_k^\top Y_k+2.0315\thinspace(Y_kY_k^\top)^2Y_k,\qquad k=0,\dots,4$$

$$\theta\leftarrow\theta-\eta\sqrt{\max(1,\mathrm{rows}/\mathrm{cols})}\thinspace Y_5$$

$\eta$ 为学习率，rows 和 cols 为权重矩阵的行数与列数，每步另施加 0.01 的权重衰减。该多项式迭代将奇异值推向 1 附近。选用 Muon 的依据来自缩小模型上的试验：同样训练 1000 步，Muon 的验证分数比最佳 AdamW 设置高约 0.25 dB（每组一个随机种子）。每个频带都有一组形状相同的小矩阵，将其堆叠后统一计算，372 个矩阵的更新耗时由 311 ms 降至 104 ms。

#### `nvs-p-v4`：静音惩罚

误删通常只持续数秒，L1 损失对其几乎不敏感。静音惩罚只作用于真实人声比伴奏低 60 dB 以上的小格，每格 0.25 s：

$$L_{sil}=\frac{1}{45\thinspace|C|}\sum_{c\in C_{quiet}}\left[10\log_{10}\left(\frac{P_{\hat v}(c)}{P_a(c)}+10^{-4.5}\right)+45\right]$$

$C$ 为全部小格， $C_{quiet}$ 为其中满足上述条件且伴奏功率大于 $10^{-6}$ 的小格， $P_{\hat v}$、 $P_a$ 为估计人声与真实伴奏的平均功率。方括号内的值在输出为零时等于 0，在输出与伴奏同样响时约为 45，除以 45 后落在 0 到 1 之间。总损失为 $L+\lambda L_{sil}$，阶段 2 取 $\lambda=0.05$，阶段 3 取 0.1。

按分贝计算的效果可由单格的数值看出（计算示例）：

| 输出低于伴奏 | 单格惩罚 | 幅度比（L1 约与其成正比） |
|---:|---:|---:|
| 0 dB | 1.000 | 1.000 |
| 10 dB | 0.778 | 0.316 |
| 20 dB | 0.556 | 0.100 |
| 30 dB | 0.336 | 0.032 |
| 45 dB | 0.067 | 0.006 |
| 60 dB | 0.003 | 0.001 |

输出由 0 dB 压至 −20 dB 时，L1 项已只剩十分之一，继续降低几乎没有收益；分贝惩罚此时仍保留一半以上，会继续推动输出下降。−45 dB 的下限使模型不在已不可闻的输出上耗费容量。

#### `nvs-p-v4`：误删片段挖掘

仅靠静音惩罚并不足够：加入后验证曲的误删由 2.12% 降至 1.21%，仍高于 0.61% 的门槛。训练集中容易引起误删的段落很少，按常规方式抽样时，2000 步内仅出现约 200 s 相关材料（估计值）。因此先用阶段 2 的模型找出这些段落，再提高其出现频率。挖掘过程如下。

```text
candidates = training tracks of at least 31 s in which the teacher's vocals are below -50 dB in every second   # 3661 tracks
for each candidate:
  separate one continuous stretch of 12% (at least 31 s); skip the track if there is no false removal
  otherwise separate the whole track                                  # 175 tracks
  compare output and accompaniment power per second; ignore seconds with accompaniment below -45 dB
  record seconds in which the output is above -25 dB relative to the accompaniment
sampling in stage 3: draw a song with records uniformly, then a passage from that song
  60% are used alone, 40% are mixed with vocals from another song
```

共处理 125,420 s 音频，用时 24 min，在 155 首歌中找到 1694 s，其中高于 −20 dB 的有 1184 s，高于 −10 dB 的有 424 s。先抽歌曲再抽位置，可避免少数误删严重的歌曲占满样本；40% 的样本混入人声，是为了避免模型学成“遇到此类乐器即不输出”。

#### `nvs-p-v4`：权重平均

微调后的模型误删更少、人声更完整，但残留略有增加（1.676 dB，门槛为 1.589 dB）。最终权重取原权重与微调权重的逐参数平均：

$$\theta=0.5\thinspace\theta_{base}+0.5\thinspace\theta_{ft}$$

该做法成立的前提是微调从同一份权重出发且步长很小，两者之间的插值点仍是可用的模型。混合比例只在 14 首验证曲上选择：

| 微调权重占比 | 误删 | 平均泄漏 | uSDR | 残留 | 是否全部通过 |
|---:|---:|---:|---:|---:|---|
| 0%（原权重，即门槛） | 0.61% | −37.9 dB | 11.337 | 1.589 | |
| 50% | 0.51% | −38.7 dB | 11.473 | 1.580 | 是 |
| 70% | 0.51% | −39.0 dB | 11.469 | 1.608 | 否，残留 |
| 85% | 0.51% | −39.1 dB | 11.434 | 1.641 | 否，残留 |
| 100% | 0.51% | −39.7 dB | 11.380 | 1.676 | 否，残留 |

平均后的 uSDR 高于两个端点，与 model soup [13] 报告的现象一致。对阶段 1 的权重做同样的混合则不成立：误删随比例单调上升，30%、50%、70%、100% 分别对应 1.11%、1.72%、1.82%、2.12%，没有任何比例能回到 0.61%。

#### `nvs-p-v5`：重新训练的目标

`nvs-p-v4` 有两处能够听出的缺点。有人演唱时，钢琴、吉他和弦乐的长音会随人声变弱，并快速起伏（下文称为发颤，flutter）；唱到齿音时，伴奏的高频同时变暗。`nvs-p-v5` 针对这两点重新训练。训练从 musetric 的公开权重开始，没有使用 `nvs-p-v4` 的任何权重；网络结构、参数量、计算量、窗口长度和文件大小都不变，因此速度和能耗预期与 `nvs-p-v4` 相同（两版权重没有单独计时比较）。训练代码、曲目清单、逐阶段日志和原始结果公开在 [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation) [21]，本节与第 8.6 节的数字均可在其中查到。

伴奏等于原曲减去人声估计，设人声为 $v$、伴奏为 $a$：

$$\hat a=x-\hat v=a+(v-\hat v)$$

人声估计的全部误差以相反的符号、相同的绝对大小出现在伴奏中，而原本能够掩盖它的人声已被减去。误差有两种表现：输出比真实伴奏响（多余能量，多为未去除的人声），或比真实伴奏轻（缺失，多为与人声一起被减去的乐器）。电平只能说明发生了哪一种，不能说明原因。设某个频点上伴奏的误差为 $R=\hat A-A$，则

$$|\hat A|^2-|A|^2=2\thinspace\mathrm{Re}(R\overline A)+|R|^2$$

残留的人声若与乐器相位相反，也会使电平下降（只要 $|R|<2|A|$）；若相位相同，则可能掩盖乐器的损失。

SDR 几乎反映不出长音的损失。计算示例：某个钢琴泛音比人声低 20 dB，功率为人声的 1%；人声 SDR 为 11 dB 时，误差能量已占人声的 7.9%；即使该泛音在有人声时完全丢失，误差也只升至 8.9%，SDR 下降约 0.5 dB，间歇性的丢失则远小于此。第 8.6 节因此把两种误差分开测量，并单独统计长音。

相对 `nvs-p-v4` 的训练，改动共有五项：由两个教师共同标注；加入带精确答案的录音棚干声；一对针对“泛音丢失”和“多余能量”的惩罚；一项只作用于最差 5% 电平误差的损失；最后一个阶段使用真实歌曲，并且只训练 2 kHz 以下的输出头。

#### `nvs-p-v5`：数据与两个教师

![训练音频的来源、时长与许可，以及每秒人声电平的分布](./images/vocal/data.zh.png)

*图：（a）按来源和许可统计的训练音频。（b）每秒人声电平的累计分布，FMA 的电平取自第一个教师。FMA 约一半的时间没有人声，干声则几乎一直有人声。*

| 来源 | 用于训练的数量 | 答案 | 许可 |
|---|---|---|---|
| FMA [14]，去掉 ShareAlike 曲目 | 8,014 首，481 h | 由教师估计 | CC0、公有领域、CC BY |
| GTSinger [18]、M4Singer [19] | 1,706 段录音，64 h | 精确：干声与不含人声的伴奏混合 | CC BY-NC-SA 4.0 |
| MUSDB18-HQ [15] 训练部分 | 86 首，5.3 h | 精确：真实分轨 | 非商业 |

第一个教师是 Duality [9]，它较少把乐器当成人声，但精度较低。第二个教师是 BS-RoFormer ViperX 1297 [20]，在 14 首验证曲上的人声 SDR 均值高 0.55 dB，却在 3.4% 的无人声时间里误删乐器（Duality 为 1.6%）。两者的复数频谱按频率合并，再按电平淡出：

$$\hat V=w(f)\thinspace V_{1297}+\bigl(1-w(f)\bigr)V_{Duality},\qquad w(f)=\tfrac12+\tfrac12\thinspace\mathrm{clip}\left(\frac{f-4000}{3000},0,1\right)$$

4 kHz 以下取两者的平均，7 kHz 以上只用 1297，中间线性过渡，例如 5.5 kHz 处 $w=0.75$。此后以 0.25 s 为一格检查：任一教师的人声比混音低 50 dB 以上，该格置为静音；低 35 dB 以内保持原样；两者之间线性过渡，前后各多留一格，以免切掉字头和字尾。这样只要有一个教师认为“此处无人演唱”，标签就是静音，1297 误删的乐器不会进入答案。

教师也会犯学生应当改掉的错误，因此下文的泛音、多余能量惩罚只在答案精确的样本（分轨与干声）上计算。该选择的单独作用没有做过对照实验。

GTSinger 与 M4Singer 的许可含 ShareAlike 条款。为避免同一份权重同时受两种不同的 ShareAlike 许可约束，清单中另外 2,742 首 CC BY-SA 的 FMA 训练曲目在读取时一律剔除。这是出于谨慎的处理，不构成法律意见。

#### `nvs-p-v5`：损失函数

所有信号先按窗口归一到相同响度。 $A$、 $\hat A$ 为真实伴奏与估计伴奏的复数频谱。主损失沿用波形 L1 加 10 倍多分辨率频谱 L1（五种窗长，4096 到 256 点），其余各项如下。

##### (1) 泛音丢失

只统计比该帧最响频点低不到 30 dB 的频点，计算泛音在真实相位方向上损失的比例：

$$\ell=\frac{\mathrm{Re}\bigl((A-\hat A)\overline A\bigr)}{|A|^2},\qquad L_{hole}=\mathrm{mean}\thinspace\min\bigl(\max(\ell-0.15,\thinspace0),\ 1.5\bigr)$$

损失以泛音自身的大小为基准，因此轻的钢琴音与响的钢琴音权重相同。计算示例： $|A|=1$ 的泛音被削去 40%，则 $\ell=0.4$，损失为 0.25。如果模型同时留下一些与 $A$ 相位垂直的人声，使 $|\hat A|$ 恢复为 1，电平看似正确， $\ell$ 仍为 0.4。反过来，同相的残留人声会降低 $\ell$，所以它并不严格等于“乐器被削去的比例”。

##### (2) 多余能量

只有 $L_{hole}$ 时，模型会学成什么都少减一些。与之配对的惩罚针对过响的伴奏：

$$L_{spill}\propto\sum\max\left(10\log_{10}\frac{|\hat A|^2+f}{|A|^2+f}-3,\ 0\right)$$

其中 $f$ 是比该帧最响频点低 50 dB 的功率。它同时加在分子和分母上，使很轻的频点影响变小；多出不到 3 dB 时不惩罚。

##### (3) 最差的电平误差

该损失的形式由一次对照选出。33 个短片段各有五到六个版本，由语言模型 GPT-6.3 Astra 在不知道版本的情况下打分，再与六种指标比较。与评分最一致的是“最差 5% 的格子的电平误差”，每格为三分之一倍频程 × 23 ms：扣除各片段的均值后，Spearman 相关系数为 −0.74 [−0.79, −0.68]，总误差只有 −0.30 [−0.45, −0.13]（95% 区间由片段重抽样得到）。这一依据有两处不足：评分来自模型而不是人；其中两个版本已用该指标训练过，也没有在另一批片段上核对。训练时直接优化该指标：

$$L_{dip}=\underset{\text{最差的百分之五}}{\mathrm{mean}}\left|10\log_{10}\frac{\hat E+f}{E+f}\right|$$

$E$、 $\hat E$ 为一格的能量， $f$ 为比窗口内最响时刻低 60 dB 的功率。计算示例：能量减半的格子误差约为 3 dB，减至四分之一约为 6 dB，与该格本身的响度无关；但某格若只比最响时刻低 40 dB，即使完全丢失，误差也以约 20 dB 封顶，低 60 dB 的格子至多 3 dB，因此接近听不见的格子不会占据这 5%。

##### (4) 其他各项与梯度平衡

另有针对安静处的压缩幅度损失、无人声处按分贝计算的输出惩罚（同上文“静音惩罚”）、针对齿音的预加重损失，以及只在 `e38_adv` 阶段使用的判别器（四种窗长，只看伴奏）。

各项损失的梯度大小相差几个数量级。首次尝试时，惩罚项合计的梯度是主损失的 17 倍，总误差几乎没有得到训练。后续阶段因此在每个窗口内把附加损失的梯度缩放到主损失梯度的固定倍数：

```text
est  = model(mix)                          # one window
g    = gradient of main loss at est
push = g
for each extra loss L with share w:        # 0.5 pre-emphasis, 0.5 penalties, 1.0 worst level errors
    h    = gradient of L at est
    push = push + h * (w * |g| / max(|h|, 1e-12))
backpropagate push through the model
```

$|\cdot|$ 为一个窗口全部采样点上的欧氏范数，缩放系数在反向传播中视为常数。两项惩罚、安静处损失和无人声惩罚共用一份梯度，合计占 0.5。倍数是在模型输出端规定的，传到权重时会改变：后来的一次实验中，输出端的 20% 到掩码处只剩约 9%。

##### (5) 真实歌曲只在两个教师一致处作答

由分轨拼成的混音缺少真实歌曲的难点，例如共同的混响、母带处理和叠唱。最后一个阶段有 40% 的窗口取自真实的 FMA 歌曲，由教师在训练时作答，但只采信两个教师一致的部分。设 $T$、 $D$ 为 1297 与 Duality 的人声频谱， $C$ 为本阶段起点模型的人声频谱，在 3 个频点 × 5 帧的邻域内求和：

$$w=\max\left(0,\ 1-10\thinspace\frac{\sum|T-D|^2}{\sum|T|^2+\sum|D|^2}\right)\ (100\ \mathrm{Hz}\text{–}2\ \mathrm{kHz}),\qquad \text{其余频率 }w=0$$

答案为 $wT+(1-w)C$。计算示例：设 $T=1$、相位相同， $D=0.9$ 时 $w=0.94$， $D=0.7$ 时 $w=0.40$， $D=0.5$ 时 $w=0$。两个教师分歧越大，答案越接近模型原来的输出，即“保持不变”；两者都接近静音时，分母中的小常数使 $w=1$，答案为静音。100 Hz 到 2 kHz 的平均采信度为 0.35。此阶段只训练频带上限低于 2 kHz 的 24 个输出头，其余权重不变，因此 2 kHz 以上的输出与上一阶段相同。

#### `nvs-p-v5`：训练阶段与权重运算

![nvs-p-v5 的训练阶段：蓝色为梯度训练，虚线框为权重运算](./images/vocal/lineage.zh.png)

*图：权重的产生过程，箭头表示权重的传递。`mean70`、`mhh`、`d80c`、`no23c` 只做权重运算，不训练。*

| 阶段 | 内容 | 步数 | 用时 |
|---|---|---:|---:|
| `ab6_new` | 从公开模型开始，使用两个教师的标签 | 1500 | 0.40 h |
| `ab6_dry` | 同上，25% 的样本改用干声 | 1500 | 0.64 h |
| `ab6_local` | 同上，另加相对局部伴奏电平的误差损失 | 1500 | 0.63 h |
| `mean70` | 公开模型 + 0.7 × 上述三次改动的平均 | — | — |
| `e38_adv` | 泛音丢失与多余能量惩罚，加判别器；干声占 50% | 1500 | 1.60 h |
| `e43_gap` | 9,577 个窗口中选出 2,000 个 1297 的误差至少低 2 dB 的窗口，以教师输出为答案 | 750 | 0.99 h |
| `mhh` | `mean70` + 0.5 × `e38_adv` 的改动 + 0.5 × `e43_gap` 的改动 | — | — |
| `e45c_dip` | 上述 2,000 个窗口加 400 个无人声窗口，以真实人声为答案，加入 $L_{dip}$ | 600 | 0.31 h |
| `d80c` | `mean70` + 0.8 × `e45c_dip` 相对 `mean70` 的改动 | — | — |
| `e46c_l0` | 4,800 个实时生成的新窗口 | 600 | 0.31 h |
| `no23c` | 与 `e46c_l0` 相同，但第 2、3 层还原为 `mean70` 的权重 | — | — |
| `e60c`，即 `nvs-p-v5` | 只训练 2 kHz 以下的输出头，40% 为真实歌曲 | 1200 | 0.65 h |

全部训练在一张 RTX 5070 Ti 上合计 5.5 h，加上数据挖掘、权重运算和验证约 8 h（后者为估计）。各阶段均以 4 或 8 个窗口累积为一步；二维权重使用 Muon，学习率 $1\times10^{-4}$，其余使用 AdamW，学习率 $1\times10^{-5}$，`e60c` 两者均加倍。编号带 c 的阶段是去掉 ShareAlike 曲目后重新训练的版本。

设阶段前后的权重为 $\theta_0$、 $\theta_1$，权重运算保留 $\theta_0+c(\theta_1-\theta_0)$， $0\le c<1$。它均匀缩小整个改动，并不挑出其中有益的部分；在本项目的实验中，缩小步幅往往能找回 SDR，同时保住大部分电平误差的改善。以 `d80c` 为例，这一阶段的最初版本（去掉 ShareAlike 曲目之前）只保留 80% 的改动，验证 SDR 提高 0.075 dB，电平误差的改善保留 87%。各系数都在同样的 14 首验证曲上选定。第 2、3 层还原的依据来自逐组加入改动的实验：这两层带来漏出的唱句，其他指标没有收益。

![前四次训练的验证曲线与后几次训练的电平误差](./images/vocal/training.zh.png)

*图：（a–c）前四次训练中的验证结果：14 首验证曲窗口的人声 SDR、伴奏缺失，以及 618 s 无人声片段中的误删比例。`e38_adv` 以 SDR 换取更完整的伴奏，其改动在 `mhh` 中减半。（d）后几个阶段训练窗口上的最差电平误差损失；`e60c` 含真实歌曲，数值不能与前两条直接比较。*

### 5.5 8 位量化

极致模型的浮点文件约 421 MB，绝大部分为线性层权重。量化后每个权重只占 1 字节，文件降至 109.2 MB，乘法也可以使用手机的整数矩阵指令。线性层使用逐行对称的 8 位权重和动态 8 位激活，其余运算（注意力中的矩阵乘法、softmax、归一化、复数乘法）保持浮点。

权重按输出行各取一个比例， $w$ 为该行的浮点权重：

$$s_w=\frac{\max_j|w_j|}{127},\qquad q_j=\mathrm{clip}\bigl(\mathrm{round}(w_j/s_w),-127,127\bigr)$$

激活的范围事先未知，因此在推理时对每一帧实时计算， $x$ 为该帧的输入向量：

$$l=\min(\min x,0),\quad h=\max(\max x,0),\quad s_x=\frac{h-l}{255},\quad z=\mathrm{round}\left(-128-\frac{l}{s_x}\right)$$

$$q=\mathrm{clip}\bigl(\mathrm{round}(x/s_x)+z,-128,127\bigr)$$

范围强制包含 0，使浮点的 0 恰好对应整数 $z$，不引入误差。计算示例：某行权重的最大绝对值为 0.5，则 $s_w=0.003937$，权重 0.1234 存为 31，还原为 0.1220；某帧激活位于 −2 到 6 之间，则 $s_x=0.03137$、 $z=-64$，数值 1.0 存为 −32，还原为 1.0039。

动态量化不需要校准数据，但每层都要先扫描输入求最大值和最小值再做转换。剖析显示，“量化与打包”约占极致模型单线程时间的 21%，8 位矩阵乘法本身约占 30%。各模型采用的格式如下。

| 模型 | 运行环境 | 权重格式 | 文件 | 理由 |
|---|---|---|---:|---|
| `nvs-p-v4`、`nvs-p-v5`，CPU | ExecuTorch | 8 位，激活动态 8 位 | 109.2 MB | 音质几乎不变，见第 8.1 节 |
| `nvs-p-v4`、`nvs-p-v5`，NPU | ggml | 16 位浮点 | 210.4 MB | 8 位并未更快，误差却大得多 |
| `nvs-m-v1` | ExecuTorch | 32 位浮点 | 26.6 MB | 文件已经很小；未做 8 位对照 |

在 NPU 上，8 位与 16 位的每窗耗时分别为 719 ms 和 726 ms，与参考输出之差却由 −52.2 dB 变为 −17.0 dB，因此采用 16 位。此处的 8 位是 ggml 的格式，与 CPU 版的量化方式不同，不能据此推断 CPU 版的误差。

### 5.6 流式调度

调度须同时满足几项相互牵制的要求：播放不得中断；伴奏不得突然变回原曲或突然变响；跳转后须尽快恢复；音量调节须立即生效；手机不得长时间满负荷运行。本节先说明窗口的拼接方式，再说明播放线程与推理线程的分工。实现见 [`KaraokeEngine.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/engine/KaraokeEngine.kt)、[`KaraokeStream.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/engine/KaraokeStream.kt) 和 [`VocalStreamAssembler.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/engine/VocalStreamAssembler.kt)。

#### 窗口拼接

设窗口长度为 $W$，步进 $S$ 由重叠比例 $o$ 决定：

$$S=\mathrm{clip}\left(\mathrm{round}(W(1-o)),\ \lceil W/2\rceil,\ W\right)$$

模型在窗口两端可用的上下文较少，结果较差，若首尾直接相接，接缝处会出现跳变。因此相邻窗口重叠 $n=W-S$ 帧，并以线性权重交叉淡化。后一个窗口重叠部分第 $i$ 帧（从 0 起计）的权重为

$$\alpha_i=\frac{i+1}{n+1}$$

前一个窗口的权重为 $1-\alpha_i$。两个窗口估计的是同一段人声，权重之和为 1，两者一致时结果不变；等功率淡化适用于互不相关的信号，此处不需要。步进不小于半个窗口，保证任一时刻至多两个窗口重叠。窗口的取用与拼接逻辑如下。

```text
next(frames available, ended):                    # frontier is the start of the next window
  finished                          -> Done
  remaining = available - frontier
  remaining >= W                    -> Run [frontier, W]
  not ended                         -> Wait
  remaining <= 0                    -> mark as finished, Done
  a tail exists and remaining equals its length -> FlushTail: the tail is the last of the vocals, no inference
  otherwise                         -> Run [frontier, remaining], padded with zeros to W, marked as last

stitch(window output, valid frames):
  crossfade the beginning with the tail left by the previous window
  last window: deliver all valid frames, finished
  otherwise: deliver the first S frames, keep the last n frames as the new tail, frontier += S
```

计算示例：极致模型在 48 kHz 下 $W=368{,}160$ 帧（7.67 s）；重叠 6% 时 $S=346{,}070$ 帧（7.21 s），重叠部分为 22,090 帧（0.46 s），计算量为无重叠时的 1.064 倍；重叠 25% 时为 1.333 倍，50% 时为 2 倍。日常档位取 6%，依据是 50 首测试曲上 12%、6%、3% 重叠的 uSDR 分别为 10.551、10.534、10.484 dB（5.1 s 窗口），由 12% 降至 6% 只损失 0.017 dB。

#### 线程与缓冲区

播放线程负责接收解码数据、混音并交给音频输出；推理线程（名为 `NeriKaraoke` 的后台守护线程）负责取窗口、计算和拼接。两者共用一把锁，仅在复制数据时持有。各缓冲区如下表。

| 缓冲 | 内容 | 大小 |
|---|---|---|
| 输入 | 原格式 PCM，尚未播放的部分 | 前瞻时长，至多 24 MiB；但不少于一个窗口加 2 s |
| 人声 | 模型采样率下的立体声浮点数据，尚未播放的部分 | 与输入等长 |
| 窗口原始字节 | 从输入复制出的一个窗口 | 一个窗口 |
| 窗口输入、输出 | 立体声浮点，48 kHz 极致模型各 2.95 MB | 一个窗口 |
| 频谱 | 极致模型 12.58 MB | 一个窗口 |
| 混音块 | 每次交给输出 1024 帧 | 1024 帧 |

15 s 的输入缓冲在 48 kHz、16 位立体声下为 2.88 MB，在 96 kHz、24 位下为 8.64 MB，在 192 kHz、32 位下为 23.04 MB；24 MiB 的上限在最后一种格式下约相当于 16.4 s。“不少于一个窗口加 2 s”的下限优先于这一上限，否则窗口永远无法凑满。

跳转、换模型和关闭功能都会使正在进行的推理结果过时。流维护一个递增的代号（generation），取窗口时记录，交还结果时比较；代号已变化则丢弃结果，无需中断正在进行的计算。

#### 播放端的状态

播放端不维护显式的状态枚举，下表按判断条件归纳其行为。“混音”指两路音量不同、需要人声的情形；两路音量相等时直接缩放原曲，任何时候都可以输出。

| 状态 | 进入条件 | 输出 | 离开条件 |
|---|---|---|---|
| 直通 | 功能关闭，且音量已淡回原声 | 原始 PCM，逐字节不变 | 打开功能 |
| 静候 | 开始播放、跳转或换曲 | 不输出 | 第一段人声就绪；两路音量相等；或等待超时 |
| 混音 | 人声余量充足 | 按两路音量混音 | 余量不足 0.25 s，或关闭功能 |
| 缺人声 | 静候超时，或人声即将用完 | 原曲按两路中较大的音量播放 | 人声余量达到 0.75 s |
| 从衰减恢复 | 两路音量刚从相等且低于 1 的值被调开，人声尚未就绪 | 原曲按两路中较小的音量播放 | 人声就绪 |
| 结束 | 输入结束 | 将余下的人声混完 | 全部交出 |

“缺人声”状态采用较大的音量，使输出不比用户设定的更响，同时仍能听到音乐；例如人声 0、伴奏 1 时，以音量 1 播放原曲。“从衰减恢复”单独处理，是因为此前两路音量都很低甚至为零，若突然按较大的音量播放带人声的原曲，会出现突兀的响声（[#984](https://github.com/cwuom/NeriPlayer/pull/984)）。

0.25 s 与 0.75 s 两个门槛取不同值，以免人声余量在边界附近时状态来回切换。音量变化采用 0.12 s 的线性过渡，0.25 s 的余量足以在人声用完之前完成淡出。每次输出的判断逻辑如下。

```text
nextOutput(target volumes, now):
  no input -> return nothing
  ahead = frames of vocals available without a gap after the playback position
  if holding:
    missing = mixing is needed and ahead <= 0
    missing and not timed out -> return nothing            # the clock starts on the first call
    initial volume = missing ? the larger value for both : target volumes   # no short burst of the original
    stop holding
  goal = target volumes; if vocals are needed but the reserve is too small, the common volume from the table
  if ahead <= 0 and the current volumes still differ -> switch to a common volume at once   # nothing left to mix
  n = min(1024, input left, frames until the next timestamp)
  both volumes are 1       -> copy
  volumes equal throughout -> scale n frames of the original
  otherwise                -> mix min(n, ahead) frames, with volumes changing frame by frame
```

尚未测得速度时，静候上限为 2.6 s；测得后为实测计算时间加 0.35 s，并限制在 0.6 到 2.6 s 之间。按第 8.4 节的数据，每窗 0.57 s 对应 0.92 s，1.80 s 对应 2.15 s，2.47 s 和 3.79 s 均取上限 2.6 s。换模型后上限恢复为 2.6 s，旧模型迟到的测速结果不予采用。上限由 1.2 s 提高到 2.6 s 是 [#1026](https://github.com/cwuom/NeriPlayer/pull/1026) 的改动，原因是窗口加长后，1.2 s 的上限会使每次跳转都先漏出一段带人声的原曲。

#### 混音

伴奏等于原曲减去人声，代入两路音量得

$$y=g_v\hat v+g_a(x-\hat v)=g_a x+(g_v-g_a)\hat v$$

因此只需保存人声一路。 $y$ 超过 0.9 的部分做软限幅，以免增益大于 1 时出现削波：

$$\mathrm{soft}(y)=\mathrm{sign}(y)\left(0.9+0.1\thinspace\frac{u}{1+u}\right),\qquad u=\frac{|y|-0.9}{0.1}\quad(|y|>0.9)$$

该曲线在 0.9 处与直线相接且斜率连续，输出不超过 1。计算示例：某采样 $x=0.5$、 $\hat v=0.3$，人声 0、伴奏 1 时输出 0.2，人声 0.3 时输出 0.29；0.95 被压至 0.933，1.3 被压至 0.98。两路音量相等且不超过 1 时不经过限幅。输入为 32 位整数时，缩放以双精度计算，以免丢失低位。

#### 推理线程的单轮流程

推理线程每一轮的处理步骤如下。

```text
step():
  read a snapshot of the settings; off, no model, or equal volumes -> stop taking windows
  choose the layout for the sample rate; tell the stream the model and window length; compute the step S
  take a window; if it cannot be filled:
    on first use without reusable cache entries, load the model now, while the buffer fills
    register the next progress notification and return
  compute the cache key; hit -> check that it is still current -> deliver, return   # no model loading, no rest
  load the model; check free memory first and report if it is too little
  under a thermal or battery limit -> wait for the rest owed by the last computation
  check again: stream, settings and generation unchanged, otherwise discard
  decimate or decode -> normalise -> STFT -> network -> iSTFT
  if limited, record the rest owed, c(100-p)/p                       # even if the result is discarded
  check again, deliver the vocals first, write the cache last
  rest according to the load limit
```

休息用于在时间上摊开计算。设一个窗口的计算时间为 $c$ 秒，占用上限为 $p$%，则每计算 $c$ 秒休息 $c(100-p)/p$ 秒，一轮共 $100c/p$ 秒。不受温度或省电限制时，人声余量不足 2 s 即不休息，余量充足时至多休息到余量剩 2 s；受限时每个窗口之后都必须休息足够时间。跳转会使窗口作废，但所欠的休息时间仍然保留，否则反复拖动进度条即可绕过温度限制。

两路音量的变化不影响人声，因此不会打断推理或休息。正在分离时，线程每 500 ms 醒来一次以更新状态；只剩模型占用内存时，每 5 s 醒来一次以检查是否应卸载；其余情况一直休眠到被唤醒。45 s 内没有计算则卸载模型和窗口缓冲。推理中抛出的运行时异常或链接错误会使该模型被标记为失败，应用继续播放原曲。

#### 时间预算

持续跟上播放的条件是一轮的时间不超过一个步进：

$$\frac{100c}{p}\le S$$

以 7.7 s 窗口、6% 重叠（ $S=7.21$ s）为例，代入第 8.4 节测得的每窗时间，计算结果如下表。最后一列假设前瞻为 15 s 且输入缓冲始终满载：此时新窗口须等到人声余量降至 $15-7.67=7.33$ s 才能凑满，计算结束时余量为 $7.33-c$，随后一次增加 7.21 s。

| 设备与方式 | $c$ | $S/c$ | 一轮， $p=100$ | 一轮， $p=70$ | 一轮， $p=50$ | 最低余量 |
|---|---:|---:|---:|---:|---:|---:|
| 一加 15，CPU 1 线程 | 1.80 s | 4.00 | 1.80 s | 2.57 s | 3.60 s | 5.53 s |
| 一加 15，NPU | 0.57 s | 12.6 | 0.57 s | 0.82 s | 1.14 s | 6.76 s |
| 小米 14 Pro，CPU 1 线程 | 3.79 s | 1.90 | 3.79 s | 5.41 s | 7.58 s，跟不上 | 3.54 s |
| 小米 14 Pro，CPU 2 线程 | 2.47 s | 2.92 | 2.47 s | 3.53 s | 4.95 s | 4.86 s |
| 小米 14 Pro，NPU | 0.83 s | 8.74 | 0.83 s | 1.18 s | 1.65 s | 6.50 s |

该表同时说明了前瞻时长的作用。若前瞻只有 10 s，窗口凑满时余量仅剩 2.33 s，而小米 14 Pro 以 2 线程计算需要 2.47 s，人声将会中断。

#### 跳转、换曲与曲尾

跳转会清空输入、人声和时间戳，代号加一，重置音量状态并进入静候。新窗口从跳转后的位置开始，须先凑满 7.67 s 的输入；本地文件和已缓冲的歌曲通常很快满足，网速较慢时则受下载速度限制，这一情形未经实测。换曲时，上一首的尾部先全部混完，再切换到新的格式。输入时间戳与推算值相差超过 10 ms 时，流记录一个新的时间点，并在该处断开输出块，以免两段不连续的音频共用一个时间戳。

#### 即时换模型

用户在播放中更换模型时，若先清空旧人声，会听到一段原曲；若等旧人声播完再切换，则要等十余秒才能听出变化。[#1026](https://github.com/cwuom/NeriPlayer/pull/1026) 的做法是让旧人声继续播放，新模型从当前播放位置开始计算，第一段完成后即接管。接管逻辑如下。

```text
model change: increase the generation; keep the old vocals and the old joiner; mark "taking over"
the new model takes its window from the next frame that has not been mixed, called start
when it is done:
  now   = next frame that has not been mixed
  spent = now - start                         # how far playback moved during the computation
  fresh = S - spent                           # what is still usable; the valid length for the last window
  need  = spent × 100 / p + 0.25 s            # the next window is assumed to take as long; p is below 100 only under a limit
  fresh < need -> do not take over; the new model continues after the old vocals
  otherwise    -> from now on use the new vocals with a 0.05 s fade and drop the old ones after it
```

最后的比较用于避免刚切换即中断。计算示例（不计模型载入时间）：一加 15 单线程 $c=1.80$ s，剩余 5.41 s，所需 2.05 s，可以接管；小米 14 Pro 单线程 $c=3.79$ s，剩余 3.42 s，所需 4.04 s，不接管；同一手机 2 线程剩余 4.74 s，所需 2.72 s，可以接管。计算期间若再次更换模型，这一段直接作废。实际切换耗时未在手机上测量。

#### 结果缓存

重复播放同一首歌时无需重新计算。缓存键为以下内容的 SHA-256 的前 20 字节：模型文件名（含权重哈希的前 12 位十六进制）、使用 NPU 或 GPU 时的权重文件名、使用 GPU 或天玑 NPU 时的运行库编号、采样率、声道数、编码、有效帧数、 $N$、 $H$、 $F$、 $T$，以及窗口内的原始 PCM。键中不含歌曲信息，从缓存文件无法得知播放过哪些歌曲。省电档与均衡档的重叠比例相同，两者切换时窗口位置不变，已存结果可以继续使用。跳转会改变窗口起点，窗口内容随之不同，因此跳转之后通常不能命中。

人声以 1/4096 的步长量化存储，再做无损压缩，思路与 FLAC 相同，文件格式如下。

```text
file = magic "NVR2" (4 bytes) | number of frames (4 bytes) | bit stream | CRC32 (4 bytes)
for each block of 2048 frames:
  left, right = round(4096 × sample), limited to ±8 times full scale
  mid = (left + right) >> 1, side = left - right   # the bit lost in mid equals the parity of side, so it can be restored
  for mid and side each:
    try fixed predictors of order 0 to 3 and take the one with the smallest sum of absolute residuals:
      0; x1; 2·x1 - x2; 3(x1 - x2) + x3           # x1 is the previous value, and so on
    write 2 bits for the order and 5 bits for the Rice parameter k; if all residuals are 0, write 31 as k and no data
    k = floor(log2(2 × mean absolute residual))
    fold each residual to a non-negative number, write its high part as zeros and a 1, then its low k bits
    if the high part reaches 24, write 24 zeros and the 24-bit value instead
```

计算示例：残差 3、−2、0、5 折叠后为 6、3、0、10；残差绝对值均值为 2.5， $k=2$，四个数分别占 4、3、3、5 位，共 15 位，而 16 位 PCM 需要 64 位。量化误差至多为半个步长（−78.3 dBFS），均方根约为 −83.0 dBFS。无人声的块每声道只占 7 位。压缩率未作统计。

缓存总量为剩余空间的 1/32，限制在 256 MB 到 1 GB 之间，超出时删除最久未使用的条目；剩余空间低于 1 GB 时不再写入。写入先写临时文件再改名；读取时检查长度、数值范围和 CRC，损坏的文件直接删除，对应窗口重新计算。

#### 参数汇总

| 参数 | 值 | 定义位置 | 作用 |
|---|---|---|---|
| 前瞻缓冲 | 10 到 40 s，默认按机型取 12 到 20 s | `KaraokeSettings.kt`、`KaraokeDeviceProfile.kt` | 为推理留出时间，见时间预算 |
| 输入缓冲上限 | 24 MiB | `KaraokeStream.kt` | 限制高采样率下的内存 |
| 混音块 | 1024 帧 | 同上 | 每次交给输出的数据量 |
| 静候上限 | 2.6 s；测速后为计算时间加 0.35 s，0.6 到 2.6 s | `KaraokeRuntime.kt` | 超过该时长则先播放原曲 |
| 音量过渡 | 0.12 s | `KaraokeStream.kt` | 避免爆音 |
| 淡出余量、恢复余量 | 0.25 s、0.75 s | 同上 | 避免状态来回切换 |
| 接管淡化 | 0.05 s | 同上 | 新旧人声之间的过渡 |
| 不再休息的人声余量 | 2 s | `KaraokeEngine.kt` | 防止人声中断 |
| 空闲卸载 | 45 s | 同上 | 归还内存 |
| 缓存步长 | 1/4096 满幅 | `VocalPacker.kt` | 误差约 −83 dBFS |

### 5.7 功耗、温度与内存策略

#### 机型参数

窗口的计算量固定，因此重叠比例直接决定耗电量，线程数决定同时占用的核心数，占用上限则通过摊开计算降低发热。[`KaraokeDeviceProfile.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/device/KaraokeDeviceProfile.kt) 按芯片给出三档参数，格式为“线程数 / 重叠 / 前瞻 / 占用上限”：

| 芯片 | 省电 | 均衡 | 高质量 |
|---|---|---|---|
| 有 SME，最高频率不低于 3.0 GHz | 1 / 6% / 12 s / 50% | 1 / 6% / 15 s / 70% | 2 / 25% / 15 s / 100% |
| 最高频率不低于 2.6 GHz | 2 / 6% / 20 s / 70% | 2 / 6% / 15 s / 100% | 多 / 25% / 15 s / 100% |
| 其他 | 2 / 6% / 20 s / 100% | 多 / 6% / 20 s / 100% | 多 / 25% / 20 s / 100% |

“多”指性能核心数，即最高频率不低于全机最高值 0.8 倍的核心数，至多为 4。读不到频率时，按核心总数的一半估计性能核心数，均衡档从 2 个线程开始。有 SME 的芯片默认使用 1 线程，因为一加 15 上 1 线程比 2 线程节省约 16% 的电量（第 8.5 节）；没有 SME 的芯片以单线程运行极致模型无法跟上播放，默认使用 2 线程。自定义模式允许在 1 到 8 线程、6% 到 50% 重叠、10 到 40 s 前瞻、20% 到 100% 占用之间选择。

总内存低于 2800 MB 的设备不受支持。极致模型只在同时满足以下条件时被默认推荐：所有核心都报告 SME，最高频率不低于 3.2 GHz，且

$$1.3m+150\le R/20$$

其中 $m$ 为清单写明的模型内存占用， $R$ 为总内存，单位均为 MB。系数 1.3 与 150 MB 为载入过程留出余量，除以 20 则使单个功能占用不超过总内存的 5%。计算示例： $m=290$ 时左边为 527 MB，要求总内存不低于 10,540 MB。推荐只考虑 CPU，不考虑 NPU，因此小米 14 Pro 默认推荐标准模型，用户可自行选择极致模型。实际载入前，再次检查当时的可用内存（系统开始清理后台应用之前仍可使用的部分）不低于 $1.3m+150$。

#### 自动模式

自动模式以均衡档为起点，根据三类信号调整参数。手动选择的档位按原样执行，直到温度达到 SEVERE：此时所有档位都降低负载，达到 CRITICAL 时都停止分离。

| 信号 | 条件 | 动作 | 恢复 |
|---|---|---|---|
| 速度不足 | 连续 2 个窗口低于 1.6 倍实时，且不满足“达到 1.0 倍实时、余量不少于 $c$ 加 2 s” | 第一级：增加 1 个线程，占用上限改为 100%；第二级：使用推荐的最多线程数，重叠 6%；仍不足则将该模型标记为过慢，换用更轻的模型 | 连续 4 个窗口不低于 2.0 倍且余量充足时，退回一级 |
| 温度 MODERATE | 系统热状态达到 2 | 省电档，占用上限 50%，优先换用更轻的模型 | 热状态回到 0 |
| 温度 SEVERE | 系统热状态达到 3 | 手动档位也按上一行处理 | 热状态低于 2 |
| 温度 CRITICAL | 系统热状态达到 4 | 停止分离，继续播放 | 热状态低于 3 |
| 系统省电模式 | 已开启 | 省电档，占用上限 70%，优先换用更轻的模型 | 关闭省电模式 |

热状态取自 Android 10 起提供的系统接口，更早的版本视为正常。进入与解除的条件不同，以避免在临界点反复切换。只有在热状态为 0 且未开启省电模式时才允许增加线程；受限期间测得的速度不计入判断，因为此时速度慢并不说明该模型在正常温度下无法运行。更换模型、更换处理器或重新开启功能时，速度记录清零。

以小米 14 Pro 为例，它属于第二行，省电档为 2 线程、70%，发热时再降至 50%。按上文的时间预算，一轮为 4.95 s，仍小于 7.21 s，分离可以继续；若只用 1 线程，一轮为 7.58 s，即无法跟上。

选择模型时，内存不足在任何模式下都会触发更换，温度 MODERATE、省电和速度不足只在自动模式下触发，温度达到 SEVERE 后同样适用于所有模式。发热或省电时换用满足条件的最轻模型，其他情况下换用比当前模型轻的模型中最重的一个。没有更轻的模型可换时，内存不足将停止分离，其余情况继续使用当前模型。

### 5.8 推理运行库

#### CPU：ExecuTorch 与 XNNPACK

CPU 推理使用 ExecuTorch 1.5.1 和 XNNPACK。选择依据是在一加 15 上的对比（标准模型结构、随机权重，每项预热 3 次、计时 15 次取中位数），结果以实时倍数表示，“—”表示无测量值。

| 运行库与写法 | 1 线程 | 2 线程 | 4 线程 | 内存增量，1 线程 |
|---|---:|---:|---:|---:|
| ExecuTorch，手写 LayerNorm | 22.6 倍 | 31.4 倍 | 38.0 倍 | 113 MB |
| ExecuTorch，原生 LayerNorm | 20.0 倍 | — | 26.4 倍 | — |
| ONNX Runtime，默认 | 13.3 倍 | 17.7 倍 | 20.9 倍 | 530 MB |
| ONNX Runtime，手写 LayerNorm | 14.9 倍 | — | 21.0 倍 | — |
| ONNX Runtime，关闭内存池 | 10.5 倍 | — | 17.8 倍 | 稳定 94 MB，峰值 308 MB |
| ONNX Runtime，XNNPACK 执行器 | 5.6 倍 | — | 6.1 倍 | — |
| ONNX Runtime，16 位浮点 | 3.7 倍 | — | 7.9 倍 | — |

1 线程时每窗耗时为 263 ms（ExecuTorch）和 447 ms（ONNX Runtime 默认设置）。测试时手机并非空闲，个别配置的中位数比最小值高近 30%，因此只宜比较较大的差距。

ExecuTorch 的速度取决于有多少运算交由 XNNPACK 执行。XNNPACK 不接管 `layer_norm`、末维求均值，以及四维 `matmul` 分解出的 `expand`；计算图会在这些位置被切成多段，每切一次都要切换一次执行环境。在 Mac 上逐步改写的结果如下。

| 写法 | XNNPACK 子图数 | 每窗 |
|---|---:|---:|
| 四维 `matmul`，原生 LayerNorm | 41 | 245 ms |
| 三维 `bmm`，原生 LayerNorm | 21 | 206 ms |
| 三维 `bmm`，手写 LayerNorm，直接求均值 | 41 | 213 ms |
| 三维 `bmm`，手写 LayerNorm，均值写成线性层 | 1 | 160 ms |

最后一种写法将 $\frac1d\sum_i x_i$ 写成权重为 $1/d$ 的线性层，在数学上等价，与原生 LayerNorm 的最大误差为 $3.6\times10^{-7}$。第三行表明只做一半的改写无效：求均值仍不被接管，子图数反而增加。导出时还须避开 XNNPACK 的两项限制：一次拼接至多 5 个输入，因此分组拼接；同一张量不能同时作为两个输入，因此先乘以 1.0 得到副本。

模型文件以内存映射方式载入。应用内所有 ExecuTorch 任务共用一个进程级线程池，播放中的人声分离优先于后台的歌词对齐。在具备 SME 的芯片上，XNNPACK 自动使用矩阵指令。在一加 15 上屏蔽 SME 后，极致模型在同一核心上慢 1.6 到 2.2 倍；再屏蔽 8 位矩阵乘法指令，则慢 2.1 到 3 倍。因此旗舰机上的速度不能推广到其他手机。

#### ARM64 兼容运行库

ExecuTorch 运行库默认使用 Maven Central 发布的 ExecuTorch 1.5.1 和 fbjni 0.7.0 原件。[#1052](https://github.com/cwuom/NeriPlayer/pull/1052)（2026-12-21 合并）为 ARM64 增加了一个兼容包 [`nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip`](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v3/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip)（2,835,056 字节），发布于 `vocal-separation-v3`，由卡拉 OK 与歌词逐词对齐两项功能共用。

该包针对 [#1046](https://github.com/cwuom/NeriPlayer/issues/1046) 报告的问题：开启卡拉 OK 一段时间后应用退出。按 #1052 的分析，原版 `libexecutorch.so` 在偏移 `0x1cff90` 处执行一条未经运行时特性检测保护的 LSE 原子指令 `ldaddal`，不具备 LSE 的 ARMv8.0 处理器（例如 Cortex-A53）执行该指令时触发 SIGILL。在 QEMU 模拟的 Cortex-A53 上、`HWCAP_ATOMICS=0` 的条件下，该问题在 Android ART 中得到复现：标准模型在 `forward` 中于 `+0x1cff90` 处失败，极致模型在 `destroy` 中于 `+0x1dc494` 处失败。

兼容包中的 `libexecutorch.so` 基于 v1.5.1 构建，合入上游修复 [pytorch/executorch#25302](https://github.com/pytorch/executorch/pull/25302)，使用 NDK r28c，关闭 LLM 扩展以及 XNNPACK 的 SME 与 SME2 内核；`libc++_shared.so` 与 `libfbjni.so` 与原包相同。包内附构建脚本、指令检查脚本和许可文件。反汇编检查显示，未受保护的 LSE 指令由 26 条降为 0 条。

运行库的选择在 [`KaraokeNativeRuntime.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/assets/KaraokeNativeRuntime.kt) 中实现，规则如下。

```text
features = the "Features" line of every core in /proc/cpuinfo (read once per process)
useBaseline = not (at least one Features line exists and every such line has
                   "atomics" and ("sme2" absent or "sme" present))
              # true when /proc/cpuinfo cannot be read or has no Features line
runtime for arm64-v8a:
  useBaseline -> nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip, under runtime/executorch-1.5.1/arm64-v8a-baseline/
  otherwise   -> the archive named in the manifest, under runtime/executorch-1.5.1/arm64-v8a/
x86_64 -> the archive named in the manifest (unchanged)
```

因此，兼容包在以下三种情形下被选用：读不到 CPU 特性；任一核心未报告 `atomics`；某个核心报告 `sme2` 而未报告 `sme`。最后一种情形见于部分虚拟 CPU，此时 XNNPACK 的 SME2 内核可能触发异常，兼容包关闭 SME 与 SME2 即为此故。具备 SME 的手机都报告 `sme`，不属于上述情形，在这一规则下使用原版运行库；其中一加 15 只有 SME 而没有 SME2，另有专用的加速包，见下文。

兼容包的文件哈希与其中 `libexecutorch.so` 的 SHA-256 都写在应用内，并存放在独立目录中，升级前安装的原版运行库不能满足兼容包的安装检查。发布页原有的文件与清单保持不变，因为旧版应用与新版共用同一份清单；兼容包的名称、大小和哈希由应用内置。受影响的设备升级应用后点击一次“下载”即可取得兼容包，已安装的标准模型和极致模型权重继续使用；离线安装时须同时选中兼容包与模型文件（或歌词对齐离线包）。

[#1052](https://github.com/cwuom/NeriPlayer/pull/1052) 的验证均在模拟器上完成，未在实体手机上测试。在上述 QEMU Cortex-A53 环境中，两个已发布模型使用兼容库均完成了 `forward` 与 `destroy`，标准模型的 2,097,152 个输出值和极致模型的 3,145,728 个输出值全部为有限值且含非零值，两个歌词对齐模型亦通过。在全系统模拟的 Cortex-A53 Android 模拟器上验证了自动选择和对旧包的拒绝；在另一个 ARM64 Android 模拟器上，两个档位以 1、2、4 线程完成了 14 s PCM 的分离与混音测试。使用正式安装器从 GitHub 下载兼容包的升级测试复用了两个已安装的权重。模拟器上的耗时不能代表报告问题的设备（vivo Y50）能否达到实时，兼容运行库在不具备 LSE 的实体处理器上的速度未经测量。

#### SME 加速包

第 5.5 节提到，“量化与打包”约占极致模型单线程时间的五分之一。原版 XNNPACK 在一加 15 上使用 KleidiAI 的普通 NEON 函数完成这一步，占单线程 CPU 时间的 16.7%。[`vocal-separation-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4) 增加的 `nvs-runtime-executorch-1.5.1-arm64-v8a-sme.zip`（2,331,003 字节）把它改写为只使用 SME1 指令的版本，由矩阵单元一次处理多行；运行时若没有 SME 或分块形状不符，仍执行原函数。打包函数本身快 1.5 到 1.8 倍，输出与原函数逐字节相同，整个模型的收益见第 8.6 节。

该包面向报告 `sme` 而不报告 `sme2` 的芯片，只在一加 15 上测试过。应用中的选择逻辑由 [#1071](https://github.com/cwuom/NeriPlayer/pull/1071) 加入（2026-12-22 合并）：先按上述规则判断是否需要兼容包，其余设备中所有核心都有 `sme`、都没有 `sme2` 时使用加速包，否则使用原版；加速包不可用时，已安装的原版可继续使用。

#### NPU：ggml Hexagon

骁龙芯片中的 Hexagon 处理器适合大批量的向量与矩阵运算。本系统使用 llama.cpp（提交 `3c7ab9a`）的 ggml Hexagon 后端，未使用高通的 QNN 运行库，因为本项目判断其许可条款不允许与 GPL-3.0 应用一同分发（这是本项目的理解，并非法律意见）。普通应用在清单中声明 `libcdsprpc.so` 即可访问 NPU，不需要 root 权限。

CPU 负责每个频带输入的均方根归一化、复数掩码乘法和重叠频带求和，其余运算由 NPU 以 16 位浮点完成。建图时逐一检查各运算是否受后端支持，只要有一个不受支持，就放弃在该设备上使用 NPU，而不是悄然将部分计算退回 CPU。

首次移植时每窗约 680 ms，其中注意力 216 ms、GELU 118 ms、乘法 105 ms、重排与复制 82 ms、矩阵乘法 104 ms。主要优化有两项。第一，旋转位置编码预先展开为完整张量，GELU 由 erf 形式改为 tanh 近似，每窗降至 478 到 488 ms；保留 erf 形式时为 592 ms。近似造成的差异已包含在下表的误差中。第二，分段计算以降低临时内存：每层将序列分成若干段，逐段算完后直接写回输入所在的位置，中间层与输出不再各占一整份内存；上采样的差值在相邻两帧之间只差一个负号，只保存一份；每组频带算完即降至低速率；精细频带提前算完，以便释放全速率的输入。

| 做法 | 临时内存 | 每窗 | 与 PyTorch 之差 |
|---|---:|---:|---:|
| 不分段 | 255 MB | 490 ms | −51.3 dB |
| 分段，每段 32 MB | 158 MB | 502 ms | −51.3 dB |
| 分段，每段 16 MB | 143 MB | 542 ms | −51.4 dB |
| 全部四项，每段 24 MB | 121 MB | 486 到 528 ms | −48.9 dB |
| 全部四项，每段 16 MB（采用） | 101 MB | 472 到 504 ms | −49.7 dB |

加上 16 位权重，内存共约 311 MB。段长再减至 12 MB 或 8 MB 时内存不再下降，图的节点数却由 5360 增至 9008。原位写回存在一个陷阱：ggml 的分配器看不到该结果的使用者，会一直为其保留内存，临时内存反而升至 436 MB；须将写回显式登记为下一步的依赖。

上表在无唤醒锁、连续运行的条件下测得；播放条件下每窗为 572 ms，见第 8.4 节。

[`KaraokeNpuCatalog.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/assets/KaraokeNpuCatalog.kt) 列出启用 NPU 的芯片：

| 芯片 | Hexagon 代数 | 是否在真机上核对过输出 |
|---|---|---|
| SM8550 | v73 | 否 |
| SM8650 | v75 | 是，小米 14 Pro |
| SM8750 | v79 | 否 |
| SM8850 | v81 | 是，一加 15 |

`vocal-separation-v3` 另含 `nvs-npu-2-v85.zip`，但应用的芯片列表中没有对应 v85 的芯片，该文件不会被使用；`vocal-separation-v4` 不再提供该包。NPU 需要 Android 12 或更高版本，且只支持 arm64。厂商驱动可能使整个应用退出，这类失败无法通过异常处理捕获，因此每次尝试前先在存储中写入计数，完成第一个窗口后清除；连续 2 次未完成即不再自动尝试，直到用户主动要求。所有原生库在载入前都核对写在应用内的 SHA-256。

##### 小型注意力的新内核（`nvs-npu-3`）

频带注意力每次调用包含 384 个很小的问题（48 个时间步 × 8 头），每个只有 52 个查询和 52 个键。原有实现中，矩阵单元的路径由一个线程依次处理，向量单元的路径则为每一行查询重新复制一遍键和值，时间大多花在搬运数据上。新内核让每个线程领取一个完整的问题，一次载入片上内存，算完写回，同时预取下一个。一加 15 上各类算子每窗的时间如下（`nvs-p-v2` 权重，结构相同）。

| 算子 | 键的数量 | 之前 | 之后 |
|---|---:|---:|---:|
| 频带注意力 | 52 | 108.1 ms | 54.6 ms |
| 局部时间注意力 | 128 | 61.9 ms | 61.7 ms（未改动） |
| 其他注意力 | 192、384 | 45.4 ms | 44.9 ms（未改动） |
| 其余算子 | — | 288.6 ms | 282.8 ms |
| 合计 | | 504 ms | 444 ms |

新内核只用于不超过 64 个键、且头宽为 64 的倍数的情形。键为 128 个时它反而更慢（57.3 ms 对 42.9 ms），因此其他注意力仍走原路径。与 PyTorch 的差距不变（约 50 dB，随机输入）。`vocal-separation-v4` 中只有 v81 包使用新内核；v73、v75、v79 的包名为 `nvs-npu-3`，内容仍是 `nvs-npu-2` 的文件，因为新版没有在这些芯片上核对过。应用侧的切换同样在 [#1071](https://github.com/cwuom/NeriPlayer/pull/1071) 中。

#### GPU：ggml OpenCL

骁龙 8 Gen 1（SM8450）和 8+ Gen 1（SM8475）不在 NPU 的芯片列表中，运行极致模型时只能使用 CPU。它们的 Adreno GPU 带有厂商提供的 OpenCL 驱动，因此应用增加了 GPU 模式，使用同一份 llama.cpp 源码中的 ggml OpenCL 后端。普通应用在清单中声明 `libOpenCL.so` 后，自 Android 12 起可以访问该驱动。

GPU 模式与 NPU 模式共用同一份 16 位权重（`nvs-p-v5-f16.gguf`）、同一张计算图和同一套前后处理，差别只有运行库。运行库 `nvs-gpu-1-arm64-v8a.zip` 为 1,761,855 字节，内含编译好的后端与 OpenCL 内核源码。已经安装 NPU 版的手机启用 GPU 时只需再下载这个包。建图时同样逐一检查各运算是否受支持，不把部分计算退回 CPU：压缩过的权重不受支持时改用普通格式再试一次，仍有运算不受支持就放弃 GPU。

内核在手机上首次使用时由驱动编译，编译结果存放在运行库目录中，之后直接载入。

| 芯片 | GPU |
|---|---|
| SM8450、SM8475 | Adreno 730 |
| SM8550 | Adreno 740 |
| SM8650 | Adreno 750 |
| SM8750 | Adreno 830 |
| SM8850 | Adreno 840 |

llama.cpp 原来的 OpenCL 后端面向语言模型，直接用于本网络时又慢又不准。运行库因此对它做了以下修改：

- **累加改用 32 位浮点。** 快速矩阵乘原来用 16 位浮点累加，一行输出要累加上千个乘积，舍入误差使整个网络只比 CPU 准到 34.5 dB。修改后每 8 个乘积先用 16 位相加，再累加到 32 位。
- **合并运算。** 矩阵乘的内核直接写入目标缓冲，并顺带完成随后的偏置、激活函数和残差相加。查询、键、值和门控读取同一个输入时，输入只重排一次。
- **压缩掩码头的权重。** 掩码头占全部权重的八成，载入时压为每个数 10 位：每 32 个数共用一个 16 位最大值，各数取其 511 分之几，计算前由 GPU 展开。其余的层对误差敏感得多，保持 16 位。下载的文件不变。
- **预先安排内存。** 计算图固定，因此事先算出每个中间结果的存续时间，从大到小依次放入最低的空位；注意力用的临时缓冲重复使用。
- **录制命令。** 第一段计算时用 `cl_qcom_recordable_queues` 录下整张图的命令，此后每段只重放，CPU 不必再逐个提交。驱动不支持时逐个提交，结果相同。
- **降低优先级。** GPU 上下文设为低优先级（`cl_qcom_priority_hint`），界面绘制可以插到分离的命令之间。
- **出错时不结束进程。** 原后端遇到 OpenCL 错误时直接结束进程。修改后改为抛出异常，由运行库接住，应用随即改用 CPU；驱动缺少某个扩展时，依赖它的内核不参与计算，其余照常。
- **首次使用时核对结果。** 别的手机的驱动可能算错而不报错。每份权重和每个驱动版本第一次使用时，先计算一段静音和一段内置的合成声音，把结果与随库附带的标准答案比较。标准答案由电脑以 32 位浮点算出，按 16 个频段、8 个时间段各留 8 个随机正负号加权和，共 4 KB；两份结果在这些和上的均方差是真实误差能量的无偏估计。整体误差须低于 −30 dB，最差的一块须低于输入 25 dB，否则先换普通格式的权重，仍不合格就不再使用 GPU。一加 15 上的结果为 −62.1 dB 和 57.5 dB。故意改坏一个内核后，压缩格式测得 −10.6 dB，随后自动换用普通格式。
- **跳过无关内核。** 只编译本网络可能用到的内核，其余 237 个文件不编译。

下表是在一加 15（骁龙 8 Elite Gen 5，Adreno 840）上的实测，每段为 7.7 s 音频。

| 项目 | 修改前 | 修改后 |
|---|---:|---:|
| 每段耗时 | 2.95 s | 0.63–0.67 s（11–12 倍实时） |
| 与 32 位 CPU 结果之差，四首真实歌曲 | — | −54 至 −59 dB |
| 与 PyTorch 参考之差，合成测试声 | −34.5 dB | −45.8 dB |
| GPU 内存 | 475 MB（只修正精度后） | 348 MB（其中权重 153 MB，中间结果 79 MB） |
| 提交的命令数 | 5,452 | 3,007（录制后每段只提交一次重放） |
| 安装后首次开启 | 28.6 s | 7–16 s，含首次核对 |
| 再次开启 | 0.55 s | 0.4 s |

四首歌各取一段，差值依次为 −59.2、−58.0、−58.3、−54.4 dB。作为对照，8 位的 CPU 版与同一参考之差在真实音乐上为 −44 至 −46 dB。另用四段特殊输入核对：音量缩小到千分之一、16 kHz 以上全空且末尾静音、从静音渐强到削波时，差值为 −43 至 −46 dB；输入全为静音时输出也全为 0。

**能耗。** 熄屏连续计算，每项三轮，GPU 每秒音频多耗 0.46 J（0.49、0.45、0.44），NPU 0.24 J（0.23、0.23、0.26），CPU 单线程 0.48 J（0.47、0.49、0.47）。因此在这部手机上，GPU 比 CPU 快约 2.7 倍而能耗相近，NPU 仍是最好的选择。

**对界面的影响。** 在一个单独的测试应用中，一边连续分离 6 到 10 段，一边按每秒 120 帧绘制带整屏模糊的动画。低优先级测了两次，共画出 1,300 帧，中位数 2.4 ms，只有 1 帧超过 16.7 ms；普通优先级测了三次，因为画面被挡住，只画出 146 帧，约 15% 超过 16.7 ms，最慢 773 ms，即界面要等一整段算完。两种情况下分离的耗时相近。测试时屏幕锁定，画面绘制在不可见的缓冲中。

该模式只在这一部手机上运行过。其他 Adreno 型号的驱动可能不同，速度也会更低；骁龙 8 Gen 1 与 8+ Gen 1 正是最需要这个模式的芯片，但尚未测试。因此自动模式不使用 GPU，只有用户主动选择时才启用；GPU 失败时按与 NPU 相同的规则回退，两者的失败次数分开记录。

#### 天玑 NPU：手机自带的 Neuron Adapter

天玑 9300、9400、9500 的 NPU 不能使用 Hexagon 后端，此前只能用 CPU 运行极致模型。llama.cpp 没有联发科后端；ExecuTorch 的联发科后端只支持天玑 9300 与 9400，并且需要随应用附带闭源库，与 GPL-3.0 冲突。应用因此选择另一条路径：直接调用手机系统自带的 NPU 库 `libneuronusdk_adapter.mtk.so`（Neuron Adapter）。其接口与安卓的 NNAPI 几乎相同，普通应用在清单中声明后即可打开。应用只在运行时打开这个库，不链接也不分发联发科的任何文件。

运行库 `nvs-mtk-1-arm64-v8a.zip` 为 642,821 字节，不分芯片，使用与 NPU、GPU 模式相同的权重（`nvs-p-v5-f16.gguf`）和前后处理。网络只在一处定义：运行库先搭出同一张 ggml 计算图，再把每个运算换成 Neuron 的运算，全部使用 16 位浮点。换法有三点需要说明：

- **归一化做两遍。** 归一化要除以每一行的均方根。实测各行的均方根从 0.078 到 15.7，单个数最大到 263，而 16 位浮点的上限是 65,504，数值超过 256 时平方就会溢出。因此第一遍先乘 1/4 再求均方；均方的下限取 $2^{-14}$，即 16 位浮点最小的规格化数，因为有的 NPU 把更小的数当作 0。这个下限会使安静的频带算偏，所以对结果再归一化一遍，这时每一行的均方根都接近 1，下限不再起作用。只做一遍时，缺少高频的歌（几乎所有 MP3 都是）与 CPU 版相比，误差只比声音低 31 dB，纯音只低 4.6 dB。
- **旋转位置编码的角度提前算好。** 角度只与位置有关，写成常数后，编码只剩乘法和加法。
- **被遮盖的位置加 −10,000**，不用负无穷，以免在加法中产生非数。经过 softmax 之后两者都是 0。

第一次使用时，网络在手机上编译，并立即核对：

```text
打开(模型):
  文件夹 = 系统版本 + 权重的校验值
  有“算不对”的记录 -> 放弃，使用 CPU
  有编译结果 -> 直接读回
  否则（在单独的线程上进行，期间播放原曲）:
    用 CPU 算一段固定的声音，得到对照结果
    有任何一个运算不受支持 -> 记下并放弃
    已经有两次开始而没有完成 -> 放弃
    记一次“开始”，编译，写入临时文件，再从文件读回
    用 NPU 依次算一段静音、同一段声音、再算一次同一段声音
    误差没有比声音低 30 dB 以上，或有任何一小块（1/16 频率 × 1/8 时间）没有低 25 dB 以上 -> 记下并放弃
    最快的一次超过这段声音时长的一半 -> 放弃
    把临时文件改为正式名称，擦掉“开始”的记录
```

核对是必需的。公开的问题报告中，有的天玑芯片会算出错误的结果而不报告任何错误，例如 [LiteRT #12804](https://github.com/google-ai-edge/LiteRT/issues/12804)（MT6989 的矩阵乘法）和 [LiteRT-LM #4932](https://github.com/google-ai-edge/LiteRT-LM/issues/4932)（MT6993）。那段固定的声音在后半段没有 16 kHz 以上的频率，最后八分之一是静音，因为只用响亮、频率齐全的声音核对时，上述归一化的误差看不出来。先算一段静音，是为了发现重复交出以前结果的驱动。正式使用时，输出中出现非数会立即停用，并作废编译结果。编译结果的大小与权重接近，删除模型时一并删除；系统更新后重新编译。用户按下“再试一次”时，以上记录会被清除。

**该模式没有在任何天玑手机上运行过。** 已完成的核对使用两个替身，它们提供与联发科的库相同的函数，由 CPU 逐个运算计算。除注明外，声音都是上述那段固定的声音：

| 替身 | 说明 | 误差（相对 ggml CPU 版的结果） |
|---|---|---:|
| 自行实现，4 首真实歌曲各 7.7 秒 | 每一步都舍入到 16 位浮点 | −48.7 至 −60.0 dB |
| 同上，把小于 $2^{-14}$ 的数当作 0 | 模拟部分 NPU 的行为 | −49.8 至 −59.6 dB |
| 自行实现 | 每一步都舍入到 16 位浮点 | −44.5 dB |
| 自行实现，把小于 $2^{-14}$ 的数当作 0 | 模拟部分 NPU 的行为 | −39.2 dB |
| 自行实现，不支持内置的 GELU | 改用基本运算拼出 | −49.5 dB |
| 自行实现，故意算错 softmax | 检验核对能否拦下错误 | −0.1 dB，已拦下 |
| 自行实现，永远交出第一次的结果 | 同上 | −13.3 dB，已拦下 |
| 安卓自带的 NNAPI 参考实现 | 模拟器，安卓 16；独立检验每个运算的参数类型和含义 | 完整网络；60 个频带的掩码分别为 −36.4 至 −48.3 dB |

替身能证明运算换得正确、半精度足够，不能证明真实芯片支持全部运算，也不能说明编译时间、速度、内存和耗电。因此自动模式不使用它，只有用户主动选择 NPU 时才启用。已知的风险还有：在部分安卓 16 系统上，应用打开 NPU 设备会被系统拒绝（[LiteRT #7080](https://github.com/google-ai-edge/LiteRT/issues/7080)），此时改用 CPU。

#### 标准模型的 NPU 与 GPU

上面三种运行库最初只认极致模型的网络。标准模型是另一种结构：时间与频带两个方向的注意力之间夹着 8 个 3×3 的逐通道卷积，注意力的头宽为 48，窗口为 5.94 s。它的权重换成 16 位浮点后为 `nvs-m-v1-f16.gguf`，13.3 MB，三种运行库共用。为它补上的内容如下。

- **GPU。** 原来的后端只接受几种固定的头宽，48 不在其中；快速矩阵乘把输入放进一张图像，宽度等于列数，而标准模型有 9 个乘法是 21,504 列，超过 OpenCL 保证的 16,384。现在头宽 48 可用，过宽的乘法分两段计算。逐通道卷积使用一个专门的内核，通道连续存放，一次算 4 个通道。
- **骁龙 NPU。** 计算图不用改后端就能全部放上 NPU。首次使用时的核对原来只有 GPU 有，现在两者共用，因为 v73 和 v79 没有在真机上核对过。小型注意力的新内核仍只在 v81 上启用，而且标准模型的头宽不符合它的要求，实际没有用到。
- **天玑 NPU。** 增加逐通道卷积、减去平均值的归一化、每层权重不同的矩阵乘，以及不带缩放表的旋转位置编码。标准模型归一化之前的数值更大（峰值 439，极致模型为 263），所以第一遍先乘 1/16。第一次准备需要的存储和内存按权重大小估算，标准模型约为 20 MB 和 244 MB，极致模型约为 316 MB 和 900 MB。

下表是与 PyTorch 32 位输出之差，三首歌各取一段。核对时极致模型的结果保持不变：天玑运行库换出的模型与修改前逐位相同。

| 处理器 | 歌 0 | 歌 1 | 歌 2 | 说明 |
|---|---:|---:|---:|---|
| GPU 后端，通用内核 | −63.2 dB | −63.5 dB | −67.3 dB | 笔记本的 Intel UHD 核显，不经过 Adreno 专用的内核 |
| 天玑运算的替身 | −57.5 dB | −57.0 dB | −61.1 dB | 每一步都舍入到 16 位浮点 |
| 同上，把小于 $2^{-14}$ 的数当作 0 | −55.8 dB | −61.1 dB | −61.7 dB | 模拟部分 NPU 的行为 |

2027-01-01 又在一加 15（骁龙 8 Elite Gen 5，未充电，电池 21 至 22 °C）上用这次的运行库测量。与 PyTorch 之差：NPU 为 −59.1、−59.8、−63.1 dB，GPU 为 −62.5、−61.8、−64.7 dB。首次使用时的核对也都通过。极致模型在新旧两版运行库上的输出逐字节相同。

速度测三轮，每轮的先后次序不同；NPU 和 GPU 每轮连续计算 43 段，即一首 4 分钟的歌。

| 处理器 | 每段中位数，三轮 | 一首 4 分钟的歌，按平均折算 | 增加的内存 |
|---|---:|---:|---:|
| GPU | 71 / 71 / 71 ms | 3.0 / 3.6 / 3.0 s | 约 42 MB |
| NPU | 120 / 113 / 128 ms | 5.2 / 5.3 / 5.7 s | 约 47 MB |
| CPU，4 线程 | 127 / 128 / 153 ms | 5.5 / 5.8 / 6.7 s | 约 114 MB |
| CPU，1 线程 | 222 / 267 / 272 ms | 9.6 / 12.9 / 12.0 s | 约 114 MB |

CPU 两行只计网络，NPU 和 GPU 含前后处理，约 10 ms 和 17 ms。三种处理器都偶尔出现慢一到两倍的段，NPU 和 GPU 变慢时在 CPU 上做的前后处理也同时变慢，所以应与手机当时的频率有关，而不是某个运行库的问题；这一次没有记录频率，后来的测量见本节末尾。安装后第一次打开，GPU 需要 7.4 s（编译内核并核对），NPU 需要 0.4 s。

GPU 为什么比 NPU 快，见本节末尾。标准模型的能耗没有测量，其他手机也没有测过。

首次使用时的核对用两个数判断：整体误差和最差的一小块。故意改坏标准模型的一处权重后，整体误差仍比声音低 54.4 dB，只看它会放行；最差的一块只低 18.9 dB，因此被拦下。

**新旧运行库并存。** 标准模型需要新版运行库 `nvs-npu-4`、`nvs-gpu-2` 和 `nvs-mtk-2`。已经装好旧版的手机可以继续用它运行极致模型，不需要重新下载；只有选用标准模型时才下载新版，装好后删除旧版。应用更新后，同一个进程可能先后载入两版，因此新版使用不同的 Java 类名，DSP 上的库也改了名称，否则后载入的一版会得到先载入的那一个。

##### 为什么标准模型在 GPU 上更快

极致模型在 NPU 上更快，标准模型却相反。下表把第 5.3、5.4 节的计算量除以同一天、同一部手机上的网络时间（不含前后处理），得到每秒实际完成的乘加次数。

| 模型 | 每窗乘加 | NPU 每窗 | NPU 每秒乘加 | GPU 每窗 | GPU 每秒乘加 |
|---|---:|---:|---:|---:|---:|
| 极致 | 395.1 G | 507 ms | 779 G | 635 ms | 622 G |
| 标准 | 27.41 G | 111 ms | 247 G | 53 ms | 517 G |

换成标准模型后，GPU 的效率降低约 17%，NPU 降低约 68%。所以差别主要来自 NPU：它的乘法能力在标准模型上没有充分用上。极致模型在 NPU 上的 507 ms 是第二次打开后三次计算的中位数；第一次打开时 NPU 较慢，中位数为 963 ms，原因见下文。

原因要看时间花在哪里。下表是标准模型在 NPU 上逐个算子计时的结果，与各算子的乘加次数对照。

| 算子 | 占乘加次数 | 占 NPU 时间 | 每窗 |
|---|---:|---:|---:|
| 矩阵乘 | 93.3% | 30.8% | 32.6 ms |
| 频带方向的注意力 | 1.6% | 26.1% | 27.5 ms |
| 时间方向的注意力 | 4.8% | 15.6% | 16.4 ms |
| 逐通道卷积 | 0.3% | 5.1% | 5.4 ms |
| 激活函数、加法、归一化、位置编码、重排等 | 0 | 22.4% | 23.7 ms |
| 合计 | 100% | 100% | 105.6 ms |

1. **注意力只用一个线程。** 两个方向的注意力只占乘加次数的 6.4%，却占 42% 的时间。频带方向每次调用有 512 个问题（128 个时间步 × 4 头），每个 42 个查询和 42 个键，数量在新内核的范围内，但新内核要求头宽是 64 的倍数，而标准模型的头宽是 48；时间方向每次有 168 个问题，每个 128 个键，超出了新内核的范围。两者都走矩阵单元的原路径，键的数量又不足以让原路径启用多个线程，所以几百个问题由一个线程依次处理。轮流开关新内核六次，每窗都是 109 到 110 ms，也说明它没有用上。GPU 没有这个限制，同一次调用中的问题同时计算。
2. **乘法少，搬运多。** NPU 的矩阵单元做乘法很快，但数据要先从内存搬进片上内存，算完再写回；加法、激活函数和归一化由向量单元完成，也是如此。按计算图逐个节点统计，极致模型每读写一个中间结果对应 49.4 次乘加，标准模型只有 26.4 次。单看矩阵乘，极致模型每秒完成约 3.6 T 次乘加，标准模型只有约 0.8 T 次。

每一步的固定开销不是主要原因：标准模型的图只有 511 个节点，平均每个 0.22 ms；极致模型有 5,360 个，平均只有 0.09 ms。

让新内核支持头宽 48，频带方向的时间大约能省一半；时间方向也改为多线程，还能再省一些。即使两项都减半，每窗也需约 89 ms（估算），仍慢于 GPU。不过速度不是唯一的标准：极致模型在 NPU 上的能耗约为 GPU 的一半（见上文“GPU：ggml OpenCL”）；标准模型的能耗没有测量，不能断定 NPU 也更省电。自动模式仍使用 NPU，不使用 GPU，规则见第 5.9 节。

##### NPU 的频率由系统决定

同一部手机当天晚些时候再测，NPU 一直停在 576 MHz，而正常时是 2,112 MHz。标准模型每窗因此由约 111 ms 变为 345 ms，极致模型由约 507 ms 变为 1,269 ms；GPU 没有受影响。

| 检查的项目 | 结果 |
|---|---|
| 温度 | 芯片约 37 °C，系统的散热状态和各个限频装置都是 0，未充电，没有开启省电模式 |
| 运行库请求的频率 | 驱动的日志显示收到的是最高频率，没有拒绝；改为请求最省电的一档，结果同样是 576 MHz |
| 另一个空闲的 NPU 会话 | 没有影响 |
| 关闭本应用、熄屏、切换前台应用 | 没有影响 |
| 重启手机 | 恢复到 2,112 MHz，此后约 5 分钟的测量中没有再降低 |

可见上限设在运行库以下的系统层，应用无法解除；具体由哪一个部件设置、在什么情况下出现，没有查清。这也能解释前面提到的慢段：当天下午极致模型在 NPU 上算到一半，每窗由 963 ms 突然变为 489 ms，此后一直较快。低频时，标准模型仍有约 17 倍实时，极致模型约 6 倍，足够播放使用。

##### 几种处理器同时计算

在同一个进程中打开 NPU 和 GPU 两个运行库，各用一个线程，先算完的领取下一窗。下表是一首 4 分钟的歌所需的时间，左边两列是正常频率，右边两列是上文所说 NPU 停在 576 MHz 时。各处理器的输出与单独计算时一样准确。

| 做法 | 标准 | 极致 | 标准，NPU 低频 | 极致，NPU 低频 |
|---|---:|---:|---:|---:|
| 只用 NPU | 5.4 s | 16.1 s | 15.2 s | 约 45 s |
| 只用 GPU | 3.4 s | 22.8 s | 3.4 s | 23.3 s |
| NPU 与 GPU | 2.2 s | 11.3 s | 2.9 s | 16.4 s |
| NPU、GPU 与 CPU（4 线程） | 约 1.8 s | 没有测量 | 约 1.9 s | 没有测量 |

标准模型的前三行是三轮的平均，极致模型只测了一轮。约 45 s 由每窗时间折算；加上 CPU 的一行由三者同时计算时各自的速度折算，CPU 只计网络。正常频率下，NPU 与 GPU 同时计算的总速度达到两者单独速度之和的 94%（标准）和 83%（极致）。播放时只需比声音算得快，单个处理器已经足够；同时计算还要多占一份权重和中间结果的内存。因此应用没有采用这种做法，它只对提前批量处理有意义。

### 5.9 下载、处理器选择与回退

极致模型有 CPU 和 NPU 两个版本，文件不同：CPU 版 109.2 MB，NPU 版 210.4 MB，另需约 2 MB 的 NPU 运行库。标准模型的 CPU 版为 26.6 MB，NPU 版为 13.3 MB，后者自 `vocal-separation-v5` 起提供。早期须先安装 CPU 版才能安装 NPU 版，使用 NPU 的手机因此多下载约 109 MB 从不使用的文件。[#1039](https://github.com/cwuom/NeriPlayer/pull/1039) 合并后，安装任一版本即可使用，实现见 [`KaraokeAcceleratorChoice.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/KaraokeAcceleratorChoice.kt)、[`KaraokeController.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/KaraokeController.kt) 和 [`KaraokeInstaller.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/karaoke/assets/KaraokeInstaller.kt)。安装 CPU 版时下载的 ExecuTorch 运行库包按第 5.8 节的规则确定，所需下载量的估计也计入该包。

处理器有自动、NPU、GPU、CPU 四个选项，只显示手机支持的项目。自动与 NPU 的判断方式相同；选择 GPU 时，把下面规则中的 NPU 换成 GPU 即可。有两点不同：自动模式不使用 GPU 和天玑 NPU；没有选择它们时，即使只安装了它们用的文件也不会使用，须先下载 CPU 版。GPU 与天玑 NPU 运行库的名称、大小和校验值由应用自带，不在清单中，因为改动清单需要重新发布全部文件。

```text
when "Download" is pressed:
  fetch the latest manifest; use the saved one if there is no connection
  NPU version installable = the chip is on the list, and the manifest has NPU weights for the model
                            and a runtime for the chip (or that runtime is already installed)
  installable, no NPU failure so far, and CPU not selected -> download only the NPU version
  otherwise                                                -> download only the CPU version
which processor a model uses right now:
  use the NPU = no NPU failure so far, NPU version installed, and (CPU not selected or CPU version not installed)
```

由此得到下表所列的行为。

| 情况 | CPU 版已安装 | 只安装了 NPU 版 |
|---|---|---|
| 选择自动或 NPU | NPU 版也已安装时用 NPU，否则用 CPU | 用 NPU |
| 选择 CPU | 用 CPU | 继续用 NPU，界面说明原因并提供 CPU 版下载 |
| NPU 载入或计算失败 | 改用 CPU | 停止分离，提供“重试 NPU”或下载 CPU 版 |
| NPU 内存不足 | 改用 CPU | 按内存不足处理，换用更轻的已安装模型；没有则停止分离 |

CPU 版不会自动下载。只装了 NPU 版时，内存不足不会引发 CPU 版的下载请求，因为两个版本所需内存相近。NPU 出错之后，只有用户重新选择处理器、点击“重试 NPU”或重新安装 NPU 版才会再次尝试；普通的下载和导入不解除这一保护。

推理线程的失败通知可能迟到，例如模型刚被更换时。通知携带完整的规格（模型、文件、布局、处理器），只有与当前正在使用的规格完全一致才被采纳。仅比较模型编号并不充分，因为新发布的权重可能沿用同一编号。

下载先写入临时文件，支持断点续传，完成后核对 SHA-256 再移至正式位置；剩余空间须比所需空间多 32 MB。新版模型安装完成后删除同一档位的旧版，但有一个例外：新版只安装了 NPU 版时，旧的 CPU 版保留下来，作为离线时的后备。两个档位共用同一份 NPU 文件时，删除一个档位不会删除仍在使用的文件。

只安装了 NPU 版的情况下回退到旧版应用时，旧版应用不能识别这一状态，需要重新下载 CPU 版。#1039 的说明写明该改动未在手机上运行过。

## 6. 数据

| 数据 | 数量 | 用途 | 许可 |
|---|---|---|---|
| FMA [14]，教师标注 | 训练 10,756 首、646.3 h；验证 204 首 | 标准模型与 `nvs-p-v4` 的训练与验证；`nvs-p-v5` 只用其中 8,014 首（CC0、公有领域、CC BY） | 逐首为 CC0、公有领域、CC BY 或 CC BY-SA |
| GTSinger [18]、M4Singer [19]，干声 | 训练 1,706 段、64 h；另留出 4 名歌手的 205 段 | 仅用于 `nvs-p-v5` | CC BY-NC-SA 4.0，另有使用条款 |
| MUSDB18-HQ [15] 训练部分 | 86 首用于训练，14 首用于验证 | 仅用于极致模型微调（两版） | 非商业 |
| MUSDB18-HQ 测试部分 | 50 首 | 仅用于评测 | 非商业 |
| FMA 留出的纯伴奏 | 77 首，15,645 s | 误删检验，从未参与训练 | 同 FMA |

`nvs-p-v5` 另由两个教师共同标注 1,457 个 31 s 片段的人声，并选出 1,070 和 2,236 个两者都判为无人声的伴奏片段；清单不含音频，随代码公开在 `repro/lists`。

FMA 的 106,574 首曲目中，11,154 首的许可允许商用与演绎：CC BY 6,960 首，CC BY-SA 2,802 首，CC0 1,014 首，公有领域 378 首。去除时长超过 20 min 的曲目后下载 11,011 首，教师成功标注 10,960 首、658.5 h，其中含人声的部分为 169.5 h。

### 6.1 教师标注

带真实分轨的公开音乐很少，不带分轨的开放授权音乐则很多。教师标注即用一个大模型分离后者，并以其输出的人声作为训练目标。教师为 Mel-Band RoFormer Duality，标准模型和 `nvs-p-v4` 只使用这一个教师，`nvs-p-v5` 增加了第二个（第 5.4 节）。标注以 25% 重叠进行，全过程用时 14.8 h，约 44.5 倍实时，51 首失败。选择 25% 而非 50% 重叠的依据是 MUSDB18-HQ 测试集上的对比：均值由 11.894 dB 降至 11.861 dB，速度由 30.8 倍实时升至 41.8 倍实时。

标注结果中，人声只占总时长的 25.7%，55% 的曲目含不少于 5 s 的人声。这两个比例直接决定了第 5.3 节的采样方式。

教师标注并非真实分轨：伴奏等于混音减去教师人声，仍含教师未分离干净的部分。教师同样会误删乐器：在 14 首验证曲上，它将 1.62% 的无人声时间判为有人声，这些错误会原样进入训练目标。按采样代码统计 2 万个样本，在默认设置下，59.5% 的样本的伴奏来自这类不完全干净的标注；混搭样本改用干净伴奏后，该比例为 25.7%。

### 6.2 许可后果

- `nvs-p-v5` 的权重采用 CC BY-NC-SA 4.0，不可商用。训练数据含 GTSinger、M4Singer（CC BY-NC-SA 4.0）和 MUSDB18-HQ（非商业），FMA 中只保留 CC0、公有领域和 CC BY 的曲目。来历和逐首署名见 `vocal-separation-v4` 发布页的 `nvs-p-v5-NOTICE.txt` 和 `nvs-p-v5-training-data.csv`。第二个教师 ViperX 1297 的下载页没有许可声明，训练数据也没有公开说明；其权重未随本项目发布，但这一环节的授权状况无法确认。
- `nvs-p-v4` 的训练使用了 MUSDB18-HQ，发布说明限定其仅可用于非商业用途。修改部分以 Apache-2.0 标注，来历和逐首署名见发布页的 `nvs-p-v4-NOTICE.txt` 和 `nvs-p-v4-training-data.csv`。
- `nvs-p-v1` 未经再训练，按 Apache-2.0 分发。
- `nvs-m-v1` 未使用 MUSDB18-HQ 训练，仅限非商业用途（发布页未附单独的许可证文件）。
- 上游模型（包括教师）的训练数据未公开，整条来历无法核实。

更多说明见[资源来源与许可范围](./resources-and-licensing.md)。

## 7. 实验设置

### 7.1 设备与软件

| 用途 | 设备 | 软件 |
|---|---|---|
| 训练、音质评测 | 一张消费级 GPU（NVIDIA RTX 5070 Ti，16 GB） | PyTorch 2.14 |
| 速度、内存、能耗 | 一加 15，骁龙 8 Elite Gen 5（SM8850），16 GB，Android 17 | ExecuTorch 1.5.1、ggml Hexagon、ggml OpenCL |
| 同上 | 小米 14 Pro，骁龙 8 Gen 3（SM8650），系统报告内存 11.4 GB，Android 16 | 同上 |

此外有一份用户反馈：在一部天玑 8100 手机上使用标准模型，首次启动约需 8 s，之后流式推理时播放不卡顿。该反馈没有附带测量记录，不计入第 8 节的结果。

音质在 PC 上计算，8 位的成绩通过模拟手机的量化方式得到：权重和激活按第 5.5 节的公式取整后再还原，其余运算仍为浮点。手机输出另以抽样方式与参考输出核对，未在手机上运行完整测试集。两部手机均具备 LSE，使用原版 ExecuTorch 运行库；本文的速度与能耗数据均不涉及第 5.8 节的兼容运行库。

### 7.2 指标

以下 $v$、 $a$ 为真实人声与伴奏， $\hat v$、 $\hat a=x-\hat v$ 为估计值，求和包括两个声道。

- uSDR（dB，越高越好）。每首歌整体计算一次，再对歌曲取平均：

$$\mathrm{uSDR}=10\log_{10}\frac{\sum_n v[n]^2}{\sum_n(v[n]-\hat v[n])^2}$$

  它是能量比：7.64 dB 表示误差能量约为人声能量的 17.2%，10.80 dB 约为 8.3%。响亮的段落占主导，安静段落的错误几乎不影响该值。测试集中有一首歌的人声参考轨为静音，按 0 dB 计入。

- cSDR（dB，越高越好）。按 1 s 分块计算同一比值，先取每首歌的中位数，再取歌曲间的中位数；任一相关信号全零的秒不计入。它不受少数极差片段的影响，因此也反映不出这些片段。本项目按此定义自行实现，未与官方工具逐项比对。

- 残留 / 缺失（dB，越低越好）。本项目定义的指标。对伴奏的估计值与真值各做 4096 点、帧移 1024 的 STFT，合并为 60 到 16,000 Hz 的 512 个梅尔频带，取 $E=20\log_{10}(\mathrm{mel}+10^{-3})$。只统计有人声的帧，以及两者中较大值高于 −35 dB 的格。设 $\delta=\hat E-E$：

$$\text{残留}=\mathrm{mean}\lbrace\delta:\delta>0\rbrace,\qquad \text{缺失}=\mathrm{mean}\lbrace-\delta:\delta<0\rbrace$$

  两者只对相应符号的误差格取平均，大量微小误差因此可能使数值变好。例如误差为 3、3、3 dB 时残留为 3；再增加三格 1 dB 的误差，残留反而降至 2。

- bleedless / fullness（越高越好）。社区指标，定义来自 Music-Source-Separation-Training [16]，在全曲的 512 带梅尔谱上计算，动态范围 80 dB，下限随信号峰值移动。多出量的均值 $p$ 换算为 $100/(p+1)$ 即为 bleedless，缺少量按同样方式得到 fullness。本项目按定义实现，未与官方代码逐项比对。

- 误删（%，越低越好）。以整秒为单位。真实人声比伴奏低 60 dB 以上、且伴奏功率大于 $10^{-6}$ 的秒称为“无人声秒”：

$$\text{误删}=\frac{\text{无人声秒中 }10\log_{10}(P_{\hat v}/P_a)>-20\text{ dB 的秒数}}{\text{无人声秒数}}$$

  高于 −10 dB 的另记为明显误删。平均泄漏先对每个无人声秒求功率比 $P_{\hat v}/P_a$，取平均后再换算为 dB，因此主要由最严重的几秒决定。SDR 与残留几乎反映不出这类错误，因为它们只考虑整曲能量或有人声的时间。作为参照，15,645 s 的 0.32% 约为 50 s，0.10% 约为 15 s。

- 额外能耗（J/s 音频）。熄屏、断开充电器并持有唤醒锁，由电池电流算出整机功率，减去待机功率后除以处理的音频秒数。每项测两轮。

第 8.6 节另外使用以下指标，精确定义以公开代码为准（[`nvs/evaluation.py`](https://github.com/cwuom/neri-vocal-separation/blob/main/nvs/evaluation.py)、[`nvs/notes.py`](https://github.com/cwuom/neri-vocal-separation/blob/main/nvs/notes.py)）。

- 被压低的长音（%，越低越好）。只由真实伴奏选取格子，每格为一个频点（21.5 Hz）× 20 帧（200 ms），范围 108 到 1787 Hz。格子须同时满足三个条件：比两侧各四个频点的中位数高 6 dB 以上，帧间标准差不超过 2 dB，比所在 10 s 内最响的格子低不到 40 dB。格子内人声高于伴奏 −10 dB 时记为“与人声重叠”；输出比真值低 3 dB 以上时记为“被压低”。一个音符通常对应多个格子，统计的是格子而不是音符。
- 发颤（flutter，dB，越低越好）。同一格子的 20 帧内，输出与真值电平差的标准差，每首歌取第 90 百分位。真实伴奏为 0。
- 多余能量（dB，相对人声，越低越好）。在人声比伴奏响 10 dB 以上、且比其最响频点低不到 50 dB 的频点上，计算 $\sum\max(|\hat A|^2-|A|^2,0)/\sum|V|^2$。它与上面按格子平均分贝数的“残留”不是同一指标。
- 高频损失与多出的高频（dB，越低越好）。只取 6 到 16 kHz 中人声比伴奏响、且比人声自身最大值低不到 30 dB 的帧，分别对电平误差的负值和正值取平均。这些帧以齿音为主。
- 局部误差（dB，越低越好）。有人声的每个 0.25 s 内误差能量与伴奏能量之比，取第 95 百分位。

配对差值的 95% 置信区间由按歌曲的自助重抽样（bootstrap）4000 次得到：从 50 首中有放回地抽取 50 首，计算平均差，重复后取 2.5% 与 97.5% 分位数。该区间反映更换一批歌曲时结果的波动，不反映更换随机种子重新训练时的波动。

### 7.3 选择与测试的划分

权重、窗口长度和混合比例在 FMA 验证集与 MUSDB18-HQ 官方的 14 首验证曲上选择，50 首测试曲只用于报告结果。例外有一次：早期一轮教师标注微调曾为尽快判断方向而查看测试集，此后的设置一律只依据验证曲。`nvs-p-v5` 的阶段和系数在 14 首验证曲与 61 个开发用片段上选择，这 61 个片段中 28 个取自验证曲，33 个由留出歌手的干声与留出的 FMA 伴奏混合而成；其测试曲结果只用于报告。极致模型的前后若干版本都报告过测试成绩，14 首验证曲也被反复使用，因此极小的差别不应解释为进步。

`nvs-p-v4` 更换原权重前须同时满足事先写定的条件。这些门槛即原权重自身的成绩，即新权重在任何一项上都不得更差：

| 指标 | 材料 | 门槛 |
|---|---|---:|
| uSDR | 14 首验证曲 | 不低于 11.337 dB |
| 残留 | 同上 | 不高于 1.589 dB |
| 误删 | 同上，无人声的 990 s | 不高于 0.61% |
| 平均泄漏 | 同上 | 不高于 −37.9 dB |
| 突发高频 | 同上 | 不高于 1.3% |
| 误删 | 77 首纯伴奏 | 不高于 0.32% |

突发高频指在人声以 5 到 14 kHz 齿音为主的帧中，伴奏高频比真值多出 6 dB 以上的帧所占比例。77 首纯伴奏参与了验收，因此尽管从未参与训练，也不是完全独立的测试集。990 s 的 0.61% 仅约 6 s，偶然性很大，这是另设 77 首纯伴奏的原因。

### 7.4 自动化测试的覆盖范围

[#1039](https://github.com/cwuom/NeriPlayer/pull/1039) 的作者报告，合并前与卡拉 OK 相关的 268 个 JVM 测试全部通过；[#1052](https://github.com/cwuom/NeriPlayer/pull/1052) 的作者报告，playback runtime 模块的 3,895 个单元测试全部通过，无跳过。主要的测试文件及其检查内容如下。

| 测试 | 检查内容 |
|---|---|
| [`neri_vocalsep_test.cpp`](https://github.com/cwuom/NeriPlayer/blob/24621b0b3/modules/native/src/main/cpp/tests/dsp/neri_vocalsep_test.cpp) | FFT 与按定义直接计算的结果一致（长度 16 到 4480）；正反变换还原，误差不超过 $2\times10^{-5}$；分析、合成与 PyTorch 生成的参考数据一致；440 Hz 和 3 kHz 的正弦在 44.1 kHz 与 48 kHz 布局下落在同一个或相邻频点；非法布局被拒绝 |
| `VocalStreamAssemblerTest` | 模型替换为“原样输出”后，1 到 96 帧的各种长度都能拼回原信号，误差不超过 $10^{-6}$；与离线加权结果一致；曲尾、空流、窗口长度变化 |
| `KaraokeHighRateTest` | 88.2 到 192 kHz 下，“原样输出”模型留下的伴奏残差低于 −75 dB；30 kHz 的成分折叠后低于 −75 dB；高于模型频宽的内容得到保留 |
| `KaraokeStreamTest` | 静候与超时（1099 ms 仍等待，1100 ms 放行）；缺人声时不超过较大的音量；换模型接管时没有跳变；来不及时接在旧人声之后；跳转后旧结果作废 |
| `KaraokeEngineTest` | 跳转后丢弃过时的计算；命中缓存时不载入模型；受限时所欠的休息不因跳转而取消；内存不足与空闲卸载 |
| `VocalPackerTest`、`VocalResultCacheTest` | 误差不超过半个步长；再次压缩得到相同数据；任一字节翻转一位均能检出；旧格式可读；容量与淘汰 |
| `KaraokeControllerTest`、`KaraokeAcceleratorChoiceTest`、`KaraokeInstallerTest` | 温度、省电、速度不足和内存不足时的模型选择；只安装一个版本时的选择与回退；断点续传、校验与旧版清理 |
| `KaraokeRuntimeCatalogTest` | 只有所有核心都报告 `atomics` 时 ARM64 才使用原版运行库，读不到特性或格式异常时选用兼容包；报告 `sme2` 而无 `sme` 的虚拟 CPU 选用兼容包；升级前安装的原版运行库不能满足兼容包的安装检查与哈希 |

JVM 测试以假的分离器代替模型、以假的时钟代替真实时间，因此能验证调度与数据处理的逻辑，但不能说明模型音质、真实的线程时序、驱动行为、耗电或温度。另有在手机上运行的 `KaraokeSeparationDeviceTest`，只在放置了模型文件时执行，检查输出长度与输入相同、没有载入失败，并记录速度，不检查音质。整理本文时未重新运行这些测试。

## 8. 结果

### 8.1 已发布模型的音质

本节为标准模型和 `nvs-p-v4` 的结果；`nvs-p-v5` 与 `nvs-p-v4` 的逐首比较见第 8.6 节。

标准模型在 MUSDB18-HQ 测试集 50 首上的 SDR 如下（浮点，单位 dB，数据来自 v1 发布页）。

| 重叠 | 人声均值 | 人声中位数 | 伴奏均值 | 伴奏中位数 |
|---|---:|---:|---:|---:|
| 12% | 7.64 | 8.09 | 14.26 | 14.20 |
| 50% | 7.69 | 8.15 | 14.32 | 14.28 |

50% 重叠时的 cSDR 为 7.46 dB（实验日志 E18，未公开）。重叠由 12% 增至 50% 只提高约 0.05 dB，计算量却增加约四分之三，因此日常使用低重叠。

`nvs-p-v4` 在同一测试集上的结果如下（8 位，7.7 s 窗口，4% 重叠）。“原权重”指 `nvs-p-v1` 的同一套权重在 7.7 s 窗口下运行的结果。数值来自 v3 发布页，区间来自实验日志 E29（未公开）。

| 指标 | 原权重 | `nvs-p-v4` | 逐首平均差 [95% 区间] | 变好的歌曲 |
|---|---:|---:|---|---:|
| uSDR ↑ | 10.73 | 10.80 | +0.075 [−0.007, +0.129] | 45 / 50 |
| cSDR ↑ | 10.60 | 10.64 | +0.138 [+0.101, +0.184] | 46 / 50 |
| 残留 ↓ | 1.68 | 1.66 | −0.022 [−0.061, +0.003] | 26 / 50 |
| 缺失 ↓ | 3.84 | 3.67 | −0.169 [−0.195, −0.143] | 50 / 50 |
| bleedless ↑ | 58.65 | 59.20 | +0.55 [+0.03, +1.26] | 28 / 50 |
| fullness ↑ | 37.71 | 38.62 | +0.91 [+0.47, +1.22] | 48 / 50 |
| 误删，测试曲 ↓ | 1.63% | 1.04% | | |
| 误删，77 首纯伴奏 ↓ | 0.32% | 0.10% | | |

误删两行以浮点权重测量，测试曲中无人声的时间共 3067 s。cSDR 的前两列为中位数，差值列为逐首差的平均，两者不能直接相减。可以确认改善的指标为 cSDR、缺失、fullness 和误删；uSDR 与残留的区间跨过 0，只能说明未观察到变差；bleedless 的区间虽不跨 0，但该指标不稳定（第 9.2 节），不单独作为依据。

平均 SDR 的差别很小，听感上的主要变化是无人声段落的误删减少。在 77 首纯伴奏上，存在误删的曲目由 10 首减至 5 首，明显误删由 0.115% 降至 0.026%，平均泄漏由 −33.0 dB 降至 −40.7 dB。测试曲上的改善较小：明显误删由 0.55% 降至 0.49%，平均泄漏由 −25.4 dB 降至 −26.2 dB。

已知存在一处退步：一首说唱（PR - Oh No，约 60 s）的人声 SDR 由 4.76 dB 降至 3.25 dB。新增误差的 86% 集中在开头两秒，主要位于 300 到 1000 Hz，表现为人声未被去除、残留在伴奏中。一种可能的解释是训练使模型倾向于“把握不足时不输出”，从而在这段开头未将其判为人声；这一解释未经单独验证。

`nvs-p-v1` 实际发布时使用 5.1 s 窗口，v2 发布页给出的 uSDR 均值为 10.55 dB、中位数为 11.15 dB（浮点，12% 重叠）。权重不变、窗口由 5.1 s 加长到 7.7 s 时，8 位 uSDR 由 10.537 dB 升至 10.728 dB，逐首平均提高 0.191 dB [0.136, 0.259]，45 首变好；残留的变化为 −0.013 dB [−0.048, +0.043]，不足以支持“更干净”的结论。因此，`nvs-p-v1` 到 `nvs-p-v4` 的 SDR 提升主要来自加长窗口，误删的减少来自重新训练。

量化的影响很小。同一权重、7.7 s 窗口下，`nvs-p-v4` 的浮点结果为 uSDR 10.803、cSDR 10.646、残留 1.644、缺失 3.698；8 位结果为 10.803、10.637、1.655、3.671。各项差别都小于更换一批歌曲带来的波动。

### 8.2 与其他模型的比较

下表中除标明由本项目测得的三行外，均为论文公布的 MUSDB18 人声 cSDR，本项目未重新测量这些模型。多个参数量更少的模型分数更高。

| 模型 | 参数量 | 额外训练数据 | 人声 cSDR |
|---|---:|---|---:|
| Mel-RoFormer，24 kHz 单声道小型配置 [4] | 9.1 M | MoisesDB | 11.01 |
| Moises-Light [7] | 5 M | 无 | 10.92 |
| SCNet-large [5] | 42 M（4 轨共用） | 无 | 10.86 |
| `nvs-p-v5`（本项目测得，8 位） | 约 105 M | 有 | 10.77 |
| `nvs-p-v4`（本项目测得，8 位） | 约 105 M | 有 | 10.64 |
| DTTNet [6] | 5 M | 无 | 10.12 |
| SCNet [5] | 10 M（4 轨共用） | 无 | 9.89 |
| HT Demucs [8]，另加 800 首 | 42 M（4 轨共用） | 有 | 9.20 |
| `nvs-m-v1`（本项目测得） | 6.61 M | 有（教师标注） | 7.46 |

因此本项目既不能声称音质领先，也不能声称在手机端音质最佳。参数少不等于计算量小，但上述模型在手机上的速度和能耗多数未经测量。各行的评测代码、声道数和采样率也不完全相同，零点几 dB 的差别不宜解读。

SCNet 有公开权重，本项目在同一测试集、同一评测代码和同一部一加 15 上与之做了对比（音质为浮点、6% 重叠；极致模型一行为 `nvs-p-v1` 权重、5.1 s 窗口）：

| 模型 | uSDR | cSDR | 残留 | 缺失 | 每秒音频耗时，单线程 | 内存增量 |
|---|---:|---:|---:|---:|---:|---:|
| SCNet 小型 | 9.587 | 9.462 | 3.456 | 2.660 | 202 ms | 1085 MB |
| SCNet 大型 | 10.759 | 10.829 | 2.870 | 2.553 | 917 ms | 3059 MB |
| 极致模型原权重 | 10.533 | 10.441 | 1.677 | 3.877 | 235 ms | 265 MB |

SCNet 的音质以 11 s 窗口测量，速度与内存以 5.1 s 窗口测量。SCNet 依赖 LSTM，所用 XNNPACK 后端不支持该算子，因此改用 ONNX Runtime 运行，而极致模型使用 ExecuTorch；运行库不同是这次比较的主要缺陷。SCNet 大型的 SDR 更高、缺失更少，但单线程只有约 1 倍实时；极致模型的残留更低。两类模型的取舍方向相反：SCNet 留下更多人声，极致模型削去更多伴奏。

### 8.3 48 kHz 布局

16 首 MUSDB18-HQ 测试曲换算到 48 kHz 后的伴奏 SDR（dB）如下，数据来自 [#978](https://github.com/cwuom/NeriPlayer/pull/978)。

| 模型 | 直接送入 | 换算布局 | 44.1 kHz |
|---|---:|---:|---:|
| 极致模型（原权重） | 16.16 | 16.78 | 16.86 |
| 标准模型 | 13.03 | 13.60 | 13.61 |

此结果更正了 v1 发布页的说法。v1 发布页称 48 kHz 直接送入只损失约 0.1 dB，但那次测试只用了 4 段 30 s 片段和尚未训练完成的模型，结论有误；按上表，损失为 0.70 dB 和 0.58 dB。换算布局后仍剩余的 0.08 dB 可能来自 0.49% 的频点偏差，也可能来自将测试曲重采样到 48 kHz 再转换回来的过程，两者未分开测量。

应用中的实际输出也经过核对。在一加 15 上以应用自身的代码分离一段 70 s、48 kHz 的歌曲，并与 PyTorch 参考输出比较（数值越大表示越接近）：极致模型（50% 重叠）与新布局参考相差 41.5 dB，与旧做法参考相差 25.6 dB；标准模型（6% 重叠）分别为 35.1 dB 和 22.9 dB。该结果表明修正在应用中确已生效，但不说明其他歌曲上的音质。

### 8.4 速度与内存

极致模型以 7.7 s 窗口处理 1 s 音频的耗时如下，数据来自 v3 发布页。

| 手机 | CPU 1 线程 | CPU 2 线程 | NPU | GPU | CPU 内存增量 |
|---|---:|---:|---:|---:|---:|
| 一加 15 | 237 ms | 172 ms | 95 ms | 87 ms | 约 315 MB |
| 小米 14 Pro | 494 ms | 322 ms | 107 ms | — | 约 313 MB |

GPU 一栏不来自发布页，由本项目于 2026-12-29 用 `nvs-p-v5` 熄屏测得，每窗 0.67 s，同时测得 NPU 为每秒音频 75 ms，CPU 单线程为 237 ms。
一加 15 的 NPU 数值需要说明。95 ms 对应优化前的版本；[#1027](https://github.com/cwuom/NeriPlayer/pull/1027) 给出的优化后结果为每个 7.7 s 窗口 0.57 s，约合每秒音频 75 ms，测量时熄屏并持有唤醒锁；相同条件下 CPU 单线程为 1.80 s。不持有唤醒锁时系统会降低 CPU 频率，测得的 CPU 单线程为 2.39 s，不代表播放时的速度。因此在播放条件下，NPU 约比 CPU 单线程快 3 倍；若采用无唤醒锁的数值，会错误地得出约 5 倍的结论。

同样在不持有唤醒锁时，NPU 连续计算 60 个窗口的中位数为 463 ms，反而快于持有唤醒锁、连续计算 150 个窗口的 572 ms，原因尚未查明。本文采用 572 ms，因为该条件更接近播放场景，结果也更保守。

其他测量结果如下。

- 标准模型在一加 15 上为 21.7 倍（1 线程）和 31.8 倍（2 线程）实时，内存增量约 115 MB；在小米 14 Pro 上处理 1 s 音频耗时 146 ms（1 线程）。
- `nvs-p-v1`（5.1 s 窗口）在一加 15 上为 4.0 倍和 5.6 倍实时，内存增量约 290 MB。
- 小米 14 Pro 上第一个窗口需要 3.8 s（1 线程）、2.5 s（2 线程）或约 0.8 s（NPU）。应用至多等待 2.6 s，因此 1 线程时开头约 1 s 会先播放带人声的原曲。
- NPU 输出与 PyTorch 参考之差，一加 15 约为 −51 dB，小米 14 Pro 约为 −45 dB。
- 小米 14 Pro 不具备 SME，其 CPU 比一加 15 慢约 2 倍，与在一加 15 上屏蔽 SME 后估计的 1.6 到 2.2 倍相符。

极致模型的时间分布由一加 15 单线程的剖析数据统计（5.1 s 窗口的改写版）：

| 部分 | 占比 |
|---|---:|
| 8 位矩阵乘法 | 30% |
| 线性层输入的量化与打包 | 21% |
| 内存复制 | 12% |
| 注意力中的浮点矩阵乘法 | 8% |
| 指数、开方等函数与逐元素运算 | 约 25% |

乘法以外的部分约占六成，因此按乘加次数裁剪模型时，所得加速会小于计算量的降幅，第 9.3 节给出了实测的例子。

### 8.5 能耗

极致模型的整机额外能耗（熄屏，每秒音频）如下，数据来自 v3 发布页，“—”表示未测量。

| 手机 | CPU 1 线程 | CPU 2 线程 | NPU | GPU |
|---|---:|---:|---:|---:|
| 一加 15 | 0.51 J | — | 0.21 J | 0.46 J |
| 小米 14 Pro | 2.19 J | 1.90 J | 0.42 J | — |

GPU 一栏于 2026-12-29 用 `nvs-p-v5` 另测，每项三轮，同一次测量中 CPU 单线程为 0.48 J，NPU 为 0.24 J，各轮数值见第 5.8 节。
两轮的原始值反映了重复性：一加 15 的 CPU 为 0.504 J 和 0.509 J，NPU 为 0.231 J 和 0.189 J；小米 14 Pro 的 1 线程为 2.22 J 和 2.15 J，2 线程为 1.93 J 和 1.86 J，NPU 为 0.40 J 和 0.44 J。NPU 两轮之间相差一到两成，而 CPU 与 NPU 之间的差距远大于这一波动。一加 15 的第三轮因中途亮屏而作废。

按电池容量折算，小米 14 Pro（约 18.9 Wh）连续使用 1 h 约多消耗 12%（1 线程）、10%（2 线程）或 2%（NPU）的电量。这是估算值，计算方法是每秒音频的能耗乘以 3600 s，例如 2.19 J 对应 2.19 Wh。一加 15 的数值以定稿前的一份权重测得，其结构、窗口和文件大小与 `nvs-p-v4` 相同。上述数值不含屏幕、界面和混音的开销，长时间使用下的发热亦未测量。

在更早的供电轨测量中，一加 15 用 1 线程约为每秒音频 549 mJ，2 线程约为 657 mJ，这是有 SME 的旗舰芯片默认使用 1 线程的依据。小米 14 Pro 的结果相反，2 线程更省电。一种可能的解释是，没有 SME 时单线程须使一个核心长时间保持高频；这一解释未以频率数据验证。

### 8.6 `nvs-p-v5` 与 `nvs-p-v4` 的比较

本节数据来自随 Zenodo 存档公开的原始结果 [21]，图由同一份数据重绘。以歌曲为统计单位：每项指标先归为每首歌一个数，再取两个模型的逐首差，报告差值的中位数；95% 区间由歌曲重抽样 20,000 次得到， $p$ 为精确双侧 Wilcoxon 符号秩检验，表中的 $p$ 未作多重比较校正。区间反映更换一批歌曲时的波动，不包括重新训练和开发过程中的选择。指标定义见第 7.2 节。

#### 测试曲

MUSDB18-HQ 的 50 首测试曲，整曲，8 位，窗口重叠 4%。两列模型数值为均值，cSDR 为中位数。

| 指标 | `nvs-p-v4` | `nvs-p-v5` | 逐首差的中位数 [95% 区间] | 变好的歌曲 | $p$ |
|---|---:|---:|---|---:|---:|
| 缺失（dB）↓ | 3.671 | 2.565 | −1.06 [−1.19, −0.93] | 50 | 1.8 × 10⁻¹⁵ |
| 人声高频下的高频损失（dB）↓ | 6.261 | 2.415 | −3.72 [−4.36, −3.31] | 49，1 首相同 | 3.6 × 10⁻¹⁵ |
| 人声 uSDR（dB）↑ | 10.802 | 10.903 | +0.064 [0.029, 0.099] | 38 | 2.5 × 10⁻⁶ |
| 人声 cSDR（dB）↑ | 10.637 | 10.770 | +0.049 [0.019, 0.102] | 36，2 首相同 | 0.0003 |
| 局部误差，最差 5%（dB）↓ | −9.625 | −9.784 | −0.066 [−0.144, −0.00002] | 32 | 0.0007 |
| **残留（多余能量，dB）↓** | 1.655 | 1.803 | **+0.154 [0.135, 0.181]** | **3** | 6.6 × 10⁻¹² |
| **人声高频下多出的高频（dB）↓** | 0.640 | 0.702 | **+0.041 [0.026, 0.050]** | **8** | 5 × 10⁻⁷ |

| 全部 3,067 s 无人声时间 | `nvs-p-v4` | `nvs-p-v5` |
|---|---:|---:|
| 误删 | 34 s（1.11%） | 30 s（0.98%） |
| 明显误删 | 15 s（0.49%） | 16 s（0.52%） |

![50 首测试曲上逐首的差值](./images/vocal/test-songs.zh.png)

*图：每首测试曲上 `nvs-p-v5` 减 `nvs-p-v4` 的差值，排序后绘制。蓝点为变好，红叉为变差；竖线与色带为中位数及其 95% 区间。图中的 p 值 按四个子图作了 Holm 校正。*

变化的方向明确：伴奏过轻处，平均由轻 3.67 dB 变为轻 2.57 dB，50 首全部改善；代价是 47 首的多余能量略有增加，约 0.15 dB。SDR 多数歌曲提高，幅度很小。无人声时的误删两版都很少，按宽松标准少 4 s，按严格标准多 1 s，不能视为变化。`nvs-p-v4` 的误删 1.11% 与第 8.1 节的 1.04% 不同，因为此处使用 8 位权重，第 8.1 节使用浮点权重。

#### 人声下的长音

该指标直接对应“长音变弱、发颤”的问题，格子只由真实伴奏选定，两个模型在同一批格子上评判。61 个开发用片段之外，在从未用于调整的测试曲上整曲测量，其中 47 首有不少于 20 个与人声重叠的格子。表中为 47 首的中位数，“公开模型”是训练的起点。

| 指标 | 公开模型 | `nvs-p-v4` | `nvs-p-v5` | Duality | 1297 | v5 − v4，逐首差的中位数 [95% 区间] | 变好 / 相同 / 变差 |
|---|---:|---:|---:|---:|---:|---|---|
| 被压低的格子，与人声重叠（%）↓ | 16.6 | 15.1 | 9.0 | 12.9 | 7.1 | −5.00 个百分点 [−5.97, −3.81] | 45 / 1 / 1 |
| 发颤，与人声重叠（dB）↓ | 3.82 | 3.65 | 3.17 | 3.07 | 2.27 | −0.40 [−0.48, −0.32] | 47 / 0 / 0 |
| 被压低的格子，人声低 30 dB 以上（%）↓ | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 | 0 | 4 / 41 / 2 |
| **多余能量，100–2000 Hz（相对人声，dB）↓** | −23.7 | −23.4 | −22.2 | −25.8 | −23.2 | **+1.50 [1.01, 1.75]** | **5 / 0 / 42** |
| **多余能量，2–4 kHz（相对人声，dB）↓** | −22.4 | −22.0 | −19.5 | −25.0 | −22.3 | **+2.67 [2.40, 2.96]** | **1 / 0 / 46** |
| **多余能量，4–10 kHz（相对人声，dB）↓** | −22.9 | −22.5 | −19.4 | −27.6 | −22.6 | **+3.29 [2.87, 3.59]** | **0 / 0 / 47** |

![47 首测试曲上被压低的长音、发颤与五个模型的比较](./images/vocal/sustained-notes-test.zh.png)

*图：（a）每首测试曲被压低的长音格子所占比例。（b）发颤，歌曲顺序与（a）相同。（c）五个模型的分布，大标记为中位数，横线为其 95% 区间。*

每 100 个与人声重叠的长音格子中，被压低 3 dB 以上的由约 15 个减至约 9 个。以中位数计，`nvs-p-v4` 与教师 1297 之间的差距在“压低”上缩小了约四分之三，在“发颤”上只缩小了约三分之一。人声比伴奏低 30 dB 以上时，各模型几乎都不压低长音，说明问题与人声同时出现。

代价同样稳定。在人声占主导的频点上，2 到 10 kHz 的多余能量比 `nvs-p-v4` 多约 3 dB，也多于两个教师，为人声以下 19 到 22 dB。多余能量不能区分残留人声与其他多出的声音，是否能够听出没有测试。

“缺失”只对过轻的格子取平均，而两个模型的过轻格子并不相同。作为核对，另在一组固定频点上测量：100 Hz 到 16 kHz 中，人声高于伴奏 −10 dB 的全部频点。缺失能量占该处伴奏能量的比例由 30.6% 降至 25.9%，47 首变好，结论一致。

#### 与人声响度的关系

![被压低的长音和发颤随人声与伴奏之比的变化](./images/vocal/ratio-response.zh.png)

*图：61 个开发用片段。（a、b）被压低的格子比例和平均发颤随格子内人声与伴奏之比的变化，色带为 95% 区间。（c）全部重叠格子的电平误差累计分布。*

| 格子内人声相对伴奏 | `nvs-p-v4` | `nvs-p-v5` | 教师 1297 |
|---|---:|---:|---:|
| −10 到 −5 dB | 2.9% | 2.3% | 0.9% |
| 0 到 5 dB | 15.9% | 10.4% | 3.0% |
| 10 到 15 dB | 43.1% | 30.9% | 21.5% |
| 20 到 25 dB | 56.3% | 45.0% | 29.7% |

人声比乐器低 15 dB 以上时，被压低的格子平均不到 1%；人声越响，比例越高，三个模型都是如此。误差也明显偏向一侧：在全部 5,083 个重叠格子中，`nvs-p-v4` 有 39.6% 至少轻 1 dB，只有 3.1% 至少响 1 dB；`nvs-p-v5` 为 31.4% 和 4.7%；教师为 22.2% 和 4.1%。

#### 各阶段的贡献

14 首验证曲上逐阶段测量的结果如下。“漏出的半秒”指残留人声使伴奏升高 0.9 dB 以上的半秒格子，按四种窗口位置合计，总数约 40,000 格。

| 阶段 | 被压低（%） | 缺失（dB） | 高频损失（dB） | 残留（dB） | 多余，< 2 kHz（dB） | 多余，2–4 kHz（dB） | 多余，> 4 kHz（dB） | 漏出的半秒 | 人声 uSDR（dB） |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 公开模型 | 16.0 | 4.37 | 6.78 | 1.59 | −24.9 | −22.9 | −26.0 | 357 | 11.34 |
| `mean70` | 13.2 | 4.02 | 6.16 | 1.52 | −24.6 | −23.8 | −24.7 | 274 | 11.52 |
| `mhh` | 7.7 | 3.71 | 5.74 | 1.62 | −22.7 | −20.8 | −23.3 | 353 | 11.47 |
| `e45c_dip` | 6.8 | 2.63 | 2.06 | 1.84 | −22.1 | −18.8 | −19.5 | 624 | 11.46 |
| `d80c` | 7.7 | 2.86 | 2.89 | 1.75 | −22.8 | −19.7 | −20.9 | 508 | 11.53 |
| `e46c_l0` | 6.4 | 2.68 | 2.07 | 1.79 | −22.9 | −20.1 | −19.5 | 306 | 11.58 |
| `no23c` | 6.8 | 2.77 | 2.44 | 1.74 | −22.9 | −20.4 | −20.5 | 299 | 11.60 |
| **`e60c`**，即 `nvs-p-v5` | 7.9 | 2.88 | 2.44 | 1.68 | −23.4 | −20.4 | −20.5 | 295 | 11.63 |
| `nvs-p-v4` | 14.2 | 4.17 | 6.51 | 1.58 | −24.9 | −24.2 | −25.5 | 365 | 11.47 |

![各阶段在 14 首验证曲上的变化](./images/vocal/stages.zh.png)

*图：蓝线为通向发布版的路径，方块为只做权重运算的步骤，灰点为仅通过平均进入主线的训练。（a）、（b）越靠左下越好，（c）越靠左上越好。*

- `mean70`（更好的标签与干声）：唯一一个在 14 首上同时减少缺失（−0.31 dB）并提高 uSDR（+0.15 dB）的步骤。
- `mhh`：被压低的长音减少最多（中位数 −6.9 个百分点，13 首可统计的歌全部改善），4 kHz 以下的多余能量也增加最多。其中 `e43_gap` 不含任何惩罚，单独也能降至 8.7%，说明长音的改善不完全依赖惩罚项。
- `e45c_dip`（最差电平误差）：缺失 −1.0 dB、高频损失 −4.1 dB，14 首全部改善。4 kHz 以上多余能量的增加（+3.4 dB）和漏出唱句的增加（353 到 624）也出现在这一步。
- `d80c`、`e46c_l0`、`no23c`：缩小步幅、使用新窗口、还原两层，合计把漏出的半秒由 624 降至 299，SDR 上升。
- `e60c`（真实歌曲）：方向相反，被压低的长音增加 1.6 个百分点，2 kHz 以下的多余能量减少 0.55 dB，伴奏更干净、略不饱满。

若只看长音，`no23c` 或 `e46c_l0` 更适合发布。选择 `e60c` 的依据是其最初版本 `e60` 的试听：语言模型偏好更饱满的 `no23`，维护者偏好更干净的 `e60`，最终以维护者的判断为准。这是一个人在两种缺点之间的取舍，不是测量结果。

上表用于选择阶段和系数，数字可能偏乐观；每个阶段只训练过一次；各阶段依次叠加，表格不能说明某项损失单独使用的效果。漏出的半秒有一半以上来自同一首歌，只宜粗略比较。

#### 盲听

一名听者比较了 `e60` 与 `nvs-p-v4`，共 12 首歌，每首一个 12 s 片段。每段给出真实伴奏和 A、B 两个版本，可随时切换和重复；响度相差不超过 0.02 LU，文件长度、大小和格式一致；`e60` 作为 A 和 B 各六次，答案提交前不打开对照表。六首歌的片段位置随机，另六首取两版差别最大的位置。规则在听之前写定：12 首中至少胜 10 首，三次重复中至多一次反转。

![盲听结果与片段 SDR 的关系](./images/vocal/listening.zh.png)

*图：（a）12 首歌的选择。（b）选择与片段人声 SDR 之差的关系。*

`e60` 胜 10 首，2 首没有差别，`nvs-p-v4` 胜 0 首，恰好达到规则的下限；三次重复中两次选择相同，一次变为没有差别。若两版一样好且各次判断独立，10 次全胜的概率为 0.002（双侧二项检验）；在分出胜负的片段中，`e60` 占比的 95% 精确区间为 69% 到 100%。“发闷、发颤或单薄”一栏被勾选三次，全部针对 `nvs-p-v4`；“残留人声”一栏没有被勾选。10 次获胜中有 3 次片段 SDR 没有提高，再次说明 SDR 不能代替试听。

该结果的适用范围有限：

- `e60` 不是发布的 `nvs-p-v5`。它的后几个阶段仍使用 ShareAlike 曲目；两者在 61 个片段上的各项电平指标相差不超过 0.03 dB，但没有直接盲听比较，`nvs-p-v5` 本身也没有做过盲听。
- 只有一名听者，即本项目的维护者，此前听过较早的版本，歌曲由其自选。
- 事后发现播放器切换时可能出现咔嗒声或微小的时间跳动。代码对 A、B 的处理相同，但没有检查两版受影响的程度是否一致。
- 片段在 PC 上生成，不是手机的输出。

#### 手机上的变化

`nvs-p-v5` 与 `nvs-p-v4` 的计算图相同，第 8.4、8.5 节的速度与能耗仍可作为参考。随 `vocal-separation-v4` 更新的两个运行库在一加 15 上的效果如下，实现见第 5.8 节。

| 改动 | 之前 | 之后 | 条件 |
|---|---:|---:|---|
| NPU 新注意力内核，每窗网络时间 | 537 / 524 / 516 ms | 456 / 463 / 455 ms | `e60` 权重，新旧交替三轮 |
| CPU 打包改用 SME，每窗周期数 | 4.38 / 4.37 G | 4.06 / 4.06 G | 单线程，两轮，原生测试程序 |
| 同上，应用所用的库经 Java 调用，每窗时间的中位数 | 2361 / 2355 / 2418 ms | 2240 / 2183 / 2261 ms | 单线程，三轮，固定在两个大核 |

NPU 每窗减少约 13%；CPU 单线程周期数减少约 7%，时间减少约 5%，4 线程时没有测到差别。各轮的测试条件与第 8.4 节不同，绝对时间不能与那里的 572 ms、1819 ms 直接比较。

![NPU 各类算子的时间、三轮实测，以及两种数值格式与浮点输出的距离](./images/vocal/runtime.zh.png)

*图：（a）新内核前后每窗的 NPU 算子时间（`nvs-p-v2` 权重）。（b）三轮实测。（c）三段公开音乐上，手机输出与 32 位 PyTorch 输出之差（`nvs-p-v5`）。*

`nvs-p-v5` 在三段音乐上，8 位 CPU 版的输出与 32 位参考之差比人声低 38 到 40 dB，16 位 NPU 版低 64 到 65 dB；模型自身在测试曲上的误差平均只比人声低约 11 dB，量化误差远小于此。该核对只有三个窗口，不是听感测试。

## 9. 未采用的方案与负面结果

除另行注明外，本节数字来自实验日志。原始日志未公开，各编号实验的问题与结论见公开仓库的 [`docs/experiments.md`](https://github.com/cwuom/neri-vocal-separation/blob/main/docs/experiments.md)。uSDR 默认指 14 首验证曲、7.7 s 窗口、浮点下的结果，不能与第 8 节的测试集分数直接比较。未发布的候选权重只作为实验结果描述。多数训练设置只运行了一个随机种子。

### 9.1 训练中的问题

| 尝试 | 结果 | 处理 |
|---|---|---|
| 按曲目时长抽样 | 超过一半的样本不含人声，6000 步后验证 SDR 为 0.16 dB；按有人声的秒数加权后为 4.40 dB | 采用加权抽样 |
| 标准模型学习率或批量加倍 | 4.09 dB 和 4.07 dB，低于基准的 4.40 dB | 保持原设置 |
| 1708 万参数的更大标准结构，学习率 $4\times10^{-4}$ | 特征峰值升至 23,651，约 5.3 万步后因显存不足中断。两组 1.5 万步的对照（均在瓶颈入口加入归一化）的训练损失为 0.0348（ $4\times10^{-4}$）和 0.0330（ $2\times10^{-4}$） | 主因是学习率过高 |
| 同一结构降低学习率重训 | 第 121,700 步时验证中位数为 8.127 dB，低于标准模型最终的 8.65 dB，也远低于极致模型路线 | 放弃这一档 |
| 极致模型将 Muon 学习率提高到 $3\times10^{-4}$ | uSDR 比 `nvs-p-v4` 低 0.225 dB [−0.369, −0.098]，误删升至 2.53% | 不采用 |

更大标准结构的失败有一个易被忽略的细节。混合精度训练使用 16 位浮点，其最大可表示值为 65,504。小一档模型的特征峰值在 700 左右，而该模型在训练中先后升至 5,328 和 23,651，距上限已不足 3 倍；峰值继续增长将溢出为无穷大并毁掉整次训练。在瓶颈入口加入归一化可以压住峰值，但两组对照表明根本原因在于学习率。

### 9.2 具有误导性的验证方式

- 教师标注的验证集。只用教师标注微调 1000 步后，教师标注验证集的分数由 13.496 dB 升至 13.977 dB，真实分轨测试集却由 10.533 dB 降至 10.470 dB。分数升高只说明模型更接近教师。此后的模型选择均以真实分轨为准。
- 短片段。结构搜索的前几步在约 120 个片段上没有损失，在整首歌上却下降 0.24 到 0.29 dB。在同一批片段上反复挑选会使成绩偏高。
- bleedless。某首歌的 bleedless 由 62 降至 48，SDR 和残留却没有变化，原因是该指标的下限随整首歌的峰值移动。在合成信号上，整体电平由 −0.01 dB 变为 +0.001 dB，该指标即由 31.9 变为 46.1。
- 用教师再次分离伴奏以检测残留。4 首验证曲各取 30 s，真实误差为 −32.1、−38.5、−36.9、−35.9 dB 时，教师检出的人声只有 −87.5、−105.5、−74.7、−60.8 dB。分离后剩余的成分已不再具有人声的特征，教师无法识别，因此“教师未检出人声”不能作为伴奏干净的证据。
- 以单一数值概括总误差。一次微调使某首歌由 12.48 dB 降至 10.62 dB，残留与缺失却几乎不变。逐秒检查发现约 73% 的新增误差来自一段 5 s 的无人声段落，第 7.2 节的误删指标即由此提出。

### 9.3 缩小极致模型

缩小极致模型的动机是中端手机。由屏蔽一加 15 加速指令后的结果推算，中端机以 2 线程运行极致模型只有 0.8 到 1.2 倍实时，不足以跟上播放。

| 方案 | 计算量 | 结果 |
|---|---:|---|
| 只裁剪前馈层和掩码头，参数由 1.05 亿降至 6050 万 | 约减少 19% | 教师标注验证集最好为 12.492 dB，未裁剪时为 13.496 dB |
| 贪心搜索 163 次得到的中端候选 | 16.8 GMAC/s | 两套片段验证集的平均：裁剪后 8.038 dB，训练 5600 步后 10.183 dB，极致模型为 12.596 dB |
| 保留四分之三计算量的候选 | 38.8 GMAC/s | 片段上的差距由 0.95 dB 缩小到 0.07 dB，整曲仍差 0.245 dB；再训练 2000 步只提高 0.01 到 0.03 dB；CPU 时间平均只减少 18%（两轮分别为 22% 和 14%） |

三个方案都未达到“不低于极致模型”的要求。第一个方案裁剪的前馈层属于性价比较低的部分：逐个部件缩小并以最小二乘补偿时，裁剪前馈层每节省 1 GMAC/s 损失 0.15 到 0.30 dB，而多合并一些高频频带只损失 0.024 到 0.069 dB。第二个方案的搜索每一步选择当前损失最小的改动，在 30 个部件上于 15 min 内评测 163 次；所得模型的速度确与标准模型相当，但音质差距过大。第三个方案停止时（第 14,200 步，计划 40,000 步）学习率仍较高，因此不能证明已到达上限。将训练窗口由 5.1 s 改为 7.7 s 也没有帮助：同样多训练 2000 步，分别为 11.125 dB 和 11.104 dB。

由于上述方案均未达标，按第 5.7 节的规则，中端机默认推荐标准模型。

### 9.4 使伴奏更干净或更饱满的训练目标

这一组实验均试图减少残留或缺失，反复出现的现象是两者此消彼长：使模型少判人声，残留增加；使其多判人声，乐器被削去。下列各项单独使用时都没有达到发布条件；其中第 3、5、6、8 项的做法经调整和加权组合后成为 `nvs-p-v5` 的一部分（第 5.4 节），其结果仍受同一取舍制约：长音和高频的缺失明显减少，残留的能量随之增加。

1. 安静处加权的损失、干净伴奏与真实分轨。假设是训练所用伴奏本身含有残留，使模型学会保留残留。六组设置各训练 1000 步（5.1 s 窗口），原模型 uSDR 为 11.082、残留为 1.696。

   | 设置 | uSDR | 残留 |
   |---|---:|---:|
   | 只用 SDR 类损失 | 11.053 | 1.685 |
   | 加安静处损失 | 10.991 | 1.800 |
   | 加安静处损失，多出部分加重 3 倍 | 10.989 | 1.749 |
   | 再加干净伴奏 | 11.017 | 1.747 |
   | 再加真实分轨 | 11.056 | 1.843 |
   | 安静处损失 1 倍，加干净伴奏和真实分轨 | 11.143 | 1.937 |

   得分最高的一组残留也最高，没有一组更干净，该假设未得到支持。1000 步可能过短，故不能完全排除该假设。
2. 第一阶段微调。测试集 8 位 uSDR 升至 10.787，但误删由 1.63% 升至 2.31%，因此未发布；与原权重按任意比例混合都不能恢复。只加入静音惩罚后，验证曲的误删由 2.12% 降至 1.21%，仍高于 0.61% 的门槛，误删片段挖掘即由此而来。
3. 两个教师的融合标签与录音棚干声。假设是不同教师的错误各不相同，取平均可以相互抵消。融合教师在验证曲上为 13.36 dB，单个教师为 12.65 dB（这 14 首属于 MUSDB18 的训练部分，大型教师可能见过，分数偏高）。然而 `nvs-p-v4` 的 uSDR 只提高 0.011 到 0.027 dB，区间均跨过 0。权重混合的最好结果为 +0.049 dB [0.005, 0.094]，语言模型的盲听（第 9.6 节）未听出差别。在 14 首训练曲上，模型也只比起点高 0.222 dB，说明瓶颈不在于标签质量或数据量。
4. 直接惩罚伴奏缺损。在压缩幅度的频谱上计算误差，使安静处的缺损也有权重。缺失由 4.175 降至 2.843，残留由 1.580 升至 1.806。按能量计算，实际补回的乐器成分只有 0.02 到 0.15 dB，指标的改善主要来自把漏判的人声计为“补回”。
5. 只惩罚塌陷的泛音。塌陷减少一半以上（钢琴类片段由 13.6% 降至 3.2%，吉他类由 31.4% 降至 11.4%），但多出的泛音增加（由 5.5% 升至 22.7%，由 9.1% 升至 29.6%），uSDR 降至 11.162，误删升至 1.01%，维护者与语言模型的听感判断均为更差。
6. 引入判别器的对抗训练。250 到 1000 Hz 的漏声比 `nvs-p-v4` 多 0.8 到 0.9 dB，整曲 uSDR 为 11.381，未通过验收条件。与微调起点混合后仍多 0.3 到 0.4 dB；维护者试听混合后的版本，判断其仍不够干净。
7. 只用轻伴奏素材训练专用权重。假设是轻伴奏与满编制需要不同的取舍。结果与通用训练几乎相同，仍是残留与缺失此消彼长，其他歌曲退步到 11.060 dB，误删 1.52%。
8. 只用大型教师明显更干净的片段训练。2000 个片段训练 750 步后，这些片段自身的误差改善约 0.6 dB，未见过的片段只改善 0.1 到 0.2 dB；uSDR 为 11.395，误删升至 3.03%，原因是训练材料中没有纯伴奏片段。

为区分“无法学会”与“学会但不能泛化”，另做了一次过拟合检查：只在 16 个固定片段上训练 600 步，误差由 −15.66 dB 降至 −21.18 dB，低于计算量约 10 倍的教师（−18.74 dB）。这表明网络结构能够表示干净的输出，困难在于泛化到未见过的歌曲。该检查只排除了一种解释，并未给出解决办法。

### 9.5 结构与推理技巧

| 尝试 | 结果 |
|---|---|
| 掩码由每两帧改为每帧计算，计算量增加 8.2% | 重新训练后 uSDR 11.366，误删 1.01%，没有改善 |
| 中间层减少时间池化，不重新训练 | 各档两音间隔下的变化不超过 0.1 dB；全部改为全速率时至多改善 0.3 dB。由于未按新帧率重新训练，只能说明结果不支持“时间池化是残留主因”的假设 |
| 双声道维纳滤波后处理 | 残留由 1.589 降至 1.468，uSDR 由 11.337 降至 10.194，14 首全部变差 |
| 错开半个窗口计算两遍取平均 | uSDR 11.479，14 首全部变好，计算量加倍，未采用 |
| 左右声道互换后取平均 | uSDR 11.393，计算量加倍，未采用 |
| 与标准模型混合 2% 到 20% | uSDR 11.334 到 11.076，变差 |
| 标准模型加长窗口 | 至多提高 0.08 dB |
| 独立的人声检测器，无人声时跳过 | 不漏掉任何有人声的窗口时，只能跳过 3.6% |
| 利用极致模型的中间特征提前结束 | 可跳过 5%，折合只节省约 3% 的计算 |
| 伴奏平滑后处理 | 较安全的参数下，115 段中仍有 6 段未通过预设检查；语言模型的 48 次盲听全部判为“相同” |
| NPU 空闲降频补丁 | 0.21 J 对 0.22 J，小于两轮之间的波动，不能认为省电 |
| CPU 的量化与打包改用矩阵单元 | 使用 SME2 的最初版本在 Mac 上每窗由 1257 ms 降至 1073 ms，输出相同，没有发布；改写为只用 SME1 的版本后，已随 `vocal-separation-v4` 发布，见第 5.8 节 |

其中几项的机理如下。

跳过无人声的窗口看似收益可观，因为测试集中约 25% 的窗口完全没有人声。但漏掉一个有人声的窗口会让用户听到数秒原唱，因此阈值必须非常保守。29 万参数的检测器在三个阈值下分别能跳过 13.3%、6.9% 和 3.6% 的窗口，同时漏掉 27、7 和 0 个有人声的窗口，只有最后一档可用。借用极致模型自身的中间特征能多跳过一些，但到判断点时已完成 43% 的计算，可节省的部分所剩无几。

维纳滤波将估计出的人声与伴奏视为两路高斯信号，重新分配每一格的能量。它确实降低了残留，但人声缺失由 4.373 dB 升至 6.332 dB，整体更差。

两种“计算两遍取平均”的方法都稳定改善结果，说明模型误差中有一部分具有随机性。以两倍能耗换取 0.14 dB 并不划算，因此未采用。

### 9.6 听感评测的局限

除第 8.6 节的一次单人盲听外，本文引用的盲听均由语言模型 GPT-6.3 Astra 完成，没有真人参与。两轮校准均未满足事先写定的条件。校准方法是将已知误差乘以不同倍数，检查平均分是否随误差增大而下降：

| 误差倍数 | 0.5 | 0.707 | 1 | 1.414 | 2 |
|---|---:|---:|---:|---:|---:|
| 第一轮平均分 | 95.0 | 89.5 | 76.4 | 77.4 | 71.1 |
| 第二轮平均分 | 92.0 | 87.4 | 77.8 | 78.3 | 72.6 |

误差放大到 1.414 倍时平均分没有下降。第二轮的 32 次会话中有 7 次未将隐藏参照评为最高，会话间标准差为 5.9 分。因此该评测能分辨误差相差一倍以上的情形，但不能为相近的模型排序。后来发现绝对自然度打分会把真实伴奏评为最低（79.2 分），据此得到的所有提升均已作废，此后改为先给出参照再作比较。

在专门挑选的困难片段上，两份未发布的权重共进行 48 次比较，“更干净”被选中 17 次。换到另一组不公开的歌曲，取新旧输出差别最大的 12 段，只用其中一份权重比较 24 次，“更干净”只被选中 3 次，另有 1 次选择现用版本。两组都没有得出“更饱满”的结论；在第一组的对照中，真实伴奏也只在 12 次中的 5 次被判为更饱满，未达到预设的 9 次，说明这一问法本身不够灵敏。在另一项比较中，计算量约为 10 倍的另一个教师模型在 24 次中也只有 5 次被判为更好。片段较少时，这种测试分辨不出小差别，“听不出差别”也不等于“没有差别”。

### 9.7 从 `nvs-p-v4` 到 `nvs-p-v5` 的负面结果

下列尝试没有进入 `nvs-p-v5`，编号对应公开的实验摘要。

| 编号 | 尝试 | 结果 |
|---|---|---|
| E39 | 只用干声与轻伴奏训练 | 仍是残留与缺失此消彼长 |
| E46 | 在新窗口上加入漏声惩罚 | 新窗口本身有益，验证 uSDR 由 11.522 升至 11.550 dB；惩罚使结果变差 |
| E47 | 惩罚“内容不对”而不是“电平不对” | uSDR 最高（11.588 dB），总误差最低，语言模型评分却低 2.9 分 |
| E48 | 将同样的训练延长一整夜 | 5 min 后停止：一段采样切片人声被完整留下，该片段评分由 88 降至 49，平均指标没有反映 |
| E49 | 直接教模型识别采样人声 | 合成器被当成人声，误删升至 2.02% |
| E50、E51 | 挖掘漏出的唱句再训练 | 学会了训练窗口，新歌没有改善。同一唱句是否漏出取决于窗口的起点，须在四种位置上测量 |
| E53、E54 | 真实歌曲由教师作答，训练全部层 | 漏出的唱句大幅减少，但教师的误删也被学会 |
| E56、E58 | 针对相撞泛音、针对可听误差的损失 | 前者使伴奏变薄，后者没有变化 |
| E61–E67 | 多种进一步减少发颤和残留的办法 | 均未通过训练前写定的条件 |
| E73 | 对长音的复数误差加损失 | 与步数相同的对照没有差别 |

E47 与第 8.6 节的盲听从两个方向说明了同一点：SDR 更高的版本可能更难听，明显更好听的版本 SDR 可能没有提高。E48 之后，每个候选模型都另外检查漏出的唱句，不再只看平均值。发颤的位置可以准确找到，但在计算量不变的条件下，所试的各种修正都没有学会；这是模型规模的限制还是训练方法的限制，目前无法判断。

## 10. 局限

评测方面的局限如下。

- 没有多人参与的听感评测，听感结论来自维护者本人和语言模型。唯一一次真人盲听只有一名听者和 12 首歌，比较的是 `nvs-p-v5` 的前身 `e60`；`nvs-p-v5` 本身没有做过盲听。
- `nvs-p-v5` 的每个阶段只训练过一次，第 8.6 节的区间不包括更换随机种子的波动。损失 $L_{dip}$ 依据语言模型的评分选定，没有经过真人验证。
- 电平指标不能区分“补回的乐器”与“填补空缺的残留人声”。
- 只在 MUSDB18-HQ 这一个带真实分轨的公开数据集上报告成绩。训练设置大多只运行了一个随机种子，0.06 dB 量级的差别不能视为可靠。
- 两个教师和上游模型的训练数据未公开，不能排除其见过测试曲；教师的错误也会进入训练目标。
- 发布页的极致模型成绩使用 4% 重叠，而应用的最低重叠为 6%，计算量略高；应用内的速度未单独测量。
- 本文采用的 51.5 GMAC/s 与发布清单的 50.7 GMAC/s 不一致（第 5.4 节）。

设备方面的局限如下。

- 只测量了两部旗舰手机。中端机只有天玑 8100 上标准模型的一份用户反馈（见第 7.1 节），没有测量数据。能耗每项只有两轮，没有长时间使用的发热数据。
- NPU 在一加 15 上无唤醒锁时 463 ms、持有唤醒锁时 572 ms 的差异原因未查明（第 8.4 节）。
- 天玑 NPU 没有在任何天玑手机上运行过，真实芯片是否支持全部运算、编译时间、速度、内存和耗电都未知（第 5.8 节）。
- 标准模型在 NPU 和 GPU 上只用一加 15 测过，能耗没有测量（第 5.8 节）。
- GPU 模式只在一加 15（骁龙 8 Elite Gen 5）上测量过，没有在骁龙 8 Gen 1 等较旧的芯片上运行过（第 5.8 节）。
- v73 和 v79 的 NPU 路径未在真机上核对，首次使用时由应用自行核对；小型注意力的新内核只在一加 15（v81）上核对过，其他芯片不启用。
- 手机系统可能让 NPU 长时间停在低频，应用无法解除；一加 15 重启后恢复正常，原因没有查清（第 5.8 节）。
- SME 加速包只在一加 15 上测试过，没有在具备 SME2 的手机上运行过。
- 网速较慢时，凑满 7.7 s 输入可能需要更长时间，未经实测。
- 换模型的实际耗时，以及 [#1039](https://github.com/cwuom/NeriPlayer/pull/1039) 之后只装 NPU 版时的下载、回退和删除流程，未在手机上测试。
- [#1052](https://github.com/cwuom/NeriPlayer/pull/1052) 的 ARM64 兼容运行库只在模拟器上验证过，未在不具备 LSE 的实体手机上测试；这类处理器上标准模型与极致模型的速度、能耗及能否达到实时均未测量。

用户可能遇到的失败情形如下。

- `nvs-p-v5` 在人声占主导处留下的能量比 `nvs-p-v4` 多，2 到 10 kHz 之间约多 3 dB。更在意人声是否去除干净、而不是伴奏是否饱满的用户，可能更适合 `nvs-p-v4`。
- 长音发颤有所减轻，没有消除。
- 经过采样和切片处理的人声，尤其是音色接近乐器时，可能完整地留在伴奏中。
- 极致模型在齿音期间会连同伴奏的高频一起削弱，镲片和沙锤会随歌词变暗。在 14 首验证曲上，5 到 14 kHz 的缺失为 9.82 dB，教师为 6.84 dB（`nvs-p-v1` 权重，7.7 s 窗口）。`nvs-p-v5` 明显减轻了这一现象，测试曲上人声高频下的高频损失由 6.26 dB 降至 2.42 dB，但没有消除。
- 伴奏很轻时残留最容易被听见。例如在人声比钢琴伴奏响 10 dB 以上的段落中，人声误差即使只有人声的百分之几，也可能与伴奏的弱音相当。
- 音色接近人声的独奏乐器仍可能被削去数秒。`nvs-p-v4` 减少了这类错误，但在测试曲上仍有 1.04%；`nvs-p-v5` 与之接近，为 0.98%（8 位权重，同条件下 `nvs-p-v4` 为 1.11%）。
- 说唱开头等大段人声偶尔会残留在伴奏中，见第 8.1 节的例子。
- 没有 SME 的手机以单线程运行极致模型时，每次开始播放或跳转后会先听到约 1 s 带人声的原曲。
- 跳转使窗口与缓存错位，之后的部分须重新计算。
- 采样率不是 44.1 kHz、48 kHz 或其 2 倍、4 倍的音频不做分离，多于两个声道的音频也不做分离。

## 11. 可复现性

| 内容 | 是否公开 | 位置 |
|---|---|---|
| 应用代码，包括 STFT、调度和缓存 | 是 | 本仓库 |
| 模型、运行库、校验值、NOTICE、FMA 曲目表 | 是 | [`vocal-separation-v3`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v3)、[`vocal-separation-v4`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4)、[`vocal-separation-v5`](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5) |
| ARM64 兼容运行库的构建脚本与指令检查脚本 | 是 | 兼容包内 |
| 训练、数据准备、评测、导出脚本，NPU 计算图与内核、SME 打包函数的源码 | 是，GPL-3.0 | [neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)，[doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511) |
| `nvs-p-v5` 的逐首结果、逐阶段测量、训练日志、曲目与片段清单、盲听选择 | 是 | 同上，`repro/` |
| 实验摘要 E1–E78 | 是 | 同上，`docs/experiments.md` |
| 原始实验日志、`nvs-p-v4` 及更早模型的逐首结果 | 否 | 正文以“实验日志”标注 |
| `e60` 的权重、盲听所用的歌曲 | 否 | 歌曲为听者个人所有，只公开选择结果 |
| MUSDB18-HQ、FMA 音频 | 由原作者提供 | 参考文献 [14]、[15] |

公开内容支持三个层次的复现。第一，无需 GPU 和音频，用存档中的原始结果重算第 8.6 节的统计量并重绘图形；本文的图即以 [`images/vocal/render.py`](./images/vocal/render.py) 由该存档重绘，中文版只替换了图中文字。第二，用 MUSDB18-HQ 重新测量模型，需要 CUDA GPU；发布页只提供手机格式的权重，用公开评测脚本测量 `nvs-p-v5` 须先训练出 PyTorch 检查点。第三，重新训练：数据备好后，在 RTX 5070 Ti 上约需 8 h，其中训练 5.5 h。

重新训练不会逐位一致，因为混合精度和多线程 GPU 计算不是确定性的。作为参考，`e60` 与 `e60c` 是后几个阶段在略有不同的数据上的两次训练，验证 uSDR 均值相差 0.005 dB。公开的训练代码经过整理，已在随机输入上与原始代码核对损失值一致，并对五个阶段做了 4 到 12 步的短训练比较；没有用整理后的代码完整重跑整套流程。误删片段清单 `pu_b` 由 `nvs-p-v4` 的一个中间检查点挖掘得到，无法精确重算，应直接使用公开的清单。

`nvs-p-v4` 第一阶段的命令系根据实验记录整理，随机种子和个别默认值未完整保留，重新训练不会逐位一致。参数表以及标为“计算值”“计算示例”的数字由结构和公式算出，不是测量结果。

流式、缓存和调度的 JVM 测试位于 [`karaoke/`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/karaoke) 目录下，各文件的检查内容见第 7.4 节。运行命令如下。

```bash
./gradlew :playback:runtime:testDebugUnitTest --tests '*karaoke*'
```

整理本文时未重新运行这些测试。

## 12. 版本历史

时间均为 UTC+8。

| 时间 | 事件 |
|---|---|
| 2026-12-17 03:41 | `vocal-separation-v1` 发布，含 `nvs-m-v1` |
| 2026-12-17 09:28 | `vocal-separation-v2` 发布，增加 `nvs-p-v1` |
| 2026-12-17 13:38 | [#973](https://github.com/cwuom/NeriPlayer/pull/973) 合并：卡拉 OK 模式 |
| 2026-12-17 19:31 | [#978](https://github.com/cwuom/NeriPlayer/pull/978) 合并：极致模型、48 kHz 布局、结果缓存 |
| 2026-12-18 02:19 | [#984](https://github.com/cwuom/NeriPlayer/pull/984) 合并：人声未就绪时保持用户设定的音量 |
| 2026-12-18 07:35 | `vocal-separation-v3` 发布，`nvs-p-v4` 取代 `nvs-p-v1`；约半小时后补充 NPU 文件 |
| 2026-12-18 08:01 | 可靠性修复合并：[#990](https://github.com/cwuom/NeriPlayer/pull/990)、[#995](https://github.com/cwuom/NeriPlayer/pull/995)、[#996](https://github.com/cwuom/NeriPlayer/pull/996)、[#997](https://github.com/cwuom/NeriPlayer/pull/997)、[#998](https://github.com/cwuom/NeriPlayer/pull/998)、[#999](https://github.com/cwuom/NeriPlayer/pull/999)、[#1000](https://github.com/cwuom/NeriPlayer/pull/1000)、[#1006](https://github.com/cwuom/NeriPlayer/pull/1006)、[#1007](https://github.com/cwuom/NeriPlayer/pull/1007)、[#1012](https://github.com/cwuom/NeriPlayer/pull/1012) |
| 2026-12-18 08:39 | [#1026](https://github.com/cwuom/NeriPlayer/pull/1026) 合并：即时换模型，下载地址改为 v3 |
| 2026-12-18 08:39 | [#1027](https://github.com/cwuom/NeriPlayer/pull/1027) 合并：NPU 推理 |
| 2026-12-18 08:39 | [#1025](https://github.com/cwuom/NeriPlayer/pull/1025) 合并：修复面板闪烁 |
| 2026-12-20 19:35 | [#1046](https://github.com/cwuom/NeriPlayer/issues/1046) 报告：开启卡拉 OK 一段时间后应用退出 |
| 2026-12-21 01:28 | [#1039](https://github.com/cwuom/NeriPlayer/pull/1039) 以 `569c649ed` 合并：CPU 版只在需要时下载，安装任一版本即可使用 |
| 2026-12-21 02:02 | `nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip` 加入 `vocal-separation-v3`，原有文件不变 |
| 2026-12-21 02:24 | [#1052](https://github.com/cwuom/NeriPlayer/pull/1052) 以 `3a1efb048` 合并：卡拉 OK 与歌词逐词对齐共用的 ARM64 兼容运行库，修复 #1046 |
| 2026-12-22 06:08 | `vocal-separation-v4` 发布，`nvs-p-v5` 取代 `nvs-p-v4`，权重改为 CC BY-NC-SA 4.0；同时发布 `nvs-npu-3` 与 SME 加速包 |
| 2026-12-22 | 训练、评测、导出和运行库代码公开（[neri-vocal-separation](https://github.com/cwuom/neri-vocal-separation)），版本 5.0.0 存档于 Zenodo |
| 2026-12-29 | 加入 GPU 模式和运行库 `nvs-gpu-1`，以及在一加 15 上的速度、内存、能耗和界面流畅度（#1322） |
| 2026-12-29 | 加入天玑 NPU 和运行库 `nvs-mtk-1`（#1327） |
| 2027-01-01 | 标准模型可使用 NPU、GPU 和天玑 NPU，运行库更新为 `nvs-npu-4`、`nvs-gpu-2`、`nvs-mtk-2`，随 `vocal-separation-v5` 提供 |

## 13. 参考文献

1. W.-T. Lu et al., “Music Source Separation with Band-Split RoPE Transformer,” 2023. [arXiv:2309.02612](https://arxiv.org/abs/2309.02612)
2. J. Su et al., “RoFormer: Enhanced Transformer with Rotary Position Embedding,” 2021. [arXiv:2104.09864](https://arxiv.org/abs/2104.09864)
3. J.-C. Wang, W.-T. Lu, M. Won, “Mel-Band RoFormer for Music Source Separation,” 2023. [arXiv:2310.01809](https://arxiv.org/abs/2310.01809)
4. J.-C. Wang, W.-T. Lu, J. Chen, “Mel-RoFormer for Vocal Separation and Vocal Melody Transcription,” 2024. [arXiv:2409.04702](https://arxiv.org/abs/2409.04702)
5. W. Tong et al., “SCNet: Sparse Compression Network for Music Source Separation,” 2024. [arXiv:2401.13276](https://arxiv.org/abs/2401.13276)
6. J. Chen, S. Vekkot, P. Shukla, “Music Source Separation Based on a Lightweight Deep Learning Framework (DTTNet),” 2023. [arXiv:2309.08684](https://arxiv.org/abs/2309.08684)
7. Y.-N. Hung et al., “Moises-Light: Resource-efficient Band-split U-Net for Music Source Separation,” 2025. [arXiv:2510.06785](https://arxiv.org/abs/2510.06785)
8. S. Rouard, F. Massa, A. Défossez, “Hybrid Transformers for Music Source Separation,” 2022. [arXiv:2211.08553](https://arxiv.org/abs/2211.08553)
9. Aname-Tommy, Mel-Band RoFormer Duality. [模型页](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality)
10. musetric, mel-band-roformer-duality-student，修订 `c9d2c65a`。[模型页](https://huggingface.co/musetric/mel-band-roformer-duality-student)，[代码](https://github.com/musetric/lab)
11. G. Hinton, O. Vinyals, J. Dean, “Distilling the Knowledge in a Neural Network,” 2015. [arXiv:1503.02531](https://arxiv.org/abs/1503.02531)
12. J. Liu et al., “Muon is Scalable for LLM Training,” 2025. [arXiv:2502.16982](https://arxiv.org/abs/2502.16982)
13. M. Wortsman et al., “Model soups: averaging weights of multiple fine-tuned models improves accuracy without increasing inference time,” 2022. [arXiv:2203.05482](https://arxiv.org/abs/2203.05482)
14. M. Defferrard et al., “FMA: A Dataset For Music Analysis,” 2016. [arXiv:1612.01840](https://arxiv.org/abs/1612.01840)，[数据](https://github.com/mdeff/fma)
15. Z. Rafii et al., “MUSDB18-HQ: an uncompressed version of MUSDB18,” 2019. [doi:10.5281/zenodo.3338373](https://doi.org/10.5281/zenodo.3338373)
16. R. Solovyev et al., Music-Source-Separation-Training. [代码](https://github.com/ZFTurbo/Music-Source-Separation-Training)；另见 “Benchmarks and leaderboards for sound demixing tasks,” 2023. [arXiv:2305.07489](https://arxiv.org/abs/2305.07489)
17. [ExecuTorch](https://github.com/pytorch/executorch)、[XNNPACK](https://github.com/google/XNNPACK)、[llama.cpp](https://github.com/ggml-org/llama.cpp)；ExecuTorch 上游修复 [pytorch/executorch#25302](https://github.com/pytorch/executorch/pull/25302)
18. Y. Zhang et al. GTSinger: A Global Multi-Technique Singing Corpus with Realistic Music Scores for All Singing Tasks. NeurIPS 2024. [arXiv:2409.13832](https://arxiv.org/abs/2409.13832)
19. L. Zhang et al. M4Singer: A Multi-Style, Multi-Singer and Musical Score Provided Mandarin Singing Corpus. NeurIPS 2022.
20. BS-RoFormer ViperX 1297，随 [Ultimate Vocal Remover](https://github.com/Anjok07/ultimatevocalremovergui) 的模型清单分发，结构见文献 [1]。
21. cwuom, *Neri Vocal Separation: On-Device Separation of Vocals and Accompaniment*, 版本 5.0.0, Zenodo, 2026. [doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)，[代码](https://github.com/cwuom/neri-vocal-separation)
