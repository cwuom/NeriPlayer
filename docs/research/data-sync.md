[English](./data-sync_EN.md) | [中文](./data-sync.md)

# 借用 GitHub 与 WebDAV 的可容忍冲突的数据同步

> **概要**　NeriPlayer 不运营同步服务器，而是借助用户自备的 GitHub 仓库或 WebDAV 目录，在经常离线的多台设备之间同步歌单、收藏、播放历史、播放统计和歌词编辑；存储端只保存文件，合并全部在客户端完成。歌单成员采用因果标记（对应 OR-Set），播放统计按设备分片（对应 G-Counter），其余冲突按修改时间和固定全序裁决；归档由内容寻址的 ZSTD 数据块和一个清单组成，替换清单是唯一的提交动作，并以分支头前置条件、ETag 或限时锁防止覆盖他人的更新。第五版归档（V5）采用基线加补丁和只追加的歌词分组，在一个约 2,900 首歌的曲库上，播放 1 首歌引起的上传由 544 KB 降至不足 1 KB。截至 2026-12-21，V5 只在开发用电脑上针对模拟服务器测试过；V4 曾在本机部署的三种 WebDAV 服务上通过 9 项测试。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.0，2026-12-21 |
| 对应代码 | Android master `24621b0b3`，归档格式 V5（封装标识 `NPSYNC05`）。V5 由 [#1041](https://github.com/cwuom/NeriPlayer/pull/1041) 于 2026-12-20 合并为 `4b89c317c`；同步相关代码在 `c20c97121` 与 `24621b0b3` 之间没有变化。桌面端对应的 [#162](https://github.com/cwuom/NeriPlayer-Desktop/pull/162) 同日合并 |
| 首次实现 | GitHub：2026-01-08，提交 [`d1cdbd2a5`](https://github.com/cwuom/NeriPlayer/commit/d1cdbd2a5)；WebDAV：2026-03-27，提交 [`23e9a0458`](https://github.com/cwuom/NeriPlayer/commit/23e9a0458)，[#85](https://github.com/cwuom/NeriPlayer/pull/85)；统计分片：2026-07-12，提交 [`dbee135f6`](https://github.com/cwuom/NeriPlayer/commit/dbee135f6)；因果标记：2026-07-14，提交 [`134e54267`](https://github.com/cwuom/NeriPlayer/commit/134e54267)；V4 归档：2026-10-03，[#475](https://github.com/cwuom/NeriPlayer/pull/475)；V5 归档：2026-12-20，[#1041](https://github.com/cwuom/NeriPlayer/pull/1041) |
| 公开版本 | GitHub 同步首见于 `NeriPlayer-8c2d9aa.01080055`，V4 首见于 `NeriPlayer-ce75d95c.10031414`，V5 首见于 `NeriPlayer-3a1efb048.12210310`（发布于 2026-12-20 20:36 UTC），此前已包含在由 `c20c97121` 构建的 Nightly 预发布版中。桌面端正式版本 `NeriPlayer-26.12.28931` 由 #162 的合并提交构建 |
| 主要代码 | [`modules/sync`](../../modules/sync/)，共享模型在 [`modules/model`](../../modules/model/)，Android 适配在 [`modules/local`](../../modules/local/) |
| 作者 | cwuom；TheSmallHanCat（#85，WebDAV 同步的首个版本）；zhoualex2011（“不喜欢”名单及其记录，提交 [`9c0cc6fdb`](https://github.com/cwuom/NeriPlayer/commit/9c0cc6fdb)） |

## 摘要

本文描述 NeriPlayer 在不运营自有服务器的前提下，如何借助用户自备的 GitHub 仓库或 WebDAV 目录，在经常离线的多台设备之间同步歌单、收藏、播放历史、播放统计和歌词编辑。存储端只保存文件，全部合并由客户端完成。歌单成员以因果标记（causal token）表示，标记由设备编号和设备内递增的计数组成；删除记录只移除其观察到的标记，因此并发的新增不会被较早的删除抹去。播放统计按设备划分为分片（shard），同一分片的多个副本取最大值，不同分片求和，使重复同步不会造成重复计数。其余冲突按修改时间裁决，平局由记录内容上的固定全序打破。

归档由内容寻址的 ZSTD 数据块和一个清单（manifest）组成。替换清单是唯一的提交动作；GitHub 上依靠分支头前置条件，WebDAV 上依靠 ETag 或限时锁，防止覆盖其他设备的更新（lost update）。第五版归档（V5）把主记录存为一份基线（base）加一个补丁（patch），把歌词正文存为只追加的分组，使一次小改动的上传量降至几 KB。

成员标记和计数分片分别与 CRDT 文献中的观察移除集合（OR-Set）和只增计数器（G-Counter）对应 [1][2]；Merkle 树、内容寻址、增量编码和条件写入同样是已有技术。本文的工作在于把这些技术应用于普通文件存储，并保持与不带标记的旧数据兼容。整个数据模型并非形式化的 CRDT；第 4.9 节逐项说明哪些部分满足交换律、结合律和幂等律，并对不满足者给出反例。本文未系统检索相近系统，不主张新颖性。

截至 2026-12-21，V5 只在开发用电脑上针对模拟服务器测试过，验证中没有使用手机，也没有使用真实的 GitHub 与 WebDAV 服务。

## 1. 问题与约束

### 1.1 设计前提

本项目没有同步服务器，维护者也不打算保管用户的听歌记录。用户几乎无需部署即可提供的存储是一个 GitHub 私有仓库，或网盘、NAS 上的一个 WebDAV 目录。二者都不能执行本项目的代码：既不会合并两份歌单，也不会为操作分配全局序号，更不会在数据变化时通知客户端。因此每台设备都需读取完整状态、在本地合并，再有条件地写回；存储端只需回答一个问题，即自读取以来状态是否被其他写入者修改过。

由这一前提可得以下约束。

- 设备可能各自离线编辑数天，时钟也可能不准确，合并时不存在可信的全局时间。
- 歌词编辑和长期积累的播放统计无法重新获取。无法确定两个版本的先后时，两者都予保留，不凭猜测取舍。
- 每次播放都会改动统计。若每次改动都重传整个曲库，手机流量和仓库体积都无法承受。
- 早期版本写出的数据没有因果标记，旧客户端也可能继续写入旧格式。
- 手机分配给单个应用的堆内存常常只有几百 MB，合并过程不能假定所有数据都可在内存中任意展开。

### 1.2 两类存储提供的保证

乐观并发控制（optimistic concurrency control）在读取时记录版本，并在写入时附加“版本仍为该值”的前置条件。下表列出客户端所依赖的保证及其不覆盖的情形。

| 存储 | 依赖的保证 | 不保证或不依赖的部分 |
|---|---|---|
| GitHub | 提交不可变，在同一提交上读取的文件树与内容彼此一致；`createCommitOnBranch` 要求传入预期分支头 `expectedHeadOid` [6]；`updateRefs` 接受更新前的值 `beforeOid`，文档说明所有引用要么全部更新，要么全部不更新 [7] | 官方文档未说明分支头不符时返回何种错误，客户端因此同时检查错误类型并重新读取分支头；请求受频率限制；旧提交与旧对象保留在历史中 |
| WebDAV：条件请求 | HTTP 规定 `If-Match` 必须使用强比较，条件不成立时不得执行方法，其目的正是防止更新丢失；`If-None-Match: *` 使 PUT 只在资源不存在时成功 [3] | 弱 ETag 不能用于 `If-Match`；部分服务端不返回 ETag；实测 rclone 忽略这两个条件头（[#495](https://github.com/cwuom/NeriPlayer/pull/495)） |
| WebDAV：锁 | 对目录取得 `Depth: infinity` 的独占写锁后，未提交锁令牌的写入必须失败 [4] | 锁的支持是可选的；客户端只能请求超时时长，最终由服务端决定，且锁可能随时失效 [4] |

多个文件之间不存在事务。在 WebDAV 上，“先写十个数据块、再写清单”的过程可能在任意位置中断；第 6.3 节说明如何使每个中断点都不造成损害。

### 1.3 故障模型

本文考虑下列故障。假定存储端如实保存文件，但不执行任何合并。任何对仓库或目录有写权限的一方都可以伪造一份格式正确的归档，因为归档只带哈希、不带签名；此类恶意写入不在本设计的防护范围内。

| 故障 | 不处理时的后果 | 处理方式 | 对应章节 |
|---|---|---|---|
| 上传中途崩溃或断网 | 其他设备读到部分新、部分旧的状态 | 数据块按内容命名并先行上传，清单最后替换 | 6.3 |
| 两台设备同时发布 | 后写入者覆盖先写入者 | 条件写入失败后重新读取并重新合并，最多重试 3 次 | 4.1、6 |
| 时钟偏差 | 较早的编辑被当作较新的编辑 | 带标记的成员和统计不依赖时间；歌词版本号不回退；其余部分仍受影响 | 4.2、4.5、4.6 |
| 设备长期离线后重新上线 | 旧删除抹去新增，或已删除的歌曲重新出现 | 删除记录只作用于观察到的标记 | 4.2 |
| 旧客户端继续写入 | 新字段丢失，清单被绕过 | 升级前要求用户确认，确认与远端内容绑定 | 6.5 |
| 下载内容残缺或损坏 | 残缺数据被解释为“用户删除了全部内容” | 逐块并对整条记录流核对 SHA-256，未全部通过则不应用 | 5.8 |
| 同步期间用户仍在编辑 | 合并结果覆盖刚做的编辑 | 本地修改序号在上传前和应用前各核对一次 | 4.1 |

## 2. 基础与相关工作

CRDT（conflict-free replicated data type，无冲突复制数据类型）允许各副本在无协调的情况下独立更新，并保证所有副本收到同一批更新后状态一致 [1][2]。基于状态的变体要求合并函数满足交换律 $a\sqcup b=b\sqcup a$、结合律 $(a\sqcup b)\sqcup c=a\sqcup(b\sqcup c)$ 和幂等律 $a\sqcup a=a$，并要求每次本地更新都是单调的，即在合并所诱导的偏序中只使状态上升。满足这些条件时，结果与状态交换的次序和次数无关。这一性质与文件存储相契合：同一份归档会被反复读取、反复合并。

本文使用该文献中的三个构件。OR-Set 为每次新增赋予唯一标记，删除只作用于已观察到的标记，因此并发的新增优先。G-Counter 为每个副本保留单独的计数，合并时逐项取最大值，总数为各项之和。最后写入者胜（last-writer-wins，LWW）寄存器按时间戳选取一个值。

提交一侧使用 HTTP 条件写入 [3]、WebDAV 锁 [4] 以及 GitHub GraphQL 的前置条件 [6][7]。数据块以 Zstandard 压缩 [5]。以哈希命名数据块、以 Merkle 树核对、按内容决定切分边界以及“基线加差异”的存储方式都是备份与版本控制软件中的常见方法，本文不把它们列为贡献。

## 3. 数据模型

### 3.1 记录类型

完整状态是一个 `SyncData` 对象。字段编号通过 Kotlin 的 `@ProtoNumber` 注解给出，没有单独的 `.proto` 文件，定义见 [`SyncDataModels.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/sync/SyncDataModels.kt)。在归档中，该对象被序列化为记录流，每种记录有一个类型号。表中“主键”一列指合并时用于配对的值。

| 类型号 | 记录 | 主键 | 主要字段 | 合并规则 |
|---:|---|---|---|---|
| 1 | 歌单 | 歌单编号 | 名称、创建时间、修改时间、删除标志、排序版本 | 4.3、4.4 |
| 2 | 歌单歌曲 | 成员标记，其次为歌曲身份 | 见 3.2 | 4.2、4.3 |
| 3、4 | 收藏的在线歌单及其歌曲 | 编号与来源 | 名称、封面、歌曲数、加入时间、修改时间、删除标志、排序值 | 4.7 |
| 5 | 最近播放 | 歌曲身份 | 播放时间、设备编号、续播位置 | 4.7 |
| 6 | 同步日志 | 时间戳 | 动作、歌单、歌曲、说明 | 去重后保留最新 100 条 |
| 7 | 最近播放的删除 | 歌曲身份 | 删除时间、设备编号 | 4.7 |
| 8 | 歌曲累计统计 | 统计键 | 总时长、次数、首末播放时间、旧基数、分片列表 | 4.5 |
| 9 | 歌曲每日统计 | 日期与统计键 | 同上，另有本地日期和每小时时长 | 4.5 |
| 10 | 歌单歌曲的删除 | 歌单编号与歌曲身份 | 删除时间、设备编号、所移除的标记 | 4.2 |
| 11、16 | 歌单打开次数及其删除 | 歌单键 | 次数、旧基数、分片、已观察到的删除标记 | 4.7 |
| 12、13 | 本地歌单播放次数，累计与每日 | 歌单编号，每日记录另加日期 | 次数、旧基数、分片 | 同 4.5 |
| 14 | B 站视频跳过区间 | 视频与分 P 编号 | 区间列表、修改时间、删除标志 | 4.7 |
| 15 | 歌词编辑与恢复 | 歌曲身份 | 六个歌词字段、来源、匹配编号、版本号、编辑状态 | 4.6 |
| 无 | “不喜欢”名单及其删除 | 类型（歌曲或歌手）与键 | 屏蔽次数、到期时间、是否永久、创建与更新时间 | 4.7 |

“不喜欢”名单没有独立的记录类型。[`SyncArchiveRecords.header`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveRecords.kt) 生成清单头时清空了其他所有列表，唯独保留这两个，因此它们随清单头一起保存。清单解压后的上限为 1 MiB，而名单最多包含 1,000 首歌曲和 200 位歌手，删除记录通常不超过 2,000 条，故能够容纳；相应地，每次发布的清单都携带整份名单。

### 3.2 歌曲记录

一条歌曲记录有 33 个字段，可分为五组。

| 组 | 字段 | 用途 |
|---|---|---|
| 身份 | 歌曲编号、专辑字符串、媒体地址、频道与音频编号 | 判断两条记录是否指同一首歌 |
| 展示 | 歌名、歌手、封面、时长，以及用户自定义和原始的歌名、歌手、封面 | 跟随合并所选的一端 |
| 歌词 | 匹配到的原文、翻译、罗马音，以及各自的原始版本 | 归档中只保存引用，见 5.7 |
| 歌词状态 | 版本号、三值编辑标志、来源、匹配编号、时间偏移 | 4.6 |
| 成员关系 | 加入时间 `addedAt`、旧加入时间 `legacyAddedAt`、成员标记、元数据版本 | 4.2、4.3 |

本地文件路径不进入同步数据。指向本地文件的媒体地址在映射与清洗阶段被移除，纯本地歌曲不参与同步。

### 3.3 因果标记

因果标记是二元组 $(d, c)$，其中 $d$ 是本机首次使用时生成的随机 UUID， $c$ 是本机内从 1 开始单调递增的整数。每次把歌曲加入歌单都分配一个新标记。[`SyncDeviceStateStore`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/store/state/SyncDeviceStateStore.kt) 先把新的计数上界提交到加密偏好，写入成功后才返回标记。若顺序相反，应用在返回标记之后、持久化之前崩溃，重启后会把同一标记分配给另一首歌，删除其中任一首都会连带删除另一首。先持久化的做法在崩溃时至多浪费少量计数值。

一个标记唯一标识一次加入操作。它不是版本向量（version vector）：系统不记录每台设备观察到了哪些更新，因此无法凭标记判定任意两次编辑的先后。

### 3.4 检查点

仅凭两份快照，无法区分“对端刚加入了这首歌”与“本端刚删除了这首歌”。标记和删除记录能解决大部分情形，但对不带标记的旧数据、歌单顺序和改名，还需要知道上次同步时的状态。保存一整份旧曲库的开销过大，因此每个同步地址的检查点（checkpoint）只包含以下内容。

- 上次开始读取远端的时刻，以及当时远端的版本（GitHub 提交号或清单指纹）。
- 每个歌单的本地名称与远端名称的 SHA-256。
- 每个歌单成员列表的 SHA-256，输入依次为每首歌的编号、加入时间、专辑、频道编号、音频编号和媒体地址。
- 每个歌单在该地址上最近四次被替换的名称和成员列表的 SHA-256，以及替换时歌单的修改时间，见 4.4 节。未变化的项目不记录历史。记录使用 `publishing` 表中的保留键 `@names` 和 `@members`，支持歌曲信息检查点的旧版仍能读取当前快照。
- 用户改过信息的歌曲：自定义歌名、歌手、封面和歌词偏移的 SHA-256 前 12 位十六进制数，以及此前出现过的至多 4 个值。没有改过信息的歌曲不占空间。
- 正在发布的歌曲信息：上传开始前记下，内容与上一项相同，在下一次成功的上传或同步后清除。

哈希只能说明某一端自检查点以来是否变化，不能还原先前的内容，因此本系统的合并介于两路合并与三路合并之间。检查点保存在加密偏好中并与地址绑定，更换地址即被清除；若旧版应用单独推进了同步时间，指纹与时间不再对应，检查点随之作废。实现见 [`SyncPlaylistBaseline.kt`](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/sync/SyncPlaylistBaseline.kt)。

记录的时刻取在读取开始之前。若改取读取完成的时刻，其他设备在读取开始之后、完成之前发布的修改会被误判为已观察到。

## 4. 合并规则

### 4.1 同步流程

```mermaid
flowchart TD
    A[记录本地变更号并取快照] --> B[读取远端归档]
    B --> C[合并]
    C --> D{与远端有实际差异？}
    D -->|否| G
    D -->|是| E{本地仍未变化？}
    E -->|否| H[推迟并安排下一次同步]
    E -->|是| F[条件发布]
    F -->|远端已变化| B
    F -->|成功| G{本地仍未变化？}
    G -->|是| I[应用到本地并推进检查点]
    G -->|否| H
```

执行顺序如下。入口为 [`SyncSession.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/runtime/SyncSession.kt)，重试逻辑在 [`SyncUploadRetryExecutor.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/retry/SyncUploadRetryExecutor.kt)，提交逻辑在 [`SyncSessionCommitter.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/runtime/SyncSessionCommitter.kt)。

```text
sync(backend):
  wait until the local repositories are loaded, otherwise fail
  if another sync is running, return "busy" at once
  m0 = local mutation number
  local = local snapshot
  checkpoint = checkpoint of this address (the same copy for all retries)
  observedAt = now                          # must precede the read
  remote = backend.fetch()                  # on failure the sync fails, local state untouched
  for attempt in 0..3:
      known = not the first sync, and remote version == last recorded version
      merged = remote is empty ? initial(local) : merge(local, remote, checkpoint, known)
      if merged has no real difference from remote and no migration is needed: no upload, break
      if local mutation number != m0: schedule a follow-up sync, return "deferred"
      result = backend.upload(merged, remote.version)
      break on success
      if this is not a version conflict, or attempt == 3: fail
      remote = backend.refetch()            # read again, then merge again
  if something was uploaded: confirm in the checkpoint the playlist names and song details that now agree
  if local mutation number == m0:
      apply in order: deletions and lyrics -> playlists -> write playlist checkpoint -> favourites
               -> history -> playback statistics -> other statistics -> skip ranges -> dislike list
  if everything was applied and local mutation number is still == m0:
      save the remote version; save sync time = observedAt
  otherwise: schedule a follow-up sync
```

本地修改序号（local mutation number）是一个持久化计数，每次编辑加一。借助它，同步过程无需长时间锁住歌单：若用户在上传期间标记了喜欢，合并结果不会应用到本地，下一次同步会把这次编辑纳入并重新计算。已上传的内容无需撤回，因为重新合并时相同的标记和分片不会重复生效。

“实质差别”排除了时间戳、设备名等会话字段。若不排除，每次同步都会产生一次空提交，两台设备会无休止地相互触发上传。

冲突重试时 `known` 恒为假。这一规则来自 [#981](https://github.com/cwuom/NeriPlayer/pull/981)：设备 B 在检查点之前离线加入一首歌，却很晚才上传；设备 A 若只比较修改时间，会断定远端自上次同步以来没有变化，从而把 B 的歌当作已删除。现在，只要远端版本此前未被观察过，就允许其中包含早于检查点的编辑。

### 4.2 歌单成员

#### 规则

设 $T_l$ 与 $T_r$ 为同一首歌在本地端与远端的标记集合， $D$ 为两端该歌单所有删除记录（tombstone）所列标记的并集。合并后

$$T = (T_l \cup T_r) \setminus D$$

$T$ 非空则保留该歌曲。设备 A 删除一首歌时，只记录它当时观察到的标记；若设备 B 并发地重新加入同一首歌，B 的加入带有不在 $D$ 中的新标记，歌曲因而保留。撤销删除同样会分配新标记，理由相同。

$D$ 作用于整个歌单，不按歌曲身份划分。因此，即使 A 删除某首歌之后，B 为这首歌更换了音源、使其身份字符串改变，标记仍能对应。

不带标记的旧歌曲只能按时间比较：其加入时间晚于该身份最近一次删除的时间才予保留。此处所用的加入时间优先取 `legacyAddedAt`，因为旧格式迁移时为编码顺序而改写了 `addedAt`；若直接比较改写后的值，所有旧删除记录会同时失效，已删除的歌曲将全部重新出现。

#### 配对

同一首歌在两端的描述可能不同，因此配对依次尝试以下条件：共同的标记；相同的身份；相同的频道、音频和子音频编号；最后是编号、歌名、歌手加来源提示。一首歌可能同时关联若干此前互不相关的条目，实现以并查集（union-find）将其合并为一组，标记取并集，位置取最靠前者。

#### 伪代码

实现见 [`SyncPlaylistSongMergePolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncPlaylistSongMergePolicy.kt)、[`SyncSongMergeSelection.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncSongMergeSelection.kt) 和 [`SyncPlaylistDeletionPolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/playlist/SyncPlaylistDeletionPolicy.kt)。

```text
mergePlaylist(L, R, deletions):
  make the user's song details in L and R agree (Section 4.3); skipped without a record of them
  (cl, cr) = compare with the checkpoint's member hash: did each side change? none without a checkpoint
  if exactly one side changed:
      P = the side that changed, S = the other     # P decides order, additions and removals
      songs = songs of P
      for each song of S: paired -> join tokens, other metadata from the side with the newer modification time;
                          unpaired with tokens -> append; unpaired without tokens -> drop
                          (append those too if there is evidence of an explicit clear)
  else if one side is empty and the other is not:
      non-empty side has tokens, or unseen remote version with clear evidence -> non-empty side; deletions decide
      both sides are legacy data -> clear if the empty side is newer, otherwise the non-empty side
      first sync of "Liked songs" with an empty local list -> remote
  else compare modification times with the last sync time:
      only one side is newer         -> that side first, same rule as above
      both newer, different times    -> the newer side first, append every unpaired song of the other
      otherwise                      -> local first, then remote; song metadata by the fixed total order (Section 4.8)
  apply deletions to songs:
      with tokens: remove the tokens in D; delete if none remain
      without tokens: delete if effective time added <= latest deletion time
```

“显式清空”的证据是：歌单为空，且同一份快照中存在一条删除记录，其时间晚于上次同步、不晚于歌单的修改时间。之所以需要这一证据，是因为旧客户端只能用空歌单表示清空，而“清空后改名”同样会推进歌单时间，仅凭时间无法区分两种情形。

合并 $n_l$ 与 $n_r$ 首歌时，索引查找为哈希操作，并查集采用路径压缩，总开销近似与 $n_l+n_r$ 成正比，内存占用也是线性的。

#### 算例：并发的新增、删除和调序

以下数值由脚本按上述规则推算得到，不是测量结果，可手工验算。检查点时歌单为 X、Y、Z，加入时间分别为 300、200、100，标记为 A1、A2、A3。所有时间均为虚构的整数。

设备 A 离线时删除 Y（时间 1100，记录 $D=\lbrace A2\rbrace$），随后加入 W（时间 1200，标记 A4）。设备 B 离线时把顺序改为 Z、X、Y（时间 1300，加入时间改写为 1300、1299、1298），随后加入 V（时间 1400，标记 B1）。

A 先同步；远端没有变化，A 直接发布。B 同步时两端都已变化，B 的修改时间 1400 较新，因此以 B 端为先。

| 步骤 | 歌单（加入时间） |
|---|---|
| B 的歌曲在前，A 中未配对的 W 追加 | V(1400)、Z(1300)、X(1299)、Y(1298)、W(1200) |
| Y 的标记 A2 属于 $D$，无剩余标记 | V、Z、X、W |
| 显示顺序：按加入时间降序 | V、Z、X、W |

A 的删除与新增、B 的调序与新增全部得以保留。交换两台设备的同步次序，结果相同，因为“较新的一端”由修改时间决定，与哪一端是本地无关。

再考虑同一首歌的并发删除与重新加入。A 删除 Y 并记录 $\lbrace A2\rbrace$；B 先删除 Y 再将其加回，标记变为 B2。合并得到 $\lbrace B2\rbrace\setminus\lbrace A2\rbrace=\lbrace B2\rbrace$，Y 保留。若 B 未改动 Y，则 $\lbrace A2\rbrace\setminus\lbrace A2\rbrace=\varnothing$，Y 被删除。

### 4.3 顺序与歌曲信息

歌单按 `addedAt` 降序显示，因此调序通过改写加入时间实现。用户完成一次拖动后，[`stampSongsForDisplayOrder`](../../modules/local/src/main/java/moe/ouom/neriplayer/data/local/playlist/editing/LocalPlaylistSongOrdering.kt) 把第 $i$ 首（从 0 开始计）的加入时间设为 $t-i$， $t$ 为操作时刻的毫秒时间。成员标记不变，故调序不影响成员判定。

这一设计无需额外的顺序结构，但有两点不足。其一，一次拖动会改变歌单内每首歌的加入时间，在记录层面相当于整张歌单发生改动。#1041 把“移动”与“喜欢、移除、改名”列在同一行，报告约 4 KB 的上传量，但未说明移动的是歌曲还是歌单、列表有多长，因此无法据此推断长歌单中一次拖动的上传量。其二，两端并发调序时，只有修改时间较新的一端生效。例如 A 排为 Z、X、Y（时间 1100），B 排为 Y、Z、X（时间 1400），结果为 Y、Z、X，A 的排序丢失。文献中的序列 CRDT 能够保留两端的局部移动，本项目没有采用。

旧格式的歌曲按“最早者在前”保存，且没有可靠的加入时间。迁移时把列表反转，以歌单自身的修改时间（或已有的最大加入时间）为锚点依次递减赋值。锚点不取当前时间，否则每台设备迁移出的数据各不相同，而且时间会高于所有旧删除记录。实现见 [`SyncPlaylistOrderPolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/playlist/SyncPlaylistOrderPolicy.kt)。

用户自己设置的歌曲信息（自定义歌名、歌手、封面和歌词偏移）逐首判断，先于成员合并进行。拖动任何一个歌单都会刷新全部歌单的修改时间，因此歌单时间较晚，不能说明其中某首歌的信息被改过。早期版本按歌单时间选取，会出现以下丢失：两台设备在 100 时一致；A 在 200 改了歌名，尚未同步；B 在 300 只拖动了歌单并先行同步；A 随后同步时远端较新，A 的歌名被改回。

现在对每首歌比较三个指纹：本端、远端，以及检查点中该地址上次同步后的值。

- 只有一端与检查点不同，取该端。
- 两端都不同，取歌单修改时间较晚的一端；时间相同则按固定次序选取，使各设备选出同一个值：依次比较歌词偏移、封面、歌名和歌手，次序与旧版本在时间相同时比较整首歌的次序一致，因此与旧版本混用时也不会来回上传。
- 同时启用两个同步地址时，本端的“改动”可能只是刚从另一个地址收到的。若检查点中的当前值与本端的值都曾经出现过，且两端歌单时间相同，则视为没有新的改动，同样按上述固定次序选取，避免两个值沿两个地址无休止地互相替换。
- 上传可能已经生效，而本端没有收到响应，此时检查点仍是旧值。若远端的值恰是本端发布过、尚未得到确认的值，则以它作为上次同步后的值：本端与它不同，说明用户后来又改过，取本端。此时不比较歌单修改时间，因为其他设备收到后只要拖动过歌单，时间就会更晚。
- 检查点中没有这项记录（更新后的首次同步）或任一端的记录由旧版本写出时，不作上述判断，仍按下一段的规则处理。

选定后两端的这组信息即为一致，成员合并无论取哪一端，结果都相同。桌面端采用同一规则和同一指纹算法。同时启用两个地址时仍有两种例外。设备若先从一个地址收到旧歌名，随后拖动了歌单，再同步另一个地址，则两端都算改过，旧歌名可能因歌单时间较晚而胜过已经替换它的新歌名。若一次改名只到达了其中一个地址，用户随后又改回原来的歌名，则另一个地址看不出这次改回，改回的歌名也可能被撤销。两种情形下各设备最终仍会一致并停止上传。彻底避免需要为每首歌单独记录修改时间，会改变归档格式，本项目没有采用。实现见 [`SyncSongDetails.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncSongDetails.kt)。

其余歌曲信息跟随成员合并所选的一端。若只有一端的成员发生变化，而另一端的修改时间较新，则成员取前者、信息取后者，使“A 加入了一首歌”不会抹去“B 为另一首歌换了匹配结果”。被选中的记录若带元数据版本 1，空字段表示用户有意清空，按原样采用；旧记录的空字段则由另一端补全。

### 4.4 歌单名称与歌单删除

名称单独处理，因为歌曲的改动也会推进歌单的修改时间，以此判断哪一端改了名会得出错误结论。[`SyncPlaylistNamePolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/playlist/SyncPlaylistNamePolicy.kt) 把两端名称的哈希与检查点比较：只有一端变化时采用该端的名称；两端都变化，或都未变化却不相同时，不自动选择，本地继续显示本地名称，远端继续保留远端名称，歌曲照常同步，手动同步时提示第一对冲突名称和待处理的冲突数量。在任一端再次改名即可消除冲突。此前的实现虽报告冲突，却仍覆盖远端名称，该问题由 [#982](https://github.com/cwuom/NeriPlayer/pull/982) 修正。

每个同步地址各有检查点，因此同时启用 GitHub 和 WebDAV 时，从一个地址收到的内容在另一个地址看来是本地的改动。若两台设备的改动各有一次只到达其中一个地址，两个版本就可能沿两个地址互相覆盖：每台设备在 GitHub 处发布自己的版本，又在 WebDAV 处取回另一个版本，每轮都上传且不会停止。成员列表的调序同样如此。若只有本地一端变化，仅当两端修改时间相同，且该地址曾在同一修改时间下分别替换过这两个版本，才按循环处理。名称按 UTF-8 字节序取较大者，成员按 4.2 节中两端都未变化时的规则合并。这样，用户改回旧名后，即使另一台设备调整排序使两端时间一致，也不会因更早的历史记录撤销改名。

歌单删除以带时间戳的标志表示。删除时间不早于另一端的修改时间时，歌单保持删除，其中的歌曲被移除；否则歌单恢复，内容取未删除的一端，并在应用歌曲删除记录之后确定。歌单没有类似歌曲的标记，因此这一步依赖设备时钟。

### 4.5 播放统计

#### 直接求和的缺陷

设某首歌在引入分片之前已累计 100 次播放，两台设备都持有这条记录。此后手机又播放 5 次，平板又播放 3 次，真实总数为 108。两端快照分别记录 105 和 103，其和 208 把共有的 100 次计入了两次。此外该运算不满足幂等律：手机保存 208，下次与仍记录 103 的旧文件合并得到 311，再下次得到 414，在没有任何播放的情况下持续增长。取最大值得到 105，结果稳定，却遗漏了平板的 3 次播放。

要得到正确结果，必须知道每个数值中哪一部分来自哪台设备。

#### 规则

每条统计记录带有一个旧基数 $b$ 和若干分片。分片的键为（设备编号，计数周期起点），值为该设备在该周期内的累计时长、次数以及首末播放时间。每台设备只增加自己的分片，因此同一键的两个副本必有一新一旧，较大者即较新者。合并为

$$b = \max(b_l, b_r),\qquad n_k=\max(n_{l,k},\ n_{r,k}),\qquad N = \max\Big(b+\sum_k n_k,\ N_l,\ N_r\Big)$$

其中 $k$ 取遍两端出现过的所有分片键， $N_l$、 $N_r$ 为两端记录中的总数。时长以毫秒计，加法溢出时饱和于整数上限。首次播放时间取最小的正值，最近播放时间取最大值。歌名等展示信息取最近播放较晚的一端。

```text
mergeCounter(L, R):
  shards = group by (device, epoch), maximum within each group
  if shards is empty: N = max(N_l, N_r), b recorded as 0, return
  # if one side is a legacy record without shards, its total is its base
  b_x = (x has no shards and b_x == 0) ? N_x : b_x          # for x = L and R
  b = max(b_l, b_r)
  N = max(b + sum(shards), N_l, N_r)
```

#### 算例

以下为计算值，不是测量值。

| 步骤 | $b$ | 手机分片 | 平板分片 | $N$ |
|---|---:|---:|---:|---:|
| 手机本地 | 100 | 5 | 无 | 105 |
| 平板本地 | 100 | 无 | 3 | 103 |
| 合并 | 100 | 5 | 3 | 108 |
| 与平板的旧文件再次合并 | 100 | 5 | 3 | 108 |
| 手机再播放 2 次后合并 | 100 | 7 | 3 | 110 |

测试 `merge sharded counters sums independent device deltas once` 以另一组数值断言同一性质：基数 10，两端分别增加 2 和 3，结果为 15，重复合并仍为 15。

#### 已知的计数偏差

有三种情形会得出错误的计数。第一，两条均无分片的旧记录只能取最大值，可能少计。第二，该规则假定一个设备编号只属于一台设备；若把应用数据连同设备编号克隆到另一台设备，两台设备会增加同一个分片，取最大值时较小的增量丢失：基数 100，两端分别增加 5 和 3，结果为 105。第三，旧客户端解码时丢弃不认识的分片字段；若它读到总数 105（基数 100 加分片 5），再把不带分片的 105 写回，新客户端会把 105 当作基数，再加上自己的分片 5，得到 110。这一情形由代码推导得出，尚无相应的用户报告。V5 引入的升级确认（第 6.5 节）在远端重新出现旧格式写入时会暂停同步并再次询问，但不能纠正已经写错的计数。

#### 每日与每小时统计

每日记录按日期和歌曲分别以相同方式合并。日期同时保存当地零点的时刻和当时的本地日历日期，因此跨时区后原日期保持不变。[#719](https://github.com/cwuom/NeriPlayer/pull/719) 引入每小时时长，键为（设备，周期，小时起点，本地小时），同样取最大值。只同步每小时的总量，精确的播放区间保留在本机。最后把累计值提升到不小于各日之和，以修补只有每日记录的旧数据。

千万条统计记录无法同时放入内存，因此 [`SyncDatasetMerger.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/dataset/SyncDatasetMerger.kt) 对两端按键排序的文件做分页归并，每页最多 256 条、1 MiB。先合并每日记录，再合并累计记录。

#### 清除

若“清除统计”只把数值置为 0，下一次按最大值合并就会恢复旧值。因此清除操作记录一个时刻 $c$，两端取较晚者，并使设备开始新的计数周期。只有周期起点与首次播放均不早于 $c$ 的分片得以保留，基数归零，最近播放早于 $c$ 的整条记录被丢弃。旧周期的分片混合了清除前后的播放，无法拆分，故整体舍弃；清除时离线设备上尚未同步的播放随之丢失。实现见 [`SyncPlaybackClearPolicy.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/stats/SyncPlaybackClearPolicy.kt)。

### 4.6 歌词与账本

歌词的难点在于来源不确定。早期版本把自动匹配的歌词与用户手动粘贴的歌词写入同一字段，而后者一旦删除便无法恢复。因此编辑标志有三种取值。

| 标志 | 含义 | 处理 |
|---|---|---|
| 真 | 用户确认的编辑，或保守保留的旧歌词 | 同步全文 |
| 假 | 自动缓存，或用户恢复了原词 | 不同步正文；版本号大于 0 时作为“恢复”参与合并 |
| 空 | 来源未知的旧数据 | 若有歌词，视为版本 1 的编辑 |

用户每次编辑或恢复时，版本号取 $\max(\text{当前毫秒时间},\ \text{已知最大版本}+1)$。例如本机时间为 1,000,000，而另一台时钟偏快的设备写过版本 1,200,000，则新版本为 1,200,001。因此即使本机时钟落后，用户在看到旧编辑之后所做的修改也必定胜出。两台设备同时离线编辑时，结果仍由时钟决定：若 A 的时钟快 5 分钟，它在 10:00 的编辑会胜过 B 在 10:03 的编辑。

合并取版本最大者；版本相同时“恢复”优先；仍相同则按内容的固定全序选取。选出的版本写入独立的登记表（registry），再投影到歌单、收藏和历史中同一首歌的所有副本，否则同一首歌在不同列表中会显示不同的歌词。

多个来源不明的旧版本都是版本 1，没有依据判断用户想要哪一个。登记表只能保存一个，其余版本移入本机账本（ledger）；账本不参与播放，但可用于找回。账本的维护规则见 [`SyncLyricCandidates.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncLyricCandidates.kt)，概括如下。

```text
compact(candidates, registry):
  seen = keys of registry entries that have revision 1 and actual lyric text
  scan the candidates: keep one if its key is not in seen, and add the key to seen
key = song identity + six lyric fields + lyric source + matched ID
when a registry entry is about to be replaced: if its revision is 1,
  write its full text back to the ledger in the same commit
```

最后一步保证任何一份旧全文在任何时刻都至少保存在一处。旧实现的键还包含歌名、封面和时间戳，这些字段每变化一次就多存一份，这是第 5.3 节所述 V4 故障的原因之一。完整规则见 [LYRIC_SYNC.md](../../modules/sync/LYRIC_SYNC.md)。

### 4.7 其余记录

| 记录 | 胜出规则 | 时间相同时 | 删除记录的生命周期 |
|---|---|---|---|
| 歌单歌曲 | 4.2 | 无标记者：删除优先 | 带标记者永久保留；无标记者在歌曲带标记重新加入后清除 |
| 歌单 | 修改时间 | 删除优先 | 以歌单形式保留，恢复后清除 |
| 收藏的在线歌单 | 修改时间较新者；未删除时歌曲取并集 | 删除优先；均未删除时取先参与合并的一端 | 同上 |
| 最近播放 | 每首歌取最近一次播放，依次比较时间、续播位置、设备编号 | 删除优先 | 出现更晚的播放后清除 |
| 歌单打开次数 | 分片计数，规则同 4.5 | 由删除标记决定 | 永久保留 |
| B 站跳过区间 | 修改时间 | 未删除者优先；均未删除时取区间并集 | 以规则形式保留，连同未删除的规则最多 2,000 条 |
| 不喜欢名单 | 更新时间 | 名单条目优先 | 最多 2,000 条，合并过程中最多 2,400 条 |

时间相同时的规则并不统一：歌单和收藏偏向删除，跳过区间和不喜欢名单偏向保留。

歌单打开次数的删除与歌曲的删除不同。每条统计记录登记自己观察到的删除标记，只有单独观察到全部删除标记的候选才能保留。若允许两个各观察到一半标记的候选合并通过，一台从未观察到删除 1 的设备与一台从未观察到删除 2 的设备就能共同复原一条本应消失的记录。

不喜欢名单超出容量时淘汰最早加入的条目，并为每条被淘汰的条目生成一条时间加一的删除记录；否则另一台设备会立即把它重新加入。

### 4.8 确定性

假设两端对同一首歌持有不同的信息，且没有任何先后依据。若各端都偏向本地版本，A 会上传 A 的版本，B 读到后又上传 B 的版本，每次同步都会产生一次提交。因此在没有先后依据时，选择必须仅由内容决定。

[`SyncPayloadOrder`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/merge/song/SyncSongPayloadKey.kt) 按固定的字段顺序逐项比较。已发布的旧版本把所有字段拼接成由“长度:内容”片段组成的长字符串再比较；新实现改为逐字段直接比较以省去拼接，但必须给出相同的顺序。由此产生一个反直觉的细节：长度按十进制文本比较，因此长度 10 排在长度 9 之前。测试 `SyncPayloadOrderTest` 以固定种子生成 400 首歌，对全部 160,000 个有序对核对两种方法的结果一致。字符串按 UTF-16 码元比较；以 Rust 实现的桌面端有意保持这一点，因为按 UTF-8 字节比较时，增补平面字符与 U+E000 至 U+FFFF 范围内字符的先后会颠倒。

两端的记录编码也逐字节相同：等于默认值的字段省略，可选文本保留首尾空白。否则内容相同而字节不同的记录会被识别为改动并重新上传。

### 4.9 代数性质

把成员状态记为 $(T, D)$，合并为 $\big((T_1\cup T_2)\setminus(D_1\cup D_2),\ D_1\cup D_2\big)$。任意多份状态以任意顺序合并，结果均为 $\big(\bigcup T_i\setminus\bigcup D_i,\ \bigcup D_i\big)$，因为在中间步骤减去的标记在最后同样会被减去。故该合并满足交换律、结合律和幂等律。论证依赖两个前提：标记不重复使用， $D$ 从不清理。只要丢弃一条带标记的删除记录，一台离线的旧设备就会把对应的歌曲带回。此外，另用脚本枚举了三个标记构成的全部 27 种状态，三条性质均成立；该枚举验证的是公式，而非程序。

| 部分 | 交换律 | 结合律 | 幂等律 | 说明 |
|---|---|---|---|---|
| 带标记的成员集合 | 是 | 是 | 是 | 前提是歌单本身未被删除 |
| 统计分片、每小时时长 | 是 | 是 | 是 | 两端都有分片时成立 |
| 总数 $N$ | 是 | 是 | 是 | 同上；涉及无分片的旧记录时不成立 |
| 歌词版本 | 是 | 是 | 是 | 全序上的最大值，相同的歌词状态视为相等 |
| 清除时刻、删除标记集合 | 是 | 是 | 是 | 最大值与并集 |
| 收藏的在线歌单 | 否 | 否 | 是 | 反例见下文 |
| 歌单的删除与恢复 | 是 | 否 | 是 | 反例见下文 |
| 歌单顺序与歌曲信息 | 否 | 否 | 是 | 依赖检查点和修改时间 |
| 歌单名称 | 否 | 否 | 是 | 冲突时两端各自保留 |

结合律的反例。某个收藏歌单有三份状态：D 为已删除（时间 100），P 为未删除、含歌曲 a（时间 90），Q 为未删除、含歌曲 b（时间 110）。

- 先合并 D 与 P：删除较新，歌曲被移除；再与较新的 Q 合并，歌单恢复，结果为 {b}。
- 先合并 P 与 Q：歌曲取并集 {a, b}，时间 110；再与 D 合并，歌单仍未删除，结果为 {a, b}。

歌曲 a 是否保留取决于同步次序。本地歌单的删除与恢复存在同样的问题，因为删除时成员被丢弃。

交换律的反例。两份未删除的收藏修改时间均为 100，名称分别为 u 和 v。代码在时间相同时取第一个参数，因此 $u\sqcup v$ 得 u， $v\sqcup u$ 得 v。两台设备会各自显示本端的名称；而变化检测不比较收藏的名称，故也不会再触发上传。该情形要求两端在同一毫秒内修改同一个收藏，实际发生的概率很低。

本文不主张系统整体收敛，只能给出以下较弱的结论：若歌单本身未被删除且所有歌曲都带标记，则在所有设备停止编辑并各自再同步若干次之后，成员集合和分片计数一致。顺序和歌曲信息通常会随最后一次发布的归档趋于统一，但这一点未经证明。未解决的改名冲突会持续不一致。

### 4.10 与 CRDT 的关系

| 部分 | 最接近的概念 | 差别 |
|---|---|---|
| 带标记的歌单成员 | OR-Set | 旧数据无标记，按时间处理；顺序不属于集合，由时间较新的一端决定 |
| 统计分片 | 按周期分组的 G-Counter | 附带旧基数，并与两端的旧总数取最大值；清除依赖时间戳 |
| 歌词、收藏、歌单信息 | LWW 寄存器 | 时间来自设备时钟；部分字段取并集或最大值 |
| 歌单改名 | 多值寄存器（multi-value register） | 两个值分别保留在各自一端，由用户决定 |
| 歌单打开次数的删除 | 观察移除（observed remove） | 要求单个候选观察到全部删除 |

## 5. 归档格式

### 5.1 格式历史

| 格式 | 内容 | 每次发布上传的内容 | 首次出现 |
|---|---|---|---|
| JSON 单文件 | `backup.json`，WebDAV 上为 `neriplayer-sync.json` | 整份状态 | 2026-01-08 与 2026-03-27 |
| 压缩单文件 | `backup.bin`：Base64(GZIP(Protobuf))；后来的 `backup-raw.bin` 去掉 Base64 | 整份状态 | 2026-01-08；2026-07-29 |
| V3，标识 `NPSYNC03` | 清单加按内容切分的 ZSTD 数据块 | 变化的数据块与清单 | 与 V4 一起经 #475 进入主分支 |
| V4，标识 `NPSYNC04` | 记录按列编码，歌词正文单独成池，三棵 Merkle 树 | 变化的数据块、受影响的索引与清单 | 2026-10-03，#475 |
| V5，标识 `NPSYNC05` | 基线加补丁，只追加的正文分组 | 补丁、新的正文分组与清单 | 2026-12-20，#1041 |

编号从 3 开始。代码中不存在名为 V1、V2 的格式，升级逻辑把所有单文件格式统称为旧载荷（legacy payload），协议号记为 0。当前程序能够读取表中每一种格式，但只写入 V5。单文件的类型由开头字节识别：`1F 8B` 为 GZIP，`{` 为 JSON，其余内容按 Base64 解码。更早的 Protobuf 布局使用另一套字段编号，解码器为其保留了单独的结构。实现见 [`SyncDataSerializer.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/codec/SyncDataSerializer.kt)。

V3 在由内容决定的位置把记录流切分为 64 KiB 到 1 MiB 的数据块。滚动值逐字节更新为 $h\leftarrow 2h+G[x]$， $G$ 为 256 项的固定表；当块长不小于 64 KiB 且 $h$ 的低 18 位为零时切开。若把数据视为随机，越过最小长度后平均再经过 256 KiB 出现切点；计入 1 MiB 上限后，块长的期望为 $64+256\thinspace(1-e^{-960/256})\approx 314$ KiB（计算值）。在记录流中间插入内容后，其后的切点会重新对齐，后续数据块的哈希因此不变；若按固定长度切块，一次插入会改变其后的所有数据块。

### 5.2 对象、Merkle 树与清单

每个数据块先压缩，再以压缩后内容的 SHA-256 命名，例如 `neriplayer-sync-v4-<哈希>.zst`。V5 沿用 V4 的对象格式，因此文件名中仍为 v4。同名文件内容必然相同，因此上传可以安全重试，未变化的数据块无需重传。

大量数据块的引用收集在索引块中，每个索引块最多 512 个引用；索引块本身也可被索引，最多 8 层。根哈希写在清单中，从根开始逐块核对，即可确认整棵树没有缺失或被替换的部分。

清单文件名固定为 `neriplayer-sync-v3.manifest`。该名称从 V3 沿用至 V5，因此支持 V3 或 V4 的旧客户端会读到新清单，遇到无法识别的标识后停止。

| 参数 | 值 | 定义位置 |
|---|---|---|
| ZSTD 级别 | 6 | [`SyncArchiveCodec.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveCodec.kt) |
| ZSTD 窗口 | $2^{22}$ 字节（4 MiB） | [`SyncArchiveV4Format.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/v4/SyncArchiveV4Format.kt) |
| 数据块解压上限 | 4 MiB（V3 为 1 MiB） | [`SyncArchiveModels.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveModels.kt) |
| 索引解压上限 | 128 KiB | 同上 |
| 单个上传对象上限 | 2 MiB；不可压缩的块继续拆分 | 同上 |
| 清单 | 解压后 1 MiB，文件 2 MiB | 同上 |
| 并发下载 | 4 个对象 | [同步模块说明](../../modules/sync/README.md) |
| 本地对象缓存 | 256 MiB | [`SyncArchiveModels.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/SyncArchiveModels.kt) |

据模块说明，压缩级别由此前的 level 19 改为 level 6，以降低本地压缩耗时；缓存中以 level 19 写入的对象在核对原始内容哈希后仍可复用。ZSTD 窗口与 4 MiB 的数据块解压上限相等。

### 5.3 V4 的容量故障

一份用户报告的曲库约有 2,900 首歌、930 段歌词，归档不足 2 MB，同步却报告“保留数据超过安全容量”。V4 读取时按展开后的大小施加 32 MiB 的上限。归档中每段正文只存一次，但读取过程把它还原到每条引用它的记录中，并把本机旧歌词账本也计入同一额度。

达到 32 MiB 的过程可作如下估算。已知该备份约含 10 MB 不重复文本和 1,225 段不同歌词；若假设文本几乎全为歌词，每段平均约 8.2 KB。账本的 2,248 条约占 18.4 MB，登记表的 924 条约占 7.5 MB，二者合计约 25.9 MB。33.55 MB（32 MiB）的上限只剩约 7.7 MB，仅够再容纳约 940 份全文。歌单、收藏或历史中每引用一次歌词就再占一份，因此很容易越界。该估算由平均值外推得出，不是内存实测。

账本的 2,248 条中只有 374 条是别处未保存的不同歌词，其余都是歌名、封面或时间戳变化时重复存入的同一份全文。账本只增不减，因此同一曲库可能在某一时刻突然无法同步，应用也无法读回同一版本自己写出的归档。

### 5.4 V4 的增量上传量

V4 的列式编码把大量记录放入同一数据块，每个数据块带有自己的字典和字符表。块内任意一条记录改变，整个数据块都要重新编码，哈希随之改变。数据块边界的规则是：至少积累 1 MiB 原始数据后，在下一条 CRC32 低 10 位为零的记录处切开，平均每 1,024 条记录出现一次。因此上传量取决于触及的数据块数量，而与改动的大小无关。

测量结果与这一解释相符。对该曲库，V4 首次上传 1,881 KB，播放 1 首歌后上传 544 KB，播放 10 首后上传 540 KB。一次播放会改动历史、累计统计、每日统计和日志，这些记录分布在记录流的不同位置；播放 1 首与播放 10 首触及的数据块大致相同，二者都约占整份归档的 29%。喜欢或移动一首歌只触及歌单所在的数据块，约 295 KB，即 16%。

歌词的代价更高。正文池按哈希排序后分组，每组共用一张字符表，一组最多 4 MiB、4,096 段。新歌词的哈希近似随机地落入某一组，该组随即整体重新编码，记录中的正文引用也随之改变。新增 1 段歌词上传 1,663 KB，占 88%。这一情形没有逐对象的上传明细，上述原因是根据编码规则推断的。

### 5.5 V5 清单与字节布局

清单文件由 44 字节的固定头和一段 ZSTD 压缩数据组成。

```text
offset  length  content
0       8       "NPSYNC05"
8       4       uncompressed length, big-endian
12      32      SHA-256 of the compressed data
44      rest    ZSTD(Protobuf manifest)

manifest {
  1 protocol = 5      2 schema = 1
  3 header            # a SyncData with most lists emptied, see Section 3.1
  4 main {
      1 base   { 1 stream  2 records  3 rawBytes  4 rawHash }
      2 patch  stream
      3 records  4 rawBytes  5 rawHash        # result after applying the patch
  }
  5 legacy            # legacy lyric source, same structure as base
  6 pool { 1 stream  2 bodies  3 bodyBytes }
  7 publicationId     # WebDAV only, random for each publication
}
stream { 1 root  2 rawBytes  3 chunks }
ref    { 1 hash  2 rawHash  3 rawBytes  4 compressedBytes  5 index }
```

`header` 之外的内容都是记录流。记录流由帧依次连接而成，每帧包含 1 字节类型号、4 字节大端长度和一段 Protobuf 消息，单条记录最大 64 MiB。补丁和哈希都作用于未压缩的记录流，因此记录顺序是格式的一部分。统计记录按键排序后输出；`SyncArchiveStatisticsOrderTest` 把 100,000 条统计记录打乱后重新生成归档，断言数据对象完全相同。

记录流在切块之前还经过一次可逆的列式编码：同一字段的值集中存放，文本进入排序字典，递增的数字存为差值。每个数据块最多 2 MiB、32,768 行、262,144 个字段，嵌套最多 8 层。该编码只影响体积而不影响语义，解码后必须逐字节还原记录流。

### 5.6 基线与补丁

#### 操作

补丁以整条记录为单位，描述如何由基线记录流得到当前记录流。补丁以 8 字节标识 `NPPTCH01` 开头，其后是一串操作；每个操作是变长整数 $4n+k$，每字节存 7 位，低位组在前。

| $k$ | 操作 | 含义 |
|---:|---|---|
| 0 | 照抄（copy） | 从基线复制接下来的 $n$ 条 |
| 1 | 跳过（skip） | 丢弃基线接下来的 $n$ 条 |
| 2 | 插入（add） | 其后紧跟 $n$ 个完整的帧 |

补丁始终相对基线计算，不会出现“补丁的补丁”。读取成本因此有固定上界，相应的开销是每次发布都要重传上一个补丁中的内容。

#### 生成

```text
write(base, next, maxBytes):
  loop:
    b = next record of base, t = next record of next
    both exhausted            -> write the pending copy count, success
    b and t are byte-identical -> copy count +1, advance both
    otherwise:
      fill a look-ahead window on both sides (4,096 records or 4 MiB, whichever first)
      find a common record in the windows that minimises skipped + added
      none found -> skipped and added are the two whole windows
      write skip and add, then advance
    as soon as maxBytes is exceeded: fail, the caller rewrites the base
```

查找使用哈希表，窗口内重复出现的记录按出现次序排队。没有公共记录的大段改动只会多写字节，不会产生错误结果。每次重新对齐最多扫描一个窗口，因此最坏情况下的时间与“改动处数 × 4,096”成正比，内存受两个窗口限制，与曲库大小无关。该算法不保证补丁最短：被移动到远处的一条记录会被编码为一次跳过和一次插入。

还原时按顺序执行各操作，要求每个计数为正、基线恰好被用完、补丁没有剩余字节，最后核对记录条数、总字节数和 SHA-256。

#### 算例

以下按格式计算，不是测量结果。基线有 2,900 条记录，每帧 205 字节（5 字节帧头加 200 字节内容），共 594,500 字节。在最前面插入一条新记录，并修改原来的第 1,501 条。

| 操作 | 编码 | 字节数 |
|---|---|---:|
| 标识 | `NPPTCH01` | 8 |
| 插入 1 条 | `06` 加一帧 | 206 |
| 照抄 1,500 条 | `F0 2E` | 2 |
| 跳过 1 条 | `05` | 1 |
| 插入 1 条 | `06` 加一帧 | 206 |
| 照抄 1,399 条 | `DC 2B` | 2 |

补丁共 425 字节，约为未压缩记录流的 0.07%。每次上传还需附带清单。

#### 基线改写阈值

设压缩后的基线为 $B$ 字节，每次编辑使补丁增长约 $c$ 字节，补丁达到上限 $P$ 时改写基线。一个周期包含 $n=P/c$ 次编辑，上传一次基线以及长度为 $c,2c,\dots,nc$ 的补丁。每次编辑的平均上传量约为

$$U(P)=\frac{B+c\thinspace n(n+1)/2}{n}\approx\frac{cB}{P}+\frac{P}{2}$$

第一项是基线的分摊成本，随 $P$ 增大而减小；第二项是反复上传补丁的成本，随 $P$ 增大而增大。令导数为零得 $P^\ast=\sqrt{2cB}$。[`SyncArchiveV5Remote.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/v5/SyncArchiveV5Remote.kt) 中的代码使用

$$P=\min\Big(B,\ \max\big(8\ \text{KiB},\ \sqrt{2\ \text{KiB}\cdot B}\big)\Big)$$

代码把 2 KiB 称为典型编辑大小，注释称上限取两者的几何平均。按上面的推导，这一取值是编辑为 1 KiB 时的最优值；若编辑为 2 KiB，最优值还应乘以 $\sqrt2$。成本曲线在最低点附近较平，编辑在 1 到 2 KiB 之间时差别很小，但编辑大得多时差距会扩大。下表按精确表达式计算， $n$ 取 $P/c$ 的整数部分。

| $B$ = 550 KiB 时每次编辑的增长 $c$ | 实际上限 33.2 KiB 下的平均上传量 | 最优上限下的平均上传量 |
|---:|---:|---:|
| 0.5 KiB | 25.1 KiB | 23.7 KiB |
| 1 KiB | 33.7 KiB | 33.7 KiB |
| 2 KiB | 51.4 KiB | 47.9 KiB |
| 4 KiB | 86.8 KiB | 68.4 KiB |
| 16 KiB | 299.0 KiB | 140.8 KiB |

这些是模型计算值，不含清单和新歌词，并假设每次编辑改动不同的记录。反复修改同一条记录时补丁不增长，实际值可能更低。该表同时表明，长期平均值明显高于第 8.1 节所报告的单次改动的几 KB，因为补丁持续增长，且基线需要周期性改写。

上限与基线大小的关系如下。8 KiB 的下限避免小曲库过于频繁地改写基线；基线小于 8 KiB 时，上限等于基线本身。

| 压缩后的基线 | 64 KiB | 200 KiB | 550 KiB | 2 MiB | 10 MiB |
|---|---:|---:|---:|---:|---:|
| 补丁上限 | 11.3 KiB | 20.0 KiB | 33.2 KiB | 64.0 KiB | 143.1 KiB |
| 占基线的比例 | 17.7% | 10.0% | 6.0% | 3.1% | 1.4% |

#### 发布决策

```text
next = the encoded current record stream, h = its SHA-256
h == hash of the previous result  -> refer to the old base and old patch as they are
h == hash of the base             -> old base + empty patch
if the locally retained base is intact:
    generate the patch, give up as soon as it exceeds 16P before compression
    at most P after compression   -> old base + new patch
otherwise                         -> next becomes the new base + empty patch
```

第二种情形对应“修改后又撤销”，此时补丁为空。系数 16 只用于提前终止：代码注释说明记录压缩后通常只剩原来的三分之一到五分之一，因此原始补丁超过上限的 16 倍时，无需再压缩比较。本机留存的基线在每次成功读取后更新，因此新安装的设备在首次读取后即可直接写入补丁。

### 5.7 歌词正文池

记录中的歌词字段被替换为引用：空值和空文本保持不变；`#` 加 64 位十六进制 SHA-256 指向正文池（body pool）；超过 1 MiB 的正文以 `=` 开头直接内联在记录中。旧歌词来源中的引用也指向同一个池。

正文按组存放，每组最多 1 MiB、4,096 段，每组对应一个数据对象。代码给出了 1 MiB 的依据：编码结果在最坏情况下略大于原文的两倍，仍能放入 4 MiB 的数据块。新正文写入新组，已有的组原样引用，这正是“新增 1 段歌词”的上传量从 1,663 KB 降至 6 KB 的原因。

```text
build(old groups, live = bodies still referenced, new bodies):
  bytes used by live * 2 >= total bytes of the group -> keep the group;
      otherwise its live bodies are written again as if new
  if unused bytes in kept groups push the total over capacity -> rewrite the most wasteful groups first
  tail = total bytes to write, modulo 1 MiB                   # the last group, not yet full
  look at kept groups from small to large:
      group > 2 * tail or tail + group > 1 MiB -> stop
      add the group's live bodies to those to write, tail grows accordingly
  write the bodies into new groups of at most 1 MiB and 4,096 bodies
```

最后的合并步骤避免每次只编辑一段歌词而逐渐积累出数千个小组。一段 4 KB 的新歌词只会并入不超过 8 KB 的组，更大的组要等尾部增大之后才能并入，因此同一段正文被重写的次数大致随总量呈对数增长。算法与参数见 [`SyncLyricPool.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/v5/SyncLyricPool.kt)。读取后，引用同一段正文的歌曲共享同一个字符串实例，内存中只保留一份。

旧歌词来源（V4 及更早版本中来源不明的候选）发布后不再改写，各设备凭其哈希只导入一次。

### 5.8 读取与完整性检查

```text
load(manifest):
  check magic, length, SHA-256, protocol number and schema; fail if unknown
  pool declares more bytes than the capacity -> fail before downloading any body
  if the locally retained base matches in length and SHA-256: do not download the base
  download the trees of base, patch, legacy source and pool (4 in parallel overall):
      per block: check compressed size and hash -> decompress -> check raw size and hash
      check depth, number of leaves and the declared total bytes
  decode the base; apply the patch; check record count, bytes and SHA-256
  resolve body references; missing, duplicate or wrong size -> fail
  only after everything succeeded: retain the new base and pass the result to the merge
```

清单中声明的数值本身也必须可信，否则一个几 KB 的文件可以声称展开后有数百 GB。因此在分配内存之前先检查以下关系：原始补丁不得超过 $10(r_b+r+1)+s$ 字节，其中 $r_b$、 $r$ 为基线与结果的记录条数， $s$ 为结果的字节数；结果的字节数不得超过基线与补丁字节数之和。这些检查针对损坏的文件。如第 1.3 节所述，对远端有写权限的一方可以构造合法的归档，哈希不能证明作者身份。

`SyncArchiveV5RepositoryTest` 以 300 首歌、450 段正文验证往返、对象复用、撤销后补丁为空、本机留存基线损坏后的改写，以及超出容量和数据损坏时的拒绝。`SyncRecordPatchTest` 对 20,000 条记录做一次插入、一次删除和一次修改，断言补丁小于 64 字节（测试记录很短）；另以固定种子生成 200 组随机编辑，逐字节核对还原结果。两项测试都未考察两台设备交替向同一归档发布时的长期体积。

### 5.9 容量

V5 把两类内存分开计算：常驻元数据（歌单、收藏、历史、歌词登记表等）与不重复的歌词正文。二者各自的上限为

$$M=\min\big(128\ \text{MiB},\ \max(48\ \text{MiB},\ H/4)\big)$$

其中 $H$ 为进程的最大堆。 $H$ 为 160 MiB 时 $M$ 为 48 MiB， $H$ 为 256 MiB 时为 64 MiB， $H$ 不小于 512 MiB 时为 128 MiB。对象数上限为 1,048,576。播放统计分页处理，不计入上述额度。此外，正文按引用展开后的总量不得超过 $4M$，因为写入本机数据库时每首歌仍各存一份全文，一段被上万首歌引用的正文否则会耗尽磁盘。旧来源与正文池各不超过 256 MiB，正文池不超过 524,288 段。

超出上限时同步中止并说明原因，不截断，也不部分应用。由于上限随堆大小变化，大堆设备可能写出小堆设备无法读取的归档。V4 归档仍按 32 MiB 和 131,072 个对象的上限读取，但不再计入本机账本，因此此前无法读取的归档现在可以读取并升级。

## 6. 发布安全

### 6.1 GitHub

一次同步依次读取仓库信息以确定默认分支、读取分支以取得提交号和根目录树、读取该提交上的清单，最后读取完整的根目录树。后两次读取固定在同一提交上，因此其他设备在此期间的推送不影响一致性。本机缓存的数据块若与目录树中的 Git 对象哈希一致，则无需下载。

| 路径 | 条件 | 做法 |
|---|---|---|
| 快速路径 | 增删合计不超过 64 个文件、原始内容不超过 3 MiB、请求正文不超过 4 MiB | 一次 `createCommitOnBranch`，附 `expectedHeadOid` |
| 分阶段路径 | 其余情形 | 上传 blob，按每批最多 1,000 项建立树，创建提交，最后以 `updateRefs` 更新并附 `beforeOid`，不允许强制推送 |

两条路径的提交点都是分支头的更新。在此之前上传的 blob 不被任何分支引用，对读者不可见。新清单、新对象以及对无用旧对象的删除位于同一提交中，因此任一提交上的归档都是完整的。删除只作用于目录树；旧内容仍保留在历史中，仓库体积只增不减。

快速请求发出后若连接中断，客户端无法确定请求是否成功。此时不能改走分阶段路径，否则可能产生两次提交。程序报告失败，下一次同步读取实际的分支头；若上次请求实际已成功，合并结果与远端相同，不会再次上传。代码把 64 个文件、3 MiB 和 4 MiB 描述为客户端快速路径的预算，更大的归档一律走分阶段路径。实现见 [`GitHubArchiveCommit.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/api/sync/github/GitHubArchiveCommit.kt) 和 [`GitHubRepositorySyncTransport.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/api/sync/github/GitHubRepositorySyncTransport.kt)。

### 6.2 WebDAV

```text
fetch():
  try to obtain an exclusive directory lock (Depth: infinity, at most 300 s)
  read the manifest, note its ETag and content fingerprint; read and check every referenced object
  release the lock                            # no lock is held during the merge
upload(next, seen):
  obtain a lock again
  no lock, and the manifest has no ETag usable with If-Match -> refuse, nothing uploaded yet
  re-read the manifest; fingerprint or ETag differs from seen -> conflict
  on first creation, also re-read the old single-file backup and confirm it is unchanged
  PUT each new object with If-None-Match: *
      412 -> an object of that name exists, read it back and compare
  on first creation, check the old backup again
  PUT the manifest, with If-Match if an ETag is usable, with If-None-Match: * on first creation
                                              # this is the commit point
  check that all objects referenced by the new manifest exist; clean up expired ones; release the lock
```

读取与上传各自取得一把锁，二者之间的合并期间不持锁。因此客户端计算时不会阻塞其他设备，间隙中发生的改动由上传时重新读取清单发现。

| 服务端能力 | 做法 |
|---|---|
| 支持不超过 300 s 的独占目录锁 | 读取与上传分别持锁；即使 ETag 缺失或为弱 ETag 也可以更新 |
| 不支持这种锁，但有可用于 `If-Match` 的 ETag | 条件写入，返回 412 时重新合并；写入后读回核对；不清理旧对象 |
| 两者都不支持 | 拒绝更新已有清单；首次创建仍可进行 |

部分服务返回不带引号的 ETag。这类值不符合 HTTP 语法，但签发它的服务端能够识别，因此程序原样送回、由服务端比较，使坚果云（Nutstore）一类的服务可以使用。读取时要求不压缩传输，因为 nginx 一类的代理在压缩响应时会把强 ETag 变为弱 ETag。这两项措施都来自 [#524](https://github.com/cwuom/NeriPlayer/pull/524) 所处理的用户报告。

锁的期限最长 300 s。上传前，客户端为一次请求预留 60 s 的预算和 5 s 的余量，剩余时间不足则续租。服务端若授予无限期或更长的锁，程序立即释放并按无锁处理；否则应用被系统终止后，目录会长期无法写入。实现见 [`WebDavArchiveLease.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/api/sync/webdav/WebDavArchiveLease.kt)。

### 6.3 崩溃点分析

下表以 WebDAV 上传为例，假设在以下各时刻发生断电或断网。

| 中断位置 | 远端状态 | 其他设备看到的内容 | 本机下次同步 |
|---|---|---|---|
| 上传任何对象之前 | 未变 | 旧归档 | 重新读取与合并 |
| 上传了部分对象 | 多出无人引用的对象 | 旧归档，完整 | 内容相同的对象直接复用 |
| 对象全部上传、清单未写 | 同上 | 旧归档，完整 | 同上 |
| 清单请求已发出、未收到响应 | 可能为新，也可能为旧 | 二者之一；前提是服务端原子地替换文件，见表后说明 | 读回清单；若已写入，合并后没有差别 |
| 清单已写、锁未释放 | 新归档 | 新归档；写入者需等锁过期 | 锁最迟在其期限到达时失效 |
| 清单已写、本地未应用 | 新归档 | 新归档 | 检查点未推进，重新合并；标记和分片不会重复生效 |
| 本地应用到一半 | 新归档 | 新归档 | 同上；已应用部分再次合并，结果不变 |

未收到响应的 PUT 是否可能留下半份清单，取决于服务端是否原子地替换文件，协议对此不作保证。程序依据清单头中的长度和 SHA-256 发现残缺并拒绝读取。此时远端没有可用的清单，需要人工处理，本地数据不受影响。

检查点最后推进，因此在任何一步中断都只会造成重复工作。GitHub 的情形更简单，因为分支头的更新由服务端原子地完成。

释放锁时若返回 408、5xx 或网络错误，上传本身已经完成。程序再取得一次锁，核对清单和全部引用的对象后确认成功，不重复上传。

### 6.4 旧对象的垃圾回收

WebDAV 不保留历史，无用的旧对象会无限期占用空间。但这些对象不能立即删除，因为另一台设备可能刚读完旧清单，正在下载其引用的对象。[`WebDavArchiveGcJournal.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/remote/WebDavArchiveGcJournal.kt) 要求本机连续观察到一个对象无人引用满 7 天后才可删除。经过的时间取墙上时钟增量与开机时长增量中的较小者；二者相差超过 5 分钟、时钟倒退或设备重启时重新计时，以防调快系统时钟导致提前删除。

删除只在持有限时锁、且对象带有强 ETag 时进行，每批最多 32 个，最多跟踪 1,024 个候选。每批删除之前先以新的 `publicationId` 重写清单，使基于旧清单的其他写入因 ETag 改变而失败。不支持锁的服务从不清理，旧对象会持续累积。离线超过 7 天后恢复的读者若持有旧清单，会遇到缺失的数据块并报错；重新读取即可恢复，残缺的数据不会被应用。

### 6.5 从旧格式升级

旧版本应用无法读取 V5。若一台设备先行升级并改写了远端，其他设备将无法继续同步。更严重的情形是旧版本仍在写入单文件格式：它不识别清单，两份数据会各自演化。应用无从得知还有哪些设备、各自运行什么版本，因此只能依赖用户确认。

```text
for each sync address:
  first start after updating the app: ask for every existing address before reading the remote
  a legacy payload, V3 or V4 is read:
      challenge = (hash of the address, hash of the remote content, source version -> 5)
      the stored approval equals challenge exactly -> continue
      otherwise store challenge, pause syncing, show the dialog
  user confirms that all devices are updated -> read challenge back from disk, store it as approval, sync now
  the address is observed to use V5 -> clear the approval and the prompt
```

许可与内容哈希绑定。用户确认之后，若某台被遗忘的旧设备再次写入，远端内容改变，许可随即失效，对话框重新出现。获准之前既不合并，也不上传。程序只能发现旧格式被再次写入，无法发现从未上线的旧设备。实现见 [`SyncProtocolUpgradeRepository.kt`](../../modules/local/src/main/java/moe/ouom/neriplayer/data/sync/host/SyncProtocolUpgradeRepository.kt)。

### 6.6 凭据与隐私

GitHub 令牌以及 WebDAV 的用户名和口令保存在 AndroidX 的 EncryptedSharedPreferences 中，键名以 AES-256-SIV 加密，值以 AES-256-GCM 加密，主密钥由 Android 系统的密钥库保管。无法解密时同步停止，存储既不被清空，也不退回明文。

归档本身没有端到端加密。任何能读取仓库或目录的一方都可以解码出歌单、播放历史、每小时收听时长和歌词。归档还包含随机的设备编号和“厂商 型号”形式的设备名。应用新建的仓库默认私有；若用户指定一个公开仓库，上述内容即公开。WebDAV 地址允许使用 HTTP，以便访问局域网内的 NAS；此时口令和数据以明文传输，设置界面会给出警告并要求确认。

### 6.7 恢复备份时的内存上限

本地备份为 JSON 文档，同一段歌词会在歌单、历史、登记表和账本中重复出现。旧实现按 JSON 原始大小限制内存，因而把一份 64 MB 的文件视为需要约 480 MB 的空闲堆，而文件中不重复的文本只有约 10 MB。

当前实现在读取时让相同的字符串共享同一实例，文本限额只计不重复的文本，对象数另行限制。设读取开始时可用的堆为 $h$ 字节，则文本上限为 $h/3$，对象数上限为 $h/2048$，且不超过 1,048,576。播放统计逐条读取，每条不超过 10 MiB 和 65,536 个对象。歌曲分小批写入数据库。超出上限时，恢复在改动任何数据之前停止并报告内存不足。实现见 [`BackupManager.kt`](../../modules/local/src/main/java/moe/ouom/neriplayer/data/backup/BackupManager.kt)。

## 7. 验证设置

验证由以下部分组成。

- 单元测试覆盖合并、编解码、容量上限、重试和发布冲突。GitHub 与 WebDAV 请求在模拟的 HTTP 服务上执行。
- [#495](https://github.com/cwuom/NeriPlayer/pull/495) 另外在一台 macOS 电脑的回环接口上运行了真实的 WebDAV 服务端软件，共 9 项测试，针对 V4。
- Android 与桌面端分别读取对方写出的固定样本，其中包括带补丁的归档；`SyncArchiveV5InteropTest` 断言读取桌面端样本后原样发布不会上传任何对象。
- “上传量”指归档对象与清单的字节数，不含 HTTP 头和 GitHub 请求中的 Base64 膨胀（约三分之一）。V5 的对比使用一份用户报告的曲库，该曲库不公开。
- 耗时在一台开发用 Mac 上测得，重复次数没有记录，不代表手机上的表现。

与合并直接相关的测试如下。

| 测试 | 断言内容 | 未覆盖 |
|---|---|---|
| [`SyncSessionTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/runtime/SyncSessionTest.kt) | 冲突后重新读取并重新合并；延迟上传的离线新增得以保留；重放不再产生上传；清空、改名及上传期间的编辑 | 三台及以上设备；随机生成的操作序列 |
| [`SyncPlaylistSongMergePolicyTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/merge/song/SyncPlaylistSongMergePolicyTest.kt)、[`SyncPlaylistDeletionPolicyTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/merge/playlist/SyncPlaylistDeletionPolicyTest.kt) | 标记、身份变化、旧数据与删除的各种组合 | 结合律 |
| [`SyncPlaybackStatsMergePolicyTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/merge/stats/SyncPlaybackStatsMergePolicyTest.kt) | 分片合并、重复合并不变、清除、旧数据 | 设备编号被克隆 |
| [`WebDavArchiveGcJournalTest`](../../modules/sync/src/test/java/moe/ouom/neriplayer/data/sync/remote/WebDavArchiveGcJournalTest.kt) | 观察期、时钟异常与重新引用 | 真实服务 |

随机数据只用于补丁、V4 格式、V5 仓库和记录排序的测试。仓库中没有随机交错多台设备的操作并检查收敛的测试。

## 8. 结果

### 8.1 每次改动的上传量（#1041，同一曲库）

| 改动 | V4 | V5 |
|---|---:|---:|
| 首次上传 | 1,881 KB | 1,914 KB |
| 播放 1 首 | 544 KB | 小于 1 KB |
| 播放 10 首 | 540 KB | 4 KB |
| 喜欢、移动、移除或改名 | 约 295 KB | 4 KB |
| 编辑 1 段歌词 | 849 KB | 5 KB |
| 新增 1 段歌词 | 1,663 KB | 6 KB |

首次上传增加约 1.8%。其余改动的上传量降至 V4 的百分之一左右或更低。读取后，本地数据之外保留的内存由约 10 MiB 降至约 2 MiB，在开发用 Mac 上的发布耗时由约 290 ms 降至约 65 ms。账本整理后，该曲库的 1,225 段不同歌词全部保留，账本由 2,248 条减至 374 条。

这些数字描述的是同一曲库上的单次改动。PR 未说明每项改动是否都从新写出的基线开始；若是，它们代表补丁最短时的情形。第 5.6 节的模型预测长期平均值为数十 KiB，仍远低于 V4 的数百 KB，但这一预测没有实测。

### 8.2 规模测试

| 测试 | 结果 | 版本 |
|---|---|---|
| 5,000 首歌的合成曲库，完整同步 | 在 160 MB 堆内完成 | V5 |
| 20,000 首歌与 40,000 段不同歌词 | 在 384 MB 堆内完成 | V5 |
| 1,000 万条播放统计，归档完整往返 | 成功，归档 25,400,264 字节 | V4 |
| 100 万个歌单成员 | 在 131,072 个对象的上限处按设计拒绝 | V4 |

V5 的两项数字取自 #1041 的说明。V4 的两项测试只覆盖归档层，不代表完整的应用流程。1,000 万条统计平均每条约 2.5 字节，原因是合成数据高度规律，故该数字不能用于估计真实归档的体积。

与更早的 GZIP 格式相比，V4 在一个样本上把体积由 1,546,630 字节降至 617,979 字节（减少 60.04%），305 个旧歌词候选完整往返。这一结果仅基于单个样本。

### 8.3 请求数与服务端兼容性

| 情形 | 请求数 | 模拟耗时 |
|---|---:|---:|
| GitHub，1,000 首歌，本地缓存齐全，无改动 | 4 次读取 | 1.677 s |
| 同上，一处改动 | 4 次读取加 1 次提交 | 2.123 s |

以上结果来自 [#516](https://github.com/cwuom/NeriPlayer/pull/516)，每个请求固定延迟 400 ms，针对 V4。五个请求的情形中，延迟本身即占 2.0 s，其余约 0.12 s 为本地计算以及回环通信等开销。V5 沿用相同的读取与提交路径，模块说明给出的请求数相同，但没有针对 V5 重新计时。首次下载还需为每个对象各发一次请求。WebDAV 的请求数未测量，其中至少包括两次加锁与释放、清单读取、一次目录列表以及各次 PUT 请求。

在本机部署的 WsgiDAV 4.3.5、rclone 1.75.1 和带 mod_dav 的 Apache 2.4.67 上，9 项真实服务测试全部通过（#495，V4）。测试发现 rclone 对前置条件不成立的写入仍返回成功，这是程序在持锁时也重新读取清单的依据。#524 针对模拟的坚果云服务做了 6 项回归测试，修复前全部失败，修复后全部通过；测试没有使用真实的坚果云账户。

### 8.4 备份恢复

| 最大堆 | 改动前 | 改动后 |
|---:|---|---|
| 64 MB | 未运行 | 连续恢复两次；同一进程中第三次因内存不足被拒绝 |
| 80、96、128 MB | 未运行 | 连续恢复三次 |
| 160 MB | 拒绝 | 连续恢复三次 |
| 256、512、640 MB | 拒绝 | 未运行 |

测试材料是同一用户的 64 MB 备份，含 2,905 首歌、1,525 条历史、924 条歌词登记和 374 条账本记录，恢复后各项数量全部一致。测试在桌面 JVM 上进行，以丢弃写入行的测试替身代替数据库，因此只反映应用自身的内存占用，不含 SQLite，也不代表 Android 运行时。

## 9. 否定结果与已放弃的做法

| 做法 | 最初的动机 | 发现的问题 | 现行设计 |
|---|---|---|---|
| 按展开后的大小限制容量 | 防止恶意或损坏的归档耗尽内存 | 不足 2 MB 的归档超过 32 MiB 上限，V4 无法读取自己的输出 | 对不重复内容与展开总量分别设限 |
| 以大的列式数据块作为增量单位 | 压缩率高，按内容切块预期可以复用 | 播放一首歌重传 544 KB，占 29% | 编码不变，外层加基线与补丁 |
| 账本按完整记录去重 | 元数据不同可能意味着来源不同 | 2,248 条中只有 374 条有用 | 只按歌词内容、来源和匹配编号去重 |
| 有损歌词压缩 | 省略来源不明的非 B 站歌词可大幅减小体积 | 其中可能含有用户手动修改的内容，无法区分 | 自 V4 起停用 |
| 没有 ETag 时无条件写入 WebDAV | [#524](https://github.com/cwuom/NeriPlayer/pull/524) 为兼容更多服务，核对指纹后直接写入，再读回确认 | 检查与写入之间存在窗口，两台设备可能相互覆盖，读回也不能发现所有情形 | 拒绝更新 |
| 完全依赖条件请求 | HTTP 已规定其语义 | rclone 忽略条件头，前置条件不成立的写入也会成功 | 锁、条件请求与重新读取三者并用 |
| 每次下载全部对象以证明完整 | 上传成功不等于内容正确 | 没有改动时也要重新下载整份归档 | 记录读回核对过的对象的 ETag，此后用一次目录列表比较 |
| 只按修改时间区分新增与删除 | 检查点之前的内容应当都已观察到 | 延迟上传的歌曲在两台设备上都丢失（[#981](https://github.com/cwuom/NeriPlayer/pull/981)） | 另外判断远端版本此前是否被观察过 |
| 提示改名冲突后仍上传 | 用户看到提示后会处理 | 远端名称已被覆盖，待处理状态也丢失（[#982](https://github.com/cwuom/NeriPlayer/pull/982)） | 两端各自保留，直到再次改名 |

为说明 #981 所修复的故障，下面给出具体序列。B 在时间 40 离线加入歌曲 y，但未同步；A 在时间 50 开始读取，100 完成；随后 B 上传；A 又在时间 110 加入 z。A 再次同步时，y 的时间早于检查点，旧规则据此断定 y 已被观察到而本地不存在，把它当作已删除，并把缩短后的歌单传播给 B。`SyncSessionTest` 分别以 y 在时间 40 和 60 加入的两种情形，断言三首歌在两端都得以保留。

## 10. 局限与对有效性的威胁

- 截至 2026-12-21，V5 没有在手机、模拟器、真实 GitHub 或真实 WebDAV 服务上测试，#1041 和桌面端 [#162](https://github.com/cwuom/NeriPlayer-Desktop/pull/162) 的说明都记录了这一点。模拟服务体现的是作者对协议的理解，而真实服务与这种理解之间的偏差正是 #495 和 #524 的起因。
- 没有形式化证明，也没有随机交错多设备操作的测试。第 4.9 节的反例表明系统整体不收敛于唯一结果；这些结论来自代码阅读和手工推导。
- 时钟偏差会影响歌词、歌单信息、收藏、歌单删除和调序。一台时钟快一天的设备会使其他设备在一天之内对同一歌单的调序全部落败。只有歌词版本号具有追赶机制。
- 两端并发调整歌单顺序时，只有一端的顺序得以保留。
- 歌单被删除后又在另一台设备上恢复时，只存在于删除一端的成员会丢失。
- 把应用数据连同设备编号克隆到新设备，会导致标记重复和统计少计。
- 带标记的删除记录和歌单使用统计的删除记录永久累积。系统无从得知哪些设备尚未观察到它们，因此没有清理机制。多年使用后的体积没有测量。
- 容量与堆大小相关，小堆手机可能拒绝大堆设备写出的归档。桌面端最多读取 2,097,152 条统计记录，Android 没有总量限制。
- 若用户在仍有设备运行旧版本时确认升级，这些设备在更新之前无法同步。
- 上传量对比基于一个曲库，不能推广到其他用户，也没有长期连续使用的数据。
- 归档既无端到端加密，也无签名（第 6.6 节）。GitHub 历史会保留已在应用中删除的内容。

## 11. 可复现性

两端的代码、格式说明和测试均已公开。用户报告的曲库和备份含个人数据，不予公开，因此第 8.1 和 8.4 节的具体数字无法由第三方复现。第 8.2 节中 V5 的两项规模数字没有公开的脚本。1,000 万条统计和 100 万个歌单成员两项测试可用下面第二条命令运行；在 `24621b0b3` 中它们仍调用 V4 的写入函数并断言协议号为 4，因此能够复核 V4 的结果，但不能为 V5 提供证据。

```bash
./gradlew :sync:testDebugUnitTest
./gradlew :sync:testDebugUnitTest --tests '*SyncArchiveScaleTest' -DrunSyncScale=true
```

本机 WebDAV 兼容测试需要自行部署服务端并设置环境变量，步骤见 [同步模块说明](../../modules/sync/README.md)。第 4、5 节的算例可按本文给出的规则和公式重新计算。

在其他项目中重新实现时，至少需要：不重复的标记分配（第 3.3 节）、成员与分片的合并规则（第 4.2、4.5 节）、全序（第 4.8 节）、清单最后写入的发布次序（第 6.2 节），以及检查点最后推进的提交次序（第 4.1 节）。补丁、正文池和列式编码只影响流量与内存。若要与现有归档互通，还需要第 5.5 至 5.7 节的字节格式以及列式编码的细节；后者以 [`SyncArchiveCompactRecords.kt`](../../modules/sync/src/main/java/moe/ouom/neriplayer/data/sync/archive/compact/SyncArchiveCompactRecords.kt) 为准，本文没有完整描述。

## 12. 时间线

| 日期 | 事件 |
|---|---|
| 2026-01-08 | GitHub 同步歌单与历史 |
| 2026-03-27 | TheSmallHanCat 提交 WebDAV 同步，随 #85 于 04-02 合并 |
| 2026-07-12 | 播放统计改为按设备分片 |
| 2026-07-14 | 歌单成员改用因果标记与观察移除 |
| 2026-08-14 | [#350](https://github.com/cwuom/NeriPlayer/pull/350)：同步歌单使用记录的删除 |
| 2026-10-03 | [#475](https://github.com/cwuom/NeriPlayer/pull/475)：V4 分块归档 |
| 2026-10-05 | [#495](https://github.com/cwuom/NeriPlayer/pull/495)：WebDAV 锁兼容，对应问题 [#492](https://github.com/cwuom/NeriPlayer/issues/492) |
| 2026-10-12 | [#516](https://github.com/cwuom/NeriPlayer/pull/516)：减少请求数 |
| 2026-10-14 | [#524](https://github.com/cwuom/NeriPlayer/pull/524)：兼容不支持锁的服务，对应问题 [#520](https://github.com/cwuom/NeriPlayer/issues/520) 等 |
| 2026-11-25 | [#719](https://github.com/cwuom/NeriPlayer/pull/719)：按设备同步每小时统计 |
| 2026-12-18 | [#981](https://github.com/cwuom/NeriPlayer/pull/981)、[#982](https://github.com/cwuom/NeriPlayer/pull/982)：保留离线新增与改名 |
| 2026-12-20 | [#1041](https://github.com/cwuom/NeriPlayer/pull/1041) 与桌面端 [#162](https://github.com/cwuom/NeriPlayer-Desktop/pull/162)：V5 归档 |
| 2026-12-20 | V5 随 `NeriPlayer-3a1efb048.12210310`（Android）和 `NeriPlayer-26.12.28931`（桌面端）发布 |

## 参考文献

1. M. Shapiro, N. Preguiça, C. Baquero, M. Zawirski. [Conflict-free Replicated Data Types](https://doi.org/10.1007/978-3-642-24550-3_29). SSS 2011, pp. 386–400.
2. M. Shapiro, N. Preguiça, C. Baquero, M. Zawirski. [A comprehensive study of Convergent and Commutative Replicated Data Types](https://inria.hal.science/inria-00555588). INRIA RR-7506, 2011.
3. R. Fielding, M. Nottingham, J. Reschke. [RFC 9110: HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110). 2022. 条件请求见第 13.1.1 与 13.1.2 节。
4. L. Dusseault. [RFC 4918: HTTP Extensions for WebDAV](https://www.rfc-editor.org/rfc/rfc4918). 2007. 锁见第 6、7 节与第 9.10 节。
5. Y. Collet, M. Kucherawy. [RFC 8878: Zstandard Compression and the application/zstd Media Type](https://www.rfc-editor.org/rfc/rfc8878). 2021.
6. GitHub. [GraphQL API：Commits，`createCommitOnBranch`](https://docs.github.com/en/graphql/reference/commits)。2026-12 查阅。
7. GitHub. [GraphQL API：Git，`updateRefs`](https://docs.github.com/en/graphql/reference/git)。2026-12 查阅。
