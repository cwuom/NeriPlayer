[English](./synchronized-playback_EN.md) | [中文](./synchronized-playback.md)

# 多设备同步播放：局域网定时起播与在线一起听

> **概要**　本文描述两种多设备同步播放。局域网模式中，各设备以成对探针估计与房主之间的时钟偏移，房主在全部成员完成缓冲与输出预热后下发一个共同的未来时刻，各设备再依据 AudioTrack 硬件时间戳把第一帧安排在该时刻播出；校时与起播提前量移植自 BeatSync。在线模式只要求进度大致一致，客户端依据服务器时钟推算期望位置，以小幅变速或跳转修正偏差。截至 2026-12-21，现有证据只覆盖软件时间戳和同一台计算机上的回环网络，没有任何实际出声误差的测量，起播后也不做漂移校正；第 9.2 节给出声学测量方案。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.0，2026-12-21 |
| 对应代码 | master `24621b0b3`，局域网房间协议版本 9；静音成员的规则（3.3.4 节）为 2026-12-28 的更改 |
| 首次实现 | 在线一起听：2026-03-27，提交 [`fbf9674eb`](https://github.com/cwuom/NeriPlayer/commit/fbf9674eb)，[#85](https://github.com/cwuom/NeriPlayer/pull/85)（2026-04-02 合并）；局域网同步：2026-10-29，提交 `ec0ff660c`（合并时被压缩，不在 master 历史中），[#632](https://github.com/cwuom/NeriPlayer/pull/632)（2026-11-21 合并） |
| 公开版本 | 在线：`NeriPlayer-8a1b999.04022058`；局域网：`NeriPlayer-c8ecee1a.11221449`；现行的全员起播屏障首见于 `NeriPlayer-b8855dfd.12020034` |
| 主要代码 | [`modules/ltwlan`](../../modules/ltwlan/)，[`core/player/lan`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/)，[`modules/listentogether`](../../modules/listentogether/) |
| 作者 | Lollipop2233（#632，局域网同步的首个版本）；TheSmallHanCat（#85，在线一起听及其服务端）；cwuom（#359、#704、#781） |
| 外部算法来源 | [BeatSync](https://github.com/freeman-jiang/beatsync) 提交 `94c38ab`，MIT 许可 |

## 摘要

本文描述 NeriPlayer 的两种多设备同步播放功能。局域网模式面向处于同一空间的多台手机：各设备以成对探针估计自身与房主之间的时钟偏移（clock offset），房主在全部成员完成缓冲与输出预热之后下发一个共同的未来时刻，各设备再依据 AudioTrack 的硬件时间戳把第一帧音乐安排在该时刻播出。在线模式面向分处异地的听众，仅要求播放进度大致一致：客户端依据服务器时钟推算期望位置，并以小幅变速或跳转（seek）修正偏差。

校时公式、探针对过滤、最小往返时延（RTT）选取与起播提前量移植自 BeatSync；成对探针的思想来自 Huygens [1]，四时间戳公式与最小时延选取见于 NTP [2]。本项目的工作包括 Kotlin 移植、全员装载与输出就绪两级屏障（barrier）、基于静音预热（silent preroll）与硬件时间戳的首帧定位、不中断输出的手动补偿，以及边下载边转发的中继。本文未对同类产品做系统检索，因此不主张上述做法具有首创性。

截至 2026-12-21，尚无任何来源给出实际出声的同步误差，现有证据仅覆盖软件时间戳与回环网络两个层次。第 6.3 节对仓库中保存的回环数据做了再分析，得到校时算法在同一台计算机上的偏移误差，该结果同样不能代表两部手机之间的情形。现行版本在起播之后不做自动漂移（drift）校正。第 9.2 节给出一份可执行的声学测量方案。

## 1. 问题与约束

### 1.1 几十毫秒级偏差的感知影响

同一空间内的两台扬声器播放相同内容时，听者先后接收到两份相同的声音。到达时间差很小时，两份声音融合为一个声像，其方位偏向先到达的一侧；时间差增大后，后到的一份被感知为独立的回声。听觉研究将这组现象称为优先效应（precedence effect），融合与分离之间的界限随信号类型和听音条件而变化 [5]，因此不存在一个对所有音乐都适用的毫秒阈值。本项目亦未开展用于确定自身目标值的听感实验，提出该需求的 [#540](https://github.com/cwuom/NeriPlayer/issues/540) 仅要求“没有明显的回声/延迟”。

另有一个与软件无关的量需要一并考虑：按 343 m/s 计算，声音在空气中每传播 1 m 约需 2.9 ms。两台手机到听者的距离相差 2 m 时，即已产生约 6 ms 的到达时间差。

### 1.2 三个误差来源

使两台设备在同一时刻输出同一个采样，需要分别处理以下三个问题。

1. 时钟。各设备的单调时钟自各自开机起计时，起点互不相关，晶振速率也存在微小差异。速率差通常以 ppm 表示，1 ppm 即每秒相差 1 μs。
2. 输出时延。应用将 PCM 写入 AudioTrack 之后，数据仍需经过混音器、驱动与数模转换才到达扬声器。这段时间随机型、输出路由以及输出是否已在运行而变化。
3. 准备时间。各设备在地址解析、缓冲与解码上的耗时不同，较慢的设备可能错过约定时刻。

三者缺一不可。即使时钟完全对齐，若各手机从调用播放到实际出声的时延不同，结果仍不同步；若有一台设备在约定时刻尚未完成缓冲，前两项的精度也无从发挥。

### 1.3 两种模式的设计取舍

| 项目 | 局域网模式 | 在线模式 |
|---|---|---|
| 场景 | 同一空间，彼此能听到对方的扬声器 | 异地，通常听不到对方的扬声器 |
| 时间基准 | 房主手机的单调时钟 | 服务器时钟 |
| 音频来源 | 房主取流后转发给成员 | 各自从平台取流，控制者可分享直链 |
| 起播方式 | 全员就绪后约定一个共同时刻 | 收到状态即开始播放，随后追赶 |
| 播放中纠偏 | 不自动纠偏 | 变速或跳转 |
| 开始纠偏的误差 | 不适用 | 600 ms |
| 单台设备变慢的影响 | 整个房间停止并等待 | 仅影响该设备 |

在线模式经过公网，往返时延更大且更不稳定，因此其目标放宽为歌词与进度大致一致。两种模式的代码相互独立，同一台设备不能同时处于两种房间中。

## 2. 理论基础与来源划分

NTP [2] 以四个时间戳估计两台机器之间的时钟偏移，并指出时延最小的样本最为可信。Huygens [1] 以已知间隔发送成对探针：若接收端观测到的间隔与发送端不同，则说明途中至少有一个探针经历了排队，该对样本应当丢弃。BeatSync 是一个在浏览器中同步播放音乐的开源项目，它将这两点应用于 WebSocket 之上。

| 部分 | 来源 |
|---|---|
| 四时间戳偏移与往返公式 | NTP，经 BeatSync |
| 成对探针与 ±5 ms 间隔检查 | Huygens 的思想，参数来自 BeatSync |
| 16 个样本的窗口、最小 RTT 选取、25 ms 探针间隔、2.5 s 稳态周期 | BeatSync |
| 起播提前量 $\mathrm{clamp}(1.5\thinspace RTT + 200, 400, 3000)$ ms | BeatSync |
| 未校时阶段的重复间隔改为 25 ms | 本项目（BeatSync 为 50 ms） |
| 全员装载屏障、输出就绪屏障、代次检查 | 本项目 |
| 静音预热、时间戳窗口、首帧定位 | 本项目 |
| 手动补偿、渐进中继、房间队列 | 本项目 |

BeatSync 的原始源码、许可证与逐文件哈希保存在 [`tools_pub/beatsync-prototype/js/upstream`](../../tools_pub/beatsync-prototype/js/upstream/)，用于生成 Kotlin 移植的对照结果。

## 3. 局域网同步方法

下图给出一次完整起播的消息序列，后续各小节按此顺序展开。

```mermaid
sequenceDiagram
    participant H as 房主
    participant A as 成员 A
    participant B as 成员 B
    A->>H: 成对探针 t0
    H-->>A: t1, t2
    H->>A: LAN_HOLD，停止旧输出
    H->>B: LAN_HOLD，停止旧输出
    H->>A: 装载音源
    H->>B: 装载音源
    A-->>H: AUDIO_SOURCE_READY
    B-->>H: AUDIO_SOURCE_READY
    H->>A: LAN_ARM_PLAYBACK
    H->>B: LAN_ARM_PLAYBACK
    A-->>H: LAN_OUTPUT_READY
    B-->>H: LAN_OUTPUT_READY
    H->>A: SCHEDULED_ACTION，时刻 O
    H->>B: SCHEDULED_ACTION，时刻 O
    Note over A,B: 各自在 O 播出第一帧
```

房主手机同时运行服务端和一个普通成员，后者经本机回环连接加入房间。房主自身的播放因此与其他成员走完全相同的路径，无需另行实现。

### 3.1 时钟偏移估计

#### 3.1.1 偏移与往返时延公式

成员在本地时刻 $t_0$ 发出请求，房主在 $t_1$ 收到、在 $t_2$ 回复，成员在 $t_3$ 收到回复。 $t_0$、 $t_3$ 由成员时钟读取， $t_1$、 $t_2$ 由房主时钟读取，单位均为 ms。双方读取的都是系统启动以来的单调时钟 `elapsedRealtimeNanos`，用户修改系统时间不会影响该时钟。

设真实偏移为 $\theta$（房主时钟减成员时钟），去程耗时为 $u$，回程耗时为 $d$，二者均不小于 0，则

$$t_1 = t_0 + u + \theta,\qquad t_3 = t_2 + d - \theta$$

两式相加消去 $\theta$，得到网络往返时延；两式相减消去收发之间的公共部分，得到偏移的估计值：

$$RTT = (t_3 - t_0) - (t_2 - t_1) = u + d$$

$$\hat\theta = \frac{(t_1 - t_0) + (t_2 - t_3)}{2} = \theta + \frac{u - d}{2}$$

房主的处理时间 $t_2 - t_1$ 已从 RTT 中扣除，处理较慢本身不会直接转化为误差。

#### 3.1.2 误差分解

上式的最后一项即为估计误差：

$$\varepsilon = \hat\theta - \theta = \frac{u - d}{2},\qquad |\varepsilon| \le \frac{RTT}{2}$$

误差仅取决于去程与回程之差。仅凭四个时间戳无法分别求得 $u$ 与 $d$，因此该误差无法自检，可确定的只有上界 $RTT/2$。将每一程分解为最小时延与排队时延， $u = u_0 + q_u$， $d = d_0 + q_d$，可得两类性质不同的误差：

$$\varepsilon = \frac{u_0 - d_0}{2} + \frac{q_u - q_d}{2}$$

后一项随排队变化，而排队同时使 RTT 增大，故选取 RTT 较小的样本可以压低这一项：若某样本的 RTT 比链路最小值大 $x$，其排队误差至多为 $x/2$。前一项是固定的不对称，每个样本都包含它，选取与平均均无法消除。应用层时间戳的位置也计入这一项： $t_1$ 在 WebSocket 回调入口记录， $t_2$ 在编码回复之前记录， $t_3$ 在客户端回调中记录，三者均非网卡时间戳，线程调度、解码与发送缓冲造成的不对称都会转化为误差。

晶振速率差同样产生误差，但量级不同。设两台设备的速率差为 $\rho$。在单次往返内，它造成的误差约为 $\rho \cdot RTT$，在速率差 50 ppm、RTT 为 100 ms 时为 0.005 ms，可以忽略。影响较大的是样本老化：一个在 $a$ 毫秒之前测得的样本，到当前时刻已偏离 $\rho a$。窗口中最老的样本约在 37.5 s 之前测得（见 3.1.4 节），按 50 ppm 计算为 1.9 ms。50 ppm 为假设值，本项目未测量过手机之间的实际速率差。

两名成员之间的同步误差为二者误差之差 $\varepsilon_A - \varepsilon_B$。若二者到房主的路径不对称程度相近，误差可部分抵消；房主自身经回环连接，不存在无线链路的不对称，因此成员与房主之间不存在这种抵消。

#### 3.1.3 成对探针检查

单个样本无法判断自身是否经历了排队，因为链路的最小时延未知。连续发送两个探针可以提供额外信息。设发送间隔为 $\Delta_c$，房主观测到的接收间隔为 $\Delta_s$：

$$\Delta_s - \Delta_c = (u_2 - u_1) + \rho\thinspace\Delta_c$$

偏移 $\theta$ 在相减时消去，速率差项在 25 ms 间隔、50 ppm 时仅约 0.001 ms，剩余部分即为两个探针去程耗时之差。若两者均未排队，或排队时间恰好相同，差值接近 0；若只有其中一个遇到排队、重传或线程停顿，差值便会显现。本项目在 $|\Delta_s - \Delta_c| > 5$ ms 时丢弃整对样本。

该检查存在两个盲区，重新实现时需要了解。其一，它只检测去程，回程上的排队不会触发检查。其二，两个探针排队时间相近时无法被检出。这两种情况只能依靠随后的最小 RTT 选取来减轻影响。

25 ms 间隔的依据记录在 BeatSync 的源码注释中：间隔须足够大，以免两次很小的写入被合并进同一个 TCP 段。

#### 3.1.4 窗口与选取

估计器保留最近 16 个通过检查的样本，输出其中 RTT 最小者的偏移，同时报告窗口内 RTT 的平均值，供房主计算起播提前量。两个量用途不同：偏移需要最可信的样本，提前量则应反映通常的时延，因此前者取最小值，后者取平均值。

```text
on_response(group, index, t0, t1, t2, t3):
    if any field is missing or not finite, or t2 < t1:  return null
    rtt    = (t3 - t0) - (t2 - t1)
    offset = ((t1 - t0) + (t2 - t3)) / 2
    sample = (group, t0, t1, rtt, offset)

    if index == 0:
        pending = sample                  # replaces an unfinished first probe
        return null
    if index != 1 or pending == null:     return null
    if pending.group != group:            return null      # pending is kept
    first = pending;  pending = null

    if abs((sample.t1 - first.t1) - (sample.t0 - first.t0)) > 5:  return null
    best = first if first.rtt <= sample.rtt else sample
    if best.rtt < 0:                      return null

    window.push(best)                     # first in, first out, at most 16
    chosen = sample in window with the smallest rtt, the earlier one on a tie
    return (chosen.offset, mean(window.rtt), synced = window.size == 16)
```

实现见 [`LanNtpEstimator.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimator.kt)。窗口装满之前 `synced` 为假，此时成员既不报告装载就绪，也不把偏移交给音频引擎。每次更新扫描 16 个元素，内存占用固定。

发送节奏由会话层控制。未校时阶段，一对探针的两次发送相隔 25 ms，第二次发送后再等待 25 ms 发出下一对，因此填满 16 个样本最快约需 0.8 s。校时完成后每 2.5 s 发送一对，16 个样本跨越 15 个周期，即 37.5 s。这既是上文样本老化问题的来源，也意味着网络路径改变之后，旧的最小 RTT 样本至多还会被沿用这么长时间。断线重连会清空窗口并重新校时。

探针消息同时携带成员当前的平均 RTT 与补偿量，其回复也用于判断连接是否存活，因此协议中没有单独的心跳消息。

#### 3.1.5 算例

以下为脚本生成的计算示例，数字并非测量结果。设真实偏移为 5000 ms，房主处理耗时为 0.5 ms。

| 组 | 两个探针的去程（ms） | 两个探针的回程（ms） | $\Delta_c$ | $\Delta_s$ | 差 | 是否通过 | 入选 RTT | 入选偏移 | 误差 |
|---:|---|---|---:|---:|---:|---|---:|---:|---:|
| 0 | 4，4 | 4，4 | 25.2 | 25.2 | 0.0 | 是 | 8.0 | 5000.0 | 0.0 |
| 1 | 4，12 | 4，4 | 25.1 | 33.1 | 8.0 | 否 | 无 | 无 | 无 |
| 2 | 9，9.5 | 4，4.5 | 25.3 | 25.8 | 0.5 | 是 | 13.0 | 5002.5 | +2.5 |
| 3 | 3.6，3.5 | 3.4，7.0 | 25.0 | 24.9 | −0.1 | 是 | 7.0 | 5000.1 | +0.1 |
| 4 | 4，4 | 20，19 | 25.2 | 25.2 | 0.0 | 是 | 23.0 | 4992.5 | −7.5 |

以第 2 组的第一个探针为例，四个时间戳为 $t_0 = 1100.9$、 $t_1 = 6109.9$、 $t_2 = 6110.4$、 $t_3 = 1114.4$，于是

$$RTT = (1114.4 - 1100.9) - (6110.4 - 6109.9) = 13.0,\qquad \hat\theta = \frac{5009.0 + 4996.0}{2} = 5002.5$$

五组中第 1 组被丢弃，尽管其第一个探针完全正常，这是成对检查带来的样本损失。第 4 组的回程慢约 15 ms，间隔检查未能发现，误差达到 −7.5 ms。窗口中剩余四个样本，RTT 最小者为第 3 组，输出偏移 5000.1 ms，误差 0.1 ms；若改为对四个偏移取平均，结果为 4998.775 ms，误差 −1.225 ms。报告给房主的平均 RTT 为 12.75 ms。本例只有 4 个样本，实际运行时须积累 16 个样本才视为校时完成。

#### 3.1.6 参数与测试

| 参数 | 值 | 定义位置 | 来源与作用 |
|---|---|---|---|
| 探针间隔 | 25 ms | [`LanSessionManager.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/session/LanSessionManager.kt) | BeatSync；避免两次写入被合并（源码注释） |
| 间隔容差 | ±5 ms | [`LanNtpEstimator.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimator.kt) | BeatSync |
| 窗口 | 16 个 | 同上 | BeatSync |
| 未校时的组间等待 | 25 ms | `LanSessionManager.kt` | 本项目（BeatSync 为 50 ms） |
| 校时后的周期 | 2500 ms | 同上 | BeatSync |
| 在途探针上限 | 128 个 | 同上 | 本项目；限制内存 |
| 判定连接断开 | 15 s 无消息后再等 5 s | 同上 | 本项目 |

[`LanNtpEstimatorTest.kt`](../../modules/ltwlan/src/test/java/moe/ouom/neriplayer/lanltw/core/LanNtpEstimatorTest.kt) 以一段由上游代码生成的 95 行轨迹逐行比较偏移、RTT 与校时状态，容差为 $10^{-6}$；另以固定随机种子生成 2,048 对探针，每 256 对比较一次摘要，并在过程中反复重置估计器。测试还覆盖配对错误、负 RTT、字段缺失与平均值溢出。这些测试证明移植与上游行为一致，但不涉及真实无线网络下的误差。

### 3.2 房间建立与消息协议

#### 3.2.1 发现、加入与认证

房主创建房间时启动两个端口随机的服务：一个 WebSocket 服务承载控制消息，一个 HTTP 服务承载音频。随后通过 Android 的网络服务发现（NSD）广播 `_neriplayer._tcp.`，附带房间标识、名称与协议版本。成员的搜索页列出协议版本相同的房间；成员也可手动输入地址与端口加入，此时房间标识要到欢迎消息到达后才能确定。

成员连接后的第一条消息必须是 `HELLO`，包含协议版本与名称，5 s 内未完成即断开。协议版本不为 9 的设备会收到 `VERSION` 错误；缺少版本字段时按版本 2 解释，同样被拒绝。房间标识不符表明成员连到了一个已被替换的旧房间，服务端以专用关闭码通知该成员停止重连。房主身份由建房时生成的随机令牌确认，只有房主自身的回环连接持有该令牌。

加入房间无需口令。同一网络中能访问该端口的任何设备都可以加入，控制消息与音频均经由未加密的 WebSocket 与 HTTP 传输。成员加入后获得一个专属媒体令牌，获取音频时必须携带，成员离开后令牌立即失效。该设计以局域网内设备可信为前提，这一前提在公共 Wi-Fi 上不成立。

#### 3.2.2 消息

控制消息为 JSON 文本，每帧至多 64 KiB。所有消息共用同一结构，未使用的字段不发送，非有限数值会被拒绝。下表列出与同步相关的消息，定义见 [`LanModels.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/lan/LanModels.kt)。

| 消息 | 方向 | 主要字段 | 作用 |
|---|---|---|---|
| `HELLO` | 成员到房主 | `protocolVersion`，`roomId`，`name`，房主另带 `hostToken` | 加入 |
| `WELCOME` | 房主到成员 | `clientId`，`room`，`mediaPort`，`mediaToken` | 确认加入，附房间快照 |
| `NTP_REQUEST` | 成员到房主 | `t0`，`probeGroupId`，`probeGroupIndex`，`clientRTT`，`clientCompensationMs`，`clientNudgeMs` | 探针，附带本机时延 |
| `NTP_RESPONSE` | 房主到成员 | `t0`，`t1`，`t2`，组号与序号 | 探针回复 |
| `LAN_HOLD` | 房主到成员 | `revision` | 立即静音并取消旧计划 |
| `LAN_HOST_PLAY` | 服务端到房主 | `loadGeneration`，`track` | 请房主解析音源 |
| `LAN_STREAM_PUBLISHED` | 房主到服务端 | `loadGeneration`，`streamResource` | 音源已可读取 |
| `ROOM_EVENT` / `LOAD_AUDIO_SOURCE` | 房主到成员 | `track`，`trackTimeSeconds`，`loadGeneration`，`revision`，`streamResource` | 装载音源 |
| `AUDIO_SOURCE_READY` | 成员到房主 | `loadGeneration`，`mediaId` | 已缓冲且已校时 |
| `LAN_ARM_PLAYBACK` | 房主到成员 | `revision`，`loadGeneration`，`mediaId`，`scheduledAction` | 开始预热输出 |
| `LAN_OUTPUT_READY` | 成员到房主 | `revision`，`loadGeneration`，`mediaId`，补偿量 | 输出已稳定 |
| `SCHEDULED_ACTION` | 房主到成员 | `serverTimeToExecute`，`scheduledAction`，`revision`，`loadGeneration` | 共同时刻 |
| `LAN_PAUSED_STATE` | 房主到成员 | `track`，`trackTimeSeconds`，`revision`，`streamResource` | 载入当前曲目并停在该位置，不出声 |
| `LAN_LOAD_FAILED` | 成员到房主 | `revision`，`loadGeneration`，`mediaId`，`code` | 本机无法按计划起播 |
| `SYNC` | 成员到房主 | `intent`，`revision`，`mediaId`，`bufferedUntilSeconds` | 重新获取当前状态，或请求全员重新准备 |
| `PLAY`，`PAUSE` | 成员到房主 | `intent`，`track`，`trackTimeSeconds` | 播放控制，受权限约束 |
| `LAN_ERROR` | 房主到成员 | `code` | 失败原因 |
| `LIVENESS_PING`，`LIVENESS_PONG` | 双向 | 无 | 房主确认静默成员是否仍在线 |

队列编辑、音量、权限、封面与歌词另有专用消息，它们不参与时间同步，规则见[设计文档](../lan-synchronized-start-design.md)。

#### 3.2.3 服务端限制

| 限制 | 值 | 超出时 |
|---|---:|---|
| 房间成员 | 16 | 拒绝加入 |
| 同时存在的连接 | 20 | 关闭新连接 |
| 每条连接每秒消息数 | 100 | 断开 |
| 单帧大小 | 64 KiB | 断开 |
| 对端未能接收数据的时长 | 2 s | 断开，视为过慢 |
| 成员静默 | 60 s 后询问，再等 5 s | 移出房间 |
| 队列长度 | 2000 首 | 拒绝 |

静默检查需要处理一种容易遗漏的情形：若房主手机自身休眠了一段时间，醒来后所有成员看起来都已长时间静默。代码检测到两次检查之间相隔超过 5 s 时，会重新询问一次，而不会直接移出全部成员，见 [`LanPeerLiveness.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanPeerLiveness.kt)。

### 3.3 全员屏障与房主状态机

#### 3.3.1 两级屏障的设计依据

若房主在收到播放命令后立即约定时刻，较慢的成员在该时刻尚无数据可播。早期版本允许错过时刻的成员自行改期，再从对应位置追上，其结果是房间内的设备先后出声。现行规则为：只要有一台设备未就绪，所有设备均不出声。

准备过程分为两级，因为两者的失败原因与耗时各不相同。第一级针对音源，要求数据已缓冲到位且时钟已校准；第二级针对输出，要求 AudioTrack 已在运行且硬件时间戳已稳定。仅完成第一级的设备无法保证首帧准时，因为冷启动的输出需要多久才能出声是未知量。

首次播放、换曲、拖动、从暂停恢复、有成员加入正在播放的房间，以及播放中有设备缓冲不足，都会重新经过这两级屏障。

静音成员不在等待之列，即因来电或耳机断开而停止出声、且尚未恢复的手机。屏障防止的是各设备先后出声，静音成员不出声，等待它无助于同步，只会让其他人停止播放。具体规则见 3.3.4 节。房主自身的声音中断时，整个房间仍会暂停。

#### 3.3.2 状态与转移

```mermaid
stateDiagram-v2
    state "暂停（Paused）" as Paused
    state "解析音源（Resolving）" as Resolving
    state "装载（Loading）" as Loading
    state "输出预热（Arming）" as Arming
    state "播放（Playing）" as Playing
    [*] --> Paused
    Paused --> Resolving: 播放，无可复用音源
    Paused --> Loading: 播放或跳转，复用音源
    Resolving --> Loading: 音源已发布
    Resolving --> Paused: 45 s 超时、失败、暂停或有人离开
    Loading --> Arming: 全部音源就绪
    Loading --> Paused: 30 s 超时、失败、暂停或有人离开
    Loading --> Paused: 全部就绪，但请求仅为准备
    Arming --> Playing: 全部输出就绪，已下发时刻 O
    Arming --> Paused: 30 s 超时、失败、暂停或有人离开
    Playing --> Loading: 跳转、加入、数据不足、请求重新准备
    Playing --> Resolving: 切换曲目
    Playing --> Paused: 暂停、失败或有人离开
```

图中的 `Arming` 与 `Loading` 在代码中是同一个准备对象，以一个标志位区分。房主的主要逻辑如下，实现见 [`LanRoomEngine.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/core/LanRoomEngine.kt)。

```text
participants = every member whose silent flag is not set        # Section 3.3.4

request_source(track, position, wantPlay):
    revision += 1
    pending = {track, position, wantPlay, generation: revision, deadline: now + 45 s}
    broadcast LAN_HOLD(revision)            # stop every old output first
    send LAN_HOST_PLAY(generation) to host

on LAN_STREAM_PUBLISHED(generation, resource):
    if pending == null or generation != pending.generation:  ignore
    start_loading(resource)

start_loading(resource):
    prep = {..., ready: {}, outputReady: {}, armed: false, deadline: now + 30 s}
    send LOAD_AUDIO_SOURCE(track, position, generation, revision, resource) to participants

restart_loading(position, wantPlay):        # seek, join, out of data
    revision += 1;  broadcast LAN_HOLD(revision);  start_loading(present source)

on AUDIO_SOURCE_READY(peer, generation, mediaId):
    if prep == null or generation or mediaId differs:  ignore
    prep.ready += peer
    if host not ready or prep.ready lacks a participant:  return
    if not prep.wantPlay:  publish(paused);  return
    if prep.armed:  send LAN_ARM_PLAYBACK to this member only;  return
    prep.armed = true;  prep.deadline = now + 30 s
    send LAN_ARM_PLAYBACK to participants

on LAN_OUTPUT_READY(peer, revision, generation, mediaId, compensation):
    if not prep.armed or peer not in prep.ready or any identifier differs:  ignore
    if now >= prep.deadline:  fail("LOAD_TIMEOUT");  return
    record compensation;  prep.outputReady += peer
    if prep.outputReady contains every participant:
        O = now + D(R, c)                   # Section 3.5
        prep = null;  send SCHEDULED_ACTION(O, revision, generation) to participants
        send LAN_PAUSED_STATE(track, position, revision) to every silent member

on LAN_LOAD_FAILED(peer, revision, generation, mediaId, code):
    if peer.silent or identifiers match neither the preparation nor the playback:  ignore
    if code != "AUDIO_SUSPENDED" or peer is the host:  fail(code);  return
    peer.silent = true                      # without a revision: for this start only
    if prep != null:  check both barriers again without this peer
    else:             send LAN_PAUSED_STATE to this peer only

on SYNC(peer), or play pressed on a silent peer:
    if peer.silent and the SYNC was sent because the clock became ready:  ignore
    returned = peer.silent;  peer.silent = false      # it counts as a participant again
    if playing:                        restart_loading(present position, true)
    else if prep != null:
        if returned:                   restart_loading(prep.position, prep.wantPlay)
        else:                          send LOAD_AUDIO_SOURCE to this peer again and wait for it
    # while the source is still being resolved: the load that follows includes it

fail(code):  revision += 1;  broadcast LAN_HOLD;  broadcast LAN_ERROR(code)

tick(every 2.5 s):
    if the preparation has expired:  fail("LOAD_TIMEOUT")
    check every member for silence
```

#### 3.3.3 版本号与代次检查

`revision` 是一个单调递增的整数，播放计划每改变一次即加一。成员记录所见的最大值并丢弃更旧的消息，房主只接受与当前值相同的回复。若无此机制，以下时序会导致错误：某成员的就绪回复仍在途中，房主已暂停并开始新一轮准备，迟到的旧回复将使新一轮屏障提前放行，而该设备实际上尚未装载新的位置。`loadGeneration` 在屏障内与 `revision` 相等，其额外用途是表明一条 `SCHEDULED_ACTION` 已经过屏障。媒体标识 `mediaId` 构成第三道检查，防止同一版本内音源被重新发布后误用旧内容。

#### 3.3.4 加入、离开与断线

有成员加入正在播放的房间时，房主计算当前播放位置，令全员停止，再从该位置重新准备。已在收听的成员会因此经历一次中断，以此换取新成员与其他设备从同一帧开始播放。若房间处于暂停状态，新成员只需取得房间快照。

任何成员离开，房间都会停在当前位置并进入暂停，需要有人再次触发播放。离开若发生在准备阶段，屏障也不会因剩余成员均已就绪而自动放行。

成员以 `AUDIO_SUSPENDED` 拒绝起播后，房主将其标记为静音。此后换曲、拖动或恢复播放时，房主不再向它发送装载、预热与起播命令，也不等待它的回复；起播时刻确定后改发 `LAN_PAUSED_STATE`，使该手机显示正确的曲目并停在起播位置。成员在播放途中静音时不会通知房主，因此中断后的第一次准备仍会询问它，收到拒绝后随即放行其余成员。用户在该手机上点“重新同步”或按下播放时（iPhone 若因通话而静音，在系统允许时会于通话结束后自动恢复，来电时房间是在播放还是暂停均可；因睡眠定时或拔掉耳机而静音的除外），标记清除，房主从当前位置令全员重新准备，过程与新成员加入相同，所有设备仍从同一帧开始。这一步只恢复该手机自身的声音，不需要播放控制权限。若房间当时处于暂停状态，恢复的成员只是重新计入下一次起播，要让房间开始播放仍须具备权限，自动恢复也不会使其开始播放。

标记的有效期取决于回报是否带有 `revision`。带有 `revision` 时，成员自身记录了这次中断，恢复时必然通知房主，因此标记一直保留到该时刻。iPhone 在通话期间连装载和定位都会被系统拒绝，若成员此前没有记录中断，这类回报不带 `revision`；房主只在当次起播中跳过它，下一次照常询问。装载被拒绝的成员在房间起播时收到 `LAN_PAUSED_STATE`，据此得知自己未被计入，将其记为中断，用户按下播放即可重新加入；成员恢复时会一并清除这次拒绝的记录，因此恢复之前发出、之后才送达的 `LAN_PAUSED_STATE` 不会使其再次静音。引入静音成员之前的应用不会记录，通话结束后仍能在下一次起播时恢复声音。

房主断线时，房主手机上的服务端仍在运行，仅客户端部分自行重连，房间的权限、音量与队列均被保留。若音源解析曾被中断，房主重连后会重新解析，但房间保持暂停。局域网模式不支持房主转移：房主关闭房间或手机离线时，房间即告结束。

成员断线后无限次重试。第 $k$ 次重试等待 $\min(1000 \times 1.1^{k-1},\ 10000)$ ms，并附加至多 15% 的随机量：

| 重试次数 | 1 | 2 | 5 | 10 | 20 | 26 及以后 |
|---|---:|---:|---:|---:|---:|---:|
| 等待（ms，不含随机量） | 1000 | 1100 | 1464 | 2358 | 6116 | 10000 |
| 累计（s） | 1.0 | 2.1 | 6.1 | 15.9 | 57.3 | 108.3（第 26 次时） |

#### 3.3.5 测试

[`LanRoomStartBarrierTest.kt`](../../modules/ltwlan/src/test/java/moe/ouom/neriplayer/lanltw/core/LanRoomStartBarrierTest.kt) 以模拟时钟驱动房主状态机，逐条检验上述规则：任何标识不符的回复都不会放行；失败或超时后迟到的回复不能重启准备；恰好在截止时刻到达的回复按超时处理；成员加入与重新准备会使全部旧回复作废；最后一台设备就绪后恰好 1000 ms 起播。这些测试只检验消息层面的决策，不包含真实音频输出，也不包含网络时延与乱序。

静音成员的规则由三组测试覆盖。[`LanSilentMemberTest.kt`](../../modules/ltwlan/src/test/java/moe/ouom/neriplayer/lanltw/core/LanSilentMemberTest.kt) 检验状态机的决策，[`LanSilentMemberDeviceTest.kt`](../../modules/ltwlan/src/androidTest/java/moe/ouom/neriplayer/lanltw/LanSilentMemberDeviceTest.kt) 以真实连接组成三人房间，[`LanSilentMemberInstrumentedTest.kt`](../../modules/playback/runtime/src/androidTest/java/moe/ouom/neriplayer/core/player/lan/LanSilentMemberInstrumentedTest.kt) 在此基础上使用真实的播放引擎。三组均覆盖换曲、拖动、暂停后再播放、两名成员同时静音、静音成员恢复，以及房主静音。

### 3.4 成员状态机

成员侧的调度器按消息驱动执行，每一步都可能被更新的消息取消，实现见 [`LanPlaybackScheduler.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/playback/LanPlaybackScheduler.kt)。

```text
accept(message):
    if message.revision < seen or message.revision <= reprepareRevision:  return false
    seen = message.revision;  return true

on LOAD_AUDIO_SOURCE:
    if not accept:  return
    cancel old loading, warming and plans
    ok = prepare(track, position)                       # at most 20 s
    if not ok:                     send LAN_LOAD_FAILED(reason);  return
    if the loaded media id changed: send LAN_LOAD_FAILED("AUDIO_CONTENT");  return
    wait until synchronised, at most 30 s
    if still not synchronised:  send SYNC later, at most 3 retries;  return
    send AUDIO_SOURCE_READY

on LAN_ARM_PLAYBACK:
    if not accept or generation != revision:  return
    wait for loading to finish
    ready = arm_output(position)                        # Section 3.6, at most 5 s
    if ready and synchronised:  armed = revision;  send LAN_OUTPUT_READY(compensation)
    else:                       reject()

on SCHEDULED_ACTION(O):
    if not accept:  return
    if not synchronised or armed != revision or mediaId differs:  reject();  return
    if not commit_output(O, offset, nudge):                       reject();  return
    state becomes playing

reject():  stop output;  send LAN_LOAD_FAILED("LOAD_TIMEOUT")

on LAN_HOLD:  if accept:  cancel everything;  stop output
```

成员无法按 $O$ 起播时保持静音并报告失败，由房主重新组织起播，成员自身从不改期。旧的改期逻辑仍保留在代码中，但只有不带屏障标识的调用才会进入该路径。

iOS 端遵守同一规则。播放器在预热阶段已停在起点，收到 $O$ 时该时刻尚未过去便按时起播，已经过去则拒绝；3.5 节所述 100 ms 的提前量针对 Android 的 AudioTrack，不适用于 iOS。通话期间系统拒绝应用出声时，无论曲目需要重新装载还是已在手中，iOS 端都以 `AUDIO_SUSPENDED` 说明原因，不会报告为音源故障。已在手中的曲目在被拒绝后仍然保留，通话结束后只需重新定位；若房主分享的格式 iOS 无法播放（例如 WebM），而 iPhone 已自行找到同一首歌，也无须再次解析；只有保留的音源已无法装载时才重新解析一次。若拒绝的答复送达时通话已经结束，iPhone 会立即再申请一次，不把它报告给房主；若这次答复送达之前又有一次通话开始并结束，则同样再次申请。

装载完成的判据是播放器进入可播放状态。网络音源须缓冲至起点之后 2000 ms，本地文件为 600 ms，接近曲终时以剩余长度为准。起播后若缓冲耗尽，本机立即静音并通知房主，整个房间停止并重新准备。

音频焦点被来电等事件抢占时，房主会暂停整个房间，普通成员则只暂停自身，其他设备继续播放。若该事件发生在准备阶段，成员改为报告失败，以免全员等待至超时。普通成员在恢复之前拒绝新的预热命令，并以 `AUDIO_SUSPENDED` 说明原因；房主据此将其视为静音成员，其余设备照常起播（3.3.4 节）。iPhone 作房主时，来电结束后按来电前的状态恢复：房间当时在播放则继续播放，当时已暂停则只恢复本机的声音，房间仍保持暂停。

失去输出设备时规则相同。有线耳机、蓝牙耳机或 USB DAC 断开后，普通成员只停下自身，房主则暂停整个房间；该设备在用户手动恢复之前保持静音。成员恢复时发送 `SYNC`，全员从房间的当前位置重新准备。Android 会报告两次：先发 `ACTION_AUDIO_BECOMING_NOISY` 广播，约 1 s 后再移除设备；个别情况下不发广播。任何一种通知都足以停下声音，设备已经静音时，后到的一种不再产生影响。普通播放器在蓝牙断开后会先确认是否只是短暂闪断，房间不作此等待：音轨一旦切到其他设备，3.8 节的检查同样会停止播放。若该检查先于上述两种通知发现设备变化，则按 3.8 节报告失败，整个房间随之暂停。

### 3.5 共同时刻的选取

房主需要将 $O$ 设置得足够远，使最慢的成员在收到消息后仍有时间提交首帧；设置得过远，则用户触发播放后的等待时间变长。

设 $R$ 为全部成员中最大的平滑 RTT， $c$ 为最大的补偿量，单位均为 ms。提前量为

$$D = \max\lbrace\mathrm{clamp}(1.5R + 200,\ 400,\ 3000),\ c + 200,\ 1000,\ c + 600\rbrace$$

共同时刻为 $O = \text{房主当前时钟} + D$。第一项来自 BeatSync，其源码注释说明 1.5 倍系数是为抖动与处理时间预留的余量。第二项 $c + 200$ 不见于仓库保存的上游文件。后两项由本项目为经过屏障的起播加入：提交首帧至少需要 100 ms 的提前量，此外还须为消息传递与线程调度留出时间。

补偿量进入公式，是因为正的手动补偿要求该设备提前开始（见 3.7 节）。补偿为 2000 ms 的设备须在 $O - 2000$ 起播，若 $D$ 仅为 1000，其截止时刻在收到消息时即已过去。成员上报的补偿量为 $\max(0,\ \text{输出时延} + n)$，其中 $n$ 为手动补偿；现行 Media3 适配层报告的输出时延恒为 0，故负的手动补偿按 0 计。房主再将收到的补偿量限制在 0 到 5000 ms 之间。

成员上报的是自身窗口内 RTT 的平均值，房主再做一次指数平滑 $R_i \leftarrow 0.8R_i + 0.2x$：首个有效值直接采用，0 到 10000 ms 范围之外的值被忽略。例如成员依次上报 8、8、200、8、8、8，房主得到 8、8、46.4、38.7、32.6、27.7，单次异常值不会立即使全房间的等待时间大幅延长。

| $R$（ms） | $c$（ms） | BeatSync 项 | $D$（ms） | 决定项 |
|---:|---:|---:|---:|---|
| 5 | 0 | 400 | 1000 | 固定下限 |
| 80 | 0 | 400 | 1000 | 固定下限 |
| 600 | 0 | 1100 | 1100 | RTT |
| 1000 | 0 | 1700 | 1700 | RTT |
| 2000 | 0 | 3000 | 3000 | 上限 |
| 5 | 800 | 400 | 1400 | $c + 600$ |
| 5 | 2000 | 400 | 2600 | $c + 600$ |
| 1000 | 2000 | 1700 | 2600 | $c + 600$ |

上表由公式计算得到。 $1.5R + 200$ 超过 1000 要求 $R$ 大于约 533 ms，这在家庭局域网中几乎不会出现，因此在没有手动补偿的房间里，提前量基本固定为 1 s。`LanRoomStartBarrierTest` 对其中 RTT 为 0 与 1000 ms、补偿为 20 与 2000 ms 的情形做了断言。

### 3.6 静音预热与相位估计

#### 3.6.1 冷启动输出时延的不确定性

调用 `AudioTrack.play()` 之后经过多久才实际出声，取决于混音线程当时是否已在运行、硬件是否刚从休眠中唤醒以及输出所走的路由，应用无法预先获知该值。#704 的做法是记录每条路由上一次的启动耗时，下一次提前相同的时间启动；该做法依赖一致的历史样本，路由一旦改变即失效。

现行做法将不确定的部分前移处理：先使输出实际运行并持续播放静音，待硬件给出稳定的时间戳之后，再决定从哪一帧开始写入音乐。此时输出已在匀速推进，问题由“启动需要多久”转化为“哪一帧会在给定时刻播出”，后者可以计算。

#### 3.6.2 输出线程循环

预热与写入都在播放器的播放线程上执行，每 10 ms 运行一次。静音与音乐写入同一个 AudioTrack，首帧音乐之前的静音帧数单独计数，因此预热期间对外报告的播放位置不会前进。实现见 [`LanHardwareAudioOutput.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanHardwareAudioOutput.kt) 与 [`LanHardwareAudioClock.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanHardwareAudioClock.kt)。

```text
pump(every 10 ms):
    if plan changed or already failed:  abort
    read playback head, frames written, underrun count
    if it was ready before and no new stable timestamp for 250 ms:  fail
    if the underrun count increased:    fail, marked as underrun
    if it was ready before and data is queued and the head did not move for 250 ms:  fail

    stamp = poll_timestamp()            # may be null
    if stamp:  window.add(stamp);  reference = window.reference(now)
    if reference exists and is older than 250 ms:   abort

    if a commit was requested and the first frame is not set:
        firstFrame = plan(reference saved at commit, deadline)
        if it cannot be placed:         abort

    target = head + frames for 200 ms
             (while the head is still 0: the larger of start threshold and buffer size)
    write silence in blocks of at most 20 ms up to target or firstFrame,
        stopping exactly at firstFrame
    run again in 10 ms

write_music(buffer):
    if first frame not set or silence has not reached firstFrame:  refuse, music stays upstream
    if this is the first block and less than 10 ms remain to the deadline:  abort
    write the music
```

维持约 200 ms 的排队量是两方面的折中：排队过少容易欠载（underrun）；排队过多时，提交首帧之际 `firstFrame` 所在位置可能已被静音占用。

输出必须是未被占用的 PCM 输出。8 位 PCM、硬件直解（passthrough）与隧道播放均不支持，遇到时直接报告失败。

#### 3.6.3 时间戳读取

`AudioTrack.getTimestamp` [4] 返回一对数值：帧位置 $f$，以及该帧已被或将被呈现的时刻。该时刻以 `System.nanoTime` 为基准，而校时使用 `elapsedRealtimeNanos`，两个时钟在设备休眠期间的行为不同，需要换算。代码在同一次操作中依次读取两个时钟：

```text
poll_timestamp():
    if there is no single known output device:  return null
    if not getTimestamp(ts):                   return null
    e1 = elapsedRealtimeNanos();  m = nanoTime();  e2 = elapsedRealtimeNanos()
    if e2 - e1 > 2 ms:              return null        # interrupted in between
    t = (e1 + e2) / 2 + (ts.nanoTime - m)
    if now - t > 250 ms:            return null        # too old
    return (ts.framePosition, t, device, sample rate)
```

当 $e_2 - e_1$ 不超过 2 ms 时，以中点代替 $m$ 对应的时刻，误差至多 1 ms。该误差在样本之间随机分布，后续的中位数运算会进一步压低其影响。

#### 3.6.4 相位与稳定条件

若输出以采样率 $r$ 匀速推进，则“第 0 帧在何时播出”应为常数。将每个时间戳换算为该量，称为相位：

$$p_i = t_i - \frac{1000\thinspace f_i}{r}$$

全部 $p_i$ 接近同一值，表明输出已经稳定； $p_i$ 出现跳动，表明输出曾经停顿，或设备报告的时间戳本身存在抖动。估计器取最近 1000 ms 内帧位置互不相同的样本，至多 64 个，以相位中位数 $c$ 作为估计值。选用中位数的原因是偶发的异常时间戳往往偏离很远，均值会被其拉偏。

```text
reference(now):
    current = samples in the window from the last 1000 ms   # one per frame position
    if size(current) < 5:                          return null
    c       = median(p)
    inliers = { i : |p_i - c| <= 5 ms }
    if size(inliers) < 5:                          return null
    if size(inliers) < 80% * size(current):        return null
    if median(|p_i - c|) > 2 ms:                   return null   # over all samples
    if time span of the inliers < 500 ms:          return null
    f = largest frame position among the inliers
    t = c + 1000 * f / r                           # from the median phase, not its own stamp
    if now - t > 250 ms or no inlier has been presented yet:     return null
    return (f, t)
```

| 参数 | 值 | 作用 |
|---|---:|---|
| 窗口 | 1000 ms，至多 64 个 | 覆盖多次硬件更新 |
| 最少内点（inlier） | 5 个 | 避免仅凭一两个时间戳下结论 |
| 内点占比 | 不低于 80% | 容许少量异常样本 |
| 内点距离 | 5 ms | 排除跳变 |
| 中位偏差 | 不超过 2 ms | 排除整体抖动较大的输出 |
| 时间跨度 | 不少于 500 ms | 排除刚启动时的短暂平稳 |
| 时间戳有效期 | 250 ms | 排除停滞的输出 |
| 排队上限 | 参考帧之后不超过 350 ms | 保证首帧位置尚未被写入 |

上述参数定义在 [`LanPrerollTimestampWindow.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanPrerollTimestampWindow.kt) 与 `LanHardwareAudioClock.kt` 中。它们共同对设备提出一项隐含要求：时间戳至少每 250 ms 更新一次，否则 1000 ms 内无法凑齐 5 个不同的帧位置。更新更慢的设备将始终无法就绪，整个房间也就无法起播。预热至多等待 5 s，超时即报告失败。

### 3.7 首帧定位

#### 3.7.1 从共同时刻到帧序号

收到 $O$ 之后，成员先将其换算到本地时钟。 $n$ 为用户设定的手动补偿，正值表示该设备的外部时延较长，需要提前开始：

$$T = O - \hat\theta - n$$

$T$ 是请求位置应当播出的时刻。一般而言，拖动后解码器给出的第一段 PCM 并不恰好始于请求位置。设请求的媒体位置为 $P$，管线中第一帧音乐的实际位置为 $A$。若将 $A$ 安排在 $T$ 播出，该设备将比其他设备超前 $A - P$。正确的播出时刻为

$$T' = T + (A - P)$$

$T$ 与 $T'$ 之间保持静音。$A$ 通常不早于 $P$；文件开头带有编码器空白时（见 3.7.3 节），$A$ 可以比 $P$ 早，至多允许 150 ms。提前量检查以 $T$ 与 $T'$ 中较早的一个为准，因此媒体位置之差不能用来掩盖迟到。

最后由参考点 $(f, t)$ 求出帧序号：

$$f_{start} = \left\lceil f + \frac{(T' - t)\thinspace r}{1000} \right\rceil = \left\lceil \frac{(T' - c)\thinspace r}{1000} \right\rceil$$

第二个等号由 $t = c + 1000f/r$ 得出，表明结果只取决于中位相位。向上取整使首帧至多晚一帧的时长，在 48 kHz 下约为 0.021 ms。若 $f_{start}$ 小于已写入的静音帧数，该位置已无法改写，提交失败。

```text
commit_output(O, offset, nudge):
    if output state, compensation or position differ from when it was armed:  return false
    T  = O - offset - nudge
    T' = T + (A - P)
    every 20 ms:
        if min(T, T') - now < 100 ms:          return false
        if the preroll is ready and a phase is available:  save the reference, commit, leave loop
    wait until T'
    return first frame written and nothing failed
```

#### 3.7.2 算例

以下同样为计算示例。采样率为 48 kHz，输出报告了 12 个时间戳：

| 帧位置 | 时刻（ms） | 相位（ms） | 与中位数之差（ms） |
|---:|---:|---:|---:|
| 9600 | 4201.1 | 4001.1 | 0.05 |
| 12000 | 4250.9 | 4000.9 | 0.15 |
| 14400 | 4301.2 | 4001.2 | 0.15 |
| 16800 | 4351.0 | 4001.0 | 0.05 |
| 19200 | 4400.8 | 4000.8 | 0.25 |
| 21600 | 4451.1 | 4001.1 | 0.05 |
| 24000 | 4509.2 | 4009.2 | 8.15 |
| 26400 | 4551.0 | 4001.0 | 0.05 |
| 28800 | 4601.2 | 4001.2 | 0.15 |
| 31200 | 4650.9 | 4000.9 | 0.15 |
| 33600 | 4701.0 | 4001.0 | 0.05 |
| 36000 | 4751.1 | 4001.1 | 0.05 |

相位按大小排序后，中位数为第六与第七个值的平均， $c = 4001.05$。第七行偏离 8.15 ms，不属于内点；其余 11 个为内点，占 91.7%。中位偏差为 0.10 ms，内点跨度为 550.0 ms，全部条件均满足。参考帧取最后一个内点 36000，重算的时刻为 $4001.05 + 750 = 4751.05$ ms。

设 $O = 125000.0$，偏移 $\hat\theta = 118500.4$，补偿 $n = 20$，则 $T = 6479.6$ ms，首帧为

$$f_{start} = \left\lceil \frac{(6479.6 - 4001.05) \times 48000}{1000} \right\rceil = \lceil 118970.4 \rceil = 118971$$

该帧的播出时刻为 6479.6125 ms，比目标晚 0.0125 ms。若直接以单个原始时间戳推算，其他样本给出的结果相差 2 到 12 帧，即 0.04 到 0.25 ms；恰好使用第七行的异常样本时相差 391 帧，即 8.15 ms。

再设请求位置 $P = 83.000$ s，而第一帧 PCM 的位置 $A = 83.021333$ s，则 $T' = 6500.933$ ms，首帧变为 119995，其间约 21 ms 为静音。

#### 3.7.3 编码器空白与统一的时间起点

MP3 与 AAC 编码器会在录音之前加入一小段空白，长度从几百到两千多个采样不等。有的文件写明了它的长度，有的没有写，而各平台的处理不同，因此同一个“第几秒”可能对应不同的声音：

- Media3 只在新开输出时裁掉写明的空白，直接跳转后不再裁剪；没有写明时完全不裁。
- AVFoundation 总会裁掉写明的空白。对于 AAC，它只承认两种写法：`elst` 并带有 `sbgp` 分组标记；没有 `elst` 且未分段时的 `iTunSMPB`。其余情况一律按惯例裁掉 2112 个采样（44.1 kHz 下 47.9 ms，HE-AAC 为 95.8 ms），若有 `elst`，其中的长度还会另外再裁一次。YouTube 与 Bilibili 的 AAC 都属于这一类。

房间统一采用以下约定：文件写明空白时，位置从录音本身的开头算起；没有写明时，从解码后的第一个采样算起。Android 端不让 Media3 裁剪，改为将全部时间提前写明的长度，新开与跳转因此一致；写明的长度超过 150 ms 时（例如 12 kHz 的 AAC，2112 个采样为 176 ms）仍由 Media3 裁剪，否则首帧位置过早，房间无法起播。结尾补的空白仍由 Media3 裁掉。iOS 端读取系统实际裁掉的长度，仅在它是按惯例裁剪时加回；`elst` 另外裁掉的部分不加回，结果与 Android 相同。无法判断时不作改动。

下表用每 0.5 s 一个脉冲的测试音频测得，数值为脉冲相对约定时刻的偏差（ms），正值表示偏晚。Android 一列取自 Android 16 模拟器上的一起听引擎，以 AudioTrack 时间戳换算；iOS 一列取自 macOS 上的 AVPlayer，二者都不包含扬声器。

| 文件 | Android 修改前（新开 / 跳转） | Android 修改后 | AVPlayer 修改前 | AVPlayer 修改后 |
|---|---:|---:|---:|---:|
| MP3，写明长度 | 0 / +13.0 | 0 | 0 | 0 |
| MP3，未写明 | +13.1 / +13.1 | +13.1 | +13.1 | +13.1 |
| M4A，`elst` 写明 | 0 / +23.2 | 0 | 0 | 0 |
| M4A，`iTunSMPB` 写明 | 0 / +47.9 | 0 | 0 | 0 |
| M4A，未写明 | +23.2 / +23.2 | +23.2 | −24.7 | +23.2 |
| M4A，`elst` 写明但没有 `sbgp` | 0 / 未测 | 0 | −47.9 | 0 |
| 分段 M4A，未写明 | +23.2 / +23.2 | +23.2 | −24.7 | +23.2 |
| 分段 M4A，`elst` 写明但没有 `sbgp` | 0 / 0 | 0 | −47.9 | 0 |
| 分段 HE-AAC，未写明 | +95.8 / 未测 | +95.8 | 0 | +95.8 |
| FLAC | 0 / 0 | 0 | 0 | 0 |

没有写明空白的文件仍有固定的正偏差，但两个平台相同，因此设备之间没有差别。以下情形没有处理：VBR MP3 依靠近似目录跳转时位置本身不准；Opus 在 Android 解码器上直接跳转后会提前约 73 ms，时间戳没有反映这一点。

### 3.8 失败检测与中断处理

提交之后至首帧播出之前，估计值仍可能失效。下表列出受监测的情形及其处理方式，共同原则是宁可停止并重新准备，也不播放位置不确定的声音。

| 情形 | 判断方法 | 处理 |
|---|---|---|
| 输出切换，例如插入耳机 | 时间戳附带的设备或采样率发生变化 | 判为失败 |
| 时间戳停滞 | 曾经就绪，此后 250 ms 无新的稳定观测 | 判为失败 |
| 相位漂移 | 首帧播出前，相位与提交时相差超过 5 ms | 判为失败 |
| 播放头停滞 | 仍有排队数据，播放头 250 ms 未移动 | 判为失败 |
| 欠载 | AudioTrack 的欠载计数增加 | 判为失败，并标记为缓冲不足 |
| 音乐到达过晚 | 写入第一块音乐时距截止时刻不足 10 ms | 中止 |
| AudioTrack 被重建、清空，或在整首歌写完之前被暂停 | 输出标识变化 | 判为失败 |

失败后本机立即将音量置 0 并暂停。播放中的检查每 200 ms 运行一次。若失败原因为缓冲不足，成员发送 `SYNC`，房主令全员停止并从当前位置重新准备；其他原因则报告 `LAN_LOAD_FAILED`，房间进入暂停，等待用户再次触发播放。二者区别处理的原因在于，缓冲不足通常补足数据即可恢复，而路由变化或时间戳异常可能反复出现。

有一种情形需要再看一次。来电或其他应用抢走音频焦点时，Media3 会在自己的播放线程上先暂停 AudioTrack，原因随后才到达主线程。因此检查可能先看到输出已暂停，却还不知道缘由，主线程繁忙时尤其如此。若输出由播放器自行暂停，检查会先等播放线程与主线程处理完各自已排队的消息（通常几毫秒，最多 1 s），此时原因必已送达，然后再看一次：失去音频焦点属于中断，按 3.4 节处理，普通成员只停下自身，房主则暂停整个房间；缓冲耗尽则发送 `SYNC`；仍无说明的暂停才判为失败。其余失败不等待，立即上报。

5 ms 的相位检查仅在首帧播出之前有效，首帧呈现之后参考点改为滚动窗口。否则输出时钟与系统时钟之间正常的速率差累积到 5 ms 时，正常播放会被误判为失败；#781 的说明记录了这一修正。测试中有一例令输出时钟慢 100 ppm 并连续播放 80 s，要求不得判为失败。

[`LanPrerollTimestampWindowTest.kt`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/lan/timing/LanPrerollTimestampWindowTest.kt)、`LanPrerollFramePlanTest.kt`、`LanPrerollMediaAnchorTest.kt` 与 `LanPrerollClockTest.kt` 覆盖上述公式与失败条件。例如时间戳为第 48000 帧对应 1000 ms、截止时刻为 2000 ms 时，首帧必须为 96000；截止时刻为 1000.01 ms 时，首帧必须为 48001。模拟器测试 [`LanPrerollPlaybackInstrumentedTest.kt`](../../modules/playback/runtime/src/androidTest/java/moe/ouom/neriplayer/core/player/lan/LanPrerollPlaybackInstrumentedTest.kt) 在真实的 Media3 管线上确认：截止时刻之前没有写入任何音乐字节，迟到的提交被拒绝，取消之后输出保持静音。上述测试均未检验扬声器的实际出声时刻。

### 3.9 播放中的手动补偿

硬件时间戳无法反映蓝牙编解码、外接功放与音箱内部处理的时延，因此用户可在 −2000 到 2000 ms 之间手动补偿。播放中调整时若重建输出会造成中断，故代码直接修改 PCM 流：提前多少时间即丢弃相应帧数，推后多少时间即插入相应帧数的静音。

设起播时已计入的补偿为 $n_0$，新的目标为 $n$，则净丢弃帧数应为

$$N = \mathrm{round}\left(\frac{n\thinspace r}{1000}\right) - \mathrm{round}\left(\frac{n_0\thinspace r}{1000}\right)$$

```text
when the target changes:  target = N
before every write:
    if queued data < 100 ms or timestamps are stale or the write is not frame-aligned:
        write unchanged
    if net > target:  insert silence in blocks of 20 ms, net -= frames inserted
    if net < target:  skip min(available, target - net) frames of the buffer, net += frames skipped
    record (hardware frame, music frame, whether music advances from here)
```

目标以绝对值表示，不累加差值，因此反复拖动滑块后回到原处不会残留取整误差。例如在 44.1 kHz 下，补偿从 0 调到 1 ms 为 44 帧（精确值 44.1），调到 2 ms 为 88 帧（精确值 88.2），回到 0 时净值恰为 0。48 kHz 下 20 ms 为 960 帧。

插入与丢弃之后，硬件已播放的帧数与音乐推进的帧数不再相等。代码以一组分段点记录二者的对应关系，并据此换算播放位置：插入静音期间音乐位置保持不变，丢弃处音乐位置向前跳跃。早于播放头 1 s 的分段点会被清理，以免长时间调整后列表无界增长。实现与测试见 [`LanPcmNudgeFrameMap.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/timing/LanPcmNudgeFrameMap.kt) 与 [`LanPcmNudgeFrameMapTest.kt`](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/lan/timing/LanPcmNudgeFrameMapTest.kt)。调整处没有淡入淡出，可能产生轻微的咔嗒声，其可闻程度未经听感检验。

若在准备阶段改变补偿，首帧计划随即失效，成员等待 150 ms 以确认用户已停止操作，再请求全员重新准备。

### 3.10 起播后的漂移处理

播放速度固定为 1.0 倍。硬件时间戳在起播后继续用于判断输出是否停滞，与计划位置的偏差也会被计算，但仅写入诊断日志，不用于校正。

#704 曾实现自动校正：将输出位置与计划位置比较，连续两次同方向偏差达到 5 ms 时以 1.002 或 0.998 倍速播放，偏差回到 2 ms 以内时停止；偏差超过 250 ms，或相邻两次观测相差超过 12 ms 时放弃校正。0.2% 的变速每秒可消除 2 ms，5 ms 的偏差从触发到降至 2 ms 的停止线约需 1.5 s。#781 移除了该机制，改为全程以 1.0 倍速播放；两种做法之间没有声学对比。

移除的影响可以估算。两台设备的音频时钟速率相差 $\rho$ 时，偏差随时间线性增长：

| 假设的速率差 | 4 分钟 | 10 分钟 | 60 分钟 | 达到 5 ms 所需时间 |
|---:|---:|---:|---:|---:|
| 10 ppm | 2.4 ms | 6.0 ms | 36.0 ms | 500 s |
| 20 ppm | 4.8 ms | 12.0 ms | 72.0 ms | 250 s |
| 50 ppm | 12.0 ms | 30.0 ms | 180.0 ms | 100 s |
| 100 ppm | 24.0 ms | 60.0 ms | 360.0 ms | 50 s |

上表是基于假设速率差的算术推算，并非实测。每次换曲、拖动与恢复都会重新对齐并使漂移归零，因此普通长度的歌曲受影响有限，长篇混音与有声内容受影响明显。变速校正也有其自身风险：它所依据的偏差包含校时误差，校时结果跳动数毫秒即会触发一次不必要的变速，且变速需要经过重采样或时间伸缩（time stretching）处理。截至 2026-12-21，尚无数据表明两种做法中哪一种的听感更好。

### 3.11 音频分发

#### 3.11.1 房主侧音源选择

房主按以下顺序尝试获取音源：本机已有的完整播放缓存、本地文件、音乐服务器、播放器已解析的地址、重新解析得到的地址。使用完整缓存时，先计算 SHA-256，并在复制前后各检查一次缓存版本，防止边写边读。成员只访问房主的 HTTP 服务，源站地址与登录信息不会离开房主手机，出错时返回的信息也不包含源站地址。截至 2026-12-21，仅提供 HLS 的来源不能中继，因为中继按字节偏移工作，而 HLS 是分段列表。

房主取得音源后立即对外提供，不等待下载完成，成员可以边下载边播放。

#### 3.11.2 基于 ETag 的一致性保证

多台设备从不同位置读取同一首歌，房主可能需要向源站重新发起请求。若两次请求之间源站替换了文件，或负载均衡将请求分配到另一份编码不同的副本，拼接后的字节即为损坏的音频。HTTP 强 ETag 保证标识相同则字节完全相同，弱 ETag 或无 ETag 时不具备这一保证。代码据此分为两条路径。

| 项目 | 有强 ETag | 无强 ETag |
|---|---|---|
| 存储 | 内存，256 块，每块 16 KiB，共 4 MiB | 私有临时文件，创建后即取消链接 |
| 向源站请求 | 可按需重开，带 `If-Match` 与 `Range` | 只用一个响应，从头读到尾 |
| 重开时的检查 | ETag、总长度、起始位置都必须一致 | 不重开 |
| 向前拖动 | 从新位置直接读取 | 等待数据下载到该位置 |
| 重复读取 | 淘汰后重新请求 | 从临时文件读取 |
| 失败 | `SOURCE_CHANGED`，重新解析 | 磁盘空间不足时只令该读取者失败 |

```text
read_block(offset):                     # path with a strong ETag
    if block is cached:                 return block
    if a task is already fetching it:   wait for it; several members share one download
    if blocks waiting >= 16:            refuse
    worker (4 in total):
        find an upstream connection positioned exactly at offset (at most 4 are kept)
        if none:  open with  Range: bytes=offset-,  If-Match: etag
        if ETag, total length or start position of the response differ:  fail SOURCE_CHANGED
        read 16 KiB, put it into the cache, evict the least recently used block
```

按码率计算，4 MiB 在 320 kbps 下约可容纳 105 s，在 CD 规格的无损 PCM 下约为 24 s。各设备的读取位置通常仅相差数秒，落在窗口之内，因此大部分数据只需向源站请求一次。临时文件路径每写入 4 MiB 检查一次磁盘，始终保留 16 MiB 空闲空间。实现见 [`LanRelayWindow.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/relay/LanRelayWindow.kt) 与 [`LanRelaySpool.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/lan/relay/LanRelaySpool.kt)。

#### 3.11.3 成员访问限制

房主的 HTTP 服务只接受 `GET` 与 `HEAD`，路径中的标识为随机 UUID，请求必须携带成员自身的令牌，响应声明为不可缓存。每名成员至多同时占用 2 个渐进传输，全房间至多 16 个；24 个工作线程全部繁忙时返回 503，并要求 1 s 后重试。单个请求只支持一个字节区间。服务端没有单独的速率控制：成员读取较慢时，TCP 接收窗口会使房主一侧的写入暂停，而共享的块缓存不会因单个成员变慢而阻塞其他成员。实现见 [`LanMediaServer.kt`](../../modules/ltwlan/src/main/java/moe/ouom/neriplayer/lanltw/media/LanMediaServer.kt)。

返回网页、播放列表或 JSON 的响应会被识别并拒绝，以免将源站的错误页面当作音频转发。`LanRelayWindowTest`、`LanRelaySpoolTest` 与 `LanRemoteRelayTest` 以本地模拟源站检验了重开时的校验、错误的区间响应、仅提供前 4 MiB 的重放、慢读者与快读者并存、磁盘空间不足等情形。真实平台的行为不在测试范围之内。

### 3.12 误差预算

下表汇总从时钟到听者耳朵的各项误差，“已知大小”一栏仅在有依据时填写。

| 环节 | 内容 | 已知大小 | 依据 |
|---|---|---|---|
| 校时 | 去程与回程不对称 | 不超过 $RTT/2$；Wi-Fi 上未测量 | 3.1.2 节；同机回环数据见 6.3 节 |
| 校时 | 样本老化期间的速率差 | 50 ppm 时至多约 1.9 ms | 计算，假设速率差 |
| 时钟换算 | 读取两个系统时钟之间的间隔 | 单个样本不超过 1 ms | 代码限制 |
| 相位估计 | 时间戳抖动 | 中位偏差不超过 2 ms 才接受；真实机型未测量 | 代码限制 |
| 首帧取整 | 向上取整到一帧 | 不超过 0.021 ms（48 kHz） | 计算 |
| 媒体位置 | 解码器首帧位置 | 由 $A - P$ 补偿；编码器空白按 3.7.3 节统一，测试文件上两个平台之差不超过 0.1 ms | 3.7.1、3.7.3 节 |
| 设备输出 | 时间戳之后的数模转换与扬声器 | 未测量 | 无 |
| 外部设备 | 蓝牙、功放、音箱处理 | 未测量，只能手动补偿 | 无 |
| 播放中 | 音频时钟速率差 | 50 ppm 时 10 分钟 30 ms | 计算，假设速率差 |
| 空气传播 | 听者到两台设备的距离差 | 每米约 2.9 ms | 计算 |

最可能占主导的几项误差均未经测量，因此不能将表中已知的几行相加作为总误差。同型号的两台设备输出误差可能相近并相互抵消，不同型号之间则不存在这一前提。

## 4. 在线一起听方法

### 4.1 角色与权威

客户端经 WebSocket 与独立的服务端 [NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW) 通信。房间中有一名控制者，其余为听众。服务端保存房间状态并为每次修改编号；客户端的操作先发往服务端，由服务端合并后将新状态下发给所有人。服务端源码位于另一个仓库，本文仅依据客户端代码描述其行为，未核对服务端实现。

服务端不转发音频。每名参与者各自向音乐平台取流，控制者也可选择将解析得到的直链随状态一同分享，供无权播放该曲目的听众使用。

控制者离线后，房间进入“控制者离线”状态，客户端按 10 分钟的宽限期显示剩余时间。客户端断线后至多重试 70 次，间隔依次为 1.5、3、5、8 s，此后均为 12 s，每次附加 ±20% 的随机量。源码注释说明了 70 次的来历：即使每次都取最短间隔，总时长也须超过这 10 分钟。按最短间隔计算为 647.6 s，确实大于 600 s。

### 4.2 消息

房间状态的主体是一个很小的播放描述，听众据此推算当前应播放到的位置，服务端无需持续推送位置。

| 字段 | 含义 |
|---|---|
| `state` | `playing` 或 `paused` |
| `basePositionMs` | 某一时刻的播放位置 |
| `baseTimestampMs` | 该时刻的服务器时间 |
| `playbackRate` | 倍速 |
| `repeatMode`，`shuffleEnabled` | 播放模式 |

| 消息或事件 | 方向 | 作用 |
|---|---|---|
| `welcome` | 服务端到客户端 | 连接后的完整状态 |
| `room_state_updated` | 服务端到客户端 | 新状态，带 `version`、`causedBy`、`nowMs` 与 `expectedPositionMs` |
| `PLAY`，`PAUSE`，`SEEK`，`SET_TRACK`，`SET_QUEUE` | 控制者到服务端 | 直接修改状态 |
| `REQUEST_PLAY` 等 | 听众到服务端 | 请求修改，受房间设置约束 |
| `HEARTBEAT` | 控制者到服务端 | 上报自身实际位置 |
| `np_ping`，`np_pong` | 双向 | 校时与保活 |
| `REQUEST_LINK`，`LINK_READY`，`LINK_UNAVAILABLE` | 双向 | 索取与提供直链 |

控制者在 22 s 内未发送其他事件时发送一次心跳，暂停时为 25 s。心跳的作用是使房间状态跟上控制者的实际进度，因为控制者本身也会因缓冲而停顿。

客户端按 `version` 只接受不旧于当前状态的状态。控制者自身发出的操作经服务端返回时会被识别并忽略，否则本机刚执行的拖动会被自身的回声再执行一次。远端触发的播放操作带有标记，不会再次作为本地操作上报。

### 4.3 时钟

客户端每 20 s 发送一次 ping，并从回复中取得服务器时间 $s$。设发送时的本机时刻为 $w$，往返耗时为 $\mathrm{RTT}$，则样本为

$$x = s - \left(w + \frac{RTT}{2}\right)$$

该式等价于 3.1 节公式在 $t_1 = t_2 = s$ 时的特例：服务端处理时间未被扣除，误差同样为去回程之差的一半。去程 80 ms、回程 220 ms 时，误差为 −70 ms。往返超过 30 s 的样本被丢弃。首个往返样本直接采用，此后做指数平滑：

$$\theta \leftarrow 0.7\thinspace\theta + 0.3\thinspace x$$

在收到首个往返样本之前，其他消息中携带的服务器时间可先提供一个粗略值，该值未扣除网络时延。获得往返样本之后，此类单程样本不再使用。

指数平滑对阶跃变化的响应为 $0.7^n$。设真实偏移突然改变 100 ms，剩余误差如下：

| 收到的样本数 | 0 | 1 | 2 | 3 | 5 | 7 | 10 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 剩余误差（ms） | 100.0 | 70.0 | 49.0 | 34.3 | 16.8 | 8.2 | 2.8 |
| 经过时间（s） | 0 | 20 | 40 | 60 | 100 | 140 | 200 |

上表按公式计算。代码使用整数运算并向零取整，向上收敛时会停在距目标 3 ms 处。相对于 600 ms 的纠偏阈值，两种情形的差异均可忽略。

此处使用的是本机的日历时钟，而局域网模式使用单调时钟。播放过程中若系统自动校正时间，偏移会突然错开同样的量，需要若干个样本才能恢复；错开量超过 600 ms 时，将触发一次不必要的变速或跳转。断线重连会清空偏移并重新采用首个样本。

此处既没有探针对，也没有按最小时延选取，平滑只能压低随机波动，无法压低固定的不对称。相对于 600 ms 的阈值，这一精度已经足够。实现见 [`ListenTogetherSocketHealthOwner.kt`](../../modules/listentogether/src/main/java/moe/ouom/neriplayer/data/ltw/session/connection/ListenTogetherSocketHealthOwner.kt)。

### 4.4 期望位置

$$P = P_0 + (t_{local} + \theta - t_0)\cdot v$$

$P_0$、 $t_0$、 $v$ 分别为状态中的基准位置、基准时刻与倍速， $t_{local}$ 为本机当前时刻。暂停时 $P = P_0$。单曲循环时对歌曲时长取余，否则限制在时长范围之内。`baseTimestampMs` 无效时改用当前时刻，以免差值将位置推到异常大的数值。

例如 $P_0 = 60000$ ms、 $t_0 = 1000000$、本机时刻 1004850、 $\theta = 150$、 $v = 1$，则 $P = 60000 + 5000 = 65000$ ms。

若服务端消息已附带 `expectedPositionMs`，客户端直接使用该值。该值在服务端计算后还需经过一段下行时延，这段时间未被补偿，会使听众落后数十至数百毫秒。此后的定时检查改用本地公式，不存在这一问题。

### 4.5 纠偏

每次收到新状态时，以及听众每 8 s 一次的定时检查中，客户端比较期望位置与本机位置，令 $e = P - P_{local}$，正值表示本机落后。

| $\lvert e \rvert$ | 动作 |
|---|---|
| 小于 600 ms | 不处理 |
| 不小于 600 ms 且小于 1500 ms | 变速 3%（0.97 或 1.03 倍） |
| 不小于 1500 ms 且小于 2500 ms | 变速 5%（0.95 或 1.05 倍） |
| 大于 2500 ms（由心跳触发时为 5000 ms，暂停时为 800 ms，换曲时为 500 ms） | 跳转 |

分级的目的是使动作与误差相称：很小的误差不值得打断播放，中等误差以变速平滑追回，大误差若靠变速追赶耗时过长，只能跳转。

```text
on_state(state, cause):
    if state.version is older than the accepted one:        return
    if muted because headphones were unplugged, and not resumed by hand:  return
    if track or queue position changed:  load the new track, note the time
    e = expected position - local position

    if within 800 ms of a change of track and cause is a passive update:  treat e as 0
    if a passive update asks for position 0 and more than 2 s were played:  treat e as 0   # suspicious state
    if a seek is needed(e, cause):   reset speed to 1.0, seek to the expected position
    else if a speed change is allowed:  set the speed from the table
    else:                            reset speed to 1.0
    play or pause as the room state says

recheck(every 1 s while the speed is not 1.0):
    if disconnected, now controller, paused, other track or player not ready:  reset to 1.0, stop
    if |e| >= 2500:  synchronise again from the room state, stop
    if |e| < 600:    reset to 1.0 and stop if this is the second time in a row
    else:            update the speed from the table
```

“允许变速”要求本机正在播放、缓冲就绪、没有等待中的载入，且未使用 USB 独占输出。控制者从不纠正自身，因为其他人以它为基准。[`ListenTogetherPlaybackSyncPolicies.kt`](../../modules/listentogether/src/main/java/moe/ouom/neriplayer/data/ltw/playback/ListenTogetherPlaybackSyncPolicies.kt) 的注释说明了排除 USB 独占的原因：该输出将引擎速度固定为 1，其他倍速会使其退出原生通路。

心跳的 5000 ms 阈值与变速的 2500 ms 上限之间存在一段空隙。误差为 3000 ms 时，由心跳触发的检查既不跳转也不变速，要到下一次 8 s 定时检查才按 2500 ms 的阈值跳转。误差恰为 2500 ms 时情形类似：变速区间不含 2500 ms，跳转条件要求严格大于 2500 ms，因此由状态更新触发的检查不做任何处理。

### 4.6 1 s 误差的收敛过程

变速 3% 意味着每播放 1 s 多推进 30 ms。按此计算，1000 ms 的误差需要 33.3 s 才能消除，但控制器并不会一直纠正到 0：误差降到 600 ms 以下并连续确认两次后，即恢复原速。按每秒复查一次逐步计算，结果如下：

| 起始误差（ms） | 过程 | 恢复 1.0 倍的时刻 | 剩余误差（ms） |
|---:|---|---:|---:|
| 620 | 3% 两次 | 2 s | 560 |
| 1000 | 3% 持续；第 13 s 为 610 ms，第 14 s 为 580 ms | 15 s | 550 |
| 2000 | 前 11 s 用 5%，降到 1450 ms 后改为 3% | 41 s | 550 |
| 2400 | 前 19 s 用 5%，降到 1450 ms 后改为 3% | 49 s | 550 |

上表为模拟计算，假设本机位置读数准确、倍速立即生效且期间没有新的房间状态。误差出现后，最多还需 8 s 才会被定时检查发现，这段时间未计入表中。

由此可见，变速只负责将误差拉回 600 ms 以内，剩余的数百毫秒会一直保留到下一次换曲或跳转。连续两次确认用于避免位置读数的瞬时波动使倍速反复切换。若需要更高精度，最直接的修改是使停止阈值低于触发阈值；截至 2026-12-21，二者均为 600 ms。

### 4.7 断线、停顿与安全暂停

听众的定时检查每 8 s 运行一次，处理三类异常。收到的版本号不连续时，说明遗漏了更新，下一次检查会经 HTTP 重新获取完整状态；WebSocket 超过 45 s 没有任何消息时同样重新获取，两次重新获取之间至少间隔 30 s。本机显示正在播放而位置 8 s 未前进时，判定为卡住，随即重新同步并再次索取直链，12 s 内不重复执行。应用回到前台时也会主动发送一次 ping，5 s 内无回复即重连。

断线期间用户的操作存放在一个至多 8 条的队列中，重连后补发。听众的请求若未在房间状态中得到反映，每隔至少 3 s 重试一次，至多发送 4 次，18 s 后放弃。

听众拔出耳机时，本机静音并暂停，此后房间的状态更新不会使其从扬声器重新发声，直至用户主动恢复。恢复时先获取最新状态，再跳转到房间的当前位置。

### 4.8 测试

[`modules/listentogether`](../../modules/listentogether/) 下的单元测试以模拟时钟与模拟播放器检验以下规则：时钟平滑、单程样本只作初值、变速的四个档位、恰为 600 ms 时继续纠正、连续两次确认后才恢复原速、换曲宽限、过期状态不生效以及定时检查的限频。没有测试覆盖真实服务端、真实网络或两台设备之间的实际误差。

## 5. 验证设置

| 层次 | 内容 | 能说明的问题 |
|---|---|---|
| 算法对照 | 在计算机上直接执行固定版本的 BeatSync 源码，与移植结果逐字段比较，容差 10⁻⁶ | 移植与上游一致 |
| 回环网络 | Windows 桌面 JVM，客户端与服务端位于同一台机器，每种服务端 4 轮共 240 对探针 | WebSocket 库与调度的开销 |
| 单元测试 | 屏障、代次、慢成员、预热窗口、首帧定位、补偿 | 决策逻辑 |
| 模拟器 | Android 15 与 API 37 模拟器上的 Media3 播放 | 控制链路；模拟器时间戳不代表真实扬声器 |
| 双机检查 | #632 中两台手机的功能验证 | 功能可用，无误差数值 |

回环实验的步骤如下：两种服务端交替运行，各 4 轮；每轮先丢弃 10 对热身探针，再记录 60 对；另一条连接同时收发控制消息，以模拟房间中的其他成员。每对探针相隔 25 ms。原始数据逐对保存在 [`websocket-loopback.json`](../../tools_pub/beatsync-prototype/results/websocket-loopback.json)，运行方法见[原型说明](../../tools_pub/beatsync-prototype/README.md)。

“纯净率”指通过 ±5 ms 间隔检查的探针对所占比例；p50、p95、p99 为分位数。

## 6. 结果

### 6.1 算法一致性

原型在 1,516 个场景（16 个边界场景与 1,500 个生成场景）上与上游一致。Kotlin 版估计器另外通过了 95 行参照轨迹与一段 2,048 对探针的连续轨迹（[#704](https://github.com/cwuom/NeriPlayer/pull/704)）。这表明移植没有改变算法，但不能说明算法在无线网络上的精度。

### 6.2 回环往返时延

| WebSocket 服务端 | p50 (ms) | p95 (ms) | p99 (ms) | 最大 (ms) | 纯净率 |
|---|---:|---:|---:|---:|---:|
| Java-WebSocket | 1.1323 | 1.6761 | 1.8668 | 2.6281 | 240/240 |
| Ktor CIO | 1.3848 | 2.0774 | 3.8499 | 15.9717 | 237/240 |

数据见 [`websocket-summary.json`](../../tools_pub/beatsync-prototype/results/websocket-summary.json)。本项目采用 Java-WebSocket。两者记录 $t_1$ 的位置不同，因此差异中既包含库的开销，也包含测量位置的不同。实验未经过 Wi-Fi，不能用于推断手机之间的时延。

### 6.3 回环数据中的偏移误差

这组数据还可用于回答原报告未讨论的一个问题。客户端与服务端在同一进程中读取同一个 `System.nanoTime`，真实偏移恰为 0，因此估计出的偏移本身即为误差。下表为本文对已保存数据的重新计算，未重新运行实验。“每对取优”指通过间隔检查后取 RTT 较小者；“16 个窗口”指在同一轮内按 3.1.4 节的规则滑动选取，相邻窗口高度重叠，并非独立样本。分位数按最近秩（nearest rank）计算。

| 服务端 | 处理 | 数量 | p50 (ms) | p95 (ms) | p99 (ms) | 最大 (ms) |
|---|---|---:|---:|---:|---:|---:|
| Java-WebSocket | 单个探针 | 480 | 0.1719 | 0.4432 | 0.5913 | 0.8272 |
| Java-WebSocket | 每对取优 | 240 | 0.1650 | 0.4137 | 0.5082 | 0.5613 |
| Java-WebSocket | 16 个窗口 | 180 | 0.1218 | 0.2357 | 0.2357 | 0.2357 |
| Ktor CIO | 单个探针 | 480 | 0.3832 | 0.6110 | 0.8373 | 7.4692 |
| Ktor CIO | 每对取优 | 237 | 0.3528 | 0.5877 | 0.7541 | 0.7985 |
| Ktor CIO | 16 个窗口 | 177 | 0.2173 | 0.3246 | 0.4007 | 0.4007 |

由上表可得四点观察。第一，所有样本的误差均未超过 $RTT/2$，最大比值为 0.9361，与 3.1.2 节的上界相符。第二，窗口选取有效，Java-WebSocket 的最大误差由 0.8272 ms 降至 0.2357 ms。第三，误差具有固定方向：单个探针的偏移均值为 +0.205 ms（Java-WebSocket）与 +0.436 ms（Ktor CIO），即去程总是略慢于回程。这正是 3.1.2 节所述选取与平均都无法消除的固定不对称。

第四点涉及成对检查。被丢弃的 3 对均来自 Ktor CIO，且情形相同：第一个探针的 RTT 约 16 ms、误差约 7 ms，第二个探针完全正常。在这些样本对中直接选取 RTT 较小者，同样会选中正常的那一个。去掉该检查后重新计算，窗口输出的最大误差不变，仍为 0.2357 与 0.4007 ms。因此在这份数据上发挥作用的是最小 RTT 选取，成对检查没有带来额外收益；它在拥塞的无线网络上是否有效，需要另行测量。

### 6.4 测试规模

| 版本 | 结果 |
|---|---|
| #704 | 124 个局域网和 2,292 个播放运行时 JVM 测试，13 个 Android 15 模拟器测试通过 |
| #781 | 779 个相关 JVM 用例（局域网 270、局域网播放运行时 254、模型 163、应用 92），12 个 API 37 模拟器用例通过 |

数字来自合并请求的说明。用例数量反映规则的覆盖范围，与同步精度无关。

### 6.5 声学同步误差

未测量。[#704](https://github.com/cwuom/NeriPlayer/pull/704) 的说明写明，30 轮起播偏差的 P95 与十分钟漂移仍需借助共同时钟的录音来测量；[#781](https://github.com/cwuom/NeriPlayer/pull/781) 的说明写明，软件层面的同步并不意味着声学时延为零。#632 附有两台手机在同一秒截取的界面截图，界面上的秒数至多说明误差小于 1 s，不能作为同步精度。在线模式同样没有误差测量，第 4 节的阈值只说明何时开始纠正，不能视为已达到的精度。

## 7. 否定结果与已放弃的做法

以下各项均未留下声学上的前后对比，只能说明改动内容及当时给出的理由。

在 #632 的首个版本中，播放经由 WebView 内的 Web Audio 实现。这一做法可直接复用 BeatSync 的前端逻辑，并获得采样级的起播定时；其缺点是必须先下载并解码整首歌曲，文件上限为 200 MiB，解码后上限为 512 MiB，较慢的成员需要长时间等待。该版本在偏差超过 150 ms 时以跳转纠正。#704 改为 Media3 渐进播放。截至 2026-12-21，房间已不再使用这一引擎，但 `LanWebAudioEngine` 及其网页资源仍保留在源码中，仅被一个设备测试引用。

早期版本在应用内以 QuickJS 执行 BeatSync 的校时脚本，优点是与上游完全一致。#704 改用 Kotlin 移植，去掉了一个脚本引擎，并以 6.1 节的对照测试保证二者结果相同。

漂移的变速校正（0.2%）由 #704 引入、#781 移除，参数与影响见 3.10 节。#704 的设计说明提到，在模拟器上人为注入约 ±35 ms 的误差后，两个方向的校正均按预期触发；这验证的是控制逻辑，并未证明听感或精度有所改善。

#704 还会学习每条输出路由的启动时延，并在下次起播时提前相应时间启动。该机制需要先获得两次一致的样本，对首次起播和刚切换过的输出无效。#781 改用静音预热，旧逻辑保留给不经过屏障的调用。

早期规则允许错过时刻的成员自行改期。#781 改为全员等待，其后果是一台较慢或网络较差的设备会拖住整个房间；最坏情况下，解析、装载与预热须依次等满 45 s、30 s 与 30 s 才会报告失败。

#781 之前，房主会把装载失败或超时的成员移出当次起播。#781 一并取消了这种做法，静音的成员因此也被计入；为免全员等满 30 s，它改为立即报告失败，结果是一名成员接听电话后，其他人无法换曲、拖动或恢复播放，直到该成员手动恢复。全员等待的理由是较慢的设备会独自追赶、先后出声，这对不出声的设备并不成立。自 2026-12-28 起，静音成员不再计入起播，其他原因的失败仍会使房间停止。

## 8. 局限与对有效性的威胁

1. 缺少声学测量，这是最大的缺口。3.12 节中可能占主导的几项误差均为未知量。
2. 偏移估计假设往返对称。手机的 Wi-Fi 省电、漫游或单向拥塞会产生持续的不对称，成对检查无法察觉，最小时延选取只能减轻。代码在房间存续期间持有 CPU 唤醒锁与 Wi-Fi 锁以减少省电的影响，但未测量其效果。
3. 一个 RTT 很小的旧样本至多被沿用约 37.5 s。设备若在此期间从一个接入点漫游到另一个，偏移不会及时更新。
4. 起播后不做漂移校正，长曲目的误差取决于两台设备的晶振。
5. 时间戳更新间隔超过 250 ms 的设备无法通过预热，并会使整个房间无法起播。哪些机型属于此类尚无统计。
6. 局域网模式只使用系统音频输出。开启 USB 独占输出的设备在准备阶段即以 `OUTPUT` 错误拒绝装载，房间的本次起播随之失败。
7. 拖动后解码器丢弃的样本无法恢复，表现为短暂静音。
8. 任何成员离开或断线都会使房间暂停。在信号不稳定的环境中，一名成员反复掉线会反复打断所有人。
9. 加入局域网房间无需口令，传输不加密，仅适用于可信网络。
10. 所有设备必须使用协议版本 9，旧版本会被拒绝。
11. 在线模式的变速只把误差压到 600 ms 以内，稳定后仍可能相差约半秒。
12. 在线模式依赖各平台返回同一版本的音源。不同版本的前奏长度不同时，位置一致并不代表内容一致。
13. 6.3 节只有一台计算机上单次运行的数据，窗口样本相互重叠，分位数只描述该次运行。

## 9. 可复现性

### 9.1 软件复现

客户端代码、设计文档、测试与原型数据均已公开。服务端位于独立仓库，由 TheSmallHanCat 维护。

```bash
./gradlew :ltwlan:testDebugUnitTest
./gradlew :playback:runtime:testDebugUnitTest --tests "*lan*"
./gradlew :app:testDebugUnitTest --tests "*ListenTogether*"
node tools_pub/beatsync-prototype/js/ntp-trace.mjs
```

6.3 节的结果可由 `websocket-loopback.json` 直接复算：对每一对样本，取 `pure` 为真且 `rttMs` 较小的探针；按各轮的顺序，以长度为 16 的窗口选取 `rttMs` 最小者；统计 `offsetMs` 的绝对值。

### 9.2 声学测量方案

截至 2026-12-21，该方案尚未执行，列于此处供维护者或其他研究者使用。

实验目的是测量两台设备的出声时刻差 $\delta$，将其分为起播偏差与播放中的漂移两部分，并检验 3.12 节的误差预算。

录音需要一台双通道录音设备，两个通道共用同一个采样时钟，采样率不低于 48 kHz。设备 A 的耳机输出接左通道，设备 B 接右通道，这一组测量的是电气输出。扬声器单独测量：两支同型号话筒分别贴近两台设备的扬声器，距离相等并加以记录，尽量减少串音。蓝牙再单独测量。三组结果不得合并。

校准时先将同一路信号分送两个通道，录制 30 次，得到录音链路自身的通道差，后续结果均减去该值。随后交换 A 与 B 的通道重复部分测量；若交换后结果的符号未随之翻转，说明偏差来自录音链路。

测试信号采用一段无损音频：开头 1 s 为对数扫频，此后每 10 s 出现一次相同的扫频，其余部分为低电平噪声。扫频的自相关峰很窄，适合求取时间差；噪声使输出保持工作状态。起播处不得有淡入。

分析时对每个扫频截取两通道的片段求互相关，峰值位置用抛物线插值精确到亚采样级。48 kHz 下一个采样为 0.021 ms，远小于待测量。主峰与次高峰接近的片段视为无效，其数量须予以记录，不得静默删除。

测试条件至少包括：同型号与不同型号各一对；5 GHz 空闲、2.4 GHz 空闲，以及 2.4 GHz 上有持续下载；房主与成员各担任一次 A。每种条件下对起播、从暂停恢复与拖动各执行 30 次，每次都完整经过屏障。随后连续播放 10 分钟，每 10 s 取一个点，以最小二乘法求斜率；每 1000 s 变化 1 ms 对应速率差 1 ppm。

报告中每种条件给出中位数、P95、最大值、失败次数与全部原始值。30 次测量按最近秩计算的 P95 即升序排列的第 29 个值，紧邻最大值，因此应以重抽样（bootstrap）给出置信区间。同时记录软件日志中的偏移、RTT 与相位，用于判断误差主要来自校时还是输出。

对照组至少包括去掉静音预热与去掉最小 RTT 选取的两个版本，其余代码保持不变，否则无法判断改善来自哪一步。另应加入一组不做任何同步、由人工同时点击两台手机播放的基线。

判定标准须在查看数据之前确定。截至 2026-12-21，本项目尚未确定目标值；若以某个毫秒数作为合格线，应说明其来自听感实验还是文献。

## 10. 时间线

日期为 UTC+8。

| 日期 | 事件 |
|---|---|
| 2026-03-27 | TheSmallHanCat 提交在线一起听的首个实现 |
| 2026-04-02 | [#85](https://github.com/cwuom/NeriPlayer/pull/85) 合并，同日发布首个包含该功能的版本 |
| 2026-08-17 | [#359](https://github.com/cwuom/NeriPlayer/pull/359)：在线会话与播放同步重做 |
| 2026-10-18 | Lollipop2233 在 [#540](https://github.com/cwuom/NeriPlayer/issues/540) 提出局域网同步需求 |
| 2026-11-21 | [#632](https://github.com/cwuom/NeriPlayer/pull/632) 合并：局域网同步首个版本 |
| 2026-11-22 | [#704](https://github.com/cwuom/NeriPlayer/pull/704)：Kotlin 校时、硬件时间戳、渐进播放 |
| 2026-12-01 | [#781](https://github.com/cwuom/NeriPlayer/pull/781)：全员输出屏障、静音预热、协议版本 9 |

## 参考文献

1. Y. Geng, S. Liu, Z. Yin, A. Naik, B. Prabhakar, M. Rosenblum, A. Vahdat. [Exploiting a Natural Network Effect for Scalable, Fine-grained Clock Synchronization](https://www.usenix.org/conference/nsdi18/presentation/geng). NSDI 2018.
2. D. Mills, J. Martin, J. Burbank, W. Kasch. [RFC 5905: Network Time Protocol Version 4](https://www.rfc-editor.org/rfc/rfc5905). 2010.
3. F. Jiang 等. [BeatSync](https://github.com/freeman-jiang/beatsync)，提交 `94c38ab16ec861835ce0b4bc3a7db82dabbb9b88`，MIT 许可.
4. Android Developers. [AudioTrack.getTimestamp](https://developer.android.com/reference/android/media/AudioTrack#getTimestamp(android.media.AudioTimestamp)).
5. R. Y. Litovsky, H. S. Colburn, W. A. Yost, S. J. Guzman. [The precedence effect](https://doi.org/10.1121/1.427914). Journal of the Acoustical Society of America 106(4), 1633–1654, 1999.
