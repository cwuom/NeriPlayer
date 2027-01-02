[English](./usb-exclusive-output_EN.md) | [中文](./usb-exclusive-output.md)

# 在 Android 用户空间实现的 USB Audio Class 1/2 输出

> **概要**　本文描述一个运行于 Android 应用进程内的 USB 音频输出驱动，它通过 libusb 独占 USB DAC 的音频接口、绕过系统混音器，支持 UAC1/UAC2 的 Type I PCM 输出及自适应、同步与带显式反馈的异步端点。核心方法包括等时包长的整数余数调度、Q32 定点的反馈估计器与时钟状态机（首次锁定前输出静音）、旧内核上基于描述符证据的总线速度推断，以及仅依据可核实条件报告的比特完美状态。在 master `24621b0b3` 上，39 个主机测试条目在三种检查配置下运行；按公式计算，44.1→48 kHz 的 Kaiser 窗 sinc 重采样器在 20 kHz 处衰减 −0.22 dB，而此前的线性插值据 #502 记录约为 −5.5 dB。实体 DAC 的检查仅有 #1031 一次（一部 Android 17 手机、三台 DAC，修复后数据经原生路径送达）。主要局限在于多数改动未经实体 DAC 验证、没有声学测量，且 ±100,000 ppm 的反馈范围无法区分 44.1 kHz 与 48 kHz，缺乏可靠速率回读的异步 DAC 可能以错误速度播放而不报错。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.0，2026-12-21 |
| 对应代码 | master `24621b0b3`（本文涉及的 USB 代码自 `c20c97121` 起未变） |
| 首次实现 | 2026-07-10，提交 [`ab469e58f`](https://github.com/cwuom/NeriPlayer/commit/ab469e58f)（UAC1）；2026-07-14，提交 [`ee746bd54`](https://github.com/cwuom/NeriPlayer/commit/ee746bd54)（UAC2）；2026-07-20，提交 [`30397b1f8`](https://github.com/cwuom/NeriPlayer/commit/30397b1f8)（显式反馈运行时） |
| 公开版本 | 首个包含该功能的版本为 `NeriPlayer-19954576.07130356`；2026-12-18 发布的 `NeriPlayer-29bc2168b.12181817` 包含本文提及的全部已合并 PR |
| 主要代码 | [`modules/native/src/main/cpp/usb/`](../../modules/native/src/main/cpp/usb/)，[`core/player/usb/`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/)，[`core/player/policy/usb/`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/policy/usb/) |
| 作者 | cwuom；采样率显示修正由 jijiayi0626 提交（[#870](https://github.com/cwuom/NeriPlayer/pull/870)） |
| 许可 | 仓库为 GPL-3.0；自有 native 代码另有附署名条件的替代授权，见 [native README](../../modules/native/src/main/cpp/README.md)；libusb 1.0.30 为 LGPL-2.1-or-later |

## 摘要

本文描述一个运行于 Android 应用进程内的 USB 音频输出驱动。该驱动通过 libusb 独占 USB DAC 的音频接口，绕过系统混音器，直接向等时（isochronous）端点发送 PCM。支持范围为 USB Audio Class（UAC）1.0 与 2.0 的 Type I PCM 输出，端点同步方式涵盖自适应（adaptive）、同步（synchronous）以及带显式反馈（explicit feedback）的异步（asynchronous）端点。正文依次给出描述符与时钟图的解析规则、端点选择、采样率协商、等时包长的整数调度、反馈值的换算与估计、重采样滤波器、旧内核上的总线速度推断、故障恢复、音量保护以及设备匹配规则，每个核心算法均附伪代码与算例。

描述符格式、显式反馈与等时传输均依据 USB 规范；按 2 的幂次修正反馈格式的做法，代码注释注明与 Linux snd-usb-audio 一致；重采样器为常规的 Kaiser 窗 sinc 多相（polyphase）滤波器。本项目的工作在于将上述方法组合于应用进程之内，具体包括 Q32 定点的估计器与时钟状态机、首次锁定前的静音门控、内核不提供速度信息时的总线速度推断、有次数上限的恢复与句柄隔离，以及仅依据可核实条件报告的比特完美（bit-perfect）状态判定。本项目未系统检索专利或商业播放器的实现，因此不主张上述做法具有首创性。

本文不含声学测量，也不含总线抓包或 DAC 数字输出的回采数据。多数改动仅经过主机测试，未在实体 DAC 上验证，第 7 节与第 9 节逐项注明。文中标注“计算”的数值由公式或简短脚本得出，未在设备上测量。

## 1. 问题与约束

### 1.1 系统混音器中的重采样

同一部手机上，音乐、通知音、导航播报与游戏音频可能同时发声，而音频硬件只有一路数据流。Android 音频服务由混音线程将各应用的数据相加后交给音频 HAL。相加要求所有输入具有相同的采样率，因此混音线程以输出端当前打开的速率运行，速率不同的应用数据须先经重采样。例如，44.1 kHz 的 CD 音轨在以 48 kHz 打开的输出上播放时，每个样本均被重新计算；混音器还会施加系统音量与系统音效，并按 HAL 打开时的位深输出。上述处理对日常使用是合理的，但其结果是 DAC 无法收到与文件相同的数据，DAC 的采样率也无法随曲目切换。[#100](https://github.com/cwuom/NeriPlayer/issues/100) 提出的需求即为绕过这一重采样环节。

自 Android 14 起，系统为 USB 设备提供首选混音属性（preferred mixer attributes），其中 `BIT_PERFECT` 行为不进行混音、音量与音效处理，但其可用性取决于厂商的音频 HAL [1]。由应用自带驱动，可以在更多设备上控制采样率与位深；相应地，下文所列各项均须由应用自行处理。

### 1.2 USB 独占模式的定义

USB DAC 接入后，通常由内核的 snd-usb-audio 驱动认领其音频接口，系统再将其作为声卡使用。本文所称独占（exclusive）模式，是指应用在用户授权后经 `UsbManager` 取得设备的文件描述符，由 libusb 将内核驱动从音频接口上分离（detach），自行认领这些接口并直接提交 USB 传输。在应用释放接口之前，系统与其他应用均无法经该 DAC 输出声音；采样率、位深、声道、音量与故障恢复亦全部由应用负责。

### 1.3 约束

第一，驱动运行于用户空间。传输由 libusb 提交，完成回调在普通用户线程上执行，调度不具备硬实时保证。事件线程延迟数十毫秒唤醒属于常见情况，驱动只能依靠预先排队的数据加以吸收。

第二，DAC 可能是时钟主设备。异步端点按自身晶振的节拍消耗数据，而手机的 USB 帧时钟与 DAC 的音频时钟之间总存在数十 ppm（百万分率）的偏差。以 50 ppm 计，44.1 kHz 下每秒多出或缺少 2.205 帧，一小时累计 7938 帧，相当于 180 ms 音频（计算）。若主机只按标称速率发送，任何固定大小的缓冲终将溢出或耗尽，因此每包帧数必须依据反馈端点调整。

第三，描述符的质量参差不齐。同一音频功能可能提供多个备用设置与多个时钟源，也可能报告不完整或自相矛盾的值；反馈值的格式也常与规范不符（见 4.6 节）。

第四，独占输出绕过系统音量。数字满幅信号直接送入耳机放大器，音量错误会立即转化为声压，因此音量逻辑缺陷的后果比普通播放更严重。

第五，故障后的资源回收更为复杂。已取消的等时传输可能长时间不返回，其间内核与 libusb 仍持有缓冲区地址；过早释放会导致访问已释放内存（use-after-free），无限期等待则会阻塞播放。

## 2. 基础与相关工作

### 2.1 USB Audio Class

UAC1 [2] 与 UAC2 [3] 将一个音频功能划分为两类接口。音频控制接口（AudioControl）描述设备内部拓扑：USB 数据由输入终端（Input Terminal）进入，经特征单元（Feature Unit，负责音量与静音），由耳机或线路输出终端（Output Terminal）输出。音频流接口（AudioStreaming）负责数据传输，包含若干备用设置（alternate setting）；0 号备用设置不含端点、不占用带宽，其余每个备用设置对应一种声道数、位深与端点的组合。开始播放即切换至某个非零备用设置，停止播放则切回 0 号。

两个版本的差异集中于采样率的表示。UAC1 的格式描述符直接列出支持的采样率，设置采样率的请求发往端点。UAC2 将采样率从格式描述中移除，新增时钟源（Clock Source）、时钟选择器（Clock Selector）与时钟倍频器（Clock Multiplier）三类实体；采样率是时钟源的属性，主机须先从终端沿时钟图找到时钟源，再向其发送请求。

### 2.2 等时传输、帧与微帧

USB 等时传输预留带宽且不重传，适用于音频。主机以固定节拍访问端点，全速（full speed，12 Mbit/s）总线每 1 ms 一个帧，高速（high speed，480 Mbit/s）总线每 125 µs 一个微帧（microframe）。端点描述符的 `bInterval` 可将该节拍按 2 的幂次放慢。下文将端点相邻两次访问之间的时间称为一个间隔（interval），每秒间隔数记为 $N$。每个间隔发送一个包，包长可变，但不得超过端点声明的最大包长。

libusb 的一个等时传输（transfer）包含多个连续的包，对应内核中的一个 URB（USB Request Block）。应用通常同时挂起多个传输，前一个完成时后续传输已在控制器中排队；已排队数据的时长即为应用可容忍的最大调度延迟。

### 2.3 同步方式与显式反馈

端点描述符的 `bmAttributes` 规定 DAC 与主机之间的时钟关系。自适应端点使自身时钟跟随接收到的数据，同步端点锁定于 USB 帧节拍，二者均只要求主机按标称速率发送。异步端点使用自身晶振，并经一个 IN 方向的反馈端点向主机报告每个间隔实际消耗的采样数。USB 2.0 规范 [4] 第 5.12.4.2 节规定了显式反馈的格式：全速设备以 10.14 定点数表示每 1 ms 帧的采样数，高速设备以 16.16 定点数表示每个 125 µs 微帧的采样数，其中“10.14”表示 10 个整数位与 14 个小数位。另有隐式反馈（implicit feedback），即设备以录音端点的数据量间接表示速率，本驱动支持 UAC2 设备以描述符标明的此种方式，见 4.7 节。

### 2.4 参考实现

Linux 的 snd-usb-audio [5] 是公开的参考实现，其文件头注释同样说明反馈载荷为 Q10.14 或 Q16.16、长度为 3 或 4 字节。libusb [6] 提供用户空间的传输接口，并支持包装 Android 的文件描述符。本项目未复制 snd-usb-audio 的代码，代码注释注明了参照其行为的两处，即反馈端点的匹配方式与反馈格式的移位修正。

## 3. 总体结构

```mermaid
flowchart LR
    A[Media3 解码的 PCM] --> B[格式选择与写入规划<br/>Kotlin]
    B --> C[PCM 环形缓冲<br/>转换、重采样、音量]
    C --> D[等时包调度]
    D --> E[等时 OUT 端点]
    F[反馈 IN 端点] --> G[解码与归一化]
    G --> H[估计器与时钟状态机]
    H --> D
    I[描述符与时钟图] --> B
    I --> D
```

Kotlin 层负责权限、设备选择、格式候选、音频焦点、恢复预算与界面；C++ 层负责描述符、控制传输、等时传输、反馈与 PCM 处理。两层之间仅传递一个递增的句柄编号，C++ 侧以加锁的表将编号映射至对象。过期编号查不到对象时调用直接返回失败，因此不会解引用失效指针。

打开一台 DAC 的步骤如下，每一步均可在 [`usb_exclusive_device_session.cpp`](../../modules/native/src/main/cpp/usb/exclusive/usb_exclusive_device_session.cpp) 中找到对应代码。

```text
nativeOpen(fd, rate, channels, valid_bits, subslot):
  service quarantined handles left from before, once
  if rate outside 8000..768000, channels outside 1..8, valid_bits outside 8..32,
     subslot outside 1..4 or valid_bits > subslot*8: fail
  if less than 1500 ms since interfaces were last released: wait for the rest
  reserve 1 quarantine slot (8 in total); refuse to open when none is free
  duplicate the fd -> initialise libusb (device discovery off) -> wrap the fd
  enable automatic detach of the kernel driver
  determine the bus speed                                   # Section 4.9
  select alternate setting and endpoints                    # Sections 4.1, 4.2
  claim the AudioControl and AudioStreaming interfaces
  store the feature units' original values, unmute, set 0 dB
  UAC1: select the alternate setting -> set the rate
  UAC2: set the rate -> select the alternate setting
  compute the transfer window                               # Section 4.5
  go back to alternate setting 0 and wait for playback
  register the handle number and return it
  any step fails: release what was acquired, in reverse order
```

UAC1 与 UAC2 的激活顺序相反，原因在于协议本身。UAC1 的采样率请求发往等时端点，而该端点仅在对应备用设置生效后才存在；UAC2 的请求发往时钟实体，先确定时钟再打开数据流，可避免 DAC 先以旧速率锁定。1500 ms 的等待用于使上一次释放接口后的设备状态趋于稳定。

运行时涉及的线程见下表。

| 线程 | 职责 | 优先级 |
|---|---|---|
| 播放线程（ExoPlayer） | 格式转换、重采样、写入 PCM 环形缓冲 | `THREAD_PRIORITY_URGENT_AUDIO` |
| USB 事件线程 | 处理 libusb 事件，在完成回调中取数、确定包长并重新提交；反馈回调亦在此线程执行 | 请求 −19，失败时仅记录日志 |
| `NeriUsbVolume` | 监听系统音量，发送 DAC 音量控制请求 | 默认 |
| 隔离泵线程 | 等待超时未返回的已取消传输，随后释放句柄 | 默认 |
| 单通道 IO 协程 | 应用在前后台之间切换时重配缓冲 | 默认 |

表中最后一行源自 [#949](https://github.com/cwuom/NeriPlayer/pull/949)。原生的暂停与冲刷操作会持有句柄锁，在慢速 DAC 上可持续数秒；缓冲重配需要同一把锁，此前在主线程执行，可能导致界面一并卡顿。

## 4. 方法

### 4.1 描述符与端点选择

#### 解析的字段

描述符由首尾相接的记录组成，每条记录以长度与类型两个字节开头。解析器逐条前进，遇到长度小于 2 或越过缓冲末尾的记录即停止并报告截断。UAC1 由 [`usb_uac1_format.cpp`](../../modules/native/src/main/cpp/usb/uac1/usb_uac1_format.cpp) 解析，UAC2 由 [`usb_uac2_format.cpp`](../../modules/native/src/main/cpp/usb/uac2/usb_uac2_format.cpp) 解析。下表中的偏移均从该条描述符的首字节起算。

| 描述符（类型/子类型） | 使用的字段与偏移 | 接受条件 |
|---|---|---|
| UAC1 AS_GENERAL（0x24/0x01，至少 7 字节） | `wFormatTag` 5–6 | 等于 0x0001（PCM） |
| UAC1 FORMAT_TYPE（0x24/0x02，至少 8 字节） | 格式类型 3，声道 4，子槽字节 5，有效位 6，采样率个数 7，采样率表从 8 起每个 3 字节 | Type I；有效位不超过子槽×8；个数为 0 时 8–10 与 11–13 为连续区间的下限与上限 |
| UAC1 端点通用（0x25/0x01，至少 7 字节） | 属性 3 的 bit 0 | 1 表示支持设置采样率 |
| UAC2 AS_GENERAL（0x24/0x01，至少 16 字节） | 终端编号 3，格式类型 5，格式位图 6–9，声道 10 | Type I，位图 bit 0（PCM）置位 |
| UAC2 FORMAT_TYPE（0x24/0x02，至少 6 字节） | 格式类型 3，子槽字节 4，有效位 5 | 同上 |
| UAC2 输入终端（0x24/0x02，至少 17 字节） | 编号 3，时钟 7 | 与 AS_GENERAL 的终端编号匹配 |
| UAC2 输出终端（0x24/0x03，至少 12 字节） | 编号 3，时钟 8 | 同上 |
| UAC2 时钟源（0x24/0x0A，至少 8 字节） | 编号 3，属性 4，控制位图 5 | 低 2 位为 01 表示只读，11 表示可读写，其余视为无控制 |
| UAC2 时钟选择器（0x24/0x0B） | 编号 3，引脚数 4，各引脚的来源从 5 起 | 引脚数大于 0 且长度足够 |
| UAC2 时钟倍频器（0x24/0x0C） | 编号 3，来源 4 | 来源大于 0 |
| 标准端点（0x05） | 地址 2，属性 3，最大包长 4–5，`bInterval` 6，UAC1 另有 `bSynchAddress` 8 | 见下文 |

输入终端与 UAC2 FORMAT_TYPE 的子类型均为 0x02。前者仅出现于音频控制接口，后者仅出现于音频流接口，解析时依所在接口加以区分。

标准端点的属性字节分为三部分，bit 0–1 为传输类型（1 表示等时），bit 2–3 为同步方式（0x04 异步，0x08 自适应，0x0C 同步），bit 4–5 为用途（0x00 数据，0x10 显式反馈，0x20 隐式反馈）。

#### 算例：UAC1 描述符的逐字节解析

以下描述符为说明而构造，不取自任何真实设备。它描述一个支持 44.1 kHz 与 48 kHz 的立体声 24 位自适应端点，共 46 字节。

```text
Offset  Bytes                                      Meaning
  0   09 04 01 01 01 01 02 00 00                   interface 1, alternate 1, 1 endpoint, audio/streaming/UAC1
  9   07 24 01 01 01 01 00                         AS_GENERAL: terminal 1, wFormatTag = 0x0001
 16   0E 24 02 01 02 03 18 02 44 AC 00 80 BB 00    FORMAT_TYPE: Type I, 2 channels, 3-byte subslot,
                                                   24 bits, 2 rates: 0x00AC44, 0x00BB80
 30   09 05 01 09 26 01 01 00 00                   endpoint 0x01 (OUT), attributes 0x09, max packet 0x0126
 39   07 25 01 01 00 00 00                         endpoint general: the rate can be set
```

`44 AC 00` 为小端序的 0x00AC44，即 44100；`80 BB 00` 为 48000。端点属性 0x09 分解为等时（1）、自适应（0x08）与数据用途。`26 01` 即 0x0126 = 294 字节；每帧占 2 × 3 = 6 字节，可容纳 49 帧，而全速下 48 kHz 每包恰需 48 帧，余量为 1 帧。该候选的得分为 10000 + 300（离散采样率）+ 100（可设置采样率）+ 40（自适应）= 10440。

#### 算例：UAC2 描述符的逐字节解析

本例同样为构造数据，描述一个 24 位有效位、4 字节子槽的立体声异步端点，其时钟经过一个选择器。音频控制接口中与时钟相关的描述符如下。

```text
11 24 02 02 01 01 00 28 02 03 00 00 00 00 00 00 00   input terminal 2, type 0x0101 (USB streaming), clock 0x28
08 24 0A 29 03 07 00 00                              clock source 0x29, internal programmable, controls 0x07 -> read/write
08 24 0A 2A 00 05 00 00                              clock source 0x2A, external, controls 0x05 -> read-only
08 24 0B 28 02 29 2A 00                              clock selector 0x28, 2 pins: 0x29, 0x2A
```

音频流接口的 1 号备用设置共 53 字节。

```text
Offset  Bytes                                            Meaning
  0   09 04 01 01 02 01 02 20 00                         interface 1, alternate 1, 2 endpoints, protocol 0x20 (UAC2)
  9   10 24 01 02 00 01 01 00 00 00 02 03 00 00 00 00    AS_GENERAL: terminal 2, Type I, PCM, 2 channels
 25   06 24 02 01 04 18                                  FORMAT_TYPE: 4-byte subslot, 24 bits
 31   07 05 01 05 C8 00 01                               endpoint 0x01 (OUT), attributes 0x05, 200 bytes, bInterval 1
 38   08 25 01 00 00 00 00 00                            class-specific endpoint descriptor
 46   07 05 81 11 04 00 04                               endpoint 0x81 (IN), attributes 0x11, 4 bytes, bInterval 4
```

属性 0x05 表示等时加异步，0x11 表示等时加反馈用途。格式描述符中不含任何采样率，主机须从终端 2 找到时钟 0x28，再经选择器到达 0x29 或 0x2A 后方可查询。数据端点每微帧发送一个包，200 字节 ÷ 8 字节/帧 = 25 帧，而 192 kHz 每微帧需 24 帧，容量足够。反馈端点的 `bInterval = 4` 表示每 $2^{3}$ 个微帧即每 1 ms 报告一次。若选择器指向 0x29，得分为 11000 + 300（可读写时钟）+ 20（带反馈的异步）= 11320。

#### 候选检查与打分

驱动首先要求声道数、有效位数、子槽字节数与采样率精确匹配。C++ 层不隐式更换格式，格式更换由上层按 4.4 节的顺序显式发起。通过格式检查的候选再依次接受以下三项端点检查。

1. 存在用途为数据的等时 OUT 端点。
2. 端点容量足够，即 $\lceil f_s / N \rceil \cdot b \le P_{max}$。其中 $f_s$ 为采样率， $b$ 为每帧字节数（声道数 × 子槽字节数）， $P_{max}$ 为按整帧向下对齐后的端点最大包长。
3. 同步方式受支持。自适应与同步端点直接接受；异步端点须能建立显式反馈配置，或能配对到隐式反馈的录音端点（仅 UAC2），没有任何反馈端点时按标称速率发送（见下文）；声明了隐式反馈却找不到可用录音端点的一律拒绝。

间隔数由总线速度与 `bInterval` 决定，其中 `bInterval` 先被限制在 1 至 16 之间：

$$N = \frac{N_0}{2^{bInterval-1}},\qquad N_0 = \begin{cases}8000 & \text{高速及以上}\cr 1000 & \text{全速、低速或未知}\end{cases}$$

反馈端点须同时满足 IN 方向、等时传输与反馈用途三个条件。UAC1 的旧式描述符将用途字段留空，仅在数据端点的 `bSynchAddress` 中给出反馈端点地址，此种写法同样接受。匹配结果必须恰为一个，零个或多个均予拒绝，因为选错反馈端点将得到无意义的速率。此外，建立反馈配置需要确定的全速或高速；速度未知或为超高速（SuperSpeed）时，异步端点被拒绝，原因见 4.9 节。

部分 DAC 将数据端点标为异步，却既不填写 `bSynchAddress`，同一备用设置中也没有任何等时 IN 端点，主机因而无从得知其实际速率。Linux snd-usb-audio 对此类设备不建立同步端点，直接按标称速率发送；本驱动采用相同做法，按 4.5 节的无反馈调度播放（[#1391](https://github.com/cwuom/NeriPlayer/issues/1391)）。若设备确以自身晶振计时，偏差将无法校正，长时间播放可能出现偶发的断续，这与系统输出的情形相同。若备用设置中存在用途不明的等时 IN 端点，则它可能是未标明的反馈端点，仍予拒绝。UAC2 设备先按下述规则查找隐式反馈，找不到时采用同样的做法。

隐式反馈的录音端点位于另一个音频流接口。候选须同时满足：IN 方向、等时传输、用途字段标为隐式反馈（0x20）且不是自适应同步；格式为 Type I PCM；容量足以承载当前采样率；沿时钟图追溯后，与播放端点必然同速，即二者位于同一音频控制接口，路径在某一实体汇合，且汇合之前没有倍频器，也没有读不到引脚的选择器；播放间隔不超过 8 个总线单位（高速下为 1 ms）。时钟不同速时，录音帧数不可用作反馈。多个候选中取最大包长最小者，因为驱动只需计数，不必占用更多总线带宽。没有标明用途的录音端点即使共用时钟也不采用，snd-usb-audio 默认亦不采用。UAC1 没有时钟图，无法证明两个方向同速，因此仍拒绝隐式反馈。规则实现见 [`usb_implicit_feedback_source.cpp`](../../modules/native/src/main/cpp/usb/exclusive/usb_implicit_feedback_source.cpp)。

选择流程的伪代码如下。

```text
select_alternate(configuration descriptor, target format):
  for protocol in {UAC1, UAC2}:
    best = none
    for each alternate setting of each AudioStreaming interface (descriptor order):
      wrong protocol, unparsable format or format != target -> note the reason, skip
      UAC2: follow the clock graph to the source                     # Section 4.2
            without rate control, GET_CUR must equal the target
      no valid OUT endpoint, too small or unsupported sync type -> note the reason, skip
      s = score()
      if best exists and s <= best.score: skip        # on a tie the first one stays
      best = this candidate
  both found: take UAC2 when its score >= the UAC1 score
  none found: fail, listing why each alternate setting was rejected
```

打分采用整数加和，各项分值见下表。

| 条件 | UAC1 | UAC2 |
|---|---:|---:|
| 基础分 | 10000 | 11000 |
| 采样率固定 / 离散 / 连续 | +400 / +300 / +200 | 不适用 |
| 可设置采样率 | +100 | +300 |
| 采样率只读 | 不适用 | +100 |
| 自适应 / 同步 / 带反馈的异步 | +40 / +30 / +20 | +40 / +30 / +20 |

UAC1 最高为 10540 分，UAC2 最低为 11000 分。因此只要存在可用的 UAC2 候选，其得分必然高于任何 UAC1 候选，“同分时选择 UAC2”的规则在现有分值下不会触发。从效果上看，自适应端点得分高于异步端点，使选择倾向于不依赖反馈运行时的路径。音质讨论中常认为带反馈的异步端点更优，该打分并未以此为依据。

实现位于 [`usb_exclusive_device_selection.cpp`](../../modules/native/src/main/cpp/usb/exclusive/usb_exclusive_device_selection.cpp)。仓库中另有一个分值不同的 [`usb_uac2_candidate_model.cpp`](../../modules/native/src/main/cpp/usb/uac2/usb_uac2_candidate_model.cpp)，它仅编译进主机测试，不代表应用的实际行为。主机测试覆盖了描述符解析、显式与隐式反馈端点匹配及同步策略；上述生产选择函数依赖 libusb 的设备对象，未编译进主机测试，故打分规则没有直接测试。

### 4.2 UAC2 时钟图

本步骤确定采样率请求的接收实体。早期实现假定终端直接连接时钟源，而 XMOS 参考固件中终端先连接到时钟选择器，导致报错 `uac2_terminal_link_not_found`，此类台式解码器因此无法进入独占模式（[#502](https://github.com/cwuom/NeriPlayer/pull/502)）。

```text
find_clock_source(terminal ID):
  entry = clock ID in the terminal descriptor
  if entry is itself a clock source, or there are no selectors or multipliers: return entry
  walk along source IDs from the terminal, remembering the entities visited:
    16 entities already visited  -> fail DepthExceeded
    ID does not exist            -> fail MissingEntity
    ID already visited           -> fail Cycle
    clock source                 -> success, return its ID
    clock selector: read the current pin with GET_CUR; use pin 1 if unreadable or out of range
    clock multiplier: go to its only source
  the same ID occurs twice       -> fail DuplicateEntity
```

以 4.1 节的例子说明：终端 2 的时钟为 0x28，是一个选择器；GET_CUR 返回 1 时遍历到达 0x29，即可读写的时钟源，函数返回 0x29。若 GET_CUR 返回 2，则到达外部时钟 0x2A；该时钟只读，仅当其当前频率恰好等于目标时可用。[`usb_uac2_clock_graph_test.cpp`](../../modules/native/src/main/cpp/tests/usb/uac2/usb_uac2_clock_graph_test.cpp) 以类似拓扑（选择器 40，内部时钟 41，外部时钟 42）断言了这两种遍历路径，以及引脚读取失败时到达内部时钟的情形。

倍频器的处理存在一项简化。图遍历代码能够按最大公约数约分倍频比并检查溢出，测试亦覆盖该部分；但生产路径不读取倍频器的分子与分母，二者保持默认值 1/1。因此，对于经过倍频器的设备，目标采样率被原样发往源时钟；倍频比不为 1 时，设置后的回读将发现不一致并拒绝该格式。截至 2026-12-21，项目未收到此类设备的报告。

#### 外部时钟无信号

选择器可能停留于光纤、同轴等外部输入，而该输入并无信号，此时 DAC 没有可用的时钟。[#502](https://github.com/cwuom/NeriPlayer/pull/502) 曾将此记为已知限制；现由 [`usb_uac2_clock_fallback.cpp`](../../modules/native/src/main/cpp/usb/uac2/usb_uac2_clock_fallback.cpp) 改接内部时钟，规则如下：

```text
settle_clock(terminal):                      # once after the claim, and before each reconfiguration
  a pin on the route is unreadable           -> keep everything as it is
  current source is internal                 -> keep   # some internal clocks always report "invalid"
  validity of the external source:
    no validity control, or read fails       -> keep
    valid now, or valid 50 ms later          -> keep
  for each writable selector on the route, for each of its pins:
    the pin leads to an internal source that does not report "invalid"
                                             -> SET_CUR the pin, read it back, done
       pin unreadable after the write        -> give up, the DAC may use either clock
                                                this holds for the whole session until the pin is read again
  none found                                 -> keep, log a warning
```

该步骤必须在认领音频控制接口之后执行。认领之前接口可能仍由内核驱动持有，控制请求会失败，选择阶段只能假定引脚 1（推断，依据为内核 usbfs 的接口检查，未经实体设备验证）。因此，认领后若能读到播放路由上的全部引脚，即按真实的时钟路由重新选择一次输出格式。引脚只看播放路由上的选择器，同一接口内其他选择器读取失败不影响切换。

重新选择遵循三条规则：

- 仅在已认领的播放接口内选择。引脚确认后，另一接口的评分可能变高，但已认领的接口仍然可用，不应因此放弃打开。此时若首次认出隐式反馈的录音接口，则补充认领。
- 使用切换时已确认的引脚，不再读取。再次读取一旦偶发失败，就会退回引脚 1，采样率请求便会发往没有信号的外部时钟。重新配置时若读取失败，同样沿用设备最近一次答复的引脚。
- 外部时钟没有采样率控制时，认领前只能读到它当前的频率，没有信号时该值无效。若此后仍可能改接内部时钟，则保留该格式并排在所有已核对的格式之后，认领后再核对。

切换只在设备明确答复无效时发生，且仅切往内部时钟：改接另一个外部输入等于替用户猜测信号来源。关闭设备时不恢复原引脚，与 Linux `snd-usb-audio` 一致。切换结果写入运行报告的 `formatSelection`，形如 `clockFallback=42->41`。[`usb_uac2_clock_fallback_test.cpp`](../../modules/native/src/main/cpp/tests/usb/uac2/usb_uac2_clock_fallback_test.cpp) 以模拟的 DAC 断言了切换、保持与写入失败等情形，[`usb_exclusive_device_selection_test.cpp`](../../modules/native/src/main/cpp/tests/usb/exclusive/usb_exclusive_device_selection_test.cpp) 断言了重新选择的三条规则。

### 4.3 采样率设置与回读

发出设置请求并不保证 DAC 已切换时钟。[#988](https://github.com/cwuom/NeriPlayer/pull/988) 之前，部分 DAC 始终报告旧时钟，而播放器仍按请求的速率打包。设 DAC 停留于 48 kHz 而播放器认定为 44.1 kHz，则播放速度快 8.8%，音高升高约 1.47 个半音（计算）。自 #988 起，回读值与请求值明确不一致时拒绝该格式。

UAC1 的请求为 SET_CUR（0x01），值字段为 0x0100，发往端点，数据为 3 字节小端频率；回读使用 GET_CUR（0x81）。UAC2 的请求发往时钟实体，数据为 4 字节小端频率。控制传输的超时为 1000 ms。UAC2 时钟可读写时，驱动先以 RANGE 请求（0x02，缓冲 512 字节）获取支持范围。RANGE 应答由 2 字节的区间个数与其后每个区间的 12 字节组成，后者依次为最小值、最大值与步进；步进为 0 仅在最小值等于最大值时有效。

```text
negotiate_rate(target f):
  UAC2 read/write clock:
    read RANGE; success and f in no range -> fail unsupported_by_range
    RANGE fails (other than device gone)  -> ignore, still try SET_CUR
  no rate control:
    UAC1 descriptor lists only f          -> accept, mark fixed_descriptor_no_control
    other UAC1 cases                      -> fail
    UAC2 read-only or no control          -> GET_CUR must equal f, otherwise fail
  send SET_CUR(f)
    UAC1 descriptor lists only f and the device does not support the request
                                          -> accept, mark fixed_descriptor_set_cur_unsupported
  for attempt = 0, 1, 2, 3:
    r = GET_CUR
    r <= 0 or the read fails -> accept, record the real rate as 0 (unknown)
    r = f                    -> accept, mark set_cur_verified or set_cur_verified_after_settle
    attempt < 3              -> wait 5, 10, 20 ms and read again
  still different -> fail; the error names the requested and the actual value
```

最坏情况下额外等待 35 ms，代码注释说明该等待用于时钟锁定。回读失败时仍继续播放，理由见 #988：部分设备没有可靠的回读，若一律拒绝，原本可用的 DAC 将无法使用独占模式；相应地，界面只能显示“未验证”。

请求被拒后，Kotlin 层的 [`UsbActivationClockRetry.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/session/UsbActivationClockRetry.kt) 可改用其他速率重试，即从候选中移除被拒速率，并将 DAC 报告的速率排至首位。同一设备在 30 s 内仅允许重试一次，以免在两个均无法锁定的频率之间往复切换。起播后由反馈测得的速率族不符（见 4.7 节）沿用同一机制。

播放中切换曲目时，优先复用已打开的设备：先排空遗留传输，切回 0 号备用设置，重新协商，再启动新的流；仅当新格式需要不同的接口时才关闭并重新打开设备。重新激活会清除旧的协商结果，因为切换备用设置可能使 DAC 改变时钟。

[`usb_uac2_format_test.cpp`](../../modules/native/src/main/cpp/tests/usb/uac2/usb_uac2_format_test.cpp) 断言了回读结果的分类、等待时长表与 RANGE 解析，[`usb_streaming_interface_lifecycle_test.cpp`](../../modules/native/src/main/cpp/tests/usb/exclusive/usb_streaming_interface_lifecycle_test.cpp) 断言了激活顺序。控制传输本身依赖真实设备，没有测试。

### 4.4 格式候选与比特完美模式

[`UsbExclusiveOutputFormatResolver.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/sink/UsbExclusiveOutputFormatResolver.kt) 生成一个有序的候选列表。native 层打开设备时从首个候选开始尝试，报告“无匹配格式”时转向下一个。

速率的排序规则如下。首位为源采样率或用户固定的速率；用户允许兼容回退时，随后加入与源同属 44.1 kHz 或 48 kHz 系列的速率，其余速率按与源速率的距离由近及远排列，距离相同时取较高者，总数至多 12 个。同系列速率优先的原因是其转换比例简单，例如 88.2→44.1 kHz 恰为 2:1。位深与容器的候选顺序见下表。

| 源有效位数 | 候选（有效位数/子槽字节数） |
|---:|---|
| 16 | 16/2，24/3，24/4，32/4 |
| 24 | 24/3，24/4，32/4，16/2 |
| 32 | 32/4，24/3，24/4，16/2 |

浮点 PCM 按 32 位请求。每个速率依次尝试全部位深布局，每个布局再依次尝试各声道数，即宁可改变声道数，也不轻易降低采样率，代码注释写明了这一取舍。以 16 位 44.1 kHz 立体声为例，若 DAC 是仅支持 48 kHz/16 位的小型 USB 解码器（俗称“小尾巴”，dongle），44.1 kHz 下的四种布局均失败，88.2 kHz 等同系列速率亦失败，最终选定 48 kHz/16/2。系统未提供声道能力时（例如开发者选项“停用 USB 音频路由”（Disable USB audio routing）处于开启状态），声道数改由描述符读取，见 4.14 节。

比特完美模式始终跟随源采样率与源位深，忽略用户固定的速率与位深，并关闭软件音量、淡入淡出与声道平衡。格式转换所采用的路径取决于输入与输出的关系（实现见 [`usb_pcm_pipeline.cpp`](../../modules/native/src/main/cpp/usb/pcm/usb_pcm_pipeline.cpp)），见下表。

| 条件（速率与声道数均相同） | 路径 | 样本值 |
|---|---|---|
| 小端整数，有效位与子槽均相同 | `memcpy` | 逐字节不变 |
| 小端整数 16→24、16→32、24→32，或 24 位由 3 字节子槽改为 4 字节子槽 | 经 float32 | 等于原值乘以 $2^{k}$，低位补零 |
| 大端整数，输出不窄于输入 | 整数移位 | 等于原值乘以 $2^{k}$，低位补零 |
| float32 输入 | 乘以 $2^{n-1}$，四舍五入，截幅 | 由不超过 24 位的整数解出的浮点值可还原原值 |
| 输出窄于输入 | 四舍五入 | 有损 |

第二行能够保持精确，原因是 float32 具有 24 位有效数字，16 位与 24 位整数均可无误差表示，乘以 2 的幂次也不引入误差。32 位整数则不然，0x12345679 经 float32 往返后变为 0x12345680（计算，与代码注释中的例子一致）。比特完美模式下，32 位小端输入配 32 位输出时走第一行，不受影响；仅在普通模式且音量调低时，32 位样本才经过浮点运算。

比特完美模式下仍可能发生兼容回退，因为代码优先保证有声输出。因此开关处于开启状态并不等同于逐位一致，界面按 4.10 节的条件报告实际状态。

### 4.5 无反馈端点的包调度

#### 每包帧数

全速总线上 44.1 kHz 每毫秒需发送 44.1 帧，而每包只能容纳整数帧。若每包固定发送 44 帧，每秒将缺少 100 帧；若以浮点数累加 44.1，长时间播放会积累舍入误差。本实现将除不尽的余数顺延至下一间隔，全程使用整数运算：

$$r_k = r_{k-1} + f_s,\quad n_k = \lfloor r_k/N \rfloor,\quad r_k \leftarrow r_k \bmod N$$

其中 $n_k$ 为第 $k$ 个间隔发送的帧数， $r$ 为以 $1/N$ 帧为单位的余数，始终满足 $0 \le r < N$。将前 $K$ 个间隔求和，余数项逐项相消，得到

$$\sum_{k=1}^{K} n_k = \frac{K f_s + r_0 - r_K}{N}$$

故任意时刻已发送帧数与理想值 $K f_s/N$ 之差小于 1 帧，误差不随时间增长； $K = N$ 时余数回到初值，任意一秒恰好发送 $f_s$ 帧。实现仅 8 行，见 [`usb_iso_packet_scheduler.h`](../../modules/native/src/main/cpp/usb/iso/usb_iso_packet_scheduler.h)，余数在每次启动流时清零。

全速 44.1 kHz 下从 $r = 0$ 开始的实际序列见下表（计算）。

| 间隔 | 1 | 2 | 3 | … | 9 | 10 | 11 |
|---|---:|---:|---:|---|---:|---:|---:|
| 帧数 | 44 | 44 | 44 | … | 44 | 45 | 44 |
| 余数 | 100 | 200 | 300 | … | 900 | 0 | 100 |

即每 10 ms 出现一个 45 帧的包。高速 44.1 kHz 时 $44100/8000 = 5.5125$，序列为 5、6、5、6……，余数依次为 4100、200、4300、400、4500、600。由于 0.5125 略大于 0.5，约每 40 个微帧出现一次连续两个 6 帧的包。一秒内共有 4100 个 6 帧包与 3900 个 5 帧包，合计 44100 帧。

由此可直接计算端点所需容量，见下表。

| 采样率 | 总线 | 每包最多帧数 | 16 位立体声（4 字节/帧） | 24 位立体声（6 字节/帧） | 24/4 或 32 位立体声（8 字节/帧） |
|---:|---|---:|---:|---:|---:|
| 44.1 kHz | 全速 | 45 | 180 | 270 | 360 |
| 44.1 kHz | 高速 | 6 | 24 | 36 | 48 |
| 192 kHz | 全速 | 192 | 768 | 1152（超过 1023，无法容纳） | 1536（无法容纳） |
| 192 kHz | 高速 | 24 | 96 | 144 | 192 |

全速等时包的上限为 1023 字节，高速单次事务（transaction）的上限为 1024 字节。因此全速 DAC 在 192 kHz 下可以传输 16 位立体声，却无法传输 24 位立体声；这一限制来自总线，与 DAC 芯片的能力无关。

[`usb_iso_packet_scheduler_test.cpp`](../../modules/native/src/main/cpp/tests/usb/iso/usb_iso_packet_scheduler_test.cpp) 断言 44.1 kHz 的 1000 个间隔中只出现 44 与 45、总和恰为 44100，重置后序列从头开始，以及 48 kHz 高速下恒为 6 帧。该测试不验证 libusb 或控制器是否按这些长度实际发送。

#### 传输窗口与延迟

每个传输所含包数与同时挂起的传输数，共同决定应用可承受的调度延迟，也决定音量变化生效所需的时间。

```text
plan_window(N, feedback or not):
  explicit feedback:
    packets per transfer p = clamp(N*8/1000, 8, 128)
    transfers c = 16
  no feedback:
    p = clamp(32*(N/1000 rounded down, at least 1), 32, 128)
    if N > 1000: p = min(p, clamp(N*8/1000, 32, 128))       # at most 8 ms per transfer, at least 32 packets
    target in flight = 160 ms (N > 1000) or 320 ms
    c = clamp(ceil(target packets / p), 8, 16)
  buffer per transfer = p * max bytes per packet             # endpoint limit with feedback, ceil(fs/N) frames without
```

| 情况 | 每个传输 | 传输数 | 实际在途时长 | 完成回调频率 |
|---|---|---:|---:|---:|
| 高速无反馈， $N$ = 8000 | 64 包，8 ms | 16 | 128 ms | 125 次/秒 |
| 高速显式反馈， $N$ = 8000 | 64 包，8 ms | 16 | 128 ms | 125 次/秒 |
| 全速无反馈， $N$ = 1000 | 32 包，32 ms | 10 | 320 ms | 31.25 次/秒 |
| 全速显式反馈， $N$ = 1000 | 8 包，8 ms | 16 | 128 ms | 125 次/秒 |

上表有两处容易误读。其一，高速时 160 ms 的目标需要 20 个传输，受 16 个的上限截断，实际在途仅 128 ms。其二，全速无反馈时按 3000 ms 的预留时长分配了 16 个传输，但仅提交 10 个，其余 6 个始终闲置。闲置源于一次失败的尝试：早期实现在预热后逐步提交更多传输，代码注释记录此举会使部分无反馈的 UAC1/UAC2 端点完全停止完成请求，此后改为全程固定窗口，余量转由 PCM 环形缓冲承担。[`usb_iso_transfer_window_test.cpp`](../../modules/native/src/main/cpp/tests/usb/iso/usb_iso_transfer_window_test.cpp) 以注明源自 KM-HIFI 停滞问题的回归用例固定了上表的数值。

从应用写入 PCM 到声音离开手机的时长，等于环形缓冲中的水位加上在途时长。前台默认缓冲为 250 ms，运行水位取其一半，即 125 ms；后台默认缓冲为 1500 ms，水位为 750 ms。据此，高速 DAC 的缓冲延迟在前台约为 253 ms，在后台约为 878 ms（计算，不含解码器与 DAC 内部延迟，未经实测）。均衡器等音效在写入环形缓冲之前处理，调节后约需上述时长方可生效；音量在从环形缓冲取数时施加，只需等待 128 ms 的在途数据播完，再加上 80 ms 的渐变。

#### 完成回调

每完成一个传输，libusb 在事件线程上调用一次完成回调，由其负责结算、取数与重新提交。

```text
on_complete(transfer):
  record the status
  count completed packets and bytes; also count packets completed without a gap from the start
  if the transfer was cancelled during a pause: put the unplayed frames in the replay buffer
  otherwise: settle the number of frames played
  if the stream generation is stale: return
  all packets succeeded -> error score minus 1 (not below 0), update the last completion time
  some packets failed   -> error score += failed packets + 1, capped at 8; at 8 report a transport failure and return
  the transfer failed   -> report a transport failure; mark a detached device separately; return
  if a stop was requested: return
  take the refill lock:
    ask the scheduler for the frame count of each packet, write the packet lengths
    fetch data: forced silence -> replay buffer -> PCM ring -> start ramp -> zero if hardware volume failed
    take the submit lock: check the stop flag again, resubmit
  submission failed -> transport failure
  exceptions are all caught inside the function
```

两把锁分离的目的在于，停止流程只需取得提交锁即可保证此后不再有新的提交，而无须等待填充完成。错误评分用于容忍零星错误：偶发的坏包会被随后若干成功的传输抵消，只有连续出现坏包才会触发流的重建。

事件线程的等待上限平时为 100 ms；存在显式反馈时缩短为一个反馈周期，并限制在 1 至 10 ms 之间，以免反馈丢失的计时因等待而滞后。libusb 返回错误时，退避时间从 4 ms 起倍增，上限为 200 ms，连续 64 次错误视为致命错误。

### 4.6 反馈值的换算

#### 换算公式

异步 DAC 周期性地报告每个间隔消耗的帧数。全速时原始值以每毫秒计，含 14 个小数位，标准长度为 3 字节；高速时以每微帧计，含 16 个小数位，长度为 4 字节，且最高 4 位必须为零。调度器需要的是每个音频间隔的帧数，而音频端点的 `bInterval` 不为 1 时，两者的节拍也不相同。设原始整数为 $v$，小数位数为 $q$，反馈单位对应的每秒间隔数为 $N_{src}$，音频端点的每秒间隔数为 $N$， $num/den$ 为反馈配置给出的修正比，结果以含 32 个小数位的定点数 $R$ 表示（下称 Q32）：

$$R = \mathrm{round}\left(\frac{v \cdot N_{src} \cdot num \cdot 2^{32}}{2^{q} \cdot N \cdot den}\right)$$

该式可逐步推导。 $v/2^q$ 为每个反馈单位的帧数，乘以 $N_{src}$ 得每秒帧数，除以 $N$ 得每个音频间隔的帧数，再乘以 $2^{32}$ 即转换为定点数。计算时先约去分子与分母的公因子，再以 64 位整数相乘；若仍溢出，则改用由 4 个 32 位字构成的 128 位长除法，并四舍五入。结果为 0 或超过 768 kHz 对应的上限时予以拒绝。

作为算例，设 DAC 晶振比标称值快 50 ppm，实际速率为 44102.205 Hz，换算结果见下表。

| | 全速，10.14 | 高速，16.16 |
|---|---:|---:|
| 每单位帧数 | 44.102205 | 5.512775625 |
| 乘以 $2^q$ 并取整后的 $v$ | 722571 = 0x0B068B | 361285 = 0x00058345 |
| 总线上的字节（小端） | `8B 06 0B` | `45 83 05 00` |
| 还原的采样率 | 44102.2339 Hz | 44102.1729 Hz |
| 相对标称值的偏差 | +50.66 ppm | +49.27 ppm |
| 最低位对应的步长 | 1.38 ppm | 2.77 ppm |
| $R$（每个反馈单位，Q32） | 189417652224 | 23677173760 |

最低位对应的步长为 $N_{src}/(2^q f_s)$，舍入误差为其一半。44.1 kHz 下高速格式的分辨率反而更低，原因是每微帧的帧数少、整数部分小。即便如此，1.4 ppm 的误差仅相当于每秒 0.06 帧，且 DAC 会在后续报告中修正。

#### 可接受的载荷与格式修正

3 字节与 4 字节的载荷均予接受，小数位数仍依总线速度解释；其他长度、全零、全一，以及高速 4 字节载荷最高 4 位不为零的情形均视为无效。长度为零的包表示 DAC 暂无新值，仅推进超时计时，不计为错误。

许多 DAC 并不按规范报告，例如高速设备沿用 10.14 格式，或按 1 ms 帧计数。[#502](https://github.com/cwuom/NeriPlayer/pull/502) 之前，载荷长度不符即被拒绝，时钟始终无法锁定，播放回退至系统输出。这些错误均表现为真实值乘以 2 的某一幂次，因而可依据数量级识别。

```text
correct(R, nominal R0):
  if the shift s is unknown:
    s = 0
    while R < 0.75*R0 and s < 8:  R *= 2, s += 1
    while R > 1.5*R0 and s > -8:  R /= 2, s -= 1
  R' = R * 2^s
  if R' is outside [0.75*R0, 1.5*R0]: set s to unknown, reject this sample
  return R'; later samples reuse s
```

区间上下限之比恰为 2，故任何仅差 2 的幂次的值都存在某个 $s$ 使其落入区间。以下两个算例取 44.1 kHz 加 50 ppm， $R_0$ 对应 5.5125 帧（计算）。高速设备以 3 字节 10.14 格式报告每微帧帧数时，原始值 90321 按 16 位小数解释为 1.3782，是标称值的四分之一，得 $s = 2$，修正后为 5.512756。高速设备以 16.16 格式报告每毫秒帧数时，原始值 2890282 解释为 44.1022，是标称值的 8 倍，得 $s = -3$，修正后为 5.512775。代码注释写明该处理与 snd-usb-audio 一致。

[`usb_feedback_decoder_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_feedback_decoder_test.cpp) 断言了 3 字节与 4 字节载荷的互换、溢出处理、 $s$ 为 +2、−3、+1 时的识别，以及数值离开区间后的重新判定。测试数据均为构造数据，项目未采集过真实 DAC 的反馈记录。

### 4.7 速率估计与时钟状态机

换算后的单个样本尚不能直接用于决定包长。样本含有量化抖动，偶尔还会出现错误值；若将一个偏高 5% 的错误值视为真值，此后每毫秒将多发 2.2 帧，缓冲很快偏离平衡。反馈也可能中断，此时驱动既不能立即停止，也不能无限期沿用旧值。驱动为此分三层处理：估计器滤除异常样本，状态机判定速率何时可信，门控决定何时开始输出音乐。

#### 估计器

```text
ingest(sample x in Q32, sequence, timestamp):
  sequence or timestamp did not increase                    -> reject
  x is 0 or above the value for 768 kHz                     -> reject
  |x/nominal - 1| > 100,000 ppm                             -> reject (outside the nominal range)
  history >= 3 and |x/median(history) - 1| > 10,000 ppm     -> reject (local outlier)
  push into a window of 5; m = window median (upper one for an even count)
  first sample: R = m
  otherwise:    move R towards m by max(1, |m - R| shifted right by 2)
  consecutive accepted += 1
  stable = consecutive accepted >= 3 and the last 3 samples lie within 2,000 ppm of their median
  any rejection: consecutive accepted = 0, stable = false
```

中位数窗口抑制单个尖峰，四分之一步长进一步平滑。若输入突然变化 1000 ppm 并保持不变，窗口要到第 3 个新样本才将中位数切换为新值，此后误差每步缩小为原来的四分之三（计算），见下表。

| 变化后的样本序号 | 1 | 2 | 3 | 4 | 5 | 8 | 12 | 16 | 20 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 估计值的偏移（ppm） | 0 | 0 | 250 | 437.5 | 578.1 | 822.0 | 943.7 | 982.2 | 994.4 |

报告周期为 1 ms 时，12 ms 后误差降至 6% 以下。真实晶振的频率随温度缓慢变化，该响应速度绰绰有余，其主要作用在于起播时的快速收敛。[`usb_feedback_estimator_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_feedback_estimator_test.cpp) 断言 1000 ppm 的阶跃在 24 个样本内单调逼近且无过冲。

±100,000 ppm 的硬范围无法区分两个速率族。48 kHz 相对 44.1 kHz 的偏差为 +88,435 ppm，反方向为 −81,250 ppm，二者均在范围之内（计算）。若 DAC 实际停留于 48 kHz 而播放器认定为 44.1 kHz，估计器会接受该速率，播放速度与音高均偏高；DAC 没有可靠的回读时，4.3 节的检查也无法发现。因此，在首次锁定之前另有一道速率族检查，见下文。相差两倍的错误（例如 96 kHz 对 48 kHz）仍会被格式修正当作移位处理，显式反馈无法发现。

#### 速率族检查

真实晶振的误差不超过数百 ppm，故反馈值若恰好落在另一族的比例上，即说明 DAC 的时钟不是所请求的时钟。检查仅在捕获状态且估计稳定时进行，实现见 [`usb_feedback_rate_family.cpp`](../../modules/native/src/main/cpp/usb/feedback/usb_feedback_rate_family.cpp)。

```text
check_family(stable estimate R, nominal R0, requested rate f):
  f is a multiple of 11025 -> other = 160/147
  f is a multiple of 12000 -> other = 147/160
  anything else            -> no check, lock as usual
  |R / (R0 * other) - 1| <= 3,000 ppm
      -> wait for the switch: restart the acquisition, keep sending silence
  already waiting          -> keep waiting, unless R is within 3,000 ppm of R0
  R is not within 3,000 ppm of R0, for the first time
                           -> discard the samples and measure once more
  otherwise                -> lock as usual

while waiting, max(1 s, 16 T) after the first such estimate, with or without feedback:
  fail feedback_rate_mismatch, report f * other
```

等待 1 s 是为了容许 DAC 延迟切换时钟：期间一旦测得所请求的速率，即照常锁定并开始播放。只有回到所请求的速率才算切换完成，途中短暂停留的其他速率不会锁定；反馈中断或抖动既不会提前结束等待，也不会延长期限。报告周期 $T$ 较长时期限取 16 个周期。等待期间只发送静音，用户不会听到变调的声音。判定失败后，由 4.3 节所述的重试机制以 DAC 的实际速率重新打开设备，音频随之重采样。速率偏离但不符合另一族比例时不作处理，因为部分 DAC 起播时会借助反馈值调整自身缓冲；但首次出现时会丢弃已有样本并重测一次（获取超时重新计时，仅此一次），因为若时钟恰在起播时切换，新旧样本的平均值也会落在两族之间。锁定前出现突变时同样丢弃旧样本，否则新速率会一直被视为异常值。[`usb_explicit_feedback_runtime_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_explicit_feedback_runtime_test.cpp) 以合成反馈断言了停留于另一族、延迟切换、切换期间反馈中断或抖动、途经其他速率，以及普通偏离等情形。

#### 状态机

| 参数 | 值 | 说明 |
|---|---|---|
| 获取超时 | $\max(250\ \text{ms}, 64T)$ | $T$ 为标称反馈周期；等待 DAC 切换时钟期间不短于该等待的期限 |
| 软丢失 | $\max(32\ \text{ms}, 8T)$ | 超过后进入保持（holdover） |
| 硬保持 | $\max(500\ \text{ms}, 64T)$ | 从进入保持时起算 |
| 重新锁定 | 连续 3 个稳定样本，误差不超过 1,000 ppm | 每个样本最多调整 2,000 ppm |
| 原地重新获取阈值 | 软丢失 + 硬保持的一半 | 周期为 1 ms 时为 282 ms |
| 连续传输错误上限 | 8 | 达到即判定失败 |

代码同时采用绝对时长与周期数两个下限：前者避免高速设备仅数毫秒无报告即被误判，后者保证慢速反馈端点至少有机会报告若干次。实现见 [`usb_feedback_clock.cpp`](../../modules/native/src/main/cpp/usb/feedback/usb_feedback_clock.cpp) 与 [`usb_explicit_feedback_runtime.cpp`](../../modules/native/src/main/cpp/usb/feedback/usb_explicit_feedback_runtime.cpp)。

```mermaid
stateDiagram-v2
    state "捕获（Acquiring）" as Acquiring
    state "锁定（Locked）" as Locked
    state "保持（Holdover）" as Holdover
    state "重新锁定（Relocking）" as Relocking
    state "失败（Failed）" as Failed
    [*] --> Acquiring: 流开始
    Acquiring --> Locked: 估计稳定
    Acquiring --> Acquiring: 速率属于另一族
    Acquiring --> Failed: 捕获超时或速率持续不符
    Locked --> Holdover: 软丢失
    Holdover --> Relocking: 有效样本
    Relocking --> Locked: 连续 3 次稳定且在容差内
    Relocking --> Holdover: 样本被拒绝
    Holdover --> Failed: 硬保持超时
    Relocking --> Failed: 硬保持超时
    Failed --> [*]
```

```text
on_event(kind, estimate E, now t):
  if t is earlier than the previous event -> Failed NonMonotonicTime
  # deadlines first, so that a late sample cannot bypass them
  Acquiring and t - start >= acquire timeout              -> Failed AcquireTimeout
  Locked and t - last valid sample >= soft miss:
      -> Holdover, start of holdover = last valid sample + soft miss   # the time it was due, not now
  Holdover or Relocking and t - start of holdover >= hard holdover     -> Failed HoldoverTimeout
  kind = tick: done
  kind = sample rejected:
      Relocking -> back to Holdover
      done
  kind = valid estimate:
      last valid sample = t
      Acquiring: rate = E; if stable -> Locked
      Locked:    rate = E
      Holdover:  -> Relocking, then as in the next line
      Relocking: move the rate towards E by at most 2,000 ppm
                 if stable and remaining error <= 1,000 ppm: count += 1, else count = 0
                 count reaches 3 -> Locked
```

以一次典型的短暂中断为例。设 $T$ = 1 ms，最后一个有效样本出现于 0 ms；32 ms 时进入保持状态，继续按最后的可信速率发送。设 90 ms 时反馈恢复且偏差为 300 ppm，由于单步上限为 2,000 ppm，第一步即可完成调整，连续 3 个样本后约于 92 ms 重新锁定，输出无可闻中断。若反馈始终未恢复，532 ms 时判定失败，由上层重建流。保持期间若真实速率漂移 100 ppm，至 532 ms 仅累计约 2.3 帧误差（计算），故短时沿用旧值是安全的；限制保持时长的因素在于驱动无法确认 DAC 是否仍在工作。

中断超过 282 ms 后才恢复的情形另行处理：反馈运行时清空估计器与门控，从获取状态重新开始。该阈值必须小于 532 ms，这一约束来自一次修正。原先两者相等，而事件线程每 1 至 10 ms 推进一次计时，总是先判定失败并拆除流，原地重新获取因此从未执行。改为取硬保持的一半后，两侧均留有余量。重新获取期间再次输出静音，因而会出现一次短暂停顿，但无须重新打开设备。

反馈传输的错误按类型区别处理。取消与设备断开立即判定失败；传输错误、包错误与长度错误计为被拒绝的样本，连续 8 次方判定失败；代次（generation）不符的回调仅计数，不影响当前流。

#### 首次锁定前的静音门控

锁定之前驱动只知道标称速率。若直接以标称速率播放音乐，DAC 的缓冲会逐渐偏移，随后速率发生跳变。驱动因此先发送静音。

```text
next_packet(music available or not):
  failed state -> terminate
  not locked yet, and not in a short holdover after music was released:
    silent packets reached the limit -> return "not ready"; the upper layer treats it as a transport failure
    take the packet length from the nominal rate, content zero, count += 1
  otherwise:
    mark music as released; in Holdover or Relocking pick up the latest trusted rate
    take the packet length from the trusted rate; fill with music if available, zero if not
```

只要一个传输中出现静音包，整个传输即全部填零，音乐数据保留在环形缓冲中，锁定后从头输出。锁定耗时因而表现为起播延迟，既不丢失开头，也不造成音高错误。启动时 16 个传输在首个反馈到达之前已全部填入静音，高速下即意味着至少 128 ms 的静音。[#502](https://github.com/cwuom/NeriPlayer/pull/502) 将每个传输从 1 ms 加大到 8 ms，在途时长从约 16 ms 增至约 128 ms，首次出声因此最多延后约 110 ms，其原因即在于此。

静音包上限按时间计算，等于最长的获取超时（含等待 DAC 切换时钟的期限）加 500 ms，再加一个完整窗口的包数。周期为 1 ms 时，高速 64×16 为 13,024 包，即约 1.63 s；全速 8×16 为 1,628 包，同为约 1.63 s（计算）。周期较长时上限随之增加，因此获取超时总是先于该上限触发，该上限仅作兜底。

锁定后的包长由 Q32 相位累加器给出：

$$\phi \leftarrow \phi + R,\quad n = \lfloor \phi/2^{32} \rfloor,\quad \phi \leftarrow \phi \bmod 2^{32}$$

这与 4.5 节的整数余数属同一思路，区别在于速率可随时改变。更新 $R$ 时保留 $\phi$，因此更新点不会多发或少发一帧。 $R$ 的舍入误差不超过最低位的一半，在每秒 8000 个间隔下至少约需 12 天才累计 1 帧（计算）；由于反馈持续修正速率，该误差可以忽略。沿用前述算例， $R$ = 23677173760 时一秒发出 44102 帧，其中 6 帧的包有 4102 个，比标称值多 2 个。新速率所需包长超过端点容量时拒绝更新。

#### 隐式反馈

隐式反馈设备不报告速率，但录音与播放由同一晶振驱动，因此录音端点在一段时间内送出的帧数等于 DAC 在同一段时间内消耗的帧数。驱动在播放期间打开该录音接口，每次请求约 4 ms 的数据，以每包的实际长度除以每帧字节数得到帧数。驱动只读取包长，不读取、不保存录音内容；停止播放时录音接口恢复为不传输数据的备用设置 0。

速率取最近至多 256 批的总帧数与总间隔数之比，累计满 64 ms 后才交给前述估计器与状态机，获取超时相应延长至 1 s，以容纳录音转换器启动期间的空包。与标称值相差超过 25% 再加 2 帧的批次视为无效。

仅使用速率仍会漂移：每批帧数为整数，速率估计的误差虽小却持续累积。锁定之后，驱动另将每批的帧数差交给包调度器补足：

$$c = N - R \cdot k$$

式中 $N$ 为该批实际收到的帧数， $k$ 为长度已知的间隔数（换算为播放间隔）， $R$ 为处理该批之前的发包速率。 $c$ 累计满一帧时，调度器在一个包内多发或少发一帧，每包至多调整一帧。若该批使速率变化 $\Delta R$，则另加 $\Delta R \cdot D$，其中 $D$ 为已排入的播放包数减去已到达的录音间隔数：按旧速率排入的包由此得到修正，录音回调先到时 $D$ 为负。因此该差值既不取决于回调到达的时刻，也不取决于录音与播放回调的先后顺序。缺少这一项时，若每处理四批录音才补一次播放包，在不利情形下（全速，88.2 kHz，+354 ppm）40 分钟漂移 6.6 帧；加入后，所试的全部组合均保持在 2.3 帧以内（模拟）。丢失的包不计入 $N$ 与 $k$，其间按当前速率发送。整批失败时也是如此，但其时长仍计入 $D$。丢失的包究竟含多少帧无从得知，因此丢包会使水位随机起伏，起伏随丢包次数缓慢增大，但不会朝一个方向持续累积。

[`usb_implicit_feedback_drift_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_implicit_feedback_drift_test.cpp) 模拟一台使用自身晶振的 DAC，并加入回调抖动与录音丢包，记录锁定后 DAC 缓冲水位的波动范围（仿真结果，不是实测）。

| 场景 | 隐式反馈 | 按标称速率发送 |
|---|---:|---:|
| 全速，44.1 kHz，+100 ppm，10 分钟 | 2.08 帧 | 2,646.9 帧 |
| 高速，48 kHz，+80 ppm，1% 录音丢包，40 秒 | 3.82 帧 | 153.6 帧 |
| 高速，384 kHz，−500 ppm，5 秒 | 1.99 帧 | 960.0 帧 |

第一个场景延长至 1 小时后，二者分别为 2.12 帧与 15,876.9 帧；若只使用速率而去掉上述差值修正，10 分钟内即偏移 50.1 帧。

仿真假设录音与播放严格同速，不包含 DAC 固件的缓冲策略与手机 USB 控制器的行为。该功能尚未在实体 DAC 上验证。

#### 测试覆盖

[`usb_feedback_clock_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_feedback_clock_test.cpp) 在精确到纳秒的截止时刻检查各状态转换。[`usb_explicit_feedback_runtime_test.cpp`](../../modules/native/src/main/cpp/tests/usb/feedback/usb_explicit_feedback_runtime_test.cpp) 以 0.5 ms 周期、96 kHz 检查完整流程，包括 3 个样本后锁定、250 ms 时获取失败、125 ms 中断后重新锁定、298.5 ms 中断后原地重新获取、超过 532 ms 时失败，以及 8 次包错误后失败。回放测试见第 5 节。未覆盖的部分为真实 DAC 的反馈分布，以及反馈回调与音频回调在真实事件线程上的交错执行。

### 4.8 PCM 转换与重采样

#### 整数与浮点的转换

整数到浮点按 $2^{n-1}$ 缩放，浮点到整数采用相同比例并四舍五入，超出范围的值截幅，NaN 与无穷大按 0 处理。旧的 Kotlin 转换按 32767 / 8388607 缩放并截断。以 16 位样本 20000 为例，20000/32768 × 32767 = 19999.39，截断后为 19999。对全部 65536 个 16 位值逐一计算，仅 0 能够还原，其余均相差 1 LSB（计算）。该误差本身不可闻，但使这条路径上的逐位一致无法成立（[#502](https://github.com/cwuom/NeriPlayer/pull/502)）。

声道数不同时，单声道复制到左右声道，立体声送往单声道设备时取平均，设备多出的声道补零。声道平衡仅衰减一侧，增益恰为 1 的一侧跳过浮点往返，从而保留 32 位样本的低位（[#954](https://github.com/cwuom/NeriPlayer/pull/954)）。

#### 长滤波器的设计依据

仅支持 48 kHz 的小尾巴较为常见，44.1 kHz 的曲库在这类设备上须经重采样。早期实现采用线性插值，存在两个问题。其一，线性插值等价于频率响应为 $\mathrm{sinc}^2(f/f_{in})$ 的低通滤波器，高频衰减严重；#502 记录 44.1→48 kHz 时 20 kHz 处约为 −5.5 dB，而按该公式计算为 −6.3 dB，PR 未说明测量方法，二者的差异无法核对。其二，线性插值不具备抗混叠（anti-aliasing）能力，192→48 kHz 时 24 至 96 kHz 的内容会折叠进可听频段。

理想做法是将离散样本还原为带限连续信号，再在新的时刻取值，对应的插值核为 sinc 函数。sinc 函数无限长，须乘以窗函数加以截断。本实现采用 Kaiser 窗：

$$f_c = 0.48 \cdot \min\left(1, \frac{f_{out}}{f_{in}}\right),\quad L = \mathrm{clamp}\left(\left\lceil \frac{32}{2 f_c} \right\rceil, 32, 320\right)$$

$$h(t) = 2 f_c\thinspace\mathrm{sinc}(2 f_c t)\thinspace w(t/L),\quad w(x) = \frac{I_0\left(9\sqrt{1-x^2}\right)}{I_0(9)},\quad \lvert t\rvert < L$$

式中 $t$ 以输入样本为单位， $f_c$ 的单位为每个输入样本的周期数，0.48 对应较低奈奎斯特频率的 96%， $I_0$ 为零阶修正贝塞尔函数。 $L$ 为单侧抽头数，按每侧 32 个过零点确定；降采样时 $f_c$ 减小，过零点间距增大，滤波器按比例加长。上限 320 仅在 $f_{in}/f_{out}$ 超过 9.6 时起作用，8 倍以内的常见转换不受影响。

输出时刻一般落在两个输入样本之间。系数按 128 个相位预先计算，共 129 行，同时存储相邻两行之差，运行时在相位之间线性插值。每一行单独归一化，使系数和为 1，因此直流增益不随相位变化。

| 转换 | 单侧抽头 $L$ | 前瞻 | 系数内存 | 卷积乘加（立体声） |
|---|---:|---:|---:|---:|
| 44.1→48 kHz | 34 | 0.77 ms | 69,904 字节 | 每秒 653 万次 |
| 48→44.1 kHz | 37 | 0.77 ms | 76,072 字节 | 每秒 653 万次 |
| 96→48 kHz | 67 | 0.70 ms | 137,752 字节 | 每秒 1286 万次 |
| 192→48 kHz | 134 | 0.70 ms | 275,504 字节 | 每秒 2573 万次 |
| 384→48 kHz | 267 | 0.70 ms | 548,952 字节 | 每秒 5126 万次 |

表中数值均由公式计算。内存为 $(129 + 128) \cdot 2L \cdot 4$ 字节，乘加次数为 $2L \cdot 2 \cdot f_{out}$，每个输出帧另有 $2L$ 次系数插值未计入。[#502](https://github.com/cwuom/NeriPlayer/pull/502) 在桌面 CPU 核心上测得两种转换的开销分别为 6 与 23 ms/秒，比值为 3.8，与乘加次数之比 3.9 相符。

按同一公式重新计算系数，所得频率响应见下表（计算，计入 float32 系数与相位插值，未在设备上测量）。

| 频率 | 44.1→48 kHz | 192→48 kHz |
|---:|---:|---:|
| 18 kHz | −0.0005 dB | 0.0000 dB |
| 19.5 kHz | −0.008 dB | 0.000 dB |
| 20 kHz | −0.22 dB | 0.000 dB |
| 21 kHz | −4.4 dB | 0.000 dB |
| 22.05 kHz | −22.6 dB | −0.64 dB |
| 24 kHz | −98.2 dB | −22.2 dB |
| 26 kHz | −100.9 dB | −92.9 dB |
| 30 kHz | −118 dB | −102.5 dB |

过渡带从通带边缘延伸至略高于奈奎斯特频率处。44.1→48 kHz 时，22.05 至 23 kHz 之间的镜像未被完全抑制；192→48 kHz 时，24 至约 25 kHz 的内容有一部分折叠至 23 至 24 kHz。二者均位于可听上限附近或以外，是以 0.96 的截止比例换取较短滤波器的结果。代码注释给出的设计目标为阻带约 −90 dB、44.1 kHz 下通带平坦至约 19 kHz，计算结果支持这两项目标。

#### 连续性与失败处理

```text
process(input frames):
  append to the history                              # it starts with L-1 zero frames
  while base + L <= index of the last frame:
    position = fraction*128/f_out -> phase + blend factor
    emit one frame = sum of input[base-L+1 ... base+L] * interpolated coefficients
    fraction += f_in
    base += integer part of fraction / f_out; fraction %= f_out
  drop history that is no longer needed

drain(at the end of a track or before a format change):
  append L zero frames, process as usual, then reset
```

读取位置由整数 `base` 与余数 `fraction` 表示，与 4.5 节同理，长时间播放不会漂移。44.1→48 kHz 下一次写入 4410 帧时，先得到 $\lfloor((4410-34)\cdot 48000-1)/44100\rfloor + 1 = 4763$ 帧，排空后补齐至 4800 帧，测试断言了这两个数值。将输入按 1、7、64、441、1000、3 帧的不规则大小切块，输出与一次性写入逐字节相同。跳转（seek）时环形缓冲与历史一并清空，旧位置的尾音不会带入新位置。切换到不同格式且来不及排空时，损失的尾部至多为前瞻长度，即不足 1 ms。

环形缓冲已满或内存分配失败时，写入必须能够原样重试。为此，计算先在重采样器的副本上进行，仅当结果成功写入环形缓冲后，才以副本替换正式状态；失败时正式状态不变，也不上报已消耗的输入。

#### PCM 环形缓冲

环形缓冲由播放线程写入、事件线程读取，其大小为

$$B = \min\left(64\ \text{MiB},\ \max(f_s\thinspace b\thinspace D/1000,\ 3\thinspace c\thinspace B_t)\right)$$

其中 $D$ 为缓冲时长（毫秒）， $b$ 为每帧字节数， $c$ 为传输数， $B_t$ 为每个传输的字节数，结果最后按整帧对齐。第二项保证环形缓冲至少能容纳三个在途窗口，因此较短的缓冲设置未必产生较小的缓冲：在 192 kHz、8 字节/帧、高速无反馈的条件下， $3 \times 16 \times 12288 = 589824$ 字节，相当于 384 ms，大于 250 ms 的设置值（计算）。有显式反馈时 $B_t$ 按端点上限计算，容量更大。实际延迟由运行水位决定，较大的环形缓冲仅占用内存。

读取端的处理顺序如下。

```text
fill(target buffer, playing or not):
  zero the whole buffer
  take the ring lock
  paused: count it as pause silence, done
  read from the ring; the missing part stays zero and counts as underrun bytes
  nothing read at all -> mark as silent, gain = 0, done
  apply gain:
    bit-perfect: zero the block if the volume is 0, otherwise leave it as it is
    normal mode: volume and balance move linearly to their targets over 80 ms
  partial underrun and not bit-perfect: fade the last 5 ms that were read to 0
  update peaks and the count of frames with signal
```

欠载后增益从 0 重新渐变上升，以避免从静音直接跳至满幅而产生爆音（click）。比特完美模式不含任何渐变，[#502](https://github.com/cwuom/NeriPlayer/pull/502) 写明暂停与恢复时可能出现轻微爆音，这是有意的取舍。

水位由 Kotlin 层的 [`UsbExclusivePcmWritePlanner.kt`](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/usb/sink/UsbExclusivePcmWritePlanner.kt) 控制。每次渲染回调最多写入 16 块，直至达到目标水位；目标不低于 120 ms、不少于 6 个传输，且不超过环形缓冲容量的四分之三。播放中一旦出现补零，目标即翻倍，最多为 8 倍，上限 1500 ms；连续 30 s 无补零则降低一级。向播放器上报的缓冲量仅为目标的一半，原因是动态调度会使播放线程按上报值的一半休眠，少报可使其更早唤醒。7.2 节说明了这些规则所解决的问题。

### 4.9 旧内核上的总线速度推断

libusb 通过 `USBDEVFS_GET_SPEED` 获取已包装句柄的总线速度。旧内核没有该 ioctl，速度因而为未知。若驱动按全速调度而设备实际工作于高速，驱动认为每秒有 1000 个间隔，总线却取走 8000 个，数据以约 8 倍的速度被消耗，250 ms 的缓冲约 36 ms 即告耗尽（计算： $250/(8-1)$，假设生产端保持实时速率）。[#428](https://github.com/cwuom/NeriPlayer/issues/428) 的报告者在一部 Android 10 手机上持续听到爆音，缓冲显示接近 0，而同一台 DAC 在其他手机上工作正常，这与上述解释相符（[#939](https://github.com/cwuom/NeriPlayer/pull/939)）。

两种误判的后果不对称。将高速误判为全速，数据被过快取走，产生破音；将全速误判为高速，每个间隔仅装入八分之一毫秒的数据，总共只送出八分之一的音频。两种结果均不可接受，因此驱动仅在有证据时下结论，按下表顺序检查，首个命中的规则生效。

| 顺序 | 证据 | 结论 | 依据 |
|---:|---|---|---|
| 1 | `bcdUSB` ≥ 3.0 | 高速时序 | 3.x 设备仅在工作于超高速时才报告 3.x，其等时节拍同样为 125 µs |
| 2 | 当前配置中存在高带宽等时端点（每微帧多次事务，或包长超过 1023 字节） | 高速 | 全速配置中不可能出现 |
| 3 | `bcdUSB` < 2.0 | 全速 | 1.x 设备不支持高速 |
| 4 | 端点 0 的包长不为 64 | 全速 | 高速设备端点 0 的包长只能为 64 |
| 5 | 设备限定描述符给出的另一速度下端点 0 包长不为 64 | 高速 | 另一速度为全速，故当前为高速 |
| 6 | 另一速度的配置中存在高带宽端点 | 全速 | 另一速度为高速 |
| 7 | 当前反馈长于 3 字节，而另一速度下为 3 字节；反之则为全速 | 高速 / 全速 | 两种速度下的标准反馈长度不同 |
| 8 | 设备限定描述符请求被拒绝，且当前反馈为 3 字节 | 全速 | 两个较弱的信号同时成立 |
| 9 | 其余情况 | 未知，按全速时序 | 见下文 |

设备限定描述符（DEVICE_QUALIFIER）描述设备在另一种速度下的配置。#939 的初版认为设备只要回应该描述符即为高速；审阅指出，双速设备接在全速集线器之后同样会回应，规则因此改为比较两种速度下的差异。第 8 条原先只需其中一个信号，[#956](https://github.com/cwuom/NeriPlayer/pull/956) 将其收紧为两个信号同时成立，因为部分高速设备沿用 3 字节反馈，也有高速设备不响应设备限定描述符。判定为全速会放行异步反馈并按 1 ms 送包，误判时将持续破音；保持“未知”则拒绝异步端点、回退至系统输出，用户仍能听到正常的声音。由此带来的限制是，少数仅支持全速的异步 DAC 在此类内核上无法使用独占模式。

探测仅在速度未知时进行，最多读取三次描述符。不响应的设备每次探测须等待 1 s 超时，而上层可能尝试 8 种速率乘 4 种布局共 32 个候选，累计等待可达 32 s。因此探测结果按总线号、地址、厂商编号与产品编号缓存，未得出结论时 30 s 后再试（[#954](https://github.com/cwuom/NeriPlayer/pull/954)）。[`usb_bus_speed_inference_test.cpp`](../../modules/native/src/main/cpp/tests/usb/exclusive/usb_bus_speed_inference_test.cpp) 覆盖了每条规则与缓存，但这些规则未在缺少该 ioctl 的真实手机上得到确认。

### 4.10 比特完美状态的判定

设置中的开关表达的是用户的意图，界面上的状态则须反映当前能够确认的事实。[#988](https://github.com/cwuom/NeriPlayer/pull/988) 之前，浮点转换与声道扩展也会显示为比特完美。此后的判定函数位于 [`UsbExclusiveSettingsPresentation.kt`](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/tab/settings/component/usb/UsbExclusiveSettingsPresentation.kt)，按下表自上而下检查，命中即返回。

| 顺序 | 条件 | 显示 |
|---:|---|---|
| 1 | 没有输出速率 | 不显示 |
| 2 | 比特完美关闭 | 关闭 |
| 3 | 没有输入速率 | 不显示 |
| 4 | 输入速率 ≠ 输出速率 | 已重采样 |
| 5 | 声道数缺失 | 未验证 |
| 6 | 输入声道 ≠ 输出声道 | 声道已映射 |
| 7 | 输出位数或输入编码缺失 | 未验证 |
| 8 | 输入为 float32 | 浮点转换 |
| 9 | 输入编码不是已知的整数 PCM | 未验证 |
| 10 | 输出位数 < 输入位数 | 位深截断 |
| 11 | 输入 MIME 不是 `audio/raw`，或子槽缺失 | 未验证 |
| 12 | 原生运行报告未能确认 | 未验证 |
| 13 | 以上均未命中 | 格式匹配 |

第 12 行的“确认”要求报告中下列条件全部成立；缺少任一字段或同名字段出现两次，均不视为确认。

| 字段 | 要求 |
|---|---|
| 会话状态 | 已打开、正在传输、不在切换中、没有错误 |
| `source` | `player_pcm` |
| `bitPerfect`、`running`、`deviceOnline` | 均为 true |
| `transportFailed`、`lastError` | false、none |
| `rateControl` | `set_cur_verified`、`set_cur_verified_after_settle`、`fixed_get_cur_verified`、`read_only_get_cur_verified` 之一 |
| `negotiatedRate`、`sampleRate` | 均等于输出速率 |
| `channels`、`bits`、`subslotBytes` | 与请求的输出格式相同 |

若干具体组合的判定结果见下表。

| 输入 | 输出 | 速率回读 | 显示 |
|---|---|---|---|
| 16 位 44.1 kHz 立体声 | 44.1 kHz，16/2 | 一致 | 格式匹配 |
| 16 位 44.1 kHz 立体声 | 44.1 kHz，24/4 | 一致 | 格式匹配（低位补零） |
| 24 位 96 kHz 立体声 | 96 kHz，24/4 | 读取失败 | 未验证 |
| 16 位 44.1 kHz 立体声 | 48 kHz，16/2 | 一致 | 已重采样 |
| 24 位 48 kHz 立体声 | 48 kHz，16/2 | 一致 | 位深截断 |
| float32 44.1 kHz 立体声 | 44.1 kHz，32/4 | 一致 | 浮点转换 |
| 16 位 44.1 kHz 单声道 | 44.1 kHz 立体声，16/2 | 一致 | 声道已映射 |

仅有一个固定采样率且无采样率控制的 UAC1 设备会停留于“未验证”。其描述符虽然只声明这一个速率，但程序未读到任何证据，而判定时不将描述符的声明视为读数。

“格式匹配”仍不构成逐位一致的证明。播放器只能看到解码后的 PCM，无从得知上游是否处理过音频；手机也无法观察 DAC 内部的重采样、数字音量或音效。证明逐位一致需要回采 DAC 的数字输出，或以总线分析仪抓取等时数据并与源文件比较。[`UsbBitPerfectStatusTest.kt`](../../app/src/test/java/moe/ouom/neriplayer/ui/screen/tab/settings/component/usb/UsbBitPerfectStatusTest.kt) 检查的是判定函数对各种字段组合的返回值。

### 4.11 音量安全

普通播放由系统控制音量。独占输出绕过系统，任何一个环节遗漏衰减，耳机都会收到满幅信号，因此本部分的设计原则是在无法确认时输出静音。

#### 软件音量

普通模式的增益为播放器增益乘以系统媒体音量比例的平方。设比例为 $x$，则衰减为 $20\log_{10}x^2 = 40\log_{10}x$ dB，比例 0.5 对应 −12.04 dB，0.25 对应 −24.08 dB，0.1 对应 −40 dB（计算）。与直接按比例相乘相比，平方律在低音量段衰减更多。打开设备前先同步读取一次系统音量，以保证首包即采用当前值；此后依靠系统的音量、静音与输出设备三类广播跟随变化，设置项观察器仅作兜底，其通知约晚 500 ms 到达。

比特完美模式不施加软件音量，单位增益时样本原样复制，音量为零时整块清零。

#### DAC 硬件音量

比特完美模式下，音量键改为调节 DAC 的特征单元。驱动从物理输出终端（耳机、线路、扬声器）沿拓扑反向查找播放路径上的特征单元，最大深度为 16。一个音量控制可用的条件是其范围至少比 $\min(\text{最大值}, 0\ \text{dB})$ 低 20 dB。优先选用主控制；没有主控制时必须凑齐全部播放声道的控制，缺少任何一个即不使用。

音量值以 1/256 dB 为单位。给定比例 $x$，目标值为 $\mathrm{round}(256 \cdot 40\log_{10}x)$，上限为 0 dB，再从最小值起按设备步进向下取整。例如最小值为 −127.5 dB、步进为 1 dB 的设备， $x = 0.5$ 时目标为 −12.04 dB，从 −127.5 起走 115 步得到 −12.5 dB。由于网格以最小值为起点，该设备的最高档位为 −0.5 dB，无法达到 0 dB，测试断言了这两个值。

```text
set_hardware_volume(x):
  no adjustable control, or x is not finite -> treat as failure
  if x equals the confirmed value: return success
  if x = 0, or several channels must be written: first make all later PCM output zeros
  write each volume control; any write shorter than 2 bytes -> failure
  if the mute state has to change: write each mute control; any write shorter than 1 byte -> failure
  remember the confirmed value; if x > 0, stop outputting zeros
failure: forget the confirmed value, output zeros for all later PCM, tell the user
```

写入多个声道时先静音，原因是左右声道的请求有先后之分，其间会短暂出现左右音量不等。失败后清除已确认的值，可保证下一次即使目标相同也会重新写入。上述规则来自 [#986](https://github.com/cwuom/NeriPlayer/pull/986)：此前只要一个声道写入成功即视为成功，另一侧可能停留在很响的位置，之后调回原档位时又因“值未改变”而跳过重试。打开设备时若控制未能完整初始化，状态变为需要重新连接，同样保持静音（[#1023](https://github.com/cwuom/NeriPlayer/pull/1023)）。关闭设备时写回 DAC 的原始值。

播放中切换比特完美模式也会引起音量跳变，因为离开该模式时 DAC 将恢复至 0 dB，软件衰减必须事先就绪。实现上先设置软件增益，再取当前已施加的增益与目标中的较小者作为起点并取消剩余渐变，最后才提高硬件音量。已提交给 USB 控制器的数据无法收回，因此写入失败后仍会有至多一个在途窗口的旧数据被播放。

#### 响度提醒

独占模式下的首次出声可能远比预期响亮，因此起播前对峰值做一次估计：

$$P = \max\left(20\log_{10}(g_{sys}\thinspace g_{player}),\ P_{obs}\right)\ \text{dBFS}$$

其中 $g_{sys}$ 为系统音量增益， $g_{player}$ 为播放器增益（尚未出声时按 1 估计），比特完美模式下二者之积取 1； $P_{obs}$ 为原生输出已观测到的峰值。 $P_{obs}$ 可能属于上一首曲目或已暂停的流，因此只用于抬高估计值，不用于降低估计值。

| 风险 | 条件 | 处理 |
|---|---|---|
| 严重 | $P \ge$ −1.5 dBFS | 要求确认 |
| 高 | $P \ge$ 用户阈值（默认 −6，可在 −24 至 −1 之间调节，步进 1） | 要求确认 |
| 偏高 | $P \ge$ 设备参考值：UAC1 为 −7；UAC2 在 96 kHz 及以上或 24 位及以上时为 −10，其余为 −8；未知设备为 −8 | 仅记录分级，不弹出确认 |
| 无 | 其余 | 无 |

确认对话框仅在应用处于前台、操作由本机触发且尚未出声时弹出。默认阈值下，普通模式的系统音量比例超过约 71% 即触发（计算： $10^{-6/40}=0.708$）；比特完美模式没有软件衰减，每次均会触发。该估计不包含 DAC 的输出电压与耳机灵敏度等信息，衡量的是数字幅度，不能当作声压。

[`usb_feature_unit_test.cpp`](../../modules/native/src/main/cpp/tests/usb/control/usb_feature_unit_test.cpp) 以模拟的控制传输断言了量化结果、部分写入后保持静音，以及下一次重写全部控制。本项目未测量任何 DAC 的模拟输出电平。

### 4.12 恢复与句柄隔离

#### 分级恢复

传输出错时有三种代价不同的处理方式，即在原句柄上重启流、关闭后重新打开设备、停止播放。反复重启会将一次短暂断流放大为持续的爆音，因此每一级均设有次数上限。

| 规则 | 值 | 用途 |
|---|---|---|
| 首次完成超时 | 3000 ms | 启动后没有任何传输完成 |
| 完成停滞 | 1500 ms | 曾经正常，之后不再完成 |
| 错误评分上限 | 8 | 连续的坏包，见 4.5 节 |
| 取消后的排空 | 1200 ms 告警，3000 ms 截止 | 停止流时等待回调返回 |
| 同一句柄内恢复 | 最多 2 次，稳定 10 s 后清零 | 仅用于上述两种超时 |
| 重新打开设备 | 每个恢复周期最多 3 次，稳定 10 s 后清零 | 其他可恢复故障 |
| 打开设备的最小间隔 | 3500 ms | 失败后延长：一般故障 5 s；认领接口、切换设置等高风险故障 18 s |
| 接口切换冷却 | 1500 ms | 释放接口后再次打开之前 |

同一句柄内的恢复不用于无反馈的自适应与同步端点，这类端点停滞时直接重新打开设备。重新打开的次数用尽后，驱动停止播放但保留播放意图，用户重新操作或重新插拔后可以继续。

播放质量下降但未完全故障的情形由 Kotlin 层另行判断。一次采样中坏包评分达到 4、坏包达到 4 个或坏传输达到 3 个时触发恢复；写入数据被丢弃达到 40 ms 或连续两次出现时触发恢复；PCM 饥饿则只记录日志而不重新打开设备，因为重新打开造成的中断长于所缺数据的时长。

每个恢复动作由 native 侧登记一次，附带流代次与动作编号，Kotlin 在执行前先进行确认。确认结果有五种：已确认、此前已确认、代次不符、句柄正在关闭、无待处理动作。仅前两种继续执行，代次不符与正在关闭者均被丢弃，因此迟到的动作不会作用于新的流。重复上报由 Kotlin 侧按代次与编号去重，设备不会被重复打开。

#### 拔出与重新插入

设备拔出由系统广播通知，或由传输返回“设备不存在”得知。此后所有控制请求均被跳过，只进行本地资源回收，播放暂停。拔出与插入事件各有一个递增编号；插入编号大于拔出编号时，先前因拔出而设的打开限制立即失效，刚插回的设备不会被旧事件拦截，同一次插入只处理一次。设备身份无法读取时，拔出事件按“可能为当前设备”处理，宁可停止当前会话（[#1020](https://github.com/cwuom/NeriPlayer/pull/1020)）。

#### 超时句柄的隔离

取消等时传输只是发出请求，在内核归还传输之前，其缓冲区仍可能被访问。多数设备在数毫秒内归还，少数设备在拔出或固件异常时会长时间不归还。

```text
stop_stream:
  set the stop flag (holding the submit lock; nothing is submitted afterwards)
  stop feedback -> cancel all transfers -> wake the event thread and join it
  keep handling libusb events until none is in flight, at most 3000 ms
  some still in flight:
    the handle stays in the slot reserved at open; a separate thread keeps handling events
    first 30 s: wait 100 ms at a time
    afterwards: wait 5000 ms at a time and mark the state as drain timeout
    on errors:  back off from 100 ms, doubling up to 5000 ms
    none in flight: restore volume -> release interfaces -> close the handle -> free the slot
```

30 s 之后仅降低轮询频率，线程会持续等待而不强制释放。这是内存安全与资源占用之间的取舍：宁可占用一个槽位，也不承担访问已释放内存的风险。一个始终不归还传输的设备会永久占用一个槽位，直至应用退出。

槽位共 8 个，由正在使用与正在排空的句柄共享。槽位在打开设备之前即已预留，槽位用尽时拒绝打开，并阻止回退至扬声器发声（[#989](https://github.com/cwuom/NeriPlayer/pull/989)）。此前的实现在超时之后才寻找存放位置，反复超时会用尽数组，多余的句柄无人处理；内存分配失败还会使句柄失去归属。该 PR 记录的一次主机验证以模拟回调使 8 个句柄全部超时，随后 1000 次打开全部被拒，排空后又完成 1000 次正常的打开与关闭。本项目未进行真实的拔插测试。

### 4.13 实时路径的约束

音频回调最需避免的是长度不可预测的等待：堆分配可能触发系统调用，锁可能被低优先级线程持有。本节区分已经满足与未满足的约束。

稳定状态下，PCM 的写入与取出不分配堆内存。[`usb_pcm_allocation_test.cpp`](../../modules/native/src/main/cpp/tests/usb/pcm/usb_pcm_allocation_test.cpp) 预热 10 次后连续执行 1000 次写入与取出，断言分配次数为 0，覆盖 44.1→48 kHz 与 192→48 kHz 两种转换；该测试还使每一次可能的分配依次失败，并断言重试后的输出与无失败时相同。测试替换的是全局分配函数，仅覆盖 PCM 管线，不包括重放缓冲、真实回调、JNI 与 Kotlin。

回调并非无锁（lock-free）。一次回调最多依次持有反馈运行时锁、填充锁、PCM 环形缓冲锁与提交锁，各临界区都很短，不含系统调用或磁盘操作，但播放线程写入时与回调共用环形缓冲锁。重采样在加锁之前完成，只有将结果拷入环形缓冲时才加锁，因此持锁时间与单次写入的字节数成正比。Android 的普通互斥锁不保证优先级继承，理论上存在优先级反转（priority inversion），本实现依靠 128 ms 的在途数据吸收其影响，持锁时长未经测量。因此本文不主张满足严格的实时要求。

回调中另有一项与输出无关的开销，即对每个样本解码并统计峰值，供界面与恢复判断使用。其复杂度与样本数成正比，192 kHz 立体声为每秒 384,000 个样本；整块静音时跳过该步骤。

跨线程传递的数值使用原子变量，例如目标增益、停止标志、在途数与流代次；仅需要一同改变的一组状态才使用锁。Kotlin 侧的写入通过一道计数门与关闭流程协同：关闭时先禁止新的写入，再等待进行中的写入退出；写入方登记后再次检查门是否仍处于开启状态，以免在检查与登记之间漏过关闭。写入完成后更新界面状态时，仅当当前状态仍为同一个已打开的句柄才合并，否则放弃（[#949](https://github.com/cwuom/NeriPlayer/pull/949)）。此前的实现先读后写，若停止操作发生在两者之间，旧的“已打开”状态会被写回，后续操作便作用于一个已关闭的句柄。

### 4.14 授权、设备身份与系统端口匹配

一台 DAC 在 Android 中具有两个身份。`UsbManager` 看到的是 USB 设备，具有厂商编号、产品编号与产品名；`AudioManager` 看到的是音频输出端口，仅有类型、名称与可能为空的地址。驱动通过前者打开设备，播放器则先向后者查询某一格式能否播放。若两侧指向不同设备，便会出现查询 A 的能力而向 B 输出的情况。

选择规则较为保守。用户指定了设备时，按厂商编号、产品编号与规范化后的名称精确匹配，设备不存在时返回空，同时命中多台同型号设备时拒绝选择。选择“自动”时，仅当候选恰为一个时才选中，多个候选一律拒绝。权限仅为选中的设备申请；取得授权后核对请求编号、设备与实时权限，再次打开连接后还要核对一次设备身份，以防在选择与打开之间设备被更换（[#1020](https://github.com/cwuom/NeriPlayer/pull/1020) 至 [#1022](https://github.com/cwuom/NeriPlayer/pull/1022)）。

系统端口没有厂商与产品编号，只能依据名称对应。名称来自内核：声卡列表中的一行格式为“驱动名 - 短名称”，USB 声卡的驱动名固定为 `USB-Audio`，短名称最多 31 个 UTF-8 字节。匹配规则如下。

```text
strip the prefix "USB-Audio - " from the system port name
the port belongs to the selected DAC if and only if:
  there is one USB audio device and one port, and the port name is empty, equals the truncated
    short name, or equals "USB Device 0xVID:0xPID", which the kernel gives to unnamed devices
  or the name maps uniquely to the selected device; with several devices, every other port
    must also map to a device of its own
otherwise there is no matching system output
```

前缀规则来自一次回归，7.4 节分析了它导致的无声故障。

开发者选项“停用 USB 音频路由”开启后，系统不再发布任何 USB 音频端口，上述匹配无从进行，而用户开启该选项往往正是为了避开系统重采样。此时驱动在三个条件同时满足时直接信任 `UsbManager`，即系统的输入与输出列表中均无 USB 音频设备、选中的 DAC 已获授权、该 DAC 具有等时 OUT 数据端点。声道数改由描述符读取，仅统计 Type I PCM 的备用设置，反馈端点不计为播放端点（[#936](https://github.com/cwuom/NeriPlayer/pull/936)、[#954](https://github.com/cwuom/NeriPlayer/pull/954)）。

## 5. 数据

本研究未使用真实设备的描述符或反馈记录作为公开数据集。截至 2026-12-21，[`tests/usb/corpus`](../../modules/native/src/main/cpp/tests/usb/corpus/README.md) 中仅有收集规则，规定真实记录不得杜撰，并须保存于非公开位置。

反馈回放测试使用合成数据，包含 10,000 个间隔 1 ms 的报告，速率在标称值附近均匀抖动 ±80 ppm，第 2000 至 2004 个报告缺失，第 5000 个报告偏离 50,000 ppm，随机种子固定为 324508639。真实 DAC 的反馈通常为晶振的慢漂移叠加缓冲水位控制产生的锯齿波，其分布与均匀抖动不同。因此该数据仅用于检查状态机是否走完预期路径，不能据以推断特定设备的表现。

## 6. 验证方法

主机测试将协议、调度、反馈、PCM 与恢复模型从 Android 中隔离出来，在电脑上编译运行。master `24621b0b3` 的源码注册了 34 个 C++ 测试，另有 1 个运行器自检与 4 个“必须失败”样例，共 39 个 CTest 条目，每项超时 60 s。“必须失败”样例故意触发断言或检查器（sanitizer）错误，用以证明门禁确实能够报告错误。截至 2026-12-21，[测试合同文档](../../modules/native/src/main/cpp/tests/usb/config/host-gate-contract.md)记载的是 37 个条目、32 个模型测试，与源码不符，应以源码为准。

同一套测试在三种配置下运行，分别为发布优化加断言与警告即错误、地址与未定义行为检查（ASan/UBSan）、线程检查（TSan），由 [`android_native_ci.yml`](../../.github/workflows/android_native_ci.yml) 执行。测试中不含模糊测试（fuzzing），仅有边界用例与确定性回放。

依赖 libusb 设备对象的代码不在主机测试范围内，包括打开流程、备用设置的实际选择、控制传输、传输回调与停止流程；这些代码仅经过四种 ABI 的编译检查与人工审阅。测试目录中另有若干仅为测试编译的模型（反馈引擎、传输生命周期、候选评分与描述符快照），其测试通过并不表示应用中对应的代码经过了测试。

实机检查方面，仅 [#1031](https://github.com/cwuom/NeriPlayer/pull/1031) 给出了接入实体 DAC 的记录。CPU 占用以“单核 = 100%”计，来自用户报告中的系统工具读数，并非受控实验。

## 7. 结果

### 7.1 主机测试断言的性质

| 性质 | 断言阈值 | 按公式重算的值 |
|---|---|---|
| 44.1→48 kHz，1 kHz 正弦（幅度 0.5）的最大误差 | < 1×10⁻³ | 4.8×10⁻⁶ |
| 同一转换，18 kHz 正弦的幅度比 | 0.944 至 1.06 | 0.99999 |
| 192→48 kHz，30 kHz 正弦折叠后的残留峰值 | < 0.5×10⁻³（相对输入幅度 −60 dB） | 4.1×10⁻⁶（−101.7 dB） |
| 稳定状态下 1000 次写入与取出的堆分配 | 0 | 不适用 |
| 合成反馈回放 | 恰好 1 次保持、1 次重新锁定、1 个离群值被拒绝 | 不适用 |

第二列为测试的通过条件，并不代表滤波器的实测极限；第三列由 Python 按 4.8 节的公式独立重算，幅度比取重采样后的峰值。二者相差两个数量级，表明测试阈值留有很大余量：测试能够发现滤波器实现错误或相位断裂，但无法发现阻带从 −100 dB 退化至 −70 dB 一类的变化。测试还跳过开头 200 帧，起始瞬态未纳入判断。

回放测试使用的参数与生产配置不同（阶跃平滑系数 1/2，局部离群阈值 5,000 ppm，4 个稳定样本），因此它验证的是代码路径，不评价生产参数的优劣。

### 7.2 缓冲与重采样开销（#502）

| 项目 | 修改前 | 修改后 |
|---|---:|---:|
| 高速显式反馈时的在途音频 | 约 16 ms | 约 128 ms |
| 首次出声延迟的增加 | 无 | 最多约 110 ms |
| 44.1→48 kHz 在 20 kHz 处的衰减 | 约 −5.5 dB（PR 记录） | −0.22 dB（计算） |

一份用户诊断显示，以 AB13X（全速、自适应、仅支持 48 kHz/16 bit）播放 192 kHz 浮点源时，环形缓冲仅剩约 29 ms，累计补零约 387 ms。原因在于生产端的节奏。每次渲染回调只写入一块即返回，而块上限按输入字节计算，192 kHz 浮点数据一块仅约 20 ms；写完后播放线程按上报的缓冲大小休眠，前台约 31 ms，后台约 190 ms。每轮生产 20 ms、消耗 31 ms，供给仅为实时速率的约 65%，后台约为 11%（计算），缓冲必然耗尽。此外，欠载触发的水位翻倍又提高了上报值，使线程休眠更久。

修复方案为一次回调连续写入直至达到水位，并在需要重采样时将浮点数据直接交给 native 层，以减少播放线程上的逐样本转换。该机制能够解释“播放高采样率源时断流、后台更为严重”的现象；由于 PR 合并时未在该设备上复测，不能排除另有因素同时起作用。

重采样在播放线程上执行，不在 USB 事件线程上执行。在桌面 CPU、体积优化编译（`-Oz`）条件下，其开销约为每秒音频 6 ms（44.1→48 kHz）与 23 ms（192→48 kHz）。PR 估计手机小核比桌面慢 4 至 5 倍，据此后者约占单核的 10%（计算）；该值为估计，未经实测。

### 7.3 CPU 占用问题（#662、#670）

| 报告 | 条件 | 进程 CPU |
|---|---|---:|
| [#662](https://github.com/cwuom/NeriPlayer/issues/662) 报告者，天玑 9400+ 平板，Android 17，同步 UAC2 DAC | 独占开启 | 109% 至 179%，主线程 13% 至 64% |
| 同上，后续补测 | 独占开启 | 194%，主线程 93% |
| 同上 | 独占关闭 | 49%，主线程 4% |
| 同一议题的第二位报告者，骁龙 8 Elite 手机，Android 16，异步 DAC | 在线 96 kHz | 平均 264%（232% 至 285%） |
| 同上 | 本地 96 kHz | 59.2% |
| 同上 | 本地 192 kHz | 225% |
| 同上，另一款播放器 | 本地 192 kHz | 17.8% |

第一位报告者以 `/proc` 中 10 秒窗口的 CPU 时间差值计算，第二位使用 `top` 的线程级读数。两人使用同一应用版本，USB 传输层均无错误与欠载，因此问题不在传输层。判断原因主要依据下表的线程级数据。

| 线程 | 第一位报告者（5 秒窗口） | 第二位报告者，在线 96 kHz |
|---|---:|---:|
| 主线程 | 约 100% | 70.3% |
| 播放线程 | 40% 至 79% | 103%（报告者标为写线程） |
| 内存回收（HeapTaskDaemon） | 20% 至 44% | 未列出 |
| 引用处理（ReferenceQueueDaemon） | 19% 至 40% | 未列出 |

据此可区分出若干原因，各自的证据强度不同。

第一个原因是诊断刷新循环，可由代码证实。旧的设置页以整个原生状态作为诊断刷新的触发条件，而一次刷新会读取最新的帧计数并发布新的原生状态，状态改变又触发下一次刷新。播放中帧计数持续变化，该循环因此在主线程上不停运行，可以解释主线程的占用。[#670](https://github.com/cwuom/NeriPlayer/pull/670) 使诊断仅在页面恢复与开关变化时刷新，此后每秒一次，并移至 IO 线程执行；页面不可见时停止收集。

第二个原因是运行报告的重复解析；该行为可由代码证实，其影响大小则属推断。native 层以一段很长的 `key=value` 文本报告状态，Kotlin 以正则表达式将其拆为字段表。写入规划自 [#502](https://github.com/cwuom/NeriPlayer/pull/502) 起已缓存解析结果，背压处理与停滞恢复则仍各自重新解析。每次解析都会产生大量短生命周期的字符串，这与两个内存回收线程的高占用相符。#670 使三处共用同一份解析结果，可用空间仍实时读取。诊断刷新同样需要生成并解析这份文本，因此两个原因会相互放大。

第三项是在线与本地播放之间的差距，原因未明。第二位报告者将同一首曲目由本地改为在线播放后，进程占用从 59.2% 升至 264%。报告者怀疑与在线流的解密和缓冲有关；USB 路径本身不区分数据来源，#670 也未改动这一部分。

另有两项观察与“由界面造成”的解释不完全吻合。第一位报告者切换到桌面后 CPU 占用并未下降（146% 对 147%）；第二位报告者发现切换页面会降低主线程占用，但写线程仍保持在约 100%。前者的原因未查明：旧代码的状态收集不随页面隐藏而停止，但界面停止后通常也不再重组（recompose），循环是否继续运行未经验证。后者表明写线程上另有开销，第二个原因只能解释其中一部分。

#670 明确写明修复后的 CPU 占用与温度未经验证。截至 2026-12-21，本文没有修复后的数据，也不能断言问题已解决。两位报告者的数据与对照播放器之间的差距同样不能直接归因于 USB 驱动，因为两款应用的解码、界面与后台任务均不相同。

### 7.4 实体 DAC 检查（#1031）

#### 故障经过

2026-12-18 发布的 `NeriPlayer-993490f5d.12181634` 在连接 DAC 并开启独占模式时完全无声，进度条却照常前进；该版本此后在 GitHub 上被标记为预发布（pre-release）。诊断报告中同时出现系统路由等待 USB 输出、独占会话空闲、无输入格式、播放器状态为正在播放四项状态。完整的因果链如下。

1. [#1022](https://github.com/cwuom/NeriPlayer/pull/1022) 开始要求系统端口必须属于已授权的 USB 设备，并直接比较两侧的名称。
2. 系统端口名为 `USB-Audio - CS43131 HIFI Audio`，USB 侧的产品名为 `CS43131 HIFI Audio`，二者永远不相等，即便只连接一台 DAC 也无法匹配。
3. 能力查询返回“无可用输出”，独占输出对所有 PCM 格式均回答不支持。
4. ExoPlayer 发现没有渲染器能够播放该音轨，因而不选择音轨，但其时钟照常推进，于是进度前进而无声音，也不报错。

[#1031](https://github.com/cwuom/NeriPlayer/pull/1031) 在读取系统端口时去除固定前缀，并接受内核为无名设备生成的名称；归属检查予以保留，其他 DAC 的端口、含义不明的名称与不符的编号仍被拒绝。新增的 5 个测试在未修复的代码上全部失败。

该缺陷能够通过当时的测试，原因是测试中的端口名均按 USB 产品名编写，没有一个带有真实系统的前缀。类似风险依然存在：内核的特例表（quirk table）为少数设备指定固定名称，截至 2026-12-21，这些端口仍会被拒绝。检查过程中还发现一个早于 #1022 存在、该 PR 未作修改的问题：设置中指定的 DAC 未连接而另一台 DAC 已连接时，进度条同样前进，但既无声音也无提示。

#### 检查结果

检查在一部 Android 17 手机上使用该分支的签名构建进行，结果见下表。

| 设备 | 观察结果 |
|---|---|
| CS43131 | 已发布版本停留在系统路径，完成帧数为 0；修复后以原生路径打开，且有完成帧 |
| KM-HIFI-384KHZ | 修复后以原生路径打开，且有完成帧 |
| AB13X | 打开阶段的日志已被覆盖；拔出前仍在播放，累计约 159 万个有信号的帧 |

拔出 DAC 后播放暂停。按 48 kHz 计，159 万帧约为 33 秒（计算）。这些记录证明数据已送达并被 DAC 接受，但不能证明逐位一致、音质或长时间稳定性。

## 8. 否定结果与已放弃的做法

早期的重采样采用线性插值，其优点是开销小且几乎没有延迟。它在 44.1→48 kHz 时于 20 kHz 处衰减约 5.5 dB，在 192→48 kHz 时将 24 至 96 kHz 的内容折叠进可听频段，现已由多相滤波器取代，相应增加了不足 1 ms 的前瞻与每秒数毫秒至数十毫秒的计算量。

早期实现中每个反馈周期对应一个传输，使每个包都能采用最新的反馈值。其结果是高速设备的在途数据仅约 16 ms，事件线程稍有延迟即发生断音。晶振频率的变化以秒为时间尺度，反馈延后 128 ms 生效不会产生可闻影响，因此改为每个传输 8 ms。

早期实现曾在播放中扩大 USB 队列，意图在预热后以更多的在途数据换取稳定性，实际却使部分无反馈端点停止完成请求。原因未查明，推测与个别手机 USB 控制器对在途等时请求数量的处理方式有关。现已改为扩大 PCM 环形缓冲。

早期实现在 PCM 饥饿时自动重新打开设备。饥饿表明播放线程供给不足，重新打开设备并不能提高其速度，反而带来更长的中断。现在仅记录日志，由水位翻倍机制处理。

早期的总线速度推断曾仅凭一个弱信号判定全速。3 字节反馈与设备限定描述符请求被拒绝，单独出现时均有反例，现已要求二者同时成立，见 4.9 节。

此外，将写入一个音量声道即视为成功的做法见 4.11 节，在超时后才寻找隔离位置的做法见 4.12 节，按系统端口名称原样匹配 DAC 的做法见 7.4 节，均已放弃。

早期实现将后台锚点音轨固定路由至扬声器。应用在独占模式下保留一条系统音轨以维持后台播放资格，早期版本将其显式指向扬声器。自 Android 12 起，系统将这类显式路由的设备视为媒体音量的控制对象，后台按音量键调节的因而是扬声器的档位。改为跟随系统默认路由后，音量键恢复正常；该做法在后台清理策略激进的厂商系统上是否仍然有效，未经验证（[#502](https://github.com/cwuom/NeriPlayer/pull/502)）。

## 9. 局限与对有效性的威胁

功能方面，本驱动不支持 UAC1 的隐式反馈、Type II/III 格式与 DSD，也不支持超高速总线或未知速度下依赖反馈的异步端点，遇到这些设备时回退至系统输出。设备标为异步却没有任何可用的反馈端点时，主机无从测量其时钟，偏差无法校正。时钟倍频比不参与计算。时钟选择器的自动切换（见 4.2 节）要求设备提供可读的时钟有效性控制，且未经实体 DAC 验证；在两个内部时钟之间按采样率选择的设备不受支持。

速率族检查（见 4.7 节）依赖反馈。异步 DAC 没有反馈端点、没有可靠的采样率回读、又未按请求切换时钟时，声音仍将以错误的速度播放而程序不报错，只能从界面的“未验证”状态看出风险。显式反馈无法区分相差 2 的整数次幂的速率；该检查亦未经实体 DAC 验证。

端点打分函数依赖 libusb 的设备对象，没有直接的测试。

除 #1031 外，绝大多数 USB 改动未经实体 DAC 验证。涉及手机 USB 控制器、DAC 固件与厂商系统的行为，例如 1500 ms 冷却是否足够、停滞检测是否误报，均缺乏数据。#939 对 #428 的解释与症状相符，但未在报告者的设备上得到确认。#1031 的检查中发现，设置中指定的 DAC 未连接而另一台 DAC 已连接时，进度条前进而无声音与提示，截至 2026-12-21 该问题未修复。

#502 记录的线性插值在 20 kHz 处的衰减为 −5.5 dB，按 $\mathrm{sinc}^2$ 公式计算为 −6.3 dB；PR 未给出测量方法，该差异无法核对。

CPU 数据来自两位用户，测量工具、曲目与系统负载均不受控，不能用于比较不同播放器。#662 中在线播放与本地播放之间的 CPU 差距原因未明；#670 合并后没有任何 CPU 数据，修复效果未经验证。

合成反馈回放的参数与生产配置不同，它验证的是状态机的行为，不代表真实 DAC 的抖动分布。滤波器测试的通过阈值远宽于计算值，轻微的性能退化不会被测试发现。测试合同文档 `host-gate-contract.md` 记载的条目数为 37/32，而 master `24621b0b3` 的源码为 39/34，二者不一致。

已提交给 USB 控制器的数据无法撤回。普通音量变化在约 128 ms 的在途数据播完后才开始生效，DAC 硬件音量写入失败后的静音也有同样的延迟；全速无反馈设备的在途时长为 320 ms，延迟更为明显。

本项目未测量端到端延迟、时钟抖动、失真、底噪与功耗，文中的延迟数值均由缓冲大小推算。

## 10. 可复现性

公开内容包括全部驱动代码、主机测试与 CI 配置，真实设备记录不公开。运行主机测试的命令如下。

```bash
tools_pub/usb-async-lab host-test \
  --manifest modules/native/src/main/cpp/tests/usb/config/run-manifest.example.yaml \
  --profile release-werror-asserts
```

`--profile` 还可取 `asan-ubsan` 与 `tsan`。各配置的编译参数见[测试合同文档](../../modules/native/src/main/cpp/tests/usb/config/host-gate-contract.md)。

文中的计算均可由给出的公式重现。包长序列与反馈换算仅用整数运算，可手工验算；滤波器响应需按 4.8 节的公式生成 129 行系数，逐行归一化并转为 float32，再对相位间线性插值后的冲激响应做傅里叶变换。

实体 DAC 上的结果还取决于手机内核、USB 控制器与 DAC 固件，复现时应一并记录，并保存诊断报告中的总线速度来源、同步方式、反馈端点、`bInterval`、速率回读状态与在途传输数。

## 11. 时间线

| 日期 | 事件 |
|---|---|
| 2026-04 | [#100](https://github.com/cwuom/NeriPlayer/issues/100) 由 Rain-Clear 提出 USB 独占需求；维护者于 04-06 回复暂无设备 |
| 2026-07-10 | UAC1 独占输出首次进入仓库 |
| 2026-07-14 | UAC2 支持 |
| 2026-07-20 | 显式反馈运行时与 UAC2 拓扑 |
| 2026-10-08 | [#502](https://github.com/cwuom/NeriPlayer/pull/502)：重采样、比特完美、缓冲与音量重做 |
| 2026-11-17 | [#670](https://github.com/cwuom/NeriPlayer/pull/670)：消除诊断刷新循环 |
| 2026-12-15 | [#936](https://github.com/cwuom/NeriPlayer/pull/936) 至 [#940](https://github.com/cwuom/NeriPlayer/pull/940)、[#949](https://github.com/cwuom/NeriPlayer/pull/949)：系统路由关闭时的输出、声道平衡、速度推断、拆流 |
| 2026-12-16 | [#954](https://github.com/cwuom/NeriPlayer/pull/954)、[#956](https://github.com/cwuom/NeriPlayer/pull/956)：审阅修正 |
| 2026-12-18 | [#986](https://github.com/cwuom/NeriPlayer/pull/986)、[#988](https://github.com/cwuom/NeriPlayer/pull/988)、[#989](https://github.com/cwuom/NeriPlayer/pull/989)、[#1020](https://github.com/cwuom/NeriPlayer/pull/1020) 至 [#1023](https://github.com/cwuom/NeriPlayer/pull/1023)、[#1031](https://github.com/cwuom/NeriPlayer/pull/1031) |
| 2027-01-01 | [#1394](https://github.com/cwuom/NeriPlayer/pull/1394)、[#1398](https://github.com/cwuom/NeriPlayer/pull/1398)：无反馈端点的异步 DAC 按标称速率播放、UAC2 隐式反馈 |
| 2027-01-02 | [#1409](https://github.com/cwuom/NeriPlayer/pull/1409)：由反馈识别停留于另一采样率族的 DAC |
| 2027-01-02 | [#1410](https://github.com/cwuom/NeriPlayer/pull/1410)：外部时钟无信号时改接内部时钟 |

[#698](https://github.com/cwuom/NeriPlayer/pull/698)（2026-11-21）调整的是系统 AudioTrack 的缓冲，不属于独占输出。

## 参考

1. Android Open Source Project. [Preferred mixer attributes on USB devices](https://source.android.com/docs/core/audio/preferred-mixer-attr).
2. USB Implementers Forum. [Universal Serial Bus Device Class Definition for Audio Devices, Release 1.0](https://www.usb.org/document-library/audio-device-document-10), 1998.
3. USB Implementers Forum. Universal Serial Bus Device Class Definition for Audio Devices, Release 2.0, 2006. 现行合订本见 [Audio 2.0 with Errata and ECN](https://usb.org/sites/default/files/Audio2_with_Errata_and_ECN_through_Apr_2_2025.pdf).
4. USB Implementers Forum. Universal Serial Bus Specification, Revision 2.0, 2000，第 5.12.4.2 节。
5. Linux kernel. [`sound/usb/endpoint.c`](https://android.googlesource.com/kernel/common/+/refs/heads/android-mainline/sound/usb/endpoint.c).
6. [libusb](https://github.com/libusb/libusb) 1.0.30.
