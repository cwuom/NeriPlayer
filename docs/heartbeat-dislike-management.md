# 心动模式「不喜欢」名单管理 / Heartbeat dislike list

> 对应 issue：[#868](https://github.com/cwuom/NeriPlayer/issues/868)
> 本文说明名单的数据契约、判定规则、计次时机、失效清理、同步与备份的边界，改动这条链路前请先对照。

## 一、范围

心动模式的「不喜欢」名单从「歌曲 key 列表」升级为带处理方式的条目，并提供管理页、同步与备份。

- 条目分歌曲 `SONG` 与歌手 `ARTIST` 两类，身份是 `(key, kind)`。
- 处理方式：永久屏蔽；或暂时屏蔽，按跳过次数（1–10）、按天数（1–90）二选一或同时开启。两项都开时，任意一项到期就恢复推荐。
- 默认行为与改造前一致：**新标记和旧版本迁移来的条目都是永久屏蔽**。用户可以在管理页改「新标记的默认处理」。
- 名单上限：歌曲 1000、歌手 200，各自按标记时间淘汰最旧的。

## 二、数据契约

| 字段 | 含义 | 说明 |
| --- | --- | --- |
| `key` | 身份文本 | 歌曲为 `HeartbeatSongIdentity.identityKey()`（如 `netease:186016`）；歌手见第四节 |
| `kind` | `SONG` / `ARTIST` | 与 `key` 一起构成身份 |
| `permanent` | 永久屏蔽 | 与次数、天数互斥 |
| `suppressCount` | 跳过次数上限 | null 表示不按次数 |
| `suppressUsed` | 已跳过次数 | 达到上限后第一次放行时记为上限 + 1，表示已经提示过 |
| `blockUntilMs` | 屏蔽到期时刻 | 绝对时间戳 |
| `createdAtMs` | 标记时刻 | 排序与淘汰用；迁移条目是很小的序号，界面显示为「在旧版本中标记」 |
| `updatedAtMs` | 处理方式最后修改时刻 | 同步合并时决定谁胜；计次不刷新它 |
| `title` / `subtitle` | 名称、歌手 | 标记时写入，会同步；旧条目进管理页时按歌曲 id 补拉 |
| `coverUrl` | 封面 | 只存本地，不同步 |
| `exhaustedAtMs` | 次数用尽的时刻 | 只存本地，用于失效满 2 天后自动清理 |

存储（DataStore `disliked_songs`）：`disliked_v2` 存条目，`disliked_deletions_v1` 存删除墓碑，`disliked_default_policy_v1` 存默认处理方式。每次写 v2 都同步把「仍在屏蔽的歌曲 key」写进 `disliked_v1`，降级回旧版本时名单仍然有效。

降级期间旧版本只读取 `disliked_v1` 的前 500 首。再次升级后，`reconcileLegacyDislikes()` 根据镜像写入时间还原旧版能看到的歌曲，只对其中被移除且仍生效的歌曲写墓碑。旧版新增的歌曲补成永久条目。镜像缺失或无法解析时以 v2 为准。

## 三、判定规则

`DislikeEntry.isBlockingAt(nowMs)` 与 `playback/logic` 的 `DislikeBlockingRule.isBlockingAt(nowMs)` 必须同口径：

```
permanent                      → 屏蔽
有次数且有天数                  → 已跳过 < 上限 且 now < 到期
只有次数                        → 已跳过 < 上限
只有天数                        → now < 到期
三项都没有                      → 屏蔽（按永久处理，与旧版本一致）
```

## 四、歌手身份

`playback-queue` 域只允许引用 `SongItem`，所以歌手键由 `SongItem.dislikeArtistKeys()` 给出：

- 有网易云歌手 id：`netease-artist:<id>`；同时给出 `artist:<小写名字>`。
- 没有 id 的老数据：把 `artist` 按 `/` 拆开，每位给 `artist:<小写名字>`。
- 为兼容 PR 时期的数据，最后再带上旧的组合键 `artistIdentityKey()`。

候选歌任意一位歌手命中即算命中。播放页「不喜欢这位歌手」对合唱曲弹出选择框，逐位标记，不会因为拉黑一位而连带另一位的全部作品。

## 五、计次时机（只走批量补货）

生产链路只调用 `selectBatch`。为了「一次补货只算一次跳过，被丢弃的预取不算」：

1. `OfficialHeartbeatSource.selectBatch` 只做判定，不写盘：被按次数屏蔽的条目记入 rejected，次数刚用尽、尚未提示过的条目记入 released，作为 pending 按锚点歌曲暂存。
2. `PlaybackHeartbeat.applyHeartbeatBatch` 在会话、锚点、一起听三道检查都通过后调用 `onBatchAccepted`；被丢弃的结果不会调用。
3. `onBatchAccepted` 一次事务写回：rejected 的已跳过次数 +1，用尽时记下 `exhaustedAtMs`；released 中真正进了队列的歌把次数记为上限 + 1，并弹出「已跳过 N 次，这次照常推荐」提示。

永久、只按天数的条目不计次。rejected 和 released 都带判定时的修订号，补货途中用户改了处理方式，旧结果不会算到新规则头上。因名单过滤而得到的空批次带 `filteredByDislikes` 标记，不计入官方来源的熔断。整页候选都被过滤时继续向后翻页（仍受 `MAX_BATCH_ROUNDS` 限制）。

## 六、失效与清理

- 失效 = 不再屏蔽。管理页把条目分为互不重叠的四组：永久 / 计次 / 限时 / 已失效；同时设了次数和天数的归入计次。
- 自动清理：失效满 2 天（`DISLIKE_PURGE_GRACE_MS`），进入管理页时由 `purgeExpired()` 清理并写墓碑。
- 修改处理方式会开启新的修订：已跳过次数归零、`exhaustedAtMs` 清空、`updatedAtMs` 刷新。

## 七、删除与墓碑

以下删除路径都写墓碑，缺一条就会出现「同步后复活」：

1. 多选「移出名单」、详情「移出名单」、播放页取消标记
2. `clear()`
3. 超上限淘汰（本机标记时、同步合并时都按同一规则淘汰并写墓碑）
4. 失效满 2 天自动清理

## 八、同步

- `SyncData` 追加 proto 编号 20 `dislikeEntries`、21 `dislikeDeletions`；`SyncDislikeEntry` 末尾追加 `title`、`subtitle`。归档 schema 不升，与 #719 新增同步字段的做法一致：旧客户端会忽略这两段并在回写时丢掉它们，新客户端从本地名单补回。
- `SyncDislikeMergePolicy.mergeSections` 是唯一合并入口，云端合并与本地落地共用：
  - 墓碑按 `(key, kind)` 取最晚；条目修改时间早于墓碑则丢弃。
  - 同身份取修改时间最新者，平局按确定性全序决胜，`merge(a, b)` 与 `merge(b, a)` 结果相同。
  - `suppressUsed` 只在**同一修订且处理方式相同**的副本之间取最大值，重新标记或修改处理方式后不会继承旧次数。
  - 超出名单容量的条目会被淘汰并写入墓碑。合并结果优先保留两端当前条目需要的墓碑，必要时从 2000 条临时扩展到最多 2400 条。各端应用删除后，本地仍最多保留 2000 条。
- 本地名单变更和备份恢复落盘后，按 GitHub 和 WebDAV 的自动同步设置调度任务。仅修改默认模板和应用远端合并结果不会重复触发同步。
- 本地落地时保留本机的 `coverUrl`，同一修订的 `exhaustedAtMs` 也保留。

## 九、备份

- `BackupData` 追加 `dislikeEntries` / `dislikeDeletions`，版本号保持 2.3；旧客户端靠跳过未知字段兼容。
- 读取阶段逐条解析，丢弃 null、非对象、空 key、非法类型的记录，导入时不会在部分落盘后才报错。
- 导入是合并，走与同步相同的 `applySyncedEntries`；导入结果里会列出名单条目数。

## 十、界面

- 入口：设置 → 播放 → 心动模式卡片里的「不喜欢名单」，右侧显示条目数。
- 管理页直接铺进设置详情页的 `LazyColumn`，每一行是独立的 lazy item，没有嵌套滚动。
- 概览卡：歌曲 / 歌手分段切换、正在屏蔽的数量、状态分布条；图例同时是状态筛选开关；最下面是「新标记的默认处理」。
- 详情、默认处理、批量修改三个面板共用同一个编辑器；详情需要点「保存」才落盘，避免误触重置已跳过次数。
- 配色和控件跟随界面风格，集中在 `DislikeStatus.colors()`：Material 从当前配色（含动态取色）取 error / primary / tertiary 三组，用 M3 分段按钮和筛选芯片；Clean 用固定的红、靛、橙和自绘的滑动分段控件。
- 长按进入多选，底部浮出操作条；返回键先退出多选。
- 打开管理页时补拉缺名字或封面的网易云歌曲信息，每批 50 首，一批失败就停，离开页面即取消。

## 十一、验证

- 单元测试：判定规则、模板、迁移、编解码、合并确定性与修订计次、淘汰墓碑、线缆兼容、计次时机（被丢弃的预取不计次、放行提示只出现一次）、翻页、备份脏数据、管理页的分组统计与排序。
- 质量门禁：`function_length`、`domain_dependency_budget`、`god_objects`、`maintainability_score`，以及各模块 `verifyCrap`。
