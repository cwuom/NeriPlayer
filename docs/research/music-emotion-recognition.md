[English](./music-emotion-recognition_EN.md) | [中文](./music-emotion-recognition.md)

# 本机音乐情绪识别与高潮点检测

> **概要**　本文描述在手机本机完成的两项分析：歌曲的情绪构成与高潮点。两者共用一次解码和同一组逐格特征；情绪部分由手写的声学线索与一个 754 个参数的小网络各占一半得出效价与唤醒度，再以 1,390 条的中、日、英、韩四语词表修正，映射到 17 种可并存的情绪；高潮部分为候选段落打分，借助旋律复现找出各次重唱，通常标出约 3 处。以网易云标注为参照，65 首歌中有歌词时 60 首、无歌词时 55 首至少有一处标记与副歌重叠，但权重基本在同一批歌曲上拟合，且随机放置 3 处标记也有约三分之二至四分之三的概率发生重叠。情绪方面，仅约 26% 的歌曲首位情绪出现在平台标签中，尚不能证明明显高于随机水平。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.1，2026-12-29 |
| 首次实现 | 2026-12-16，提交 `5521c96dc`，[PR #971](https://github.com/cwuom/NeriPlayer/pull/971)，合并于 2026-12-16T23:47:35Z（合并提交 `768954b0d`） |
| 公开版本 | [NeriPlayer-29bc2168b.12181817](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-29bc2168b.12181817)（2026-12-18）包含本地第 4 版算法；[NeriPlayer-3a1efb048.12210310](https://github.com/cwuom/NeriPlayer/releases/tag/NeriPlayer-3a1efb048.12210310)（发布于 2026-12-20T20:36:55Z）包含本地第 6 版（[PR #1040](https://github.com/cwuom/NeriPlayer/pull/1040)） |
| 主要代码 | [`audio/analysis`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis)、[`model/insight`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/insight)、[`player/insight`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/insight)、[`platform/netease/insight`](../../modules/platform/src/main/java/moe/ouom/neriplayer/platform/netease/insight) |
| 作者 | `cwuom` |
| 本文对应的算法版本 | 本地第 7 版、网易云标签第 2 版。第 7 版只在情绪部分加入 4.7.2 的小网络，其余与 master `24621b0b3` 上的第 6 版相同 |

## 1. 摘要

本文描述 NeriPlayer 在手机本机完成的两项音频分析：一首歌曲的情绪构成，以及曲中的高潮点（high point），即副歌等听众最可能直接跳转收听的段落。两项分析共用一次解码与同一组逐格特征，都不上传音频。情绪部分由频谱、起音（onset）、节拍与大小三和弦等声学线索计算效价（valence）与唤醒度（arousal），与一个很小的神经网络的判断取平均，再以一份含 1,390 条词条的中、日、英、韩四语词表加以修正，最后按平面距离映射到 17 种可以并存的情绪。高潮部分对每个候选段落打分，借助旋律复现找出同一段落在曲中的各次重唱（rendition），再补充证据相近的段落，通常标出约 3 处。若能从网易云音乐取得平台标注，两份结果在读取时合并。

以网易云标注为参照，在 65 首副歌标注精确到毫秒的歌曲上，有歌词时 60 首、无歌词时 55 首至少有一处标记与标注重叠。这些权重基本是在同一批歌曲上拟合的，而且按第 7.1 节的模拟，随机放置 3 处标记也有约三分之二至四分之三的概率与标注发生重叠。情绪与平台标签的一致性明显更弱：65 首带情绪标签的歌曲中，44 首至少有一种本地情绪与标签相同，仅 17 首（约 26%）的首位情绪出现在标签之中。由于每首歌的标签数与标签分布没有保存，26% 是否明显高于随机水平无法确定；该对照只针对第 3 版，此后各版修改了算法而没有重做。

第 7 版加入小网络后，在 161 段带人工标注的科英布拉数据上，象限一致率由 50.3% 升至 57.1%，效价相关系数由 0.224 升至 0.366；在同样带人工标注的 1,743 段 DEAM 上则变差，象限一致率由 64.1% 降至 60.4%，效价相关系数由 0.662 降至 0.591（7.7）。因此这是一次取舍，而非各方面都更好。第 7 节讨论这些数字与随机水平的距离，第 9 节列出相应的局限。

### 1.1 沿用的方法与本项目的工作

本文沿用以下已有方法：效价与唤醒度平面 [1]；利用自相似矩阵与 chroma（把频谱按十二个音级折叠所得的向量）寻找重复段落 [2][3][4]；以左右两侧特征之差表示段落边界的新颖度（novelty）方法 [5]；基于频谱通量的 onset 检测 [6]；以自相关加对数高斯偏好估计速度 [12]；基于词表的情感分析及其否定处理 [14]；以及结合歌词与音频的情绪分类 [15]。响度所用的频率加权借鉴 ITU-R BS.1770 [7] 的 K 加权，但只做了近似。

本项目完成的部分包括：特征的具体组合与全部权重；小网络的输入设计与训练；四语词表及其否定规则；在音乐变化不足时拒绝给出情绪的判据；平台粗略标注的识别与合并规则；按收听时长汇总情绪的统计口径；以及可在手机上单线程流式运行的 Kotlin 实现。本项目没有进行系统的文献或专利检索，因此不对上述组合的新颖性作出判断。

## 2. 问题与约束

输入为一段完整音频，可能附带带时间轴的歌词和歌名。输出有两份，二者都允许缺席。

- 高潮：一个主高潮和若干次要高潮，每处包含起点、终点、最高点和置信度。
- 情绪：1 至 4 种情绪及其占比，占比之和为 1，另附可缺席的 BPM（每分钟拍数）。

播放器用高潮点在进度条上绘制隆起，点击后从该段开头播放；情绪用于进度条配色，并在统计页按收听时长汇总。这两种用途决定了误差的代价。高潮起点偏差两三秒时，用户从半句歌词处开始收听；情绪误判会使统计失真，但不影响播放。

实现受五项约束。第一，音频只在本机处理，输入限于本地文件或已完整缓存的歌曲，不为分析另行下载音频。第二，整首 PCM 不驻留内存，解码出的样本随到随处理：4 分钟 44.1 kHz 双声道浮点 PCM 约占 85 MB，而本文的逐格特征仅约 0.24 MB（计算见 4.3.5）。第三，歌词经常缺失，或只有平摊生成的伪时间轴，算法必须能够仅凭声音工作。第四，纯音、噪声、静音和提示音不应得到情绪。第五，分析与播放同时进行，因此只占用一个低优先级线程，并在省电模式下停止。

PR #971 将最初的实现描述为“基于规则的算法，没有模型，也没有新的原生代码”。第 7 版起情绪部分含一个小网络，但它只是 Kotlin 里的几次乘加，权重写在源码中，仍不需要模型文件和推理框架。

## 3. 相关工作

### 3.1 情绪的平面表示

Russell 的环形模型 [1] 以两根轴描述情感：效价表示愉悦程度，唤醒度表示激活程度。音乐情绪识别（music emotion recognition）的研究大致分为两类，一类在若干离散类别中分类，另一类直接回归两根轴上的数值。Eerola 与 Vuoskoski [11] 在同一批音乐片段上比较离散类别模型与维度模型，发现两者在效价和唤醒度上高度对应，而离散类别在情绪含混的片段上表现较差。Yang 等 [10] 较早将该问题表述为回归，报告唤醒度的 $R^2$ 为 58.3%，效价为 28.1%。效价比唤醒度更难估计，是该领域反复出现的结论。

本文先计算平面坐标，再按距离映射到具名情绪。这一做法能够同时给出几种相邻情绪，并使每一步都可检查；其不足在于各情绪在平面上的位置由人工指定。

DEAM [8] 是常用的公开数据集，含 1,802 段带二维标注的音乐，其中 1,744 段为 45 s 片段。该数据集也显示了参考标注本身的上限：论文表 2 中，逐时刻标注的 Cronbach α（衡量多位标注者一致程度的系数，1 为完全一致）在唤醒度上按年份为 0.28、0.31、0.66，在效价上为 0.28、0.20、0.51。MERGE [9] 提供音频、歌词与双模态三组带象限标注的数据，论文报告的最好成绩为双模态 F1 81.74%、仅用歌词 75.05%，均来自在该数据集上训练的有监督模型。

### 3.2 段落结构与高潮

基于 chroma 的音频缩略（thumbnailing）方法 [2] 和副歌检测方法 RefraiD [3] 都以重复作为副歌的首要线索。自相似矩阵 [4] 将一首歌的每个时刻与其他所有时刻两两比较，重复段落在矩阵中表现为平行于主对角线的线段。Foote 的新颖度方法 [5] 沿矩阵主对角线寻找段落分界。本文与这些方法的主要区别在于，旋律复现不参与“哪一段是副歌”的判定，只用于确定“该段落还在何处出现”，原因见 8.1。

### 3.3 速度估计与八度误差

八度误差（octave error）指估计速度恰为真值的两倍或一半。周期为 $T$ 的信号在 $2T$、 $4T$ 处同样自相似，仅凭自相关无法区分这些层级。Gouyon 等 [13] 比较多种速度估计算法时发现，若不要求命中特定的节拍层级，对速度恒定的音乐正确率可超过 80%，说明主要困难在于层级的选择。Ellis [12] 在对数时间轴上以高斯函数为自相关加权，中心为 120 BPM，宽度为 1.4 个八度，并提出把相邻两个节拍层级的值相加后再作选择。式 (8) 采用相同思路，但中心与宽度取值不同，并增加了一项对“每拍 onset 数”的偏好。

## 4. 方法

### 4.1 总流程

```mermaid
flowchart TD
    A[本地文件或完整缓存] --> B[解码为 PCM]
    B --> C[中置与侧向声道，降采样至 22.05 或 24 kHz]
    C --> D[逐格特征]
    L[歌词与标题] --> G
    L --> K
    D --> E[音乐变化检查]
    E -- 不足 --> X[不给出情绪]
    E -- 通过 --> F[整首歌的手写线索]
    E -- 通过 --> W[小网络逐段判断，再平均]
    F --> U[唤醒度、效价、BPM]
    W --> U
    U --> G[词表证据与分类]
    G --> M[本地情绪]
    D --> H[强度与新颖度曲线]
    D --> I[chroma 与旋律复现]
    H --> K[候选段落打分]
    I --> J[重唱搜索]
    K --> J
    J --> N[本地高潮点]
    P[网易云标注，可选] --> Q[读取时合并]
    M --> Q
    N --> Q
    Q --> R[进度条与听歌统计]
```

入口为 [`TrackInsightAnalyzer`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TrackInsightAnalyzer.kt)。特征少于 48 格（22.05 kHz 时约 17.8 s）或音频长于 900 s 时，两项分析都不执行，直接返回空结果。下限用于排除试听片段和提示音。上限的理由记录在代码注释中：更长的音频多为播客或串烧，而且自相似矩阵的内存随时长平方增长。

### 4.2 解码与降采样

#### 4.2.1 PCM 的获取

解封装使用与播放器相同的 Media3 解封装器。内置 FFmpeg 支持的编码由其解码，WAV 等本身即为 PCM 的格式直接读取，其余格式交给系统 `MediaCodec`。支持 8、16、24、32 位整数 PCM 和浮点 PCM。分析只取前两个声道，单声道输入时把左声道复制到右声道。两个声道折合为半和与半差：

$$m=\frac{L+R}{2},\qquad s=\frac{L-R}{2} \tag{1}$$

居中的人声、贝斯和底鼓主要落在中置分量 $m$，宽声场的和声与混响主要落在侧边分量 $s$。两者满足 $m^2+s^2=(L^2+R^2)/2$，因此两路功率之和等于左右声道的平均功率，不会因左右反相而相互抵消。后文的响度、频带和质心均使用这一功率和。

以下四种情况下放弃分析：解码时间戳超过 900 s；采样率在中途改变（时间轴会错位）；解码器未输出任何一帧；系统解码器在约 5 s 内没有任何进展。

#### 4.2.2 降采样的依据与实现

情绪与段落分析所用的信息都在 10 kHz 以下，而高解析度文件的采样率可达 192 kHz。先行降采样可将后续 FFT 的计算量降至原来的几分之一。规则为：只要减半后的采样率不低于 20 kHz，就继续减半。

| 输入采样率 | 减半次数 | 输出 | 一格时长 |
|---|---|---|---|
| 44.1、88.2、176.4 kHz | 1、2、3 | 22.05 kHz | 0.3715 s |
| 48、96、192 kHz | 1、2、3 | 24 kHz | 0.3413 s |
| 32 kHz | 0 | 32 kHz | 0.2560 s |

44.1 kHz 与 48 kHz 两族没有统一到同一采样率，所有频率映射都按实际输出采样率计算，由此避免了非整数倍的重采样。

若直接隔点抽取，高于新奈奎斯特频率的成分会折叠为原本不存在的低频成分，因此每次抽取前先进行低通滤波。最后一级采用 25 抽头的加窗 sinc 滤波器：

$$h[n]\propto\frac{\sin\left(2\pi\cdot0.22\thinspace(n-12)\right)}{\pi(n-12)}\left(0.42-0.5\cos\frac{2\pi n}{24}+0.08\cos\frac{4\pi n}{24}\right),\quad n=0,\dots,24 \tag{2}$$

括号内为 Blackman 窗，0.22 为截止频率与该级输入采样率之比， $n=12$ 处取极限值 0.44，系数最后归一化为和为 1。此前各级距折叠点较远，采用 11 抽头最大平坦半带滤波器，系数为 $\frac{1}{512}(3,0,-25,0,150,256,150,0,-25,0,3)$。除中心系数外每隔一个系数为零，每个输出只需 4 次乘法。

下表为根据上述系数计算的最后一级幅频响应，属计算值，未另行测量。

| 频率 | 输入 44.1 kHz | 输入 48 kHz |
|---|---|---|
| 6 kHz | −0.09 dB | −0.03 dB |
| 8 kHz | −1.52 dB | −0.74 dB |
| 9 kHz | −3.65 dB | −1.97 dB |
| 10 kHz | −7.29 dB | −4.21 dB |
| 新奈奎斯特频率（11.025 / 12 kHz） | −13.07 dB | −13.07 dB |
| 13 kHz | −33.28 dB | −20.60 dB |
| 16 kHz | −92.07 dB | −71.96 dB |

由此可见两项限度。其一，通带在 8 kHz 以上已开始衰减，最高频带和质心会被略微低估，且 44.1 kHz 来源的低估程度大于 48 kHz 来源。其二，紧邻新奈奎斯特频率处的混叠抑制只有十余分贝：44.1 kHz 输入中 12.05 kHz 的成分会以 −21.65 dB 折叠到 10 kHz。音乐在该频段的能量通常已经很低，以较短的滤波器换取速度在此可以接受，但该滤波器并不透明。首级半带滤波器在 88.2 kHz 和 96 kHz 输入时，对会折叠到 10 kHz 的镜像分别衰减 36.56 dB 和 40.55 dB。

滤波器在行缓冲中保留上一块末尾的 24（或 10）个样本，并记录抽取相位，因此无论输入如何分块，输出都逐位相同，`RealFftTest` 对此有断言。

### 4.3 帧、格与特征

#### 4.3.1 两种分析窗

音高与音色分析需要长窗，才能分辨相邻半音；onset 分析需要短窗，才能定位鼓点的时刻。因此同一路信号分别用两种窗各计算一次。

| 窗 | 点数与步长 | 22.05 kHz 时的时长与频点间隔 | 用途 |
|---|---|---|---|
| 长窗 | 4096，步长 2048 | 186 ms，5.38 Hz | 响度、频带、质心、音级、人声频段 |
| 短窗 | 1024，步长 512 | 46 ms，21.5 Hz，每秒 43.07 帧 | onset |

信号加 Hann 窗后做实数 FFT，功率按下式归一化：

$$P_k=\frac{2\thinspace\lvert X_k\rvert^2}{0.375\thinspace N^2}\quad(0\lt k\lt N/2) \tag{3}$$

其中 0.375 为 Hann 窗平方的均值，因子 2 计入负频率。归一化后，全部频点之和约等于该帧信号的均方值，满幅正弦约为 0.5。

每 4 个长帧合为一格（cell），22.05 kHz 时约 0.37 s。该长度足以分辨乐句，同时使 4 分钟的歌曲只有 645 格，自相似矩阵保持在每边几百格的规模。不足一格的尾部被丢弃。由于长帧相互重叠一半，第 $c$ 格实际覆盖样本 $8192c$ 至 $8192c+10240$，其窗中心比名义中心晚 1024 个样本（约 46 ms）；归入该格的 onset 再晚约 0.1 s。与长达数秒的段落相比，这些固定偏移可以忽略，代码没有进行补偿。

#### 4.3.2 逐格特征

| 特征 | 维数 | 计算方式 | 音乐含义 |
|---|---|---|---|
| 响度 | 1 | 加权功率（中置加侧边）的 $10\log_{10}$，4 帧平均，下限 −100 dB | 主观响度 |
| 频带 | 20 | 40 至 10,000 Hz 等比分段，各段功率以 dB 表示 | 各音区的占用情况 |
| 细分 chroma | 36 | 110 至 2,100 Hz 的局部谱峰，按功率的 1/4 次方累计到每半音 3 档，再除以格内最大值 | 和声与旋律所用的音 |
| 质心 | 1 | 幅度加权的平均频率（频谱质心，spectral centroid），单位 Hz | 音色明暗 |
| 中置占比 | 1 | 300 至 3,400 Hz 内中置能量占中置与侧边能量之和的比例；全曲侧边能量不超过中置的 $10^{-5}$ 时记为未知 | 人声通常居中 |
| 谐波占比 | 1 | 人声频段内，各谱峰及其左右相邻频点的能量之和除以该频段总能量 | 声音偏音高性还是偏噪声性 |

20 个频带的边界依次为 40、53、69、92、121、159、210、276、364、480、632、834、1,099、1,448、1,908、2,515、3,314、4,368、5,757、7,588、10,000 Hz，相邻边界之比为 $250^{1/20}\approx1.318$，约 0.4 个八度。最低 5 段（至约 159 Hz）用于计算低频占比。

细分 chroma 只累计谱峰，因为鼓和噪声的宽带能量会同时抬高所有音级。取 1/4 次方用于压缩强弱差异，使较轻的和声音也能留下痕迹。每半音分 3 档，用于应对现场录音或变调录音整体偏离 A=440 Hz 的情况，4.3.4 将用到这一点。

谐波占比存在一项需要说明的缺陷。对 4096 点白噪声计算 200 次，其均值为 0.92，范围 0.86 至 0.96；由五个正弦组成的和弦为 0.99。原因在于噪声谱中同样布满局部峰，而每个峰又连带计入左右两个频点。因此该特征的有效范围很窄：4.6 中 rough 线索以 0.91 为中心、0.06 为半径，与噪声的典型值只差 0.01。相邻谱峰共用一个频点时该点会被重复计入，因此该值理论上可略高于 1。代码注释将这一量的单位写作 dB，而实际存储的是比值，本文以代码为准。

响度的频率加权近似 K 加权：

$$w(f)=\frac{(f/38)^4}{1+(f/38)^4}\left(1+\frac{1.51}{1+(1500/f)^4}\right) \tag{4}$$

$f$ 的单位为 Hz， $w$ 作用于功率。第一个因子是 38 Hz 的二阶高通，去除听感上不明显却占有能量的超低频；第二个因子是高架滤波，高频端增益趋于 2.51 倍，即 4.0 dB。计算得 38 Hz 处为 −3.01 dB，1 kHz 处为 0.97 dB，10 kHz 处为 4.00 dB。该加权未按标准校准绝对电平，也没有门限，只用于同一首歌内部的比较。

#### 4.3.3 两条 onset 包络

onset 指音符开始的时刻，鼓击、拨弦和换字都会产生 onset。检测方法是把 60 至 9,000 Hz 的频谱分为 12 段，计算每段能量相对上一短帧的增量，只计增加，不计衰减。每首歌计算两条包络，分别用于不同环节。

高潮检测所用的包络对每段取 $\ln(1+10^6P)$，再对正向增量求均值。情绪与节拍所用的包络为

$$o_t=\frac{1}{12}\sum_{b=1}^{12}\max\left(0,\ \ln\frac{P_{b,t}+10^{-4}q_t}{P_{b,t-1}+10^{-4}q_t}\right),\qquad q_t=\max\left(q_{t-1}e^{-\Delta/2\thinspace\mathrm{s}},\ \max_b P_{b,t}\right) \tag{5}$$

其中 $P_{b,t}$ 为第 $b$ 段在第 $t$ 个短帧的功率， $\Delta$ 为短帧间隔， $q_t$ 为以 2 s 时间常数衰减的峰值，由 12 段共用。第一帧没有前一帧，取 0。

第二条包络在第 4 版加入，原因是第一条包络随音量变化。以某段功率从 $10^{-4}$ 升至 $8\times10^{-4}$ 为例，计算值如下。

| 整体功率增益 | 0 dB | −20 dB | −30 dB | −40 dB |
|---|---|---|---|---|
| $\ln(1+10^6P)$ 的增量 | 2.071 | 1.504 | 0.492 | 0.067 |
| 式 (5) 的增量（ $q=2\times10^{-3}$） | 2.078 | 2.078 | 2.078 | 2.078 |

当 $10^6P$ 远大于 1 时，加 1 可以忽略，两者几乎相同；信号变小后，这个 1 成为固定的噪声底，onset 随之被压平。式 (5) 的噪声底随曲内峰值同步变化，增益在分子与分母中相互抵消。

两条包络最后都减去左右各 21 帧（约 0.49 s）的局部均值，并把负值截为 0；首尾处只用现有的帧求均值。高潮检测仍使用第一条包络，因为其权重是在该包络上拟合的。

#### 4.3.4 折叠到 12 个音级

36 档细分 chroma 首先确定一次全曲的调音偏移：将档号按模 3 的余数分为三组分别求和，取和最大的一组作为各音级的中心档 $c_p=3p+\mathrm{offset}$，然后取

$$x_p=y_{c_p}+0.5\thinspace(y_{c_p-1}+y_{c_p+1}) \tag{6}$$

其中 $y$ 为 36 档 chroma，下标按 36 取模， $x$ 为 12 维音级向量。高潮检测还要从每格减去全曲平均音级向量的一半，再去均值并归一化为单位长度。代码注释给出的理由是：对于始终循环同一和弦进行的歌曲，可区分的信息来自旋律，直接比较会导致处处相似。情绪所用的大小三和弦线索使用未归一化的 $x$。

#### 4.3.5 存储与复杂度

每格存储 $1+20+36+1+1+1=60$ 个浮点数，加上两条 onset 包络各 16 个值，共 92 个，即 368 字节。按 22.05 kHz 计算，240 s 的歌曲有 645 格，约 0.24 MB；900 s 有 2,422 格，约 0.89 MB。工作缓冲在构造时一次性分配，逐帧处理不创建新对象。

#### 4.3.6 参数

| 参数 | 值 | 定义位置 | 说明 |
|---|---|---|---|
| 最低输出采样率 | 20 kHz | [PcmDecimator](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/PcmDecimator.kt) | |
| 末级抽头数、截止 | 25，0.22 | 同上 | 注释：需在保留频段边缘陡降 |
| 长窗、短窗、每格帧数 | 4096，1024，4 | [TrackFeatureExtractor](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TrackFeatureExtractor.kt) | 长窗用于音高与音色，短窗用于 onset；格长兼顾乐句分辨率与矩阵规模 |
| 音高范围、人声范围 | 110–2,100 Hz，300–3,400 Hz | 同上 | |
| 单声道判据 | 侧边不超过中置的 $10^{-5}$ | 同上 | |
| onset 频段数、局部均值半径 | 12，21 帧 | 同上 | |
| 峰值时间常数、噪声底比例 | 2 s， $10^{-4}$ | 同上 | 注释：使整体增益在比值中抵消 |

### 4.4 速度估计

#### 4.4.1 基本思路

节拍稳定的歌曲，其 onset 包络平移一拍后与自身重合，自相关在拍长处出现峰值。困难在于平移两拍、四拍同样会重合，因此需要额外线索来判定听者实际跟随的节拍层级。[`TempoEstimator`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TempoEstimator.kt) 使用三条线索：正确的拍长在半拍、一拍、两拍、四拍和八拍处都应自相似；速度多分布在 102 BPM 附近；一拍内通常有两到三个 onset。

#### 4.4.2 算法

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

$r$ 为去均值包络的归一化自相关：

$$r_\ell=\frac{\sum_{t=0}^{n-\ell-1}(o_t-\mu)(o_{t+\ell}-\mu)}{\sum_{t=0}^{n-1}(o_t-\mu)^2} \tag{7}$$

分子比分母少 $\ell$ 项，长滞后的值因此自然变小，形成对短拍长的轻微偏向。每个候选拍长的得分为

$$S(\ell)=\max\left(0,\ \hat r_{\lfloor\ell/2\rfloor}+r_{\ell}+\hat r_{2\ell}+\hat r_{4\ell}+\hat r_{8\ell}\right)\cdot e^{-\frac12\left(\frac{\log_2(B/102)}{0.8}\right)^2}\cdot e^{-\frac12\left(\frac{\log_2(d/2.2)}{0.9}\right)^2} \tag{8}$$

其中 $B=60R/\ell$ 为该拍长对应的 BPM； $d=60\thinspace d_1/B$ 为每拍 onset 数， $d_1$ 为每秒 onset 数； $\hat r$ 表示在前后 1、2、2、3 帧范围内取最大值（依次对应半拍、两拍、四拍、八拍）。设置容差的原因是拍长取整后再乘以倍数会偏离实际的峰。后两个因子分别为速度偏好与密度偏好，均按八度距离以高斯形式衰减。

半拍项用于排除附点节奏。附点节奏会在四分之三拍长处造成伪峰，该伪峰在一拍处与正确拍长相似，但其半拍位置落在没有音符的间隙中，相关值为负。

#### 4.4.3 整数拍长的量化误差

帧率为 43.07 Hz 时，120 BPM 的拍长为 21.53 帧，只能取 21 或 22，分别对应 123.05 和 117.45 BPM。对 $B=60R/\ell$ 求导可知，拍长相差 1 帧引起的速度误差约为

$$\lvert\Delta B\rvert\approx\frac{B^2}{60R} \tag{9}$$

该误差在 120 BPM 处约为 5.6，在 60 BPM 处约为 1.4，速度越快分辨率越粗。第 6 步用峰值及其左右两点拟合抛物线， $\delta=\frac{r_{\ell-1}-r_{\ell+1}}{2(r_{\ell-1}-2r_\ell+r_{\ell+1})}$，限制在 ±0.5 帧以内，以恢复拍长的小数部分。

#### 4.4.4 算例：均匀脉冲序列的半速误判

取 60 s、每拍一个等强脉冲的 120 BPM 序列，用按 Kotlin 规则移植的脚本计算。序列共有 119 个 onset，每秒 1.98 个。跳过第 3 步的捷径、直接计算式 (8) 的结果如下。

| 项 | $\ell=22$（117.45 BPM） | $\ell=43$（60.09 BPM） |
|---|---|---|
| 半拍 | −0.049 | 0.503 |
| 一拍 | 0.503 | 0.922 |
| 两拍、四拍、八拍 | 0.922，0.844，0.200 | 0.844，0.689，0.439 |
| 五项之和 | 2.420 | 3.397 |
| 速度偏好 | 0.968 | 0.634 |
| 每拍 onset 数 $d$ 与密度偏好 | 1.01，0.462 | 1.98，0.986 |
| $S$ | 1.083 | 2.124 |

60 BPM 以接近两倍的得分胜出，插值后为 60.07。三个因素共同造成这一结果：半拍位置恰好有脉冲；43 帧几乎等于整数个周期，而 21.5 帧被拆到两个整数拍长上，相关值只剩一半；每拍约两个 onset 恰好符合密度偏好。速度偏好支持 120 BPM，但不足以抵消前三项。

第 3 步的捷径正是针对这类信号加入的。对上述序列，它算得 $B=119.996$，且 $r_{22}=0.503\ge0.35$，于是直接采用该值。若把偶数位脉冲减弱到 0.45，奇偶强度差为总强度的 37%，超过 15% 的限值，捷径不再适用，完整搜索给出 60.07 BPM，与强弱交替时每两次击打计为一拍的听感一致。

#### 4.4.5 BPM 的输出条件与参数

只有清晰度 $c=r_{\ell^*}\ge0.08$ 且每秒 onset 数不少于 0.5 时才输出 BPM。不输出 BPM 时， $c$ 和 onset 密度仍进入 4.6 的公式。

| 参数 | 值 | 说明（均定义于 `TempoEstimator`） |
|---|---|---|
| 搜索范围 | 55–200 BPM | |
| 速度偏好的中心与宽度 | 102 BPM，0.8 个八度 | Ellis [12] 采用 120 BPM 与 1.4 或 0.9 个八度 |
| 每拍 onset 数的中心与宽度 | 2.2，0.9 个八度 | 注释：一拍内通常有两到三个 onset，明显偏少说明拍子被数快了一倍 |
| 捷径的速度上限 | 144 BPM | |
| 捷径的个数、间隔、强弱、清晰度门限 | 12，2 帧，0.15，0.35 | |

自相关需计算到 $8(\lfloor60R/55\rfloor+1)+3=379$ 帧，即 8.8 s。240 s 歌曲的包络有 1 万多帧，约需 390 万次乘加；每算完一个滞后就检查一次是否需要中止。

### 4.5 情绪的拒判条件

第 3 版对任何输入都输出情绪。PR #992 以 50 个持续纯音测试，得到 50 个情绪结果和 21 个 BPM。原因在于量化误差形成的微小周期经归一化自相关后呈现很强的规律性，而公式中的常数项总会落在某种情绪附近。因此 [`MoodCueReader`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/MoodCues.kt) 首先判断声音是否具有音乐性的变化，歌词和歌名都不能绕过这一判定。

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

第 2 步排除淡入淡出和长时间停顿，避免它们夸大 $D$。第 4 步的第一条规则针对宽频编配：编配饱满时质心可能十分稳定，但强弱仍有变化。第二条要求音色至少有 6% 的变化，持续纯音和稳态噪声在此被排除。第三条补足另一方面：代码注释指出，浮点相位误差会抬高高频噪声并使质心漂移，因此还要求存在可测的动态或 onset。

PR #992 报告了这些门限（1.06、0.3 dB 与 0.003）的效果：原有的 50 个纯音以及另外两种采样率下的 50 个纯音均不再产生结果。该判据的副作用是极为平稳的音乐（例如以持续低音为主的氛围音乐）可能得不到标签。

### 4.6 从特征到线索

各特征单位不同，不能直接相加。每个特征先减去中性值，再除以半径，并截断到 −1 至 1，得到表示偏向及其程度的线索。记 $\sigma(v,c,r)=\mathrm{clip}((v-c)/r,-1,1)$。

| 线索 | 定义 | 含义 |
|---|---|---|
| attack | $\sigma$（onset 包络第 90 百分位, 0.30, 0.30） | 重音的显著程度 |
| regularity | $\sigma(c, 0.25, 0.25)$ | 节拍的稳定程度 |
| speed | $\sigma(\mathrm{BPM}, 100, 45)\cdot\mathrm{clip}(c/0.25,0,1)$ | 快慢，节拍不清晰时减弱 |
| density | $\sigma$（每秒 onset 数, 4, 2） | 音符密度 |
| bright | $\sigma$（质心中位数, 1800 Hz, 1200 Hz） | 音色明暗 |
| rough | $\sigma$（0.91 − 谐波占比中位数, 0, 0.06） | 失真、气声与打击乐成分 |
| bass | $\sigma$（最低 5 段能量占比的均值, 0.30, 0.30） | 低频分量 |
| width | $\sigma(W, 9, 5)$ | 音区的占用宽度 |
| compression | $\sigma(6-D, 0, 6)$ | 动态起伏的小幅程度 |
| mode | $\sigma$（三和弦差, 0, 0.05） | 偏向大调或小调 |

质心、谐波占比、低频占比、 $W$ 与 $D$ 只在活跃格上统计；onset 包络的百分位和节拍使用全曲。整体音量改变时这些量均保持不变；质心还受采样率影响，见 9.2。

三和弦差的计算方法如下。对每格的 12 维向量 $x$，在 12 个根音 $p$ 上分别求大三和弦与小三和弦的支持度，各取最大值，二者之差再除以总量：

$$\mathrm{triad}=\frac{\max_p(x_p+x_{p+4}+x_{p+7})-\max_p(x_p+x_{p+3}+x_{p+7})}{\sum_p x_p} \tag{10}$$

下标按 12 取模，结果在活跃格上求平均。只有 C、E、G 三个音时，大三和弦占满总量，小三和弦至多凑齐两个音，差为 $1-2/3=0.333$。加入少量 D 与 A（C、D、E、G、A 依次为 1、0.15、0.8、0.9、0.2）后，差变为 0.230；把 E 换成降 E 则为 −0.262。A、C、E、G 四音等强时，Am 与 C 都能凑齐，差为 0。真实歌曲中这类重叠很多，逐格结果正负相抵，因此中性半径只取 0.05。该线索统计的是和弦类型的多寡，并不判定全曲的调性。

### 4.7 唤醒度与效价

唤醒度使用十条线索中除 mode 以外的九条：

$$A=0.47+0.15\thinspace bright+0.06(width+compression+rough)+0.04\thinspace bass+0.05(speed+density)+0.04\thinspace regularity+0.02\thinspace attack \tag{11}$$

效价先计算基础值 $T$，再加上节拍项并减去紧张项：

$$\begin{aligned}
T&=0.46+0.13\thinspace attack+0.09\thinspace width+0.06\thinspace compression+0.06\thinspace bright+0.10\thinspace mode\cr
K&=bright^+\cdot density^+\cdot\left(1-\max(attack,regularity,mode)^+\right)\cr
V&=0.5+0.90(T-0.5)+0.09\thinspace regularity\cdot\mathrm{clip}(c/0.08,0,1)-0.20K
\end{aligned} \tag{12}$$

上标 + 表示截去负值， $A$ 与 $V$ 最后都限制在 0 至 1 之间。

以下几处设计需要说明。speed 与 density 只进入唤醒度，代码注释说明此举是为了避免把激烈的小调歌曲推向欢快；在第 4 版中，speed 仍以 0.05 的权重进入效价。节拍项乘以 $\mathrm{clip}(c/0.08,0,1)$，因为节拍不可辨认时 regularity 为 −1，而缺少节拍并不意味着情绪低落。 $K$ 表示紧张：音色明亮、onset 密集，却缺少重音、稳定节拍或大调和声的支持；三者中最强的一项决定紧张项被抵消的程度。

把各线索推到端点，可得不受截断影响的取值范围： $A$ 为 $0.47\pm0.53$；不计紧张项时， $V$ 从 0.007 到 0.95。所有线索为 0 时， $A=0.47$， $V=0.464$，落在梦幻、思念、浪漫与治愈之间。所有权重均为人工设定的经验值，不表示标签概率。第 3 版的系数曾在带标签的歌曲上拟合，自第 4 版起改为人工设定（见 8.4）。

#### 4.7.1 算例：一首虚构的慢歌

以下特征值为虚构，仅用于演示计算过程：onset 包络第 90 百分位 0.24，清晰度 0.20，78 BPM，每秒 2.6 个 onset，质心中位数 1,350 Hz，谐波占比 0.925，低频占比 0.27， $W=7.5$， $D=8.4$ dB，三和弦差 −0.012。

| 线索 | 取值 | 对 $A$ 的贡献 | 对 $V$ 的贡献 |
|---|---|---|---|
| 常数 | | 0.4700 | 0.4640 |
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
| 紧张 $K$ | 0 | | 0 |
| 合计 | | 0.2862 | 0.3349 |

效价常数 0.464 由 $0.5+0.9\times(0.46-0.5)$ 得到，效价列已乘以 0.9。speed 一行为 $(78-100)/45\times0.20/0.25=-0.391$。4.9 沿用这组坐标继续计算，不计入下一节的小网络。

#### 4.7.2 小网络

手写线索有一个改权重也难以修正的缺点：明亮、饱满、鼓点强的歌总被推向快乐，暗淡、稀疏的歌总被推向低落（8.8）。原因在于各线索只能分别加减，而“响而愤怒”与“响而快乐”的差别在于若干线索的组合。第 7 版因此加入一个很小的网络 [`MoodNetwork`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/mood/MoodNetwork.kt），与手写线索并用。

网络的输入共 44 个数，全部由 4.3 已经算好的逐格特征得到，不需要另做 FFT。

| 输入 | 个数 | 说明 |
|---|---|---|
| 十二个音级的占比 | 12 | 从最强的音级开始数，因此这 12 个数与调无关 |
| 式 (11)、(12) 对这一段的结果 | 2 | 网络只需学习规则错在哪里 |
| $\mathrm{BPM}\cdot c$、 $c$、每秒 onset 数 | 3 | $c$ 为节拍清晰度 |
| onset 包络的第 90 百分位与平均值 | 2 | |
| 质心的中位数，第 90 与第 10 百分位之差 | 2 | |
| 谐波占比、 $D$、三和弦差 | 3 | 定义见 4.6 |
| 20 个频带的平均电平 | 20 | 减去各频带的总平均；比最响处低 70 dB 以上按低 70 dB 计 |

绝对响度不在其中。网络含 16 个隐藏节点和 2 个输出：

$$\begin{aligned}
h_j&=\tanh\Bigl(b_j+\sum_{i=1}^{44}w_{ji}x_i\Bigr),\quad j=1,\dots,16\cr
(V_n,A_n)&=d+Uh
\end{aligned} \tag{12a}$$

参数共 $44\times16+16+16\times2+2=754$ 个。训练样本都是约 30 s 的片段，因此应用也把一首歌去掉首尾静音后等分为约 30 s 的若干段，逐段计算，再对有结果的段取平均；某一段没有通过 4.5 的判据时跳过该段。最终坐标为两者各半：

$$V=\mathrm{clip}\left(\frac{V_r+\overline{V_n}}{2},0,1\right),\qquad A=\mathrm{clip}\left(\frac{A_r+\overline{A_n}}{2},0,1\right) \tag{12b}$$

$V_r$ 与 $A_r$ 为式 (11)、(12) 对整首歌的结果。是否给出情绪仍完全由整首歌的判据决定，BPM 也不受影响。取一半而不是全部交给网络，是因为网络单独使用时在 DEAM 上效价相关只有 0.429，混入一半规则后为 0.591；规则在没有见过的声音上较稳，可以限制网络出错的幅度。

**训练。** 样本取自 Free Music Archive [18] 中以 CC BY、CC BY-SA、CC0 或公有领域授权的歌曲，每首取约 30 s，共 1,663 段、约 1,100 位艺人，逐首署名见[训练歌曲表](./mood-training-data.csv)。每段先统一到 −20 LUFS，再由多模态模型 GPT-6.3 Astra 只凭听感给出 0 至 100 的效价与唤醒度，以及 1 至 3 种情绪；问题中写明愤怒、恐怖、压抑的激烈音乐也属于低效价。95 段在互不知情的情况下标了两次，两次的相关系数为效价 0.91、唤醒度 0.96，首位情绪相同的有 70 段。**这些标签是一个模型的判断，不是人的听测结论。**

直接在 1,663 段上训练小网络容易过拟合。做法是先训练两个较大的模型（支持向量回归与梯度提升树，取平均）作为老师，再在成对样本之间随机插值得到 24,000 个新输入，由老师给出答案，小网络学习老师答案的 70% 与原标签的 30%。所有 FMA 成绩都来自按艺人分组的五折交叉验证，同一位艺人不会同时出现在训练与测试中。DEAM 与科英布拉只用于检验，没有任何一段参与训练；二者都是非商业授权，由其训练的权重不适合放进 GPL 源码。

### 4.8 词表证据

#### 4.8.1 引入歌词的依据

声学线索能够较好地反映激活程度，却难以区分“平静的幸福”与“平静的悲伤”。歌词可以弥补这一点，但逐词计数容易出错：“不难过”包含“难过”，副歌中的一句可能重复十余次，英文单词 gladiator 中包含 glad。[`LyricMoodLexicon`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/LyricMoodLexicon.kt) 的规则即针对这些情形设计。

#### 4.8.2 词表构成

词表共 1,390 条，其中 1,098 条为按子串匹配的短语，292 条为按整词匹配的英文单词。下表按字符类型统计；纯汉字一列主要为简体与繁体中文，也包括少数中日通用的写法。

| 情绪 | 纯汉字 | 含假名 | 韩文 | 英文短语 | 英文单词 | 合计 |
|---|---|---|---|---|---|---|
| 欢快 | 48 | 9 | 7 | 0 | 19 | 83 |
| 动感 | 32 | 8 | 6 | 4 | 10 | 60 |
| 亢奋 | 27 | 5 | 4 | 2 | 11 | 49 |
| 激昂 | 56 | 7 | 4 | 4 | 13 | 84 |
| 自信 | 34 | 2 | 5 | 3 | 13 | 57 |
| 甜蜜 | 32 | 7 | 4 | 0 | 13 | 56 |
| 浪漫 | 51 | 11 | 7 | 7 | 11 | 87 |
| 治愈 | 45 | 11 | 6 | 9 | 17 | 88 |
| 放松 | 39 | 8 | 5 | 6 | 11 | 69 |
| 安静 | 33 | 6 | 5 | 0 | 17 | 61 |
| 梦幻 | 41 | 6 | 5 | 0 | 15 | 67 |
| 思念 | 62 | 8 | 8 | 4 | 11 | 93 |
| 孤独 | 44 | 11 | 4 | 6 | 8 | 73 |
| 伤感 | 76 | 13 | 6 | 0 | 24 | 119 |
| 心碎 | 52 | 6 | 3 | 9 | 10 | 80 |
| 忧郁 | 50 | 7 | 5 | 1 | 15 | 78 |
| 紧张 | 89 | 11 | 11 | 1 | 74 | 186 |
| 合计 | 811 | 136 | 95 | 56 | 292 | 1,390 |

简体与繁体各占一条，因此中文的实际概念数约为条目数的一半。日文与韩文条目少得多，覆盖率应当更低，但没有测量。用移植脚本把 1,098 条短语逐一作为单独一行输入，每条都恰好为自身所属情绪计一票，且不会同时命中其他词条。

#### 4.8.3 匹配与否定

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

上述规则有几项不易察觉的后果。标点会截断否定，因此“不开心，但今天很开心”仍计欢快一次。否定按奇偶计数，“不是不开心”恢复命中，“不得不微笑”亦然。撤销命中时不会为相反情绪记分，因为“不开心”的含义有多种可能。“不放弃”“没有人懂”“别难过”本身即为词条，否定词位于词条内部，不会撤销该词条；“别难过”归入治愈，其中的“难过”因前面的“别”被撤销，不会同时为伤感计票。“离别难过”中的“别”属于“离别”，“难过”照常计入伤感。韩语只识别独立成词的 안 与 못；사랑하지 않아 这类后置否定没有专门处理，只因词表收录的是 사랑해 等活用形才恰好没有命中。

日语“寂しくない、でも寂しい”中，第一次出现因否定词尾被撤销，第二次成立，结果计孤独一次。

#### 4.8.4 从命中到证据

某种情绪的总命中数为 $h$ 时，其证据为

$$e=1-e^{-h/3.2} \tag{13}$$

| $h$ | 1 | 2 | 3 | 4 | 6 | 8 | 10 |
|---|---|---|---|---|---|---|---|
| $e$ | 0.268 | 0.465 | 0.608 | 0.713 | 0.847 | 0.918 | 0.956 |

第一次命中的作用最大，此后逐渐饱和，长歌词不会单凭词数取胜。只有存在命中的情绪才有证据。

只有在不存在任何非空歌词行时才使用歌名。先去除成对括号内的注记（支持嵌套以及中英文括号，缺少右括号时保留原文），所得证据再乘以 0.5，即一次命中为 0.134。只要存在歌词，即使没有任何命中，歌名也不参与，以免歌名覆盖歌词中的否定。作词、作曲等署名行在进入词表匹配之前已被去除。

### 4.9 映射到 17 种情绪

#### 4.9.1 情绪坐标

每种情绪在平面上有一个固定坐标（效价, 唤醒度），定义于 [`TrackInsight.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/insight/TrackInsight.kt)。

| 情绪 | 坐标 | 情绪 | 坐标 | 情绪 | 坐标 |
|---|---|---|---|---|---|
| 欢快 | 0.80, 0.62 | 浪漫 | 0.60, 0.42 | 孤独 | 0.24, 0.26 |
| 动感 | 0.64, 0.78 | 治愈 | 0.60, 0.34 | 伤感 | 0.20, 0.34 |
| 亢奋 | 0.66, 0.90 | 放松 | 0.64, 0.28 | 心碎 | 0.20, 0.46 |
| 激昂 | 0.50, 0.80 | 安静 | 0.50, 0.14 | 忧郁 | 0.15, 0.26 |
| 自信 | 0.55, 0.70 | 梦幻 | 0.46, 0.32 | 紧张 | 0.22, 0.78 |
| 甜蜜 | 0.76, 0.46 | 思念 | 0.34, 0.36 | | |

这些坐标为人工指定。以 0.5 为界划分四个象限，高唤醒、低效价象限只有紧张一种情绪，低唤醒、低效价象限有 6 种（梦幻、思念、孤独、伤感、心碎、忧郁），激昂与安静恰好位于效价 0.5 的分界线上。距离最近的几对相距不足 0.1：治愈与放松 0.072，浪漫与治愈 0.080，孤独与伤感 0.089，孤独与忧郁 0.090，伤感与忧郁 0.094。坐标估计稍有偏差，首位情绪就会换为相邻情绪，这是首位情绪不稳定的原因之一。

#### 4.9.2 打分

歌词通过两种方式起作用。首先整体平移效价：

$$V'=V+0.44\cdot\frac{\sum_m (v_m-0.5)\thinspace e_m}{\max(1,\sum_m e_m)} \tag{14}$$

然后对每种情绪单独打分：

$$s_m=u_m\exp\left(-\frac12\left[\left(\frac{V'-v_m}{0.2}(1-e_m)\right)^2+\left(\frac{A-a_m}{0.2}\right)^2\right]\right) \tag{15}$$

其中 $(v_m,a_m)$ 为情绪 $m$ 的坐标， $e_m$ 为其证据，没有证据时取 0。有证据时 $u_m=1+3e_m$；没有证据时，浪漫与自信取 0.85，其余取 1。 $V'$ 在代入前截断到 0 至 1。

宽度 0.2 决定了距离的尺度：相差 0.2 时得分降至 0.61，相差 0.4 时降至 0.14。因子 $(1-e_m)$ 表示歌词证据越明确，越少依赖音色判断情绪的正负；唤醒度没有相应的放宽，因此少数伤感词汇不会使快歌被判为悲伤。分母 $\max(1,\sum e)$ 防止几种近义情绪的偏移相互叠加：即使五种低落情绪同时出现，效价的平移量最多仍为 $0.44\times0.35=0.154$。浪漫与自信的折扣在代码注释中的理由是：两者靠近中性区域，仅凭音色难以确认此类主题。

```text
# Section 4.9.2: MoodClassifier, selection of moods
sort the 17 moods by score s_m, descending; ties keep enum order (Happy first, Tense last)
keep the first 4, then drop every mood whose score is below 0.5 × the top score
share_m = s_m / (sum of kept scores)
```

不存在因距离所有情绪过远而弃权的情况，是否弃权只由 4.5 的判据决定。

#### 4.9.3 算例（续）

沿用 4.7.1 的 $V=0.3349$、 $A=0.2862$。无歌词时的得分如下。

| 情绪 | 思念 | 孤独 | 梦幻 | 伤感 | 忧郁 | 心碎 | 安静 |
|---|---|---|---|---|---|---|---|
| $s_m$ | 0.934 | 0.886 | 0.811 | 0.768 | 0.647 | 0.546 | 0.544 |

前 4 种均超过首位得分的一半，归一化后为思念 27.5%、孤独 26.1%、梦幻 23.8%、伤感 22.6%。忧郁同样超过一半，但排在第五，因数量上限被排除。四种情绪的占比几乎相等，表明仅凭声学线索只能确定一个区域。

再为其配上七行虚构歌词：“我很想念你”重复三遍，另有“眼泪落下来”“回忆里的那年”“我不再难过”“谢谢你的陪伴”。“想念”所在行重复三次，只计两次；“回忆”与“那年”位于同一行，计两次；“难过”被“不再”撤销。于是思念 $h=4$，伤感 1，治愈 1，对应证据为 0.7135、0.2684、0.2684。

$$V'=0.3349+0.44\times\frac{(0.34-0.5)\times0.7135+(0.20-0.5)\times0.2684+(0.60-0.5)\times0.2684}{1.2503}=0.2758 \tag{16}$$

| 情绪 | 效价项 $\frac{V'-v}{0.2}(1-e)$ | 唤醒度项 | $u$ | $s$ |
|---|---|---|---|---|
| 思念 | −0.092 | −0.369 | 3.140 | 2.921 |
| 伤感 | 0.277 | −0.269 | 1.805 | 1.675 |
| 孤独 | 0.179 | 0.131 | 1 | 0.976 |
| 治愈 | −1.186 | −0.269 | 1.805 | 0.862 |
| 忧郁 | 0.629 | 0.131 | 1 | 0.814 |

首位得分的一半为 1.461，只有思念与伤感保留，占比分别为 63.6% 与 36.4%。

#### 4.9.4 参数

| 参数 | 值 | 定义位置 | 说明 |
|---|---|---|---|
| 宽度 | 0.2 | [MoodClassifier](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/MoodClassifier.kt) | |
| 最多情绪数、保留比例 | 4，0.5 | 同上 | |
| 歌词增益、效价偏移 | 3，0.44 | 同上 | |
| 无佐证主题的折扣 | 0.85 | 同上 | 理由见 4.9.2 所引注释 |
| 饱和常数 | 3.2 | [LyricMoodLexicon](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/LyricMoodLexicon.kt) | |
| 修饰词上限 | 3 | 同上 | 使否定只作用于邻近词语 |
| 重复行、每行同一情绪的上限 | 2，2 | 同上 | 避免副歌中的一句决定整体情绪 |
| 歌名权重 | 0.5 | [TrackInsightAnalyzer](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/TrackInsightAnalyzer.kt) | 歌名只作弱证据 |

### 4.10 高潮点检测

#### 4.10.1 流程概述

检测分三步：先确定最像副歌的段落，再确定以该段落的哪一遍作为主高潮，最后补充证据相近的其他段落。短于 45 s 的歌曲、无法列出候选段落的歌曲，以及边界曲线处处为 0 的声音（代码注释所举的例子为静音和白噪声）不产生结论。实现位于 [`ChorusDetector`](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/ChorusDetector.kt) 及同目录文件。

#### 4.10.2 强度曲线

副歌通常更响、更饱满、更明亮，鼓点更密集，人声更突出。五个分量先按本曲内的分布缩放，使安静的民谣与高度压缩的电子音乐可以使用同一尺度：

$$z(x)=\mathrm{clip}\left(0.5+0.5\thinspace\frac{x-Q_{50}}{\max(Q_{85}-Q_{15},\ \mathrm{floor})},0,1\right) \tag{17}$$

其中 $Q_p$ 为曲内第 $p$ 百分位。下限 floor 防止几乎不变的分量把噪声放大到满幅。

| 分量 | 定义 | 权重 | floor |
|---|---|---|---|
| 响度 | 经式 (4) 加权后的 dB | 0.40 | 2.5 dB |
| 频带密度 | 各频带 $\mathrm{clip}(1-(\text{该带第 95 百分位}-\text{当前值})/24,0,1)$ 的均值 | 0.20 | 0.08 |
| onset | 格内 onset 包络（高潮用）的均值 | 0.14 | 0.02 |
| 质心 | Hz | 0.12 | 180 Hz |
| 人声显著度 | 谐波占比乘以中置占比；中置占比未知时只用谐波占比 | 0.14 | 0.05 |

加权和经滑动平均后得到强度 $E$，取值 0 至 1。平滑参数为 1.6 s，取整后为前后各 2 格、共 5 格，约 1.9 s。

#### 4.10.3 边界曲线

每格比较其左右各 6 s 的均值，差别大的位置可能是段落分界。该曲线即新颖度曲线（novelty curve）：

$$N_c\propto1.2\thinspace\Delta E+\frac{0.6}{6}\thinspace\Delta_{\mathrm{bands}}+0.5\thinspace\Delta_{\mathrm{chroma}} \tag{18}$$

$\Delta$ 为左右均值之差，频带（dB）与 12 维 chroma 取各维的均方根。结果除以全曲第 98 百分位并截断到 1。距有声范围两端不足约 2 s 的格记为 0，因为从静音进入声音无论多么突然都不构成段落边界。计算使用前缀和，每格的代价与窗长无关。

#### 4.10.4 候选段落

歌词具有真实时间轴时，候选段落的边界只取歌词行，长度为 11 至 62 s。代码注释指出，人工标注的高潮绝大多数从某一句歌词开始。终点一般取下一句的起点；若下一句与本句相隔超过 2.2 个典型行长，则同时尝试两个终点：本行起点之后 1.6 个行长处，以及包含少量尾奏、至多 9 s 处。

真实时间轴的判定条件是：行数为 8 至 500，且不是平摊生成的。播放器会把没有时间轴的歌词平摊到整首歌上，其识别方法为：至少 90% 的行间隔与中位间隔相差不超过 20 ms，且末行加一个间隔恰好落在全曲时长的 80% 至 120% 之间；间隔本身不超过 20 ms 时也视为平摊，这种情况由歌曲时长未知引起。平摊歌词只用于情绪分析。

没有可用歌词时，以 14、18、23、28、34、42、50 s 七种窗长滑动，步长为 2 格，窗长不超过全曲的一半。240 s 的歌曲共有 1,981 个候选。

#### 4.10.5 打分

$$\begin{aligned}
Q=\thinspace&16.5\thinspace lift+1.85\thinspace standing+5.2\thinspace bright+4.45\thinspace edge-1.85\thinspace straddle\cr
&-4.5\ln^2(len/28)-3.9\thinspace\mathrm{clip}\left(\frac{pos-0.6}{0.4},0,1\right)+lyric
\end{aligned} \tag{19}$$

| 项 | 定义 | 作用 |
|---|---|---|
| $lift$ | 开头 7 s 与之前 7 s 的强度差，限制在 0 至 0.5，再乘以 $\mathrm{clip}((standing-0.4)/0.3,0,1)$；从 0 s 开始的段落取 0 | 衡量段首强度的陡升 |
| $standing$ | 开头强度在全曲所有格中的排位，0 至 1 | 衡量陡升后达到的绝对高度 |
| $bright$ | 段内质心缩放值的均值 | 衡量音色是否变亮 |
| $edge$ | 终点前后 2 格内的最大边界值 | 衡量终点处是否存在段落转换 |
| $straddle$ | 段内（两端各留 5 s）边界值乘以强度上升幅度（上升 0.12 记满）的最大值 | 惩罚跨越“主歌尾加副歌头”的候选 |
| $len$ | 长度，单位 s | 以 28 s 为典型值，按对数距离扣分 |
| $pos$ | 起点在全曲中的相对位置 | 对过于靠后的候选扣分 |
| $lyric$ | 见下文 | 歌词结构的支持程度 |

$lift$ 乘以由 $standing$ 构成的门控，原因是从前奏进入主歌时编配同样会突然变满，但达到的只是中等水平。长度项换算为分数：14 s 扣 2.16，18 s 扣 0.88，42 s 扣 0.74，62 s 扣 2.84。

$lyric$ 由四部分相加：重唱块恰好从此处开始（起点相差小于 0.6 s）时最多 4.1 分，按块内行数除以 4 计；与重唱块的交并比（intersection over union，IoU）超过 0.3 后最多 1 分；唱到歌名的行每行 1.5 分，最多计 2 行；段落结束后的停顿最多 2 分，以典型行长为单位计。重唱块指连续两行以上、在曲中其他位置以相同顺序再次出现的歌词。两行歌词的字符二元组 Dice 系数（公共部分的两倍除以两者之和）不低于 0.72、且相距至少 12 s 时视为同一句。12 s 的要求用于排除同一段落内的叠句。

权重由 95 首带平台标注的歌曲拟合，拟合方法与目标函数没有公开记录。

#### 4.10.6 重唱检测

取最佳段落的前 15 s（段落结尾常有增减，最后一遍还可能被截断），在全曲范围内按滞后进行比对。两格之间的相似度为

$$g(i,i+\ell)=0.7\cdot\max_k\left[\mathrm{smooth}\left(\gamma_k\thinspace\langle x_i,\ \mathrm{rot}_k\thinspace x_{i+\ell}\rangle\right)-\kappa_k\right]+0.3\thinspace\langle t_i,t_{i+\ell}\rangle \tag{20}$$

其中 $x$ 为相邻格以 0.25、0.5、0.25 平滑后的 chroma， $t$ 为减去各频带中位数后归一化的频带形状。 $k$ 取 0、+1、+2、+3、−1 个半音，以容许最后一遍升调； $\gamma_k$ 依次为 1、0.94、0.94、0.9、0.9， $k\ne0$ 时再减去 $\kappa=0.08$。每种移调先沿滞后方向平滑约 25 格再取最大值，以防逐格切换移调拼凑出虚高的相似度。

每个滞后保存一条前缀和，因此任意片段与其平移副本的平均相似度只需一次减法即可求得。以 48 格的窗口在全部滞后上采样，得到背景均值 $\bar g$ 与标准差 $s_g$（下限 0.02），片段得分换算为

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

例如背景均值为 0.18、标准差为 0.16、片段相似度为 0.62 时， $z=2.75$，强度为 0.75。强度 0.3 对应 $z=1.76$。

三角形存储的元素数约为 $n^2/2$：240 s 约 0.84 MB，900 s 约 11.7 MB。计算量同样随时长平方增长，这是设置 900 s 上限的另一项理由。

#### 4.10.7 主高潮选择与补充标记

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

0.37 的理由记录在代码注释中：过于靠前的一遍往往只是预告，末尾的重唱又晚于听众心目中的高潮时刻，因此在证据相当时选取最接近全曲四成处的一遍。4 处的上限只约束补充段落；若副歌本身有 5 遍重唱，则全部保留，标记总数可达 5 处。

#### 4.10.8 算例

设一首无歌词的 240 s 虚构歌曲，六个候选的各分量为虚构值，得分由脚本计算。“强度差”为截断与门控之前的值。

| 候选 | 起点, 长度 (s) | 强度差 | standing | bright | edge | straddle | $Q$ | 扣除位置项后 |
|---|---|---|---|---|---|---|---|---|
| 主歌 | 24, 28 | 0.06 | 0.48 | 0.45 | 0.30 | 0.10 | 4.64 | 0.59 |
| 主歌尾加副歌头 | 45, 34 | 0.05 | 0.52 | 0.58 | 0.55 | 0.85 | 5.01 | 2.28 |
| 第一遍副歌 | 52, 28 | 0.22 | 0.82 | 0.72 | 0.80 | 0.10 | 12.27 | 9.97 |
| 第二遍副歌 | 124, 28 | 0.19 | 0.86 | 0.74 | 0.78 | 0.10 | 11.86 | 9.66 |
| 间奏独奏 | 152, 23 | 0.04 | 0.90 | 0.80 | 0.45 | 0.15 | 7.71 | 3.76 |
| 末遍副歌 | 196, 34 | 0.15 | 0.90 | 0.76 | 0.60 | 0.10 | 8.29 | 1.59 |

第一遍副歌的 12.27 分由 3.63（lift）、1.52（standing）、3.74（bright）、3.56（edge）与 −0.19（straddle）构成，长度恰为 28 s，不扣分。第二行的候选虽然也包含副歌，但内部存在一道强边界，被扣 1.57 分，且其开头并不突出。

主高潮在三遍副歌中选取。第一遍位于 0.217，扣 2.30；第二遍位于 0.517，扣 2.20；末遍位于 0.817，扣 6.70。第一遍以 9.97 对 9.66 胜出，差距仅 0.31 分，说明两遍证据接近时，主高潮落在哪一遍并不稳定。三遍副歌已占 3 个名额，其余候选均比最高分低 3 分以上，不再补充。仅在这六个候选上计算时置信度为 0.59，原因是第二遍副歌分走了较大份额。

#### 4.10.9 参数

| 参数 | 值 | 定义位置 | 说明 |
|---|---|---|---|
| 最短歌曲 | 45 s | [ChorusDetector](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/ChorusDetector.kt) | |
| 式 (19) 各权重 | 见式 (19) | 同上 | 由带标注的歌曲拟合 |
| 典型位置与位置代价 | 0.37，15 | 同上 | 见 4.10.7 |
| 补充段落的分差、上限 | 3，4 处 | 同上 | 注释：与其只押一处，不如全部标出，由听众选择 |
| 平滑、边界窗 | 1.6 s，6 s | [IntensityCurve](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/IntensityCurve.kt) | |
| 候选长度 | 11–62 s，网格七种 | [ChorusWindows](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/ChorusWindows.kt) | |
| 复现门限与跨度 | 1.1，2.2 | [RefrainMatrix](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/RefrainMatrix.kt) | |
| 同句 Dice 系数、间距 | 0.72，12 s | [LyricRefrain](../../modules/playback/logic/src/main/java/moe/ouom/neriplayer/core/player/audio/analysis/LyricRefrain.kt) | 间距用于排除叠句 |

### 4.11 与网易云标注的合并

两份结论各存一行，读取时由 [`InsightFusion`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/insight/InsightFusion.kt) 合成，因此切换来源无需重新分析。

#### 4.11.1 高潮

平台的副歌标注分为两类。一类精确到毫秒；另一类起止都是 500 ms 的整数倍，多为估计值。在对照过的 95 首歌曲中，后一类有 30 首，其中 17 首标在歌曲的前 15%；精确标注的 65 首中这一比例只有 2%。因此两类标注分别处理。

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

#### 4.11.2 情绪

网易云的标签把情绪、场景和曲风混合返回。[`NeteaseMoodTags`](../../modules/platform/src/main/java/moe/ouom/neriplayer/platform/netease/insight/NeteaseMoodTags.kt) 将 140 个标签按整项匹配对应到 17 种情绪，“KTV”“助眠”等标签不作换算，原样保留为标签。平台按相关度排序但不给出分数，因此第 $k$ 种情绪（从 0 开始计数，同义词只计一次）的权重取 $1/(1+0.35k)$ 后再归一化：两种时为 0.574 与 0.426，三种时为 0.429、0.318、0.253。

本地情绪只有在平面上与某种平台情绪的距离不超过 0.5 时才视为相容。设平台权重为 $p_m$，相容的本地权重为 $l_m$，其和为 $g\le1$，则

$$w_m=(1-0.35g)\thinspace p_m+0.35\thinspace l_m \tag{22}$$

取最大的 4 种后重新归一化。不相容部分的份额归还平台，而不分配给其余本地情绪，否则仅剩的一条弱线索会被放大到 35%。没有平台情绪时直接使用本地结果；用户将来源设为“本地分析”时优先级相反，存在本地情绪时不使用平台情绪。曲风标签与 BPM 各自取第一个有值的来源。

沿用前文的例子。假设平台给出“怀旧、KTV、欢快”，即思念 0.574、欢快 0.426。本地的思念与平台的思念距离为 0，伤感与思念相距 0.141，二者均相容， $g=1$，结果为思念 59.6%、欢快 27.7%、伤感 12.8%。再看一个存在冲突的例子：平台只有忧郁，本地为思念 0.4、伤感 0.3、动感 0.3。动感与忧郁相距 0.714，被排除， $g=0.7$，结果为忧郁 75.5%、思念 14.0%、伤感 10.5%。

17 种情绪两两组合共 136 对，其中 43 对相距超过 0.5，因此该条件主要排除“伤感对亢奋”这类明显对立的组合，对相邻区域基本不起作用。

### 4.12 播放统计中的汇总

一首歌的收听时长按其情绪占比分摊，因此各情绪的时长之和等于已识别歌曲的总收听时长，一首含 4 种情绪的歌不会被计 4 次：

$$L_m=\sum_{\text{歌曲 }i} t_i\thinspace w_{i,m},\qquad share_m=\frac{L_m}{\sum_{m'}L_{m'}} \tag{23}$$

其中 $t_i$ 为所选时段内第 $i$ 首歌的收听时长， $w_{i,m}$ 为合并后的占比。例如，上一节合并所得的歌曲收听 40 分钟，另一首伤感 70%、孤独 30% 的歌曲收听 20 分钟，则思念 23.8 分钟（39.7%）、伤感 19.1 分钟（31.9%）、欢快 11.1 分钟（18.4%）、孤独 6 分钟（10.0%），合计 60 分钟。

没有识别结果的歌曲不计入分母，界面另行显示已识别的歌曲数。占比不低于 1% 的情绪单独列出（PR #977），其余合并显示；若低于 1% 的只有一种，则仍以原名显示。展开某种情绪时，歌曲按分摊到该情绪的时长排序，最多列出 30 首。汇总在读取时计算，不另行存储。

### 4.13 运行方式、版本与隐私

#### 4.13.1 播放时的调度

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

省电模式会使解码与分析中途停止，之后从头重新开始。系统回收解码器不计为失败，下次播放时重试。分析在单个后台优先级线程上运行，同一时间只处理一首歌。

#### 4.13.2 充电时的后台任务

[`DownloadedInsightWorker`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/insight/DownloadedInsightWorker.kt) 每 12 小时运行一次，要求设备正在充电且电量不低，首次运行延后 15 分钟。每次运行至多 8 分钟，因为系统给单次后台任务的时间约为 10 分钟；未完成的部分按 1 分钟线性退避继续。该任务只读取已下载的文件和本机歌词，不访问网络。下载的文件与播放过的录音版本不同时，保留按实际播放音频算出的结论。

#### 4.13.3 存储与重新分析

结果存入本机数据库表 `track_insight`，主键为（歌曲, 来源）。

| 列 | 内容 |
|---|---|
| `chorus` | `起点,终点,最高点,置信度`，单位为毫秒与千分数，段间以分号分隔，主高潮在首位 |
| `moods` | `情绪,千分占比`，以分号分隔，读取时重新归一化 |
| `tags`，`bpm` | 曲风等标签；整数 BPM |
| `subject`，`audio_ms` | 平台曲目编号；结论对应的录音时长 |
| `revision`，`updated_at` | 算法或解析版本；写入时间 |

`chorus` 与 `moods` 为 NULL 表示尚未查询，空串表示已查询但没有结果。二者必须区分，否则无法给出情绪的歌曲在每次播放时都会被重新计算。无法识别的情绪名逐个跳过，因此旧版本读到新增情绪时不会使整行作废。情绪、标签和节拍随收听统计一起参与云同步（`SyncTrackStat.moods`），高潮位置只留在本机。合并时每个来源只保留一份，解析版本较新者优先，版本相同则按固定次序取舍，因此各设备最终得到同一结果。旧版本读到该字段时直接跳过；桌面版尚未读取该字段，独立进行识别。

| 已有记录 | 第 7 版的处理 |
|---|---|
| 第 3 至 6 版本地记录，录音时长相符 | 保留高潮，只重算情绪与 BPM |
| 更早的版本，或录音不符 | 重新分析；后台任务遇到不同录音时让位于播放时的结论 |
| 更高版本 | 不作改动，避免降级覆盖 |
| 平台第 1 版，其普通标签命中新词典 | 重新查询歌曲百科，高潮不重新查询 |
| 平台确认没有结果 | 14 天后重新查询 |

重新计算只在下次播放或充电时发生，在此之前界面显示旧结果。结论入库之后才到达的歌词也不会触发重新计算。

#### 4.13.4 隐私

| 来源设置 | 联网行为 |
|---|---|
| 网易云（默认） | 将歌曲编号发送至网易云的副歌接口 `/api/song/chorus` 与歌曲百科，需要核对版本时再查询歌曲时长。其他平台的歌曲只有在已匹配网易云曲目且时长相差不超过 1.5 s 时才采用平台结果 |
| 本地分析 | 不为识别发起任何网络请求，歌词也只使用本机已有的 |

两种设置下音频都不离开设备。高潮与情绪两个开关默认开启，可分别关闭；关闭的项目既不查询也不计算。

## 5. 数据

应用不附带任何语料或标注。源码中含有拟合得到的参数：高潮打分的权重，以及 4.7.2 小网络的 754 个参数。下列数据只用于开发与评估；除 FMA 按每首歌的授权筛选外，其余数据的授权条款未在本文中核实。

| 数据 | 用途 | 数量 |
|---|---|---|
| 带网易云副歌标注的歌曲（曲目未公开，音频不可再分发） | 拟合高潮权重 | 95 首，其中 65 首标注精确到毫秒，30 首为粗略标注 |
| 带网易云情绪标签的歌曲（与上一行的重合程度无记录） | 拟合第 3 版情绪系数，考察一致性 | 65 首用于对照 |
| DEAM [8] | 第 4 版线索的开发集与保留集 | 报告集 120 段，探索集 546 段，保留集 214 段 |
| DEAM 另一组选取 | 第 6 版 | 开发集 72 段，按曲目划分的保留集 43 首 |
| 科英布拉大学数据 [16] | 第 6 版开发 | 161 段 |
| 音频与歌词象限一致的配对 | 第 6 版开发 | 119 对，已排除与选词语料重叠者 |
| MERGE [9] 验证集 | 仅用歌词的象限比较 | 356 首 |
| FMA [18] | 训练第 7 版的小网络 | 1,663 段，标签由 GPT-6.3 Astra 听出；按授权只取 CC BY、CC BY-SA、CC0 与公有领域 |
| DEAM [8] | 检验第 7 版，不参与训练 | 1,743 段 |
| 科英布拉大学数据 [16] | 检验第 7 版，不参与训练 | 161 段 |
| ChineseLyrics、Spotify Million Song、Japanese Lyric、Kpop Lyric Datasets [17] | 词条筛选 | 过滤与去重后 115,983 条 |

网易云的副歌标注与情绪标签均由平台接口返回，平台没有说明其由人工标注还是由算法生成，也没有说明标注人数。本文将其作为参照，而非听测结论。每首歌的情绪标签数以及各标签的出现次数都没有保存，这限制了 7.2 可进行的分析。

## 6. 实验设置

所用指标的定义见下表。

| 指标 | 定义 |
|---|---|
| 至少一处命中 | 算法给出的任一处高潮与平台副歌标注重叠；PR 未写明重叠需达到何种程度 |
| 交并比（IoU） | 两段的重叠时长除以二者合并后的时长；交叉验证中不低于 0.3 视为找到 |
| 主高潮为同一遍 | 主高潮与标注落在同一次演唱上 |
| 皮尔逊相关系数 | 两组数值的线性一致程度，1 为完全一致，0 为无线性关系 |
| 平均绝对误差（MAE） | 预测值与标注值之差的绝对值的平均，坐标范围 0 至 1 |
| 象限一致 | 按情绪占比加权得到的坐标以 0.5 为界划为四个象限，与标注落在同一象限；该指标不能说明 17 种标签是否正确 |

高潮的交叉验证为十折，在 65 首精确标注的歌曲上进行：每次留出一折，用其余歌曲拟合权重。补充相近段落的步骤没有经过交叉验证。第 4 版的 214 段保留集与开发集在规范化歌手名和文件哈希上均不重复，以 44.1 kHz PCM16 解码，且不提供歌名、歌词与平台标签。第 6 版的 43 首只按曲目划分保留，部分歌手与早先实验重复。

耗时测量涉及三种环境：一部实体手机（PR #971，型号未记录）；API 37 ARM64 模拟器，2 个虚拟 CPU、4 GB 内存、96 MiB 堆（PR #1040）；桌面电脑上的 JVM，只测量线索读取（PR #1040）。

文中括注的 95% 区间为根据原始计数另行计算的 Wilson 区间，相关系数的区间采用 Fisher 变换。这些区间只反映抽样误差，不包括在同一批歌曲上拟合所带来的乐观偏差。

## 7. 结果

### 7.1 高潮点

以下数字来自第 3 版。此后第 4 至 6 版没有改动高潮算法，比较两版源码可以确认：负责打分、候选、强度、复现和歌词结构的文件没有差异。

| 65 首精确标注的歌曲 | 有歌词 | 无歌词 |
|---|---|---|
| 十折交叉验证，找到标注的副歌（交并比不低于 0.3） | 83% | 72% |
| 十折交叉验证，主高潮与标注为同一遍 | 54% | 42% |
| 同批歌曲，补充相近段落之前至少一处命中 | 85% | 77% |
| 同批歌曲，补充之后至少一处命中 | 92%（60 首） | 85%（55 首） |
| 同批歌曲，主高潮与标注为同一遍 | 38 首 | 28 首 |

后三行是在拟合权重所用的歌曲上得到的，在其他歌曲上应当更低。

平均每首歌标出约 3 处，标记越多越容易命中，因此需要随机参照。假设歌长 240 s，标注与标记均为 28 s，将标记随机放置且彼此基本不重叠，模拟 40,000 次得到下表。该参照为计算值，歌长与段长均为假设，没有使用那 65 首歌的真实长度。

| 随机放置 | 歌长 240 s | 歌长 210 s |
|---|---|---|
| 1 处，交并比超过 0.3 | 14% | 16% |
| 3 处，至少一处交并比超过 0.3 | 40% | 47% |
| 3 处，至少一处有任意重叠 | 66% | 74% |

据此比较，92% 明显高于 66% 至 74%，但远不如孤立看待时那样突出。交叉验证的 83% 更有说服力，它采用更严格的交并比条件，对应的随机水平视标记数而定，在 14% 至 47% 之间。主高潮为同一遍的 54% 约合 35 首，区间约为 42% 至 65%；无歌词时为 42%，区间约为 30% 至 54%。选择哪一遍作为主高潮，在很大程度上仍未解决；平台标注所选的那一遍也未必是唯一正确的答案。

### 7.2 情绪与平台标签

第 3 版在 65 首带情绪标签的歌曲上，有 44 首至少一种本地情绪与标签相同（68%，区间 56% 至 78%），有 17 首的首位本地情绪在标签之列（26%，区间 17% 至 38%）。换言之，约四分之三歌曲的首位情绪与平台标签不符。

26% 与随机水平的距离取决于每首歌的情绪标签数 $k$。若首位情绪在 17 种中均匀随机选取，命中率为 $k/17$；若随机给出 4 种不同情绪，至少命中一种的概率为 $1-\binom{17-k}{4}/\binom{17}{4}$。

| 每首标签数 $k$ | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| 首位随机命中率 | 5.9% | 11.8% | 17.6% | 23.5% | 29.4% |
| 折合 65 首中的首数 | 3.8 | 7.6 | 11.5 | 15.3 | 19.1 |
| 4 种情绪至少命中一种 | 23.5% | 42.6% | 57.9% | 70.0% | 79.2% |

平均标签数达到约 4.4 时，均匀随机选取即可得到 17 首。平均标签数没有记录，因此只能得出如下结论：标签少于 3 个时结果高于均匀随机，标签约为 4 个时二者没有差别。

更重要的参照是多数类基线，即始终给出最常见的标签。平台标签的分布没有记录，该基线无法计算。只要 65 首中有 17 首带有同一种情绪（例如伤感），一个常数答案就能与首位情绪的结果持平，现有材料不能排除这种可能。因此，26% 的首位一致率没有被证明明显高于随机水平。

另有两点要求更谨慎地解读这些数字。第 3 版代码注释写明情绪系数“由带情绪标签的真实歌曲拟合而来”，PR 也说明拟合与评估所用的基本是同一批歌曲，因此 17 首属于偏乐观的估计。第 4 版与第 6 版修改了公式，但没有重做这项对照，现行版本与平台标签的一致程度未知。

不一致可能有多种原因，现有资料无法加以区分：声学线索本身无法区分相邻情绪；情绪坐标为人工设定；平台标签可能更多反映歌词主题、歌手形象与听众印象；相邻标签（伤感、忧郁、孤独）本身可以互换。44 与 17 之间的差距支持其中一部分解释：所处区域常常正确，而排在首位的那一种往往不对。

### 7.3 第 4 版：相对线索（PR #993）

| 测量 | 改前 | 改后 |
|---|---|---|
| 120 段，降低 6 dB 后首位情绪改变的段数 | 35 | 0 |
| 120 段，降低 12 dB 后首位情绪改变的段数 | 51 | 0 |
| 214 段保留集，效价相关系数 | 0.512 | 0.710 |
| 214 段保留集，唤醒度相关系数 | 0.639 | 0.706 |

保留集中有 213 段得到情绪结果，相关系数按这些段成对计算。区间约为效价 0.64 至 0.77，唤醒度 0.63 至 0.77。

前两行是稳定性检查，表明算法不再随母带电平改变，但不能说明结果正确。后两行是本文最可靠的外部证据，因为其歌手与文件均与开发集分离。二者平方后约为 0.50，即坐标解释了标注约一半的方差。

效价相关系数提升到与唤醒度相当，应谨慎解读。式 (12) 与式 (11) 共用 bright、width、compression、attack 等线索，而 DEAM 论文指出 2013 年与 2014 年片段的效价标注与唤醒度标注高度相关。一个主要反映激活程度的效价估计，在这样的数据上同样可以得到不错的相关；本文所用片段属于哪些年份没有记录。由于没有报告控制唤醒度之后的偏相关，无法判断效价线索独立贡献了多少。

与文献只能作粗略对照。Yang 等 [10] 的 $R^2$ 为 58.3% 与 28.1%，所用数据不同。DEAM 论文表 6 中，2015 年各参赛方法的逐时刻唤醒度相关为 0.52 至 0.66，效价不超过 0.15；该评估针对曲内随时间的变化、使用整首歌曲和另一批音乐，与本文按片段求单一值的做法不属于同一任务。

### 7.4 第 6 版：词表与紧张线索（PR #1040）

表中“改前”指同一 PR 的上一构建，而非上一个正式版本。

| 测量 | 改前 | 改后 |
|---|---|---|
| 科英布拉 161 段，仅用声音，象限一致（开发集） | 73 | 79 |
| DEAM 72 段，仅用声音，象限一致（开发集） | 43 | 45 |
| DEAM 43 首，象限一致 | 29 | 29 |
| DEAM 43 首，加权效价 MAE | 0.1127 | 0.1078 |
| DEAM 43 首，加权唤醒度 MAE | 0.1052 | 0.1095 |
| DEAM 43 首，原始声学效价 MAE | 0.0990 | 0.0940 |
| 119 对，仅用声音，象限一致（开发集） | 57 | 63 |
| 119 对，声音加歌词，象限一致（开发集） | 80 | 82 |
| MERGE 356 首，仅用歌词，象限一致 | 125 | 167 |
| 5,894 首未参与选词的中文歌词，至少命中一条 | 4,754（647 条词） | 5,344（1,390 条词） |

科英布拉数据由 45% 升至 49%，DEAM 72 段由 60% 升至 63%，MERGE 由 35% 升至 47%。四个象限均匀随机选取的水平为 25%。这些子集的象限构成没有记录，多数类基线无法计算；MERGE 完整歌词集中最大的象限占 710/2,568，即 27.6%，可作为仅用歌词一行的大致参照。同一论文中经过训练的歌词模型最好可达 F1 75.05%，词表方法与之差距很大，其长处是不需要训练数据，并且能够指出起作用的词条。二者的数据划分与指标不完全相同，只能作量级上的比较。

119 对的结果表明歌词有效：仅用声音时为 63 对，加入歌词后为 82 对。不过这批数据本就是按声音与歌词象限一致挑选的，对歌词有利。

43 首保留集上的结果有升有降：效价误差下降，唤醒度误差上升，象限一致数不变。加权坐标的误差（0.1078）大于原始声学坐标（0.0940），原因是至多 4 种情绪的加权平均会把坐标拉向这些情绪的中心；映射到具名情绪需要付出这一精度代价。最后一行衡量的是覆盖率，而非准确率。

### 7.5 耗时与跨平台一致性

| 测量 | 结果 |
|---|---|
| 实体手机，每首歌分析一次的 CPU 时间（第 3 版） | 多数为 2 至 2.6 s |
| 模拟器，4 分钟合成信号，含特征提取、不含解码（第 6 版，两轮预热后的中位数） | 373 ms、806 ms |
| JVM，已有特征时读取声学线索，276 段的中位数 | 由 0.349 ms 变为 0.340 ms |
| 桌面版 Rust 移植，每首歌（桌面 PR #150，发布构建） | 0.2 至 0.4 s |
| 桌面版词表匹配，80 行 / 2,000 行混合语言歌词，Apple M5（桌面 PR #163） | 由 301 变为 67 µs / 由 7.69 变为 1.77 ms |

模拟器两轮测量相差一倍以上，PR 注明主机负载存在波动。功耗没有测量。词表匹配的加速来自按首字索引短语，每行只检查其中出现过的首字。

桌面版只移植了情绪部分，没有高潮点检测，两端的常数与公式一致。在相同的解码输入上，Kotlin 与 Rust 在 276 段纯音频和 131 组音频加歌词样本上的首位情绪与 BPM 全部一致，加权坐标的最大差异小于 0.000004，表明移植在相同输入下与原实现一致。两端的解码器不同，同一首歌在两台设备上的结果仍可能有细微差别。桌面版的在线歌曲须等整首缓存完成后才能分析，且没有充电时的后台任务。

### 7.6 自动化测试

分析器的 JVM 测试位于 [`src/test` 的 `analysis`](../../modules/playback/logic/src/test/java/moe/ouom/neriplayer/core/player/audio/analysis) 目录，共 81 项。测试使用由脚本合成的歌曲，其和弦、旋律、力度与鼓点均由参数给定，因此副歌的真实位置已知。

| 测试类 | 断言内容 |
|---|---|
| `TrackInsightAnalyzerTest`（26 项） | 重复出现的强段落成为主高潮，起点误差不超过 2.5 s；前奏进入主歌不被判为高潮；不再出现的响亮独奏输给副歌；有歌词时起点对齐到对应行，误差 0.05 s；纯音与噪声没有情绪和 BPM；增益降至 0.06 时排序与 BPM 不变，占比误差小于 0.001；慢速小调在无歌词时首位情绪落在低唤醒、低效价一侧；76、100、128 BPM 不发生加倍或减半；1 至 8 kHz 的采样率不越界；分析可在中途中止 |
| `TempoEstimatorTest`（7 项） | 72 至 140 BPM 的均匀脉冲误差不超过 1；120 BPM 强弱交替时输出 60；平坦、无效和过短的包络不输出速度 |
| `RealFftTest`（4 项） | FFT 与直接计算一致；低频保留，指定的高频被滤除；分块方式不影响结果 |
| `LyricEvidenceTest`、`LyricVocabularyTest`（12、13 项） | 四种语言的否定、双重否定、固定短语、引号与全角字符；重复行只计两次；歌词不能把快歌判为悲伤 |
| [`MoodNetworkTest`](../../modules/playback/logic/src/test/java/moe/ouom/neriplayer/core/player/audio/analysis/mood/MoodNetworkTest.kt)（8 项） | 四段真实录音的特征得到与训练脚本相同的输出；整体变响不改变结果，十二个音级的占比与调无关；测量数据有缺失时只用规则；分段长度约 30 s；静音没有结果；规则与网络各占一半 |
| `ChorusWindowsTest`、`LyricSheetTest`（6、6 项） | 候选段落落在歌词行上；平摊的歌词不被当作时间轴；叠句不被视为重唱 |

合并规则另有 15 项测试（`InsightFusionTest`）；播放调度、缓存版本与读写各有独立的测试类；另有一项仪器测试检查 MP4 封装中的 96 kHz FLAC 能否解码。

合成信号只能验证规则是否按设计执行，不能验证结果是否符合听感。没有自动化测试检查真实歌曲上的准确率，也没有测试移动端编码格式对特征的影响。

### 7.7 第 7 版：小网络

“改前”为第 6 版的手写线索，“改后”为应用实际采用的各半混合，均只用声音。区间为成对自助法（1,000 次重采样）得到的差值 95% 区间。

| 数据 | 指标 | 改前 | 改后 | 差值区间 |
|---|---|---|---|---|
| 科英布拉 161 段，人工标注 | 效价相关 | 0.224 | 0.366 | +0.082 至 +0.197 |
| | 唤醒度相关 | 0.855 | 0.888 | +0.019 至 +0.048 |
| | 象限一致 | 50.3% | 57.1% | +2.5 至 +12.4 |
| DEAM 1,743 段，人工标注 | 效价相关 | 0.662 | 0.591 | −0.088 至 −0.053 |
| | 唤醒度相关 | 0.693 | 0.706 | +0.003 至 +0.022 |
| | 象限一致 | 64.1% | 60.4% | −5.4 至 −2.0 |
| | 四象限各自一致率的平均 | 47.1% | 46.4% | −2.5 至 +1.1 |
| FMA 1,663 段，GPT 标注，交叉验证 | 效价相关 | 0.375 | 0.636 | +0.236 至 +0.288 |
| | 唤醒度相关 | 0.703 | 0.779 | +0.067 至 +0.086 |
| | 象限一致 | 52.8% | 60.6% | +5.8 至 +9.6 |

三份数据的结论并不一致，需要分别说明。

FMA 的提升最大，但标签来自训练所用的同一位标注者，只能说明网络学会了 GPT 的判断，不能单独作为更准的证据。

科英布拉由人标注，按四个象限选取片段，其中效价与唤醒度几乎无关（相关系数 −0.07）。这里的改善因此不能靠“激烈等于快乐”得到。改善主要来自高唤醒、低效价的 45 段：判对的比例由 18% 升至 31%。不过该数据在开发第 6 版规则时已经用过，规模也小。

DEAM 上效价变差是真实的损失。该数据中效价与唤醒度相关达 0.59，1,743 段里有 1,305 段落在“安静且低落”或“激烈且快乐”两个象限，跟随激活程度的规则恰好适合它；网络不再把安静的歌一概判为低落，“安静且低落”的一致率由 83% 降至 69%。第 4 版与第 6 版的线索还曾参照 DEAM 的一部分调整。

用户实际看到的是情绪名称，因此另外统计了映射到 17 种情绪之后的结果。“相距很远”指情绪坐标与标注相距超过 0.4，约等于从放松到孤独。

| 测量 | 改前 | 改后 |
|---|---|---|
| FMA，首位情绪在听感所选的情绪之中 | 37.5% | 43.0% |
| FMA，听感的首位情绪被列出 | 41.3% | 50.8% |
| FMA，至少一种情绪相同 | 71.0% | 79.7% |
| 科英布拉，首位情绪相距很远 | 37.9% | 32.3% |
| 科英布拉，所有给出的情绪都相距很远 | 11.2% | 8.1% |
| DEAM，首位情绪相距很远 | 2.8% | 4.3% |
| DEAM，所有给出的情绪都相距很远 | 0.8% | 0.7% |

作为参照，FMA 中最常见的听感情绪是动感，出现在 47.0% 的片段里；始终回答动感就能让第一行达到 47.0%，高于现在的 43.0%。首位情绪仍然不可靠，把给出的几种情绪作为整体看待更合适。

耗时方面，在已有特征时读取情绪由每首约 3.4 ms 变为约 6.2 ms（Apple M5 上的 JVM，四分钟的歌分为 8 段），增加的部分主要是逐段重新估计速度，网络本身的乘加不足 1 万次。特征提取没有改动，它在实体手机上需要数百毫秒至两秒多（7.5），因此总耗时的增加约为百分之一量级。Kotlin 与训练脚本在 1,668 段上的输出最大相差 $8.2\times10^{-7}$。

## 8. 负面结果与被放弃的做法

### 8.1 以重复程度判定副歌

经典做法把重复最多的段落视为副歌。代码注释记录的理由是主歌同样会复现：复现只能确定“该段落还在何处出现”，无法确定“该段落是否为副歌”，因此复现没有进入式 (19)，只用于寻找重唱。资料中没有保留加入该项时的对照数字，无法据此判断损失的大小。

### 8.2 只标一处

交叉验证中，主高潮与标注为同一遍的比例只有 54% 和 42%。代码注释提到，有的歌曲存在两处性格不同的高潮，有的歌曲主歌与副歌难分高下，只标一处常常落空，因此改为标出证据相近的多处。至少一处命中的比例由此从 85% 升至 92%（55 首至 60 首），无歌词时从 77% 升至 85%（50 首至 55 首）。标记数量增加本身就会抬高该指标，升幅中有多少来自判断、多少来自数量，没有分开测量。

### 8.3 直接采信平台标注

最初的实现直接以平台标注作为主高潮。30 首粗略标注中有 17 首落在歌曲的前 15%，绘制出的主高潮会停留在前奏或主歌。现在粗略标注需要本地结果印证。该识别规则也会误判：恰好落在整半秒上的精确标注会被视为粗略标注。若毫秒值均匀分布，起止两端同时为 500 的整数倍的概率只有 $1/500^2$，可以忽略。

### 8.4 以绝对响度作为线索

第 3 版的唤醒度为 $0.12+0.28\thinspace loud+0.36\thinspace bright+0.26\thinspace drive-0.15\thinspace consonant$，其中 loud 将加权响度的第 70 百分位从 −20 至 −6 dB 线性映射到 0 至 1。同一录音降低 6 dB 时，loud 减少 $6/14=0.43$，唤醒度下降 0.12；降低 12 dB 时唤醒度下降 0.24，足以跨越好几种情绪。旧的 onset 包络还会随音量降低而变平，连 BPM 也随之改变。120 段中分别有 35 段和 51 段的首位情绪发生变化，改用曲内相对量后均为 0。

旧效价为 $0.56+0.27\thinspace punch-0.29\thinspace swell$，最低只能到 0.27。忧郁的效价为 0.15，孤独为 0.24 且唤醒度相同，因此仅凭声音时孤独总比忧郁更近，忧郁永远不可能排在首位。

第 3 版的注释还记录：在当时那批歌曲中，大小调和速度快慢与情绪正负几乎不相关，因此没有进入公式。第 4 版重新加入了大小三和弦线索。支持这一改动的证据只有 7.3 的整体结果，没有逐条线索的消融实验。

### 8.5 对任意输入都输出情绪

第 3 版对 50 个持续纯音给出了 50 个情绪结果和 21 个 BPM。加入变化检查后，这 50 个纯音以及另外两种采样率下的 50 个纯音均不再产生结果。其副作用是极为平稳的音乐可能得不到标签；这类误拒在真实歌曲上的比例没有统计，在 DEAM 保留集中为 214 段中的 1 段。

### 8.6 逐词计数式歌词匹配

最初的词表不处理否定，“不难过”会被计为伤感；#991 加入了局部否定。#1040 又区分了“离别难过”与安慰语“别难过”。词表在 #1040 中从 226 条扩充到 1,390 条，中间版本为 647 条。在未参与选词的中文歌词中，至少命中一条的比例在 647 条时为 81%，扩充到 1,390 条后为 91%，其余 9% 仍没有任何词义证据。

### 8.7 默认每拍两个 onset 的假设

旧的速度估计把等距、无重音的 120 BPM 信号报告为 60 BPM，原因见 4.4.4。第 6 版先检查一音一拍的情形，三种四分钟合成信号共 60 次运行全部得到 120 BPM。276 段真实录音的 BPM 没有任何变化，说明如此均匀的信号在真实音乐中很少见，该修正只在受控信号上得到验证。真实歌曲上的八度误差率没有测量。

### 8.8 高唤醒度的负面歌曲

第 6 版在开发集上新增的 8 个象限一致样本全部属于这一类，但科英布拉数据中这类片段的 45 段中仍只有 6 段判对，占 13%；同一数据其余 116 段中判对 73 段，占 63%。

公式可以解释其中一部分原因。愤怒、激烈的音乐通常明亮、音区饱满、动态起伏小、鼓点强，而这些线索在式 (12) 中都会抬高效价。设一首虚构的重型音乐，onset 包络第 90 百分位 0.55，清晰度 0.18，150 BPM，每秒 6.5 个 onset，质心 3,000 Hz，谐波占比 0.85，低频占比 0.40， $W=14$， $D=2$ dB，三和弦差 −0.03。显著的鼓点使 attack 为 0.83，紧张项只剩 0.17， $V=0.62$，首位为亢奋，紧张排在第六。将鼓点减弱至 0.28、清晰度降至 0.12、其余不变时， $V$ 降至 0.33，首位才变为紧张。因此紧张线索只能捕捉缺少清晰重音的那一类音乐。此外，高唤醒、低效价象限中只有紧张一种情绪，不存在更近的落点。

第 7 版的小网络专门针对这一问题，科英布拉同一批 45 段中判对的比例由 18%（8 段）升至 31%（14 段），多数仍然判错。此处的起点与上文的 6 段不同，因为上文统计的是情绪加权坐标，这里是原始声学坐标。

### 8.9 系统解封装器

系统的 `MediaExtractor` 无法读取 MP4 封装中的 96 kHz FLAC，高解析度下载因此一直没有结果；此后改用 Media3 的解封装器，仓库中保留了一个这样的文件用于仪器测试。

## 9. 局限与有效性威胁

### 9.1 评估

- 高潮权重在 95 首歌曲上拟合，用于评估的 65 首是其中的一部分。交叉验证只覆盖打分步骤，没有独立的测试集。
- 参考标注来自平台，没有听测小组，也没有测量不同听众之间的一致程度。平台标签的来源和质量未知，标签分布没有保存，无法计算多数类基线。
- 首位情绪与平台标签一致的约 26%（65 首中的 17 首）没有被证明明显高于随机水平：每首歌的标签数与标签分布没有记录，标签约为 4 个时均匀随机选取即可达到同等水平，多数类基线也无法计算。该对照只针对第 3 版，而且在拟合系数所用的歌曲上进行；第 4 版与第 6 版修改了公式，没有重做该对照，现行版本与平台标签的一致程度未知。
- 17 个情绪坐标、线索权重和词表证据常数均为人工设定。象限一致率、相关系数与 MAE 都不能证明 17 种标签可靠。
- 第 6 版的多数提升出现在用于调整规则的开发集上。43 首保留集规模过小，且与早先实验存在歌手重叠。
- 没有按语种或曲风分组评估，也没有逐条线索的消融实验。
- 第 7 版的小网络由 GPT-6.3 Astra 的听感标签训练，会继承该模型的偏差。FMA 以独立音乐人和电子、摇滚、实验音乐为主，中文、日文、韩文流行歌曲很少，应用中最常见的曲风因此代表不足。它在 DEAM 上比规则差（7.7）。
- CPU 时间只在一部实体手机上测量过，功耗没有测量。PR #1040 记录第 6 版未在实体设备上测试，截至 2026-12-21 也没有其他实体设备上的测试记录。
- 开发过程使用了 AI 辅助：PR #971 声明使用 Claude Opus 5.5 开发、GPT-6.3 Astra 审阅，PR #991、#992、#993 与 #1040 声明使用 OpenAI Codex（GPT-6）。资料中没有母语者对词表条目进行系统审校的记录。

### 9.2 已知失效情形

- 鼓点很重的愤怒或压抑歌曲会偏向亢奋、动感，原因见 8.8。
- 三拍子与附点节奏：式 (8) 按二分层级求和，代码注释也说明其假定流行音乐几乎都是二分节拍。华尔兹类歌曲的速度容易落到错误的层级。
- 中途变速的歌曲只得到一个 BPM，清晰度也会偏低，进而压低 regularity。
- 副歌比前后段落更安静的歌曲： $lift$、 $standing$、 $bright$ 三项都对其不利，只能依靠歌词与边界；没有歌词时很可能找错。
- 副歌从全曲第 0 秒开始时， $lift$ 固定为 0。
- 32 kHz 录音不降采样，一格只有 0.256 s，以帧数定义的平滑与局部均值随之变短，质心可达的频率上限也更高，结果与其他采样率不完全可比。44.1 kHz 与 48 kHz 之间也存在小得多的同类差别。
- 解码器输出多声道时只取前两路。5.1 声道混音把人声置于中置声道时，人声可能完全没有进入分析。
- 词表基于表层匹配，不理解反讽、引述、叙事视角和跨行语义，“我曾经很快乐”仍计为欢快。
- 同一首歌升调或降调后，质心和频带随之移动，网络会把升调的版本听得稍亮一些，首位情绪可能改变。
- 频带电平以 −100 dB 为下限。录音比常见响度低很多时，最弱的频带先碰到下限，网络的结果会有少许偏移。
- 情绪是对整首歌的单一结论，不描述随时间的变化。先抑后扬的歌曲会落在中间区域，而该区域恰好是梦幻、思念和浪漫所在的位置。

## 10. 复现

全部算法、词表、测试和合成歌曲生成器均已公开，许可证为 GPL-3.0。测试的运行命令如下。

```bash
./gradlew :playback:logic:testDebugUnitTest --tests '*audio.analysis*'
./gradlew :model:testDebugUnitTest --tests '*InsightFusionTest*'
```

本文的算例只用到文中的公式和表格，可以手工验算，或用几十行脚本重算；4.8.2 的词表统计可以直接从源码数出。

未公开的部分包括：95 首歌曲的清单与音频、拟合脚本、公开数据集上的评估脚本及逐条输出。第 5 节所列公开数据集可从各自主页获取，但仅凭仓库无法逐字重现第 7 节的表格。桌面版实现见 [NeriPlayer-Desktop #150](https://github.com/cwuom/NeriPlayer-Desktop/pull/150) 与 [#163](https://github.com/cwuom/NeriPlayer-Desktop/pull/163)。

## 11. 版本历史

合并与发布时间均为 UTC。

| 日期 | 变更 | 来源 |
|---|---|---|
| 2026-12-16 | 首次提交；同日合并 PR #971，本地第 3 版，数据库升至第 25 版 | `5521c96dc`，#971 |
| 2026-12-17 | 播放统计列出所有占比不低于 1% 的情绪 | #977 |
| 2026-12-17 | 桌面版移植情绪部分 | 桌面 #150 |
| 2026-12-18 | 局部否定 | #991 |
| 2026-12-18 | 变化不足时不输出情绪与 BPM | #992 |
| 2026-12-18 | 改用曲内相对线索 | #993 |
| 2026-12-18 | 本地第 4 版，只重算情绪，保留高潮；随后修正缓存的录音时长 | #994，#1001 |
| 2026-12-18 | 正式版 NeriPlayer-29bc2168b.12181817，含本地第 4 版 | 发布页 |
| 2026-12-20 | 词表由 226 条扩充到 1,390 条，平台标签由 30 个扩充到 140 个，加入一音一拍检查与紧张线索，本地第 6 版；第 5 版只存在于该 PR 的开发过程中 | #1040，桌面 #163 |
| 2026-12-20 | 正式版 NeriPlayer-3a1efb048.12210310，含本地第 6 版 | 发布页 |
| 2026-12-21 | 本文 1.0 版，代码核对至 master `24621b0b3` | 本文 |
| 2026-12-29 | 情绪部分加入小网络，与规则各占一半，本地第 7 版；本文 1.1 版 | [#1313](https://github.com/cwuom/NeriPlayer/pull/1313) |

## 12. 参考文献

1. J. A. Russell. A circumplex model of affect. *Journal of Personality and Social Psychology*, 39(6), 1980. [doi:10.1037/h0077714](https://doi.org/10.1037/h0077714)
2. M. A. Bartsch, G. H. Wakefield. Audio thumbnailing of popular music using chroma-based representations. *IEEE Transactions on Multimedia*, 7(1), 2005. [doi:10.1109/TMM.2004.840597](https://doi.org/10.1109/TMM.2004.840597)
3. M. Goto. A chorus section detection method for musical audio signals and its application to a music listening station. *IEEE Transactions on Audio, Speech, and Language Processing*, 14(5), 1783–1794, 2006. [doi:10.1109/TSA.2005.863204](https://doi.org/10.1109/TSA.2005.863204)
4. J. Foote. Visualizing music and audio using self-similarity. *ACM Multimedia*, 1999. [doi:10.1145/319463.319472](https://doi.org/10.1145/319463.319472)
5. J. Foote. Automatic audio segmentation using a measure of audio novelty. *IEEE ICME*, 2000. [doi:10.1109/ICME.2000.869637](https://doi.org/10.1109/ICME.2000.869637)
6. J. P. Bello et al. A tutorial on onset detection in music signals. *IEEE Transactions on Speech and Audio Processing*, 13(5), 2005. [doi:10.1109/TSA.2005.851998](https://doi.org/10.1109/TSA.2005.851998)
7. ITU-R BS.1770-5. Algorithms to measure audio programme loudness and true-peak audio level, 2023. [itu.int](https://www.itu.int/rec/R-REC-BS.1770)
8. A. Aljanaki, Y.-H. Yang, M. Soleymani. Developing a benchmark for emotional analysis of music. *PLOS ONE*, 12(3), 2017. [doi:10.1371/journal.pone.0173392](https://doi.org/10.1371/journal.pone.0173392)，[DEAM 主页](https://cvml.unige.ch/databases/DEAM/)
9. P. L. Louro et al. MERGE: A bimodal audio-lyrics dataset for static music emotion recognition. [arXiv:2407.06060](https://arxiv.org/abs/2407.06060)，[Zenodo 13939205](https://zenodo.org/records/13939205)
10. Y.-H. Yang, Y.-C. Lin, Y.-F. Su, H. H. Chen. A regression approach to music emotion recognition. *IEEE Transactions on Audio, Speech, and Language Processing*, 16(2), 448–457, 2008. [doi:10.1109/TASL.2007.911513](https://doi.org/10.1109/TASL.2007.911513)
11. T. Eerola, J. K. Vuoskoski. A comparison of the discrete and dimensional models of emotion in music. *Psychology of Music*, 39(1), 18–49, 2011. [doi:10.1177/0305735610362821](https://doi.org/10.1177/0305735610362821)
12. D. P. W. Ellis. Beat tracking by dynamic programming. *Journal of New Music Research*, 36(1), 51–60, 2007. [doi:10.1080/09298210701653344](https://doi.org/10.1080/09298210701653344)
13. F. Gouyon et al. An experimental comparison of audio tempo induction algorithms. *IEEE Transactions on Audio, Speech, and Language Processing*, 14(5), 1832–1844, 2006. [doi:10.1109/TSA.2005.858509](https://doi.org/10.1109/TSA.2005.858509)
14. M. Taboada et al. Lexicon-based methods for sentiment analysis. *Computational Linguistics*, 37(2), 267–307, 2011. [doi:10.1162/COLI_a_00049](https://doi.org/10.1162/COLI_a_00049)
15. X. Hu, J. S. Downie. Improving mood classification in music digital libraries by combining lyrics and audio. *JCDL*, 159–168, 2010. [doi:10.1145/1816123.1816146](https://doi.org/10.1145/1816123.1816146)
16. 科英布拉大学 MIR 组数据下载页：[mir.dei.uc.pt](https://mir.dei.uc.pt/downloads.html)
17. 歌词语料：[ChineseLyrics](https://github.com/dengxiuqi/ChineseLyrics)、[Spotify Million Song](https://huggingface.co/datasets/sebastiandizon/spotify-million-song)、[Japanese Lyric](https://huggingface.co/datasets/skytnt/japanese-lyric)、[Kpop Lyric Datasets](https://github.com/EX3exp/Kpop-lyric-datasets)
18. M. Defferrard, K. Benzi, P. Vandergheynst, X. Bresson. FMA: A dataset for music analysis. *ISMIR*, 2017. [arXiv:1612.01840](https://arxiv.org/abs/1612.01840)
