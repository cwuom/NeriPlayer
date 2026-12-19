# 🔄 同步 / Sync

[English](#english) | [中文](#中文)

## 中文

`:sync` 通过 GitHub 或 WebDAV 同步歌单、歌曲、历史与统计，负责传输、编解码、合并和冲突重试。共享模型在 `:model`，Android 仓库与 Worker 适配在 `:local`。

### 🧩 结构

源码位于 `src/main/java/moe/ouom/neriplayer`：

- `api/sync`：GitHub/WebDAV 请求与响应
- `data/sync/archive`：V4/V5 可逆记录压缩、ZSTD、Merkle 校验与块缓存
- `data/sync/runtime/SyncSession.kt`：会话入口，通过 `SyncLocalDataStore` 与 `SyncBackend` 读写
- `data/sync/codec`、`sanitize`、`change`、`merge`：编解码、清洗、变化检测与合并
- `data/sync/remote`、`retry`、`store`、`schedule`：远端版本、重试、凭据与调度

### 歌单成员合并

- 歌单修改时间决定哪一端的排序和元数据优先。远端版本首次出现或冲突重读取得新版本时，离线新增的歌曲即使早于本地检查点也要参与合并。
- 有成员标记的歌曲只移除删除记录中明确列出的标记。没有标记的旧数据沿用时间判定。已确认版本上的旧式成员替换和旧客户端的整单清空仍按原兼容规则处理。空歌单所在快照中，上次同步后且不晚于歌单修改时间的删除记录可指示显式清空，允许清空后改名。
- 两份旧记录相遇时保留旧元数据版本，避免把缺失的字段误作用户主动清空。

### 歌单改名

上传成功后，本机先记录已发布且与上传前本地快照一致的名称，避免重试时撤销上传期间的新改名。本地歌单应用成功后再记录完整的名称和成员摘要。摘要保存在当前目标的加密偏好中，旧版如果单独推进了同步时间，原摘要就会失效。即使后续历史记录等步骤失败，重试也能识别新的改名。只有一端成员有变时，另一端不会把已删的旧成员补回。没有共同检查点或明确删除记录时，无法区分部分旧式删除和延迟新增，此时优先保留歌曲。改动歌曲或顺序不会替用户决定名称。两端改名发生冲突时，本地和远端各保留自己的名称，其它内容照常同步。手动同步会提示第一对冲突名称和待处理数量。可在一端重命名后再次同步，或直接让两端同名。更换目标会清除原有检查点。

### 📦 归档协议

#### 发布与版本

- 发布文件名：`neriplayer-sync-v3.manifest`，是唯一的发布入口
- 内容封装标识：V4 为 `NPSYNC04`，V5 为 `NPSYNC05`
- 数据对象前缀：`neriplayer-sync-v4-`，V5 沿用同一种对象
- 显式记录协议与 record schema 版本
- 缺失版本字段或遇到未知未来版本，立即中止读取与发布
- 传统 JSON/GZIP 与 V3 格式仅供只读迁移
- 旧客户端无法写入 V4，迁移前须升级共用同一同步目标的所有设备

#### V5 归档

V4 传输时每段歌词只存一份，读取时却要还原成每条记录都带全文的原始流，再按展开后的大小计算容量。曲库和歌词多了以后，实际只有几兆的数据也会超限。另外，V4 的记录按大块编码，播放一首歌或加一段歌词都可能让整批记录重新上传。V5 同时解决这两点。

- 主记录由基线和一个补丁组成。平时基线不动，每次只重传补丁，补丁总是直接作用在基线上，不会越叠越长
- 补丁只有三种操作：照抄基线、跳过基线、插入新记录。它必须恰好用完基线，重建后还要核对条数、字节数与 SHA-256
- 补丁压缩后超过 8 KiB 与 √(2 KiB × 基线压缩大小) 中较大的一个，就写入新基线并清空补丁，550 KiB 的基线对应约 33 KiB
- 记录里只留歌词正文的引用：空文本原样保留，其余为 `#` 加正文的 SHA-256，超过 1 MiB 的正文以 `=` 开头内联
- 每段正文在正文池中只存一份，读取后所有引用它的歌曲共享同一个字符串
- 正文池按组存放，新歌词写进新组，旧组原样保留。无用正文超过一半的组才重写，小组逐步合并，每组最多 1 MiB
- 旧歌词来源发布后不再改写，后续发布逐字节沿用，各设备据此只接收一次
- 清单记录每个流的条数、字节数与哈希，正文池另记正文数量和总字节数，下载前先按这些数字检查容量
- 歌单、收藏和历史中的歌曲不允许携带歌词正文，歌词只来自 registry 和旧歌词来源
- 记录编码与桌面端逐字节一致，两端交替同步时不会互相重写基线

#### 编码与内容复用

- 元数据按有界块组织
- 歌词全文按内容寻址复用
- V4 的分块边界由记录内容决定，改动只影响所在的块：记录块从 64 KiB 起，歌词组从 128 KiB 起
- 数字、时间戳与文本编码均精确可逆
- 保留同曲不同内容的旧歌词候选、可空字段、原词基线与历史日桶元数据

#### Merkle 树与块大小上限

- 主记录、旧歌词候选与正文池分别构建独立 Merkle 树，V5 的补丁单独一棵
- 数据块解压上限 4 MiB，索引上限 128 KiB
- 网络对象上限 2 MiB，不可压缩块继续拆分

#### 完整性与临时目录

- 解包后的原始记录流须通过完整 SHA-256 校验
- 完成、失败或取消时，自动清理临时工作目录

#### 压缩级别

- 新对象使用 ZSTD level 6，降低本地压缩耗时
- V3/V4 沿用同一窗口限制和帧校验
- 已有 level 19 缓存校验原始内容哈希后复用
- 缺失或损坏的块按当前设置重建
- 压缩级别不影响无损协议，仍须通过原始哈希和记录流校验

### 📥 读取与缓存

#### 读取流程

- 先按顺序验证索引、叶子数量和字节预算
- 每批最多并发下载 4 个数据对象
- 同一读取中的重复对象复用已校验内容，记录顺序不变
- 生产读取验证所有远端引用对象
- 取消会中止归档 GET 与缺失目录探测的实际 HTTP 请求
- WebDAV 续租与租约状态由共享锁保护，网络读取与正文解析在锁外执行
- GitHub 同一冷却期内的并发限流响应只计一轮，新一轮仍遵守自动重试上限

#### 分支与根树解析

- 每轮同步重新解析默认分支
- 从同一次分支响应获取 commit 与 root tree OID
- 读取完整根文件树

#### 本地块缓存校验

- 缓存块先通过压缩长度与 SHA-256 校验
- 再与根树中普通 blob 的 Git OID 比对
- 匹配则直接复用，省去逐块 GET 与重复 `fsync`
- 缺失、损坏或 OID 变化的块重新下载，并核对响应 OID

#### 树证明复用与垃圾清理

- 同一轮上传仅在 API 地址、仓库、分支与 commit 全部一致时复用树证明，否则重读
- 对象清理基于完整根树，而非清单引用的子集
- 树被截断、缺失引用对象或正文不符时直接失败
- 全程执行解压、原始哈希与完整记录流校验

#### 请求开销

- 热缓存且无变更的平铺归档需 4 次读取请求
- 少量修改增加 1 次发布请求
- 总耗时取决于网络状况与本地数据规模

#### 临时目录回收

- 归档仓库初始化和创建工作目录时，回收进程退出后遗留的规范 `sync-stage-UUID` 目录，含旧版本未标记的目录
- 每个活跃目录持有独立文件锁，创建与回收由稳定根锁保护
- 并发实例使用中的原始记录不会被误删
- 进程终止时自动释放锁
- 清理不跟随符号链接，不处理无关目录或保留的旧歌词来源
- 删除失败时保留所有权文件，供后续重试

### 🚀 发布与并发控制

#### GitHub 快速路径（单次提交）

- 读取固定 HEAD
- 新增与删除合计不超过 64 项、原始内容不超过 3 MiB、完整 UTF-8 JSON 不超过 4 MiB 时走此路径
- 调用 GraphQL `createCommitOnBranch`，附带 `expectedHeadOid`
- 单次原子提交二进制对象、清单与清理

#### GitHub 分阶段上传

- 超出快速路径预算时，发送任何写请求前切换为分阶段上传
- 最后通过 `updateRefs`（`beforeOid`、`force=false`）原子更新引用
- 快速提交发出后若报错、取消或响应不完整，不切换到其他写入流程

#### GitHub 清理范围

- 同一提交内发布新清单与引用对象
- 同一提交内移除根目录中未引用的规范 V3/V4 内容对象
- 保留无关文件与既有 Git 历史

#### WebDAV 对象创建与读取

- 内容对象与首次清单使用 `If-None-Match: *` 创建
- 读取归档强制 identity encoding，避免 nginx 等服务端因压缩将强 ETag 降为弱 ETag

#### WebDAV 条件发布与无引号 ETag

- 每次发布前重读清单并核对内容指纹
- 首次发布清单前重读旧备份文件，读取之后被其他设备改写时按冲突重新合并
- 有强 ETag 时同时核对，并提交 `If-Match`
- 坚果云等无锁服务端返回无引号 ETag，原样填入 `If-Match`，由服务端拦截并发
- 返回 `412` 按冲突处理，不退回无条件写入

#### WebDAV 无可用 ETag 的更新

- 无有限锁且无可用于 `If-Match` 的 ETag 时，上传任何对象前拒绝更新已有清单
- 本地与远端数据均保留
- 首次创建仍使用 `If-None-Match: *`
- 发布后的回读可发现部分覆盖，但不能替代服务端原子条件写入

#### WebDAV 有限独占目录锁与 7 天观察

- 支持有限租期独占 `Depth: infinity` 写锁的服务端，在完整读取、上传、发布全程持锁
- 每个请求携带锁令牌
- 每次发布生成新 `publicationId`，仅保护当前完整闭包
- 前代对象刚失去引用时，重置候选年龄并启动 7 天本地观察
- 无变更读取同样推进观察

#### WebDAV 到期条件清理

- 前提：持有有限锁，且候选满 7 天
- 先条件刷新同一闭包的 `publicationId`，不重传内容对象，并确认获得新强 ETag
- 再核对当前完整闭包，按各对象强 ETag 条件删除规范对象，每批最多 32 个
- 本地最多跟踪 1,024 个候选
- 目录、无关文件与传统备份永不删除

#### WebDAV 无锁兼容

- 尚未确认有限锁能力的目标，仅在有可用 ETag 时更新已有清单，并保留旧对象
- 触发条件之一：不支持 `LOCK`，返回 `405`、`501` 或 `403`，如坚果云
- 触发条件之二：初次获授无限期或超过 300 秒的锁，并已成功释放
- 曾确认支持有限锁的目标，失锁或能力降级时立即中止操作

#### WebDAV 远端闭包验证

- 生产读取强制验证完整远端对象闭包
- 本地缓存命中不能证明远端对象存在
- 完整读回并核对过的对象，按同步地址记下它的 ETag；上传成功本身不算核对。之后用一次目录列表核对，ETag 未变且本地缓存通过哈希校验的对象不再下载
- 列表缺少该对象、没有 ETag 或 ETag 有变化时，照常下载并完整校验

#### WebDAV 租期上限与释放

- 目录锁会短时阻塞同目录的其他写入方
- 实际授予租期必须有限且不超过 300 秒
- 无限期或超过 300 秒的锁立即尝试释放并拒绝持有，避免进程异常退出后遗留长期目录锁

#### WebDAV 重定向与 URL 规范

- 持锁请求禁止跟随重定向
- 带 `query` 的地址沿用既有路由与强 ETag 同步，不探测目录锁，不清理对象
- 已确认支持有限锁的目标，即使地址带 `query` 也拒绝降级
- `fragment` 不参与 HTTP 锁与维护状态的资源身份计算

#### WebDAV 本机观察与无锁读取

- 7 天宽限期基于本机观察，不是跨设备的全局引用历史
- 时钟异常、对象重新被引用或内容变化均重置候选年龄
- 使用有限锁的客户端整段读取全程持锁
- 旧版无锁读取在清理后遇到缺块时，完整校验拒绝应用部分数据

#### WebDAV 清理失败与解锁恢复

- 普通延迟清理失败：返回已校验或已发布的版本，留待后续同步重试，不回滚清单
- 完整上传成功后，仅释放锁阶段因网络或服务端错误而结果不确定时，客户端重新获取一次有限独占锁
- 核对原清单的强 ETag、指纹与全部远端引用对象，成功释放新锁后才确认发布
- 恢复期间不重复上传或清理
- 失锁、条件冲突、取消或核对未完成时，不确认本次同步，保留远端已发布清单，下次同步重读

#### 不兼容服务的处理

- 既无有限目录锁，也无服务端支持的条件 ETag 时，更新同步会明确报错
- 可改用支持其一的 WebDAV 服务，或切换 GitHub 同步
- 切换前先导出本地备份，新目标同步完成后再处理旧目标
- 有限锁下，弱 ETag 或缺失 ETag 同样可用
- 无锁写入的安全性无法靠错开手动同步获得

### ⬆️ 升级与容量

#### 升级流程

- 新安装和空远端使用 V4，数据放不进 V4 时直接写 V5
- 已有同步地址首次升级时显示一次升级确认
- 新增地址读取到合法传统载荷或 V3 时提示
- 迁移许可绑定地址、实际内容指纹和来源/目标版本，其一变更即重新确认
- 观察到该地址已使用 V4，才完成升级并移除提示
- 数据放得进 V4 就一直写 V4，只更新应用不会触发升级
- 已有远端且数据超出 V4 时，先整理旧歌词来源再试一次，仍放不下才请求升级到 V5，获准前远端保持原样
- V5 许可绑定同步地址，不绑定远端内容，其他设备在确认期间继续同步不会让许可失效
- 远端已是 V5 时一直写 V5
- 数据放得进 V4 时也可以主动升级：点按设置里的「同步数据库版本」，确认所有设备都已更新后，下一次同步改写为 V5。不点按则保持 V4
- 失败或取消后可重试
- 升级完整保留旧歌词
- 历史有损开关已停用，不参与快照、迁移和投影，常驻压缩选项已移除
- 普通网络缓存按既有编辑状态语义省略，已编辑歌词和恢复版本独立持久保存

#### 容量预算

- 分块与内容寻址复用降低增量同步流量
- 首次全库体积与压缩比取决于实际数据
- 播放统计采用磁盘暂存与分页处理
- 歌单、历史与歌词 registry 仍有列表开销
- V4 写入上限：主元数据与旧歌词来源合计 32 MiB 展开后的载荷、131,072 个已知解码对象、131,072 段不重复的歌词正文，保证旧版应用和桌面端都能读取
- V4 读取只计算归档自身，本机旧歌词账本不再占用这份额度
- V5 分开计算留存的元数据和去重后的歌词正文，各为可用堆上限的四分之一，限制在 48 到 128 MiB，对象上限 1,048,576
- 真正分页处理的统计不计入该聚合总额，单条记录仍有独立上限
- 物化为 `SyncData` 列表的统计共享该聚合预算
- 超出预算时直接中止并说明原因，不截断历史或歌词，不应用部分数据
- 完整 Android 合并流程在低堆内存设备上的表现需独立验证

歌词同步说明见 [歌词同步](LYRIC_SYNC.md)。

### 🧪 测试

```bash
./gradlew :sync:verifyCrap :sync:verifyDomainDependencies :sync:lintDebug
./gradlew :local:verifySyncIntegrationCrap
```

`SyncArchiveScaleTest` 默认跳过，显式设置 `-DrunSyncScale=true` 才运行：

- 百万歌单成员的容量拒绝测试
- 千万统计记录的归档测试
- 仅验证归档层，完整 Android 同步流程的内存验证需另行进行

```bash
./gradlew :sync:testDebugUnitTest --tests '*SyncArchiveScaleTest' -DrunSyncScale=true
```

#### 🔌 本地 WebDAV 兼容测试

真实服务测试使用独立临时目录，覆盖：

- 首次 V4 发布与冷缓存重开
- V3 升级
- 歌词与分页统计完整性
- 陈旧发布拒绝
- 中文目录续租、锁竞争和释放后重取

运行要求：

- 服务绑定 loopback 并允许匿名访问
- 地址不带凭据、query 或 fragment
- 租约测试只读取 `NERIPLAYER_WEBDAV_COMPAT_URLS`
- 完整同步测试同时读取该变量和 `NERIPLAYER_WEBDAV_COMPAT_UNLOCKED_URLS`
- 未配置对应地址时跳过

本地验证服务为 WsgiDAV 4.3.5 + Cheroot 11.1.2、rclone 1.75.1 和 Apache 2.4.67 mod_dav，回归覆盖：

- WsgiDAV 的裸令牌
- rclone 的十进制令牌与续租目录规范化
- Apache 省略的 lockroot
- 有限锁下缺失或弱 ETag
- 任意相对令牌与错误锁根均被拒绝

拒绝 LOCK 的服务（如坚果云）放入 `NERIPLAYER_WEBDAV_COMPAT_UNLOCKED_URLS`，验证有可用 ETag 的条件同步。缺失或弱 ETag 的更新拒绝，以及条件冲突不降级，由确定性交错回归覆盖。

```bash
NERIPLAYER_WEBDAV_COMPAT_URLS='http://127.0.0.1:38091/,http://127.0.0.1:38090/,http://127.0.0.1:38092/' \
  ./gradlew :sync:testDebugUnitTest --tests '*WebDavProviderLeaseTest' \
  :local:testDebugUnitTest --tests '*WebDavProviderCompatibilityTest'
```

## English

`:sync` synchronizes playlists, songs, history, and statistics through GitHub or WebDAV. It handles transport, codecs, merging, and conflict retries. Shared models live in `:model`. Android repository and Worker adapters are in `:local`.

### 🧩 Layout

Sources are in `src/main/java/moe/ouom/neriplayer`:

- `api/sync`: GitHub/WebDAV requests and responses
- `data/sync/archive`: V4/V5 reversible record packing, ZSTD, Merkle validation, and chunk cache
- `data/sync/runtime/SyncSession.kt`: session entry point, accessing data through `SyncLocalDataStore` and `SyncBackend`
- `data/sync/codec`, `sanitize`, `change`, `merge`: codecs, sanitization, change detection, and merging
- `data/sync/remote`, `retry`, `store`, `schedule`: remote versions, retries, credentials, and scheduling

### Playlist membership

- Playlist timestamps select the preferred order and metadata. A previously unseen remote version, including a version fetched after a write conflict, can contain offline additions older than the local checkpoint.
- Deletions remove only the membership tokens they observed. Unmarked legacy songs use deletion timestamps. Legacy replacements against an acknowledged version and whole-list clears retain their existing behavior. An empty playlist may have been renamed after a clear. Removals on its own snapshot after the checkpoint and through its last edit count as evidence of an explicit clear.
- Merging two legacy copies preserves their metadata version so a missing field cannot become an intentional reset.

### Playlist renames

After an upload, the device records published titles that match its original snapshot so a retry respects renames made during the upload. Applying playlists locally records the full title and membership fingerprints. The device stores them in encrypted preferences for that target and discards stale fingerprints if an older client advances the sync time. A later failure applying history does not hide a new rename on retry. An unchanged copy cannot restore a legacy member removed on the other side. With no shared checkpoint or deletion evidence, ambiguous partial removals are indistinguishable from delayed additions and the merge favors keeping songs. Editing songs or changing their order cannot settle a rename. Conflicting titles stay on their respective sides while other data syncs. Manual sync shows the first pair and the pending count. Rename the playlist on one side and sync again, or give both copies the same title. Changing targets clears the checkpoint.

### 📦 Archive protocol

#### Publication and versions

- Publication filename: `neriplayer-sync-v3.manifest`, the sole publication entry
- Envelope identifier: `NPSYNC04` for V4 and `NPSYNC05` for V5
- Data object prefix: `neriplayer-sync-v4-`, shared by V5
- Protocol and record schema versions are recorded explicitly
- A missing version field or an unknown future version aborts both reads and publication
- Legacy JSON/GZIP and V3 formats are read-only, for migration
- Older clients cannot write V4, so upgrade every device sharing a target before migrating

#### V5 archives

V4 transfers each lyric once, but reading rebuilds a raw stream in which every record carries its full text, and capacity is charged on that expanded size. With a large library, a few megabytes of real data can exceed the limit. V4 also encodes records in large blocks, so playing one song or adding one lyric can re-upload a whole batch. V5 removes both problems.

- Main records consist of a base and one patch. The base normally stays put and only the patch is uploaded again. The patch always applies directly to the base, so patches never pile up
- A patch has three operations: copy from the base, skip in the base, and insert new records. It must consume the base exactly, and the rebuilt stream is checked by count, size, and SHA-256
- When the compressed patch exceeds the larger of 8 KiB and √(2 KiB × compressed base), a new base is written and the patch is emptied. A 550 KiB base allows about 33 KiB
- Records hold references to lyric bodies: empty text stays empty, other text becomes `#` plus the SHA-256 of the body, and bodies above 1 MiB are kept inline after `=`
- Each body is stored once in the pool, and every song that references it shares the same string after reading
- The pool is stored in groups. New lyrics go into new groups and old groups are kept as they are. A group is rewritten only when more than half of it is unused, small groups are merged gradually, and a group holds at most 1 MiB
- The legacy lyric source is never rewritten once published. Later publications reuse it byte for byte, so each device imports it once
- The manifest records the count, size, and hash of each stream plus the number and total size of bodies, so capacity is checked before anything is downloaded
- Songs inside playlists, favorites, and history may not carry lyric bodies. Lyrics come only from the registry and the legacy source
- Record encoding matches the desktop client byte for byte, so alternating between the two does not rewrite the base

#### Encoding and content reuse

- Metadata is organized into bounded blocks
- Lyric text is deduplicated by content address
- V4 block boundaries depend on record content, so an edit only affects the block it falls in. Record blocks start at 64 KiB and lyric groups at 128 KiB
- Numeric, timestamp, and text encodings are exactly reversible
- Legacy lyric variants for the same song, nullable fields, original baselines, and historical daily-bucket metadata are retained

#### Merkle trees and block limits

- Main records, legacy candidates, and the text pool each get a separate Merkle tree, and so does the V5 patch
- Decoded data blocks are capped at 4 MiB and indexes at 128 KiB
- Wire objects are capped at 2 MiB, and incompressible blocks are split further

#### Integrity and temporary directories

- Unpacked raw record streams must pass full SHA-256 verification
- Temporary workspaces are cleaned up on completion, failure, or cancellation

#### Compression level

- New objects use ZSTD level 6 to reduce local compression time
- V3/V4 share the same window limits and frame checksums
- Existing level 19 cache objects are reused after raw-content hash validation
- Missing or corrupt blocks are rebuilt with the current setting
- The compression level does not affect the lossless protocol, and raw hashes and record-stream checks remain required

### 📥 Reads and caching

#### Read flow

- Validates indexes, leaf counts, and byte budgets in order
- Downloads at most 4 data objects concurrently per batch
- Repeated objects within one read reuse verified content, and record order is preserved
- Production reads verify every referenced remote object
- Cancellation aborts the actual archive GET and missing-directory probe HTTP calls
- WebDAV lease renewal and state are guarded by a shared lock, with network reads and body parsing outside the lock
- Concurrent GitHub rate-limit responses in one cooldown count as one round, and new rounds still observe the automatic retry limit

#### Branch and root tree resolution

- Resolves the default branch on every sync round
- Takes the commit and root tree OIDs from that same branch response
- Fetches the complete root tree

#### Local chunk cache validation

- Cached chunks first pass compressed-length and SHA-256 checks
- They are then matched against the Git OID of the regular blob in the root tree
- A match is reused directly, skipping per-object GETs and repeated `fsync` calls
- Missing, corrupt, or changed entries are downloaded again and checked against the response OID

#### Tree proof reuse and garbage collection

- Uploads in one round reuse the tree proof only when API base, repository, branch, and commit all match, and reread it otherwise
- Object cleanup inspects the complete root tree, not just the manifest-referenced subset
- A truncated tree, a missing referenced object, or a body mismatch fails immediately
- Decompression, raw-hash, and complete record-stream checks always run

#### Request overhead

- A warm flat archive with no changes takes 4 read requests
- A small edit adds 1 publication request
- Total latency depends on network conditions and local dataset size

#### Temporary directory reclamation

- Archive initialization and workspace creation reclaim canonical `sync-stage-UUID` directories left by a terminated process, including unmarked older workspaces
- Each active workspace holds its own file lock, and a stable root lock protects creation and recovery
- Raw records used by concurrent instances are never deleted by mistake
- Process termination releases locks automatically
- Cleanup does not follow symbolic links or touch unrelated directories or retained lyric sources
- A failed deletion keeps the ownership file for a later retry

### 🚀 Publication and concurrency

#### GitHub fast path (single commit)

- Reads a fixed HEAD
- Used when additions plus deletions total at most 64, raw content is at most 3 MiB, and full UTF-8 JSON is at most 4 MiB
- Calls GraphQL `createCommitOnBranch` with `expectedHeadOid`
- Publishes binary objects, the manifest, and cleanup in one atomic commit

#### GitHub staged upload

- When fast-path budgets are exceeded, switches to staged upload before sending any write request
- Finalizes by updating refs atomically through `updateRefs` (`beforeOid`, `force=false`)
- After a fast commit is sent, errors, cancellation, or incomplete responses never switch to another write flow

#### GitHub cleanup scope

- Publishes the new manifest and its referenced objects in one commit
- Removes unreferenced canonical V3/V4 root objects in the same commit
- Preserves unrelated files and existing Git history

#### WebDAV object creation and reads

- Content objects and the initial manifest are created with `If-None-Match: *`
- Archive reads force identity encoding so servers such as nginx do not weaken strong ETags through compression

#### WebDAV conditional publication and unquoted ETags

- Rereads the manifest before every publication and verifies its content fingerprint
- Rereads the legacy backup file before the first manifest is published, and merges again if another device rewrote it in the meantime
- When a strong ETag exists, verifies it too and submits `If-Match`
- Unlocked servers such as Nutstore return unquoted ETags, which are placed verbatim in `If-Match` so the server rejects concurrent writes
- A `412` response is treated as a conflict and never falls back to an unconditional write

#### WebDAV updates without usable ETags

- Without a finite lease or an ETag usable in `If-Match`, updates to an existing manifest are rejected before any object upload
- Local and remote data are both retained
- Initial creation still uses `If-None-Match: *`
- A post-publication read can detect some partial overwrites but cannot replace atomic conditional writes on the server

#### WebDAV finite exclusive collection locks and the 7-day window

- Servers supporting finite exclusive `Depth: infinity` write locks hold the lease across the full read, upload, and publication
- Every request carries the lock token
- Each publication assigns a fresh `publicationId` that protects only the current closure
- Objects that just lost their last reference reset their candidate age and start a 7-day local observation window
- Unchanged reads also advance the window

#### WebDAV conditional garbage collection

- Precondition: a finite lease is held and the candidate is at least 7 days old
- First conditionally refreshes the same closure's `publicationId` without re-uploading content objects, and confirms a new strong ETag
- Then re-validates the complete closure and deletes canonical objects conditionally by each object's strong ETag, at most 32 per batch
- The local journal tracks at most 1,024 candidates
- Directories, unrelated files, and legacy backups are never deleted

#### WebDAV lockless compatibility

- Targets without a confirmed finite-lease capability update existing manifests only with a usable ETag, and retain old objects
- Trigger one: `LOCK` is unsupported, returning `405`, `501`, or `403`, as with Nutstore
- Trigger two: the initial grant was infinite or longer than 300 seconds and was released cleanly
- Targets with a confirmed finite-lease capability abort immediately on lease loss or capability downgrade

#### WebDAV remote closure verification

- Production reads verify the complete remote object closure
- A local cache hit does not prove remote availability
- The ETag of an object is recorded per target once it has been read back and verified; a successful upload alone does not count. Later reads check it with one directory listing, and objects with an unchanged ETag and a cached copy that passes its hash are not downloaded again
- Objects that are missing from the listing, have no ETag, or have a different one are downloaded and fully verified as before

#### WebDAV lease cap and release

- Collection locks briefly block other writers in the same directory
- Granted leases must be finite and at most 300 seconds
- Infinite or longer grants are released immediately where possible and never held, so a crashed process cannot leave a long-lived collection lock

#### WebDAV redirects and URL identity

- Locked requests never follow redirects
- URLs with a `query` keep their routing and strong ETag sync, without probing locks or collecting objects
- Targets with a confirmed finite-lease capability still refuse to downgrade, even for such URLs
- URL `fragment`s are excluded from lock and maintenance resource identity

#### WebDAV local observation and lockless readers

- The 7-day window reflects local observations, not global cross-device reference history
- Clock anomalies, renewed references, or object changes reset the candidate age
- Lease-capable clients hold a finite lock across the entire read
- When an older lockless reader hits a block removed by cleanup, full verification rejects the partial data

#### WebDAV cleanup failure and unlock recovery

- Ordinary deferred cleanup failure: returns the validated or newly published version, retries on a later sync, and does not roll back the manifest
- After a full upload succeeds, if only lock release fails with an uncertain network or server error, the client reacquires a finite exclusive lock once
- It verifies the original manifest's strong ETag, fingerprint, and complete remote object closure, and acknowledges publication only after releasing the new lock
- No re-upload or cleanup happens during recovery
- On lease loss, conflict, cancellation, or incomplete verification, the sync is not acknowledged, the published remote manifest stays intact, and the next sync rereads it

#### Handling incompatible servers

- A server with neither finite collection locks nor server-supported conditional ETags gets an explicit update error
- Use a WebDAV server supporting either mechanism, or switch to GitHub sync
- Export a local backup before switching, and retire the old target only after syncing the new one
- Under a finite lease, weak or absent ETags still work
- Staggering manual syncs cannot make unlocked writes safe

### ⬆️ Upgrade and capacity

#### Upgrade flow

- New installations and empty targets use V4, or V5 directly when the data does not fit V4
- Existing sync targets show a one-time upgrade prompt on first update
- Newly configured targets prompt when validated legacy payloads or V3 data are found
- Approval binds the target, the actual content fingerprint, and the source/destination versions, and any change requires renewed approval
- The upgrade completes and the prompt disappears only after V4 is observed for that target
- Data that fits V4 stays on V4, so updating the app never triggers an upgrade by itself
- When an existing target outgrows V4, the legacy source is tidied and tried once more. Only then is an upgrade to V5 requested, and the remote stays untouched until it is approved
- V5 approval binds the sync target rather than the remote content, so other devices syncing in the meantime do not invalidate it
- A target already on V5 stays on V5
- Data that fits V4 can also be upgraded by choice: tap "Sync database version" in settings and confirm that every device is updated, and the next sync writes V5. Otherwise the target stays on V4
- Failures and cancellations can be retried
- The upgrade preserves legacy lyrics completely
- The historical lossy preference is retired, takes no part in snapshots, migration, or projection, and the permanent compression option is removed
- Ordinary network caches are omitted per the existing edit-state semantics, while edited lyrics and reset versions persist independently

#### Capacity budget

- Chunking and content-addressed reuse reduce incremental sync traffic
- Initial archive size and compression ratio depend on the dataset
- Playback statistics use disk staging and pagination
- Playlists, history, and the lyric registry still carry in-memory list costs
- V4 writes: main metadata and the legacy source combined are capped at 32 MiB of expanded payloads, 131,072 decoded objects and 131,072 distinct lyric bodies, which older app versions and the desktop client can read
- V4 reads charge only the archive itself. The local legacy ledger no longer uses this allowance
- V5 budgets retained metadata and deduplicated lyric bodies separately. Each gets a quarter of the maximum heap, bounded to 48 to 128 MiB, with up to 1,048,576 objects
- Truly paged statistics are excluded from this aggregate total, with per-record limits still applied
- Statistics materialized into `SyncData` lists share the aggregate budget
- Exceeding the budget stops with an explanation, without truncating history or lyrics or applying partial data
- Low-heap behavior across the full Android merge workflow needs separate verification

For lyric sync details, see [Lyric synchronization](LYRIC_SYNC.md).

### 🧪 Tests

```bash
./gradlew :sync:verifyCrap :sync:verifyDomainDependencies :sync:lintDebug
./gradlew :local:verifySyncIntegrationCrap
```

`SyncArchiveScaleTest` is skipped by default. It runs only with an explicit `-DrunSyncScale=true`:

- Capacity rejection for a million playlist members
- Archiving test for ten million statistics records
- These cover the archive layer only, and memory validation of the complete Android sync flow is done separately

```bash
./gradlew :sync:testDebugUnitTest --tests '*SyncArchiveScaleTest' -DrunSyncScale=true
```

#### 🔌 Local WebDAV compatibility tests

Real provider tests use isolated temporary collections and cover:

- Fresh V4 publication and cold-cache reopening
- V3 migration
- Complete lyrics and paged statistics
- Stale publication rejection
- Encoded collection lease refresh, contention, and reacquisition after release

Requirements:

- The provider binds to loopback and allows anonymous access
- URLs carry no credentials, query, or fragment
- Lease tests read only `NERIPLAYER_WEBDAV_COMPAT_URLS`
- Full sync tests read that variable and `NERIPLAYER_WEBDAV_COMPAT_UNLOCKED_URLS`
- Tests without configured targets are skipped

The local matrix covers WsgiDAV 4.3.5 with Cheroot 11.1.2, rclone 1.75.1, and Apache 2.4.67 mod_dav. Regression coverage includes:

- WsgiDAV bare tokens
- rclone decimal tokens and refreshed collection normalization
- Optional lockroot in Apache
- Absent or weak ETags under finite leases
- Arbitrary relative tokens and mismatched lock roots, which are rejected

Providers that refuse LOCK, such as Nutstore, go in `NERIPLAYER_WEBDAV_COMPAT_UNLOCKED_URLS` to verify conditional sync with usable ETags. Deterministic interleaving regressions cover rejected updates without usable ETags and conflicts that must not downgrade to unconditional writes.

```bash
NERIPLAYER_WEBDAV_COMPAT_URLS='http://127.0.0.1:38091/,http://127.0.0.1:38090/,http://127.0.0.1:38092/' \
  ./gradlew :sync:testDebugUnitTest --tests '*WebDavProviderLeaseTest' \
  :local:testDebugUnitTest --tests '*WebDavProviderCompatibilityTest'
```
