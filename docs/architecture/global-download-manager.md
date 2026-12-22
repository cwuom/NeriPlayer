[English](./global-download-manager_EN.md) | [中文](./global-download-manager.md)

# GlobalDownloadManager 与它的 owner

`GlobalDownloadManager` 是下载运行时的门面，提供下载、取消、恢复和目录操作，以及供界面订阅的状态流。它创建共享的协程作用域、状态 owner 和职责类。公开的下载请求、移动数据中断请求和元数据同步结果定义在同包的顶层文件中。

## owner 一览

以下状态类位于 `manager/state/`。

| 门面上的引用 | 类型 | 职责 |
| --- | --- | --- |
| `startupRecoveryState` | `DownloadStartupRecoveryState` | 启动恢复就绪、互斥槽位、开机看门狗、进程内调度和收尾快照 |
| `batchPresentations` | `DownloadBatchPresentationRegistry` | 批次展示、持久批次身份和批量任务 |
| `downloadClear` | `DownloadClearState` | 清空下载的展示、收敛结果和 Provider 清理任务 |
| `downloadCancellation` | `DownloadCancellationState` | 取消标记、operation 身份快照、收敛任务和替代请求 |
| `networkPolicy` | `DownloadNetworkPolicyState` | 流量确认与移动数据中断、Wi‑Fi 策略代次及授权 |
| `executionState` | `DownloadExecutionState` | 歌曲执行锁、元数据处理并发、artifact lease 和手动重试优先级 |
| `progressCheckpoints` | `DownloadProgressCheckpointState` | 进度绑定、最新进度和检查点写入队列 |
| `downloadedSongCatalog` | `DownloadedSongCatalogState` | 已下载目录与索引、发布锁、版本和旧版试听标记 |
| `catalogPersistence` | `DownloadCatalogPersistenceState` | 目录增量落盘、延迟对账和快速索引写入 |
| `catalogRefresh` | `DownloadCatalogRefreshState` | 目录刷新状态、后续刷新请求和扫描序号 |
| `downloadedSongDeletes` | `DownloadedSongDeleteState` | 下载删除会话、可见性、失败提示和进度 |
| `downloadedPlayback` | `DownloadedPlaybackRequestState` | 播放请求代次和当前解析任务 |
| `terminalTemporaryWriteCleanup` | `TerminalTemporaryWriteCleanupState` | 未完成临时写入的合并清理调度 |
| owner 内部 | `SingleFlightFlag` | 保证同一恢复或清理入口只有一次在途执行 |

## 职责类

| 类型 | 职责 |
| --- | --- |
| `DownloadAdmission` | 清空栅栏下的准入票据、存储变更等待队列、启动 artifact 恢复和 Wi‑Fi 策略校验 |
| `DownloadBatchPresentation`、`DownloadBatchMemberPersistence` | 批次身份、预检、成员进度和终态，以及 Room 中的成员状态 |
| `DownloadBatchRequests`、`DownloadCancellationRecovery` | 请求代次、恢复命中收尾、取消快照及新请求与旧 operation 的隔离 |
| `DownloadScheduling`、`DownloadRuntime` | 执行泵、启动看门狗和收尾快照，以及歌曲锁、取消等待、快速索引与乐观目录发布 |
| `DownloadCatalogPublication`、`DeleteRecoveryCatalog` | 目录发布、落盘、对账和删除恢复后的可见性 |
| `DownloadProgressController`、`DownloadProgressProjection` | 接收传输进度、写入与恢复检查点，并向任务列表合并同一 attempt 的进度 |
| `DownloadClearProgress`、`DownloadNetworkPolicyPause` | 清空进度的持久化与恢复，以及受 Wi‑Fi 策略约束的任务暂停与唤醒 |
| `LegacyPreviewClips`、`DownloadRecoveryLease` | 旧版试听识别，以及 artifact 接管与 operation lease 的事务写入 |
| `DownloadClearCoordinator`、`DownloadClearFence`、`DownloadClearArtifacts`、`DownloadClearRecovery` | 停止执行、收敛清空、管理栅栏和临时产物，以及恢复中断的任务清空和全库删除 |
| `DownloadCatalogDeletion`、`DownloadCatalogDeleteFiles`、`DownloadDeleteWaitingTasks` | 管理删除会话和进度，核验并删除物理引用，持久化等待清理的下载 |
| `DownloadCatalogScan`、`DownloadCatalogMetadata`、`DownloadCatalogPlayback`、`DownloadCatalogArtifacts` | 刷新目录和快速索引，同步元数据，解析播放引用，管理 artifact 租约 |
| `DownloadCoreCommit`、`DownloadCorePublicationRecovery`、`DownloadFinalization` | 提交音频和持久记录，恢复待发布的 core 音频，受目录租约保护的完成回调 |
| `DownloadEnrichment`、`DownloadFinalizedPublication`、`DownloadCommitArtifacts` | 补齐封面和歌词，校验并发布成品，清理临时写入和取消残留 |
| `DownloadBatchStartup`、`BatchDownloadStartupGate`、`DownloadBatchPreparation`、`DownloadBatchArtifactPreparation` | 批次准入与启动、已存在音频预检、成员准备和 artifact 复用 |
| `DownloadBatchRecovery`、`DownloadBatchHostScheduling`、`DownloadBatchFinalizationLookup` | 恢复批次成员和执行调度，定位可完成提交的音频 |
| `DownloadTaskCancellation`、`DownloadTaskClear`、`DownloadTaskClearConvergence` | 单曲取消、清空准入与流程，以及持久清空的重试和收敛 |
| `DownloadStartup`、`DownloadStartupStateRestore`、`DownloadRecoveryTriggers`、`DownloadRecoveryCandidates` | 注册启动观察者，恢复批次与进度，响应存储、网络和并行数变化 |
| `DownloadArtifactRecovery`、`DownloadPendingRecovery`、`DownloadMigrationRecovery` | 恢复未确认的音频产物、待恢复请求和迁移前的旧目录状态 |
| `DownloadPostCoreRecovery`、`DownloadPostCoreOperationRecovery`、`DownloadInvalidCoreRecovery`、`DownloadCoreAudioLookup` | 查找已提交的 core 音频，继续资产补齐或重新排队传输 |
| `DownloadNetworkPolicy`、`DownloadInteraction` | 持久 Wi‑Fi 约束、移动网络确认、暂停和恢复 |
| `DownloadUserRequests`、`DownloadTransferAdmission`、`DownloadExecution` | 单曲请求、传输准入和宿主执行入口 |
| `FavoriteAutoDownload`、`AutomaticDownloadQueue` | 监听新加入「我喜欢的音乐」的歌曲，写入只走 Wi‑Fi 的持久队列 |
| `DownloadOperationPreparation`、`DownloadTransferPreparation`、`DownloadConfirmedTransfer`、`DownloadOperationSettlement` | 准备和执行单曲传输，更新 operation 与任务的结果 |
| `DownloadExistingAudio`、`DownloadOptimisticCatalogEntry` | 校验已有音频和目录命中，生成用于即时展示的目录条目 |
| `DownloadTaskInteraction`、`DownloadTaskPresentationUpdates` | 恢复界面中的下载任务并更新任务状态、进度与批次展示 |

## 约定

- 门面创建并共享状态 owner。新增行为通过构造参数接收 owner，并沿用 owner 的锁、作用域和 Flow 实例。
- `GlobalDownloadManagerCatalogWiring` 组装目录、提交和清理职责类，`GlobalDownloadManagerRuntimeWiring` 组装批次、执行和恢复职责类。两处共用 `AudioDownloadManagerCollaboratorsWiring.kt` 提供的音频 owner，播放协调器在首次使用时初始化。执行宿主 Worker 通过 `AudioDownloadManagerExecutionHostPort` 暂停被取消的 operation，下载运行时的其他文件不直接读取 `AudioDownloadManager` 的内部成员。
- 目录删除、播放和元数据职责分别位于 `manager/catalog/delete/`、`playback/` 和 `metadata/`。扫描与元数据发布共用目录状态。
- 有构造依赖环时，职责类通过小接口调用另一侧，实现在对应的 `GlobalDownloadManager*Port.kt` 中。运行时通过这些接口处理批次恢复回收传输租约、批次准备延后网络策略受限的任务，以及网络策略、恢复触发与网络唤醒处理之间的回调。
- `GlobalDownloadManager` 的扩展均已迁移。公开入口由门面委托给职责类或内部顶层函数，无状态规则使用顶层函数，状态通过 owner 的方法读写。
- 保持目录发布、Room 事务、下载取消和清空栅栏的操作次序。清空流程的阶段见 [下载执行 README](../../modules/download/runtime/README.md)。
