# 心动模式「不喜欢」名单管理 / Heartbeat dislike list

> 状态：与 `feat/heartbeat-dislike-management` 分支实现同步（2026-12-08）
> 对应 issue：[#868](https://github.com/cwuom/NeriPlayer/issues/868)
> 本文说明名单的数据契约、策略判定、失效清理、同步与导出的边界，供后续维护者与 AI agent 改动该链路前对照。

## 一、范围 / Scope

心动模式（网易云每日推荐）的「不喜欢」名单从「纯歌曲 key 列表」升级为「带策略的结构化条目」，并增加管理界面、同步与备份导出。

- 条目类型：歌曲 `SONG` 与歌手 `ARTIST` 两类，使用 `(key, kind)` 组合身份。
- 每类条目支持三种策略的组合：抑制次数（1~10）、日期拉黑（1~60 日）、永久拉黑。
- 抑制次数与日期拉黑可共存，二者命中其一即解除拦截；永久拉黑与二者互斥。
- 名单上限两类独立裁剪：歌曲 1000、歌手 200，按 `createdAtMs` 淘汰最旧。

## 二、数据契约 / Data contract

| 字段 | 含义 | 说明 |
| --- | --- | --- |
| `key` | 条目身份文本 | 歌曲为 `netease:<id>`，歌手为 `artistIdentityKey()` 的结果 |
| `kind` | `SONG` / `ARTIST` | 与 `key` 共同构成唯一身份 |
| `suppressCount` | 抑制次数上限 | null 表示跟随全局默认 |
| `suppressUsed` | 已用次数 | 每次被拦截并放行后累加 |
| `blockUntilMs` | 日期拉黑到期时刻 | 绝对时间戳，不做日期字符串换算 |
| `permanent` | 永久拉黑 | 与抑制次数、日期拉黑互斥 |
| `createdAtMs` | 标记时刻 | 超上限淘汰时按它取最旧 |
| `updatedAtMs` | 策略修改时刻 | 同步合并时用它判定策略字段谁胜 |
| `exhaustedAtMs` | 失效时刻 | 仅在本地记录，用于失效满 N 天后自动清理；**不同步** |

存储键：`disliked_v2` 存放条目，`disliked_deletions_v1` 存放删除墓碑；`disliked_v1` 在首次读取时无损迁移为 v2 结构。

边界约定：

- `updatedAtMs` 只裁决策略字段；`suppressUsed` 独立取两侧较大值，二者不互相覆盖。
- `exhaustedAtMs` 各设备本地计算，不进同步载荷，避免时钟差导致的互相覆盖。
- 时钟回拨会让已失效条目暂时复活（仍受墓碑保护不被同步复活），前调会让正常条目提前失效。该取舍已知：名单条目量小，最坏结果是多看几次推荐或多等两天清理。

## 三、策略判定 / Matching

策略判定下沉为纯函数，选歌链路与 UI 共用同一实现，避免两处口径不一致。

- `DislikeEntry.isBlockingAt(nowMs, defaultSuppressCount)` 是唯一判定出口。
- `effectiveSuppressCount` 统一「条目自身次数或全局默认」的选择，不允许调用点各自判空。
- 匹配顺序：先按 `(key, kind)` 精确取条目，再判 `isBlockingAt`。
- 抑制次数用尽后条目自动失效并放行，放行路径仍记录一次 `suppressUsed`。

## 四、失效与清理 / Expiry and purge

失效判定（任一满足即失效，永久拉黑永不失效）：

```
失效 = !permanent && (
          suppressUsed >= effectiveSuppressCount
          或 blockUntilMs != null && nowMs >= blockUntilMs
       )
```

- 分类五项：`全部`（不含失效）/ `永久` / `抑制` / `日期` / `失效`。
- 手动清理：失效页内多选 → 移出名单 → 二次确认，不提供一键清空。
- 自动清理：条目失效满 2 天，每次进入二级页触发清理。

## 五、删除与墓碑 / Deletions

以下全部删除路径都必须写墓碑，缺一条即产生「同步后复活」缺陷：

1. 多选「移出名单」
2. 详情面板「移出名单」与播放页取消标记（toggle 取消分支）
3. `clear()` 清空
4. 超上限淘汰最旧（`toggle` 落盘时一并写墓碑）
5. 失效满 2 天自动清理

删除按 `(key, kind)` 精确匹配。只按 `key` 匹配会把「同文本的另一类型条目」一并删除并写双份墓碑，同步后两台设备一起消失。

## 六、同步 / Sync

- `SyncData` 追加 proto 编号 20 `dislikeEntries` 与 21 `dislikeDeletions`；编号 1~19 不动，老版本读到 20/21 忽略，新版本读到缺失取默认空列表。
- 合并策略：
  - 只在一边存在则并入。
  - 同 `(key, kind)` 策略不同时 `updatedAtMs` 较新者胜。
  - 墓碑晚于条目 `updatedAtMs` 则删除，不复活。
  - `suppressUsed` 取较大值。
  - 合并前先按墓碑剔除旧版本，再取较新者；顺序颠倒会把已删除条目的 `suppressUsed` 合并到重新标记的新条目上，导致新策略立刻耗尽。
- 同步读取名单快照失败必须中止本轮同步。把异常吞成「空名单」会让本轮同步的本地状态不完整，且出问题无从排查。

## 七、备份导出 / Backup

- `BackupData` 追加 `dislikeEntries` / `dislikeDeletions`；版本号保持 2.3 不升，老客户端靠未知字段跳过兼容。
- 导入语义是合并而非整份覆盖：本地有、备份没有的条目保留。
- 仅含名单而无歌单的备份也可导入。
- 两个集合计入备份读取的内存预算，避免超大备份耗尽堆。

## 八、UI 组成 / UI composition

- 入口：设置 → 播放设置页底部心动说明卡改为可点击行，进入二级页。
- 行布局复用 `PlaylistModernSongRow` 结构；搜索复用 `SearchTextMatcher.filterAndRank`，排序复用 `LocalPlaylistSortPolicy`。
- 二级页内层列表运行在外层设置页的 `LazyColumn` 中，必须给高度上限（`heightIn`），否则会拿到无限高约束而测量崩溃。
- 名单页存活期间每分钟重算一次失效状态，日期到期能即时反映。
- 搜索框状态由 ViewModel 持有，返回页面不残留上次查询。

## 九、验证 / Verification

- 单元测试覆盖：条目策略与迁移、编码解码、匹配策略、合并策略（含墓碑与计数污染）、线缆兼容（新写老读 / 老写新读）、备份字段往返与导入合并、删除按 `(key, kind)` 精确匹配。
- 质量门禁：`function_length`、`domain_dependency_budget`、`god_objects`、`module_graph`、`reflection_budget`、`maintainability_score`。
- 行数红线处理一律通过抽独立函数/组件/数据项，不允许压缩既有代码写法。

## 十、已知待办 / Known follow-ups

以下内容不属于本分支当前实现范围，后续单独提交：

- 条目元信息（歌名 / 歌手 / 封面）按普通歌单的本地缓存机制补齐，复用 `PlatformPlaylistCacheRoomStore` 与批量 `getSongDetail`，不自造同步字段。
- 全局默认策略从单值改为三行策略模板。
- 多选批量更改策略。
