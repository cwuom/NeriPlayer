[English](#english) | [中文](#中文)

# 下载执行 / Download runtime

## 中文

`:download:runtime` 负责下载传输、Room 队列、受管文件、目录迁移和恢复，以及 WorkManager 与 JobScheduler 接入。

### 结构

- 主要入口：[GlobalDownloadManager](src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt) 和 [ManagedDownloadStorage](src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt)
- 下载规则来自 `:download:logic`
- 来源、网络、歌词和存储使用 `:platform`、`:network`、`:lyrics`、`:database`、`:local`
- app 在 `core/integration/download` 调用 `DownloadHosts.install(DownloadHostBindings(...))` 安装宿主接口，之后才启动下载

### 最终音频校验

校验规则：

- 平台解析器不支持的容器不直接判为损坏
- Bilibili 独立 FLAC-in-MP4 音频流可用项目现有版本的 Media3 解析器独立核验
- 传输完成后的首次校验与最终发布校验使用同一解析器，平台打不开的 FLAC 不会在首次校验被拒绝
- 支持普通 MP4 与 DASH 分片 MP4；分片文件解析首个分片，其余分片只核对 box 边界
- 分片文件的时长只取自 `sidx`，且索引须覆盖全部分片、引用的分片都在文件内；没有 `sidx` 或只有局部索引时视为无法确认
- 核验要求：存在音轨、实测时长、至少一个完整可读样本
- 解析过程限制读取量与内存分配

Media3 兜底范围：

- 仅接受纯音频 MP4
- 所有 sample entry 及 FLAC 配置须通过 `fLaC` 白名单预检
- 含视频或其他编码条目的混合容器不在兜底范围
- 平台解析、可信 TagLib 属性和元数据 retriever 校验独立执行
- Media3 在输出轨道前已解析各轨道的编码配置，仅丢弃非音频输出无法限制这些配置的内存分配

恢复与取消：

- 恢复已有收尾操作时，按持久 attempt 和进度检查点重建任务展示
- 取消须等该 operation 的资产处理和不可取消写入完成，再释放取消状态
- 启动时即使能列出 SAF 目录，也可能没有权限读取某个 `.npmeta.json`。后台清理遇到这种情况会停止本轮操作，保留文件
- 下载索引、曲库目录和每首歌的元数据都带着歌词。读取后经 `SyncLyricTexts.share` 与歌单共用同一份文本；整库处理只需要状态和引用时，用 `withoutLyricContents` 丢掉正文。冷启动时多个入口同时要索引，只解析一次
- 封面修复需要完整的下载库快照。如果无法取得快照，整轮修复会推迟到下次恢复。取得快照后，单首歌曲的文件访问失败只会跳过该曲

### 清空下载的阶段与不变量

入口是 `requestAllDownloadTaskCancellation(purpose, forceConvergence)`。`purpose` 为 `TASK_PROGRESS`（清空任务列表）或 `FULL_LIBRARY_DELETE`（全选删除已下载歌曲）。`GlobalDownloadManager` 只转交，实现是 `manager/batch/` 下的这些类：

| 文件 | 职责 |
| --- | --- |
| `clear/DownloadTaskClear.kt` | 清空的入口与主流程 |
| `clear/DownloadTaskClearConvergence.kt` | 清空的收敛循环 |
| `GlobalDownloadManagerCancellation.kt` | 取消单个或多个任务，以及它们的收敛 |
| `GlobalDownloadManagerClear.kt` | 后台收敛阶段目录 `cancelDownloadTasksInBackground`；快速阶段，停止执行宿主、音频下载和批量协程 |
| `GlobalDownloadManagerClearArtifacts.kt` | 持有目录删除 lease 的物理清理 |
| `GlobalDownloadManagerClearFence.kt` | fence 激活与释放、owner 捕获、Room 取消记录的有界重试 |
| `GlobalDownloadManagerClearRecovery.kt` | 后台恢复调度与硬截止，全选删除的恢复与无 catalog 回放 |
| `GlobalDownloadManagerClearProgress.kt` | 进度持久化与恢复 |

持久化位置：

- SharedPreferences `download_clear_fence_v1`：active、epoch、requested_at_ms、purpose、owner 集合、owner_capture_complete，以 `commit()` 同步写入
- SharedPreferences `download_clear_progress_v1`：清空横幅进度
- `filesDir/downloaded_song_delete_intent_v1.json`：全选删除意图，只用于 `FULL_LIBRARY_DELETE`
- Room：operation 的 `CANCEL_REQUESTED` / `CANCELLED` 状态，下载批次的 `CLEARING` 标记

阶段顺序（以 `TASK_PROGRESS` 为例）：

1. 已有持久 fence 且不是 `forceConvergence`：不新建清空，调度后台恢复，最多等待 2 秒 fence 释放
2. 取内存 admission gate、锁住任务展示，`PersistentDownloadClearFenceStore.beginClear` 生成本轮 epoch
3. 激活 fence 并写入进度。落盘失败时有界重试 6 轮；仍失败且没有任何持久凭据时回收本次请求并保留任务，否则保留失败进度等待恢复
4. Room 批次标记 `CLEARING`，调度硬截止
5. 捕获 owner：Room 中 `createdAtMs` 不晚于 requested_at_ms 的 operation 加上 staging 恢复清单，与批次 owner 合并后写入 fence 并标记捕获完成。读取或写入失败时保留 fence，交给后台恢复。捕获完成后解除内存 gate，其他歌曲可以开始新下载，owner 仍被持久 fence 拦住
6. 快速阶段（非 `forceConvergence`）：标记取消，Room 写入 `CANCEL_REQUESTED`（最多等 250 毫秒），异步停止宿主。500 毫秒内完成就返回，其余工作由 `scheduleDeferredTaskClearRecovery` 以 `forceConvergence = true` 重新进入
7. 收敛循环，每轮写进度：记录 Room 取消 → 失效请求代次 → 停止宿主 → 确认取消 → `cancelDownloadTasksInBackground`。未收敛时最多 6 轮、间隔 1 秒；Room 调用超过 2 秒或 Provider 清理未结束时，直接交给后台恢复
8. 收敛后进入 3/4，删除 Room 中已清空的 operation
9. 批次终态落盘 → 按 epoch 释放 fence → 清除持久进度。4/4 只在内存中发布

`cancelDownloadTasksInBackground` 的阶段：

1. fence 未激活：直接返回已收敛
2. 处理上一轮 Provider 清理：旧 epoch 已完成就确认；旧 epoch 未完成，或本 epoch 在 1.5 秒内未完成，返回 `providerCleanupInFlight`
3. 标记仍属于本轮的取消，等待音频下载、批量协程和资产整理退出，各最多 5 秒
4. `FULL_LIBRARY_DELETE` 跳过 Provider 清理，由全库快照删除处理
5. 以 fence epoch 为 key 启动 Provider 清理协程，最多等 1.5 秒；超时后协程继续运行并持有目录 lease
6. 取得目录删除 lease 后依次释放 artifact 租约、批量删除 pending 音频与恢复元数据、清理孤儿、复查目录、删除工作文件。目录迁移占用 lease 时不删除任何文件，返回残留

崩溃恢复：

- 启动时若全选删除意图还在而 fence 不在，先重建 `FULL_LIBRARY_DELETE` fence
- fence 仍激活时先恢复已下载歌曲 catalog。全选删除调用 `scheduleDeferredFullLibraryDeleteRecovery`，按目录快照回放，不依赖 catalog；任务清空调度硬截止，以 `forceConvergence = true` 重新进入，再调度一次后台恢复
- 已落盘的 owner 集合是本轮边界，恢复时不重新捕获，也不重置 requested_at_ms；横幅进度从 `download_clear_progress_v1` 恢复
- 硬截止：requested_at_ms 之后 3 秒 fence 仍未释放时升级停止旧执行。owner 已捕获时只停止 owner，否则停止全部执行；同一 epoch 只升级一次，fence 保留

不变量：

- 旧请求不能清掉新请求的状态：标记取消、释放租约、删除工作文件前都检查 `isCancellationCleanupStillCurrent`，已登记新请求代次的歌曲会被跳过；owner 捕获只收清空开始前创建的 operation
- fence 按 epoch 释放（`clearIfCurrent`）：旧 epoch 得到 `SUPERSEDED`，不会释放新一轮的 fence
- `TASK_PROGRESS` 的 owner 捕获落盘之前，fence 不能释放
- Provider 清理按 fence epoch 去重；等待超时只解除调用方，不中断清理，也不提前释放目录 lease
- 物理删除只在执行全部退出、取得目录删除 lease 之后进行
- Room 超时和落盘失败只会让 fence 保留，不会被当作成功继续删除
- 4/4 不持久化，只在 fence 真正释放后发布；清空横幅只归 `TASK_PROGRESS` fence 所有，全选删除意图不会让横幅一直挂着

修改这条流程前后，运行 `manager/batch/` 下的 `GlobalDownloadManagerClear*CharacterizationTest`、`FullLibraryDeleteFenceReleaseTest`，以及 `cleanup/ManagedDownloadFullDeleteOwnershipTest`。

### 兼容

以下类须保持完整类名兼容，以保留已持久化任务和系统入口：

- [后台 Worker](src/main/java/moe/ouom/neriplayer/core/download/execution/worker)
- [ManagedDownloadMigrationWorker](src/main/java/moe/ouom/neriplayer/core/download/storage/migration/ManagedDownloadMigrationWorker.kt)
- [Manifest](src/main/AndroidManifest.xml) 中的 `UidtDownloadJobService`

### 测试

在仓库根目录运行，设备测试使用 Android 模拟器。JVM 测试不能替代实际 Provider 的读写、权限丢失和进程恢复验证。

```bash
./gradlew :download:runtime:verifyCrap :download:runtime:lintDebug
./gradlew :app:verifyDomainDependencies :app:connectedDebugAndroidTest
```

## English

`:download:runtime` owns transfers, Room queues, managed files, directory migration and recovery, and WorkManager/JobScheduler integration.

### Layout

- Main entry points: [GlobalDownloadManager](src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt) and [ManagedDownloadStorage](src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt)
- Download rules come from `:download:logic`
- Sources, networking, lyrics, and storage use `:platform`, `:network`, `:lyrics`, `:database`, `:local`
- The app installs host interfaces with `DownloadHosts.install(DownloadHostBindings(...))` in `core/integration/download` before starting downloads

### Final audio validation

Validation rules:

- Containers unsupported by platform parsers are not treated as damaged outright
- Bilibili's standalone FLAC-in-MP4 audio stream can be checked independently with the project's existing Media3 version
- The check after transfer and the check before publication use the same parser, so FLAC that the platform cannot open is not rejected by the first one
- Both plain and DASH fragmented MP4 are supported; for fragmented files the first fragment is parsed and the rest only have their box boundaries checked
- A fragmented file's duration comes only from `sidx`, which must cover every fragment and reference only fragments inside the file; without `sidx`, or with one that covers only part of the file, the duration is treated as unconfirmed
- The check requires an audio track, a measured duration, and at least one complete readable sample
- Parsing is limited in reads and memory allocation

Media3 fallback scope:

- Accepts audio-only MP4 only
- All sample entries and the FLAC configuration must pass the `fLaC` allowlist precheck
- Mixed containers with video or other codec entries are outside the fallback
- Platform parsing, trusted TagLib properties, and metadata-retriever validation run independently
- Media3 parses each track's codec configuration before emitting track output, so discarding non-audio output cannot bound those allocations

Resume and cancellation:

- Resuming a post-core operation restores task presentation from the durable attempt and progress checkpoint
- Cancellation waits for that operation's asset processing and non-cancellable writes before releasing cancellation state
- At startup, Android may allow listing a SAF directory but deny access to an individual `.npmeta.json` file. Background cleanup stops that pass and leaves the files in place
- The download index, the song catalog, and each track's metadata all carry lyrics. After reading, `SyncLyricTexts.share` makes them use the same text as playlists; whole-library passes that only need states and references drop the text with `withoutLyricContents`. When several callers need the index during a cold start, it is parsed once
- Cover repair requires a complete download library snapshot. If the snapshot is unavailable, the entire pass waits until the next recovery. Once the snapshot is available, a file access failure skips only the affected track

### Clear-downloads stages and invariants

The entry point is `requestAllDownloadTaskCancellation(purpose, forceConvergence)`. `purpose` is `TASK_PROGRESS` (clear the task list) or `FULL_LIBRARY_DELETE` (delete every downloaded song). `GlobalDownloadManager` only passes the call on; these classes under `manager/batch/` do the work:

| File | Responsibility |
| --- | --- |
| `clear/DownloadTaskClear.kt` | Entry point and main flow of clearing |
| `clear/DownloadTaskClearConvergence.kt` | Convergence loop of clearing |
| `GlobalDownloadManagerCancellation.kt` | Cancelling individual tasks, and their convergence |
| `GlobalDownloadManagerClear.kt` | Stage list of the background settlement, `cancelDownloadTasksInBackground`; the fast phase that stops execution hosts, audio downloads, and batch coroutines |
| `GlobalDownloadManagerClearArtifacts.kt` | Physical cleanup while holding the directory delete lease |
| `GlobalDownloadManagerClearFence.kt` | Fence activation and release, owner capture, bounded retries of Room cancellation records |
| `GlobalDownloadManagerClearRecovery.kt` | Background recovery scheduling and the hard deadline; full-library-delete recovery and catalog-free replay |
| `GlobalDownloadManagerClearProgress.kt` | Progress persistence and restore |

Persisted state:

- SharedPreferences `download_clear_fence_v1`: active, epoch, requested_at_ms, purpose, owner sets, owner_capture_complete, written synchronously with `commit()`
- SharedPreferences `download_clear_progress_v1`: clear banner progress
- `filesDir/downloaded_song_delete_intent_v1.json`: full-library-delete intent, used only by `FULL_LIBRARY_DELETE`
- Room: `CANCEL_REQUESTED` / `CANCELLED` operation states and the `CLEARING` flag on download batches

Stage order (`TASK_PROGRESS`):

1. A persisted fence already exists and `forceConvergence` is false: no new clear starts; background recovery is scheduled and the caller waits up to 2 seconds for the fence to be released
2. Take the in-memory admission gate, lock the task presentation, and create this round's epoch with `PersistentDownloadClearFenceStore.beginClear`
3. Activate the fence and write progress. A failed write is retried for up to 6 rounds. If it still fails and nothing durable was written, the request is abandoned and tasks are kept; otherwise the failed progress is kept for recovery
4. Mark Room batches `CLEARING` and schedule the hard deadline
5. Capture owners: Room operations whose `createdAtMs` is not later than requested_at_ms, plus staging recovery manifests, merged with batch owners, then written to the fence and marked complete. A failed read or write keeps the fence and hands off to background recovery. Once capture completes, the in-memory gate is released so other songs can start downloading; the owners stay blocked by the persisted fence
6. Fast phase (not `forceConvergence`): mark cancellations, write `CANCEL_REQUESTED` to Room (waiting at most 250 ms), and stop hosts asynchronously. If this finishes within 500 ms the call returns, and `scheduleDeferredTaskClearRecovery` re-enters with `forceConvergence = true` for the rest
7. Convergence loop, writing progress every round: record Room cancellations → invalidate request generations → stop hosts → finalize cancellations → `cancelDownloadTasksInBackground`. An unsettled round retries up to 6 times, 1 second apart; a Room call over 2 seconds or a Provider cleanup still running hands off to background recovery
8. Once settled, move to 3/4 and delete the cleared operations from Room
9. Persist batch terminal state → release the fence by epoch → clear persisted progress. 4/4 is published in memory only

Stages of `cancelDownloadTasksInBackground`:

1. Fence inactive: return settled immediately
2. Handle the previous Provider cleanup: acknowledge an earlier epoch that has finished; return `providerCleanupInFlight` if an earlier epoch is still running or this epoch's cleanup does not finish within 1.5 seconds
3. Mark cancellations that still belong to this round, then wait for audio downloads, batch coroutines, and asset processing to exit, up to 5 seconds each
4. `FULL_LIBRARY_DELETE` skips Provider cleanup; the full-library snapshot delete handles it
5. Start a Provider cleanup coroutine keyed by the fence epoch and wait up to 1.5 seconds; after a timeout the coroutine keeps running and keeps the directory lease
6. With the directory delete lease: release artifact leases, batch-delete pending audio and recovery metadata, remove orphans, rescan the directory, then delete working files. If a directory migration holds the lease, nothing is deleted and the residue is returned

Crash recovery:

- At startup, if a full-library-delete intent exists without a fence, the `FULL_LIBRARY_DELETE` fence is rebuilt first
- While the fence is active, the downloaded-song catalog is restored first. Full-library delete runs `scheduleDeferredFullLibraryDeleteRecovery`, which replays from a directory snapshot without the catalog; a task clear schedules the hard deadline, re-enters with `forceConvergence = true`, and schedules one background recovery
- Persisted owner sets bound the round: recovery neither recaptures owners nor resets requested_at_ms, and the banner progress is restored from `download_clear_progress_v1`
- Hard deadline: if the fence is still active 3 seconds after requested_at_ms, stopping old execution is escalated. Only owners are stopped when capture is complete, otherwise all execution; each epoch escalates once and the fence stays

Invariants:

- An old request must not clear a newer request's state: marking cancellations, releasing leases, and deleting working files all check `isCancellationCleanupStillCurrent`, which skips songs that registered a newer request generation; owner capture only takes operations created before the clear started
- The fence is released by epoch (`clearIfCurrent`): an older epoch gets `SUPERSEDED` and never releases a newer round's fence
- A `TASK_PROGRESS` fence cannot be released before owner capture is persisted
- Provider cleanup is deduplicated by fence epoch; a wait timeout only releases the caller and neither interrupts the cleanup nor releases the directory lease early
- Physical deletion happens only after all execution has exited and the directory delete lease is held
- Room timeouts and failed writes only keep the fence; they are never treated as success that continues deleting
- 4/4 is never persisted and is published only after the fence is actually released; the clear banner belongs to the `TASK_PROGRESS` fence, so a full-library-delete intent cannot keep it on screen

Before and after changing this flow, run `GlobalDownloadManagerClear*CharacterizationTest` and `FullLibraryDeleteFenceReleaseTest` in `manager/batch/`, and `cleanup/ManagedDownloadFullDeleteOwnershipTest`.

### Compatibility

These classes must keep compatible fully qualified names for persisted jobs and system entry points:

- [Background Workers](src/main/java/moe/ouom/neriplayer/core/download/execution/worker)
- [ManagedDownloadMigrationWorker](src/main/java/moe/ouom/neriplayer/core/download/storage/migration/ManagedDownloadMigrationWorker.kt)
- `UidtDownloadJobService` in the [Manifest](src/main/AndroidManifest.xml)

### Tests

Run from the repository root; device tests use an Android emulator. JVM tests do not replace actual Provider checks for I/O, permission loss, and process recovery.

```bash
./gradlew :download:runtime:verifyCrap :download:runtime:lintDebug
./gradlew :app:verifyDomainDependencies :app:connectedDebugAndroidTest
```
