package moe.ouom.neriplayer.data.heartbeat

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.heartbeat.evictionOf
import moe.ouom.neriplayer.data.model.heartbeat.toDislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.toSyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeMergePolicy

private const val TAG = "DislikedSong"
private val DislikedKey = stringPreferencesKey("disliked_v1")
private val DislikedKeyV2 = stringPreferencesKey("disliked_v2")
private val DislikedDeletionKey = stringPreferencesKey("disliked_deletions_v1")
private val DislikedDefaultSuppressKey = stringPreferencesKey("disliked_default_suppress")
private val DislikedDefaultBlockDaysKey = intPreferencesKey("disliked_default_block_days")
private val DislikedDefaultPermanentKey = booleanPreferencesKey("disliked_default_permanent")
private val DislikedDefaultSuppressEnabledKey = booleanPreferencesKey("disliked_default_suppress_enabled")

/** 全局默认抑制次数，与改造前的固定重试次数保持一致。 */
internal const val DEFAULT_SUPPRESS_COUNT = 2

/** 抑制次数可调范围，UI 滑杆与数据校验共用。 */
internal const val MIN_SUPPRESS_COUNT = 1
internal const val MAX_SUPPRESS_COUNT = 10

/** 日期拉黑可调范围（天）。 */
internal const val MIN_BLOCK_DAYS = 1
internal const val MAX_BLOCK_DAYS = 60

/** 一天的毫秒数；默认日期拉黑按天数换算成绝对截止时刻。 */
internal const val DAY_MS = 24L * 60L * 60L * 1000L

private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L

private val Context.dislikedSongDataStore by preferencesDataStore(
    name = "disliked_songs",
    corruptionHandler = ReplaceFileCorruptionHandler {
        NPLogger.e(TAG, "disliked song DataStore is corrupted", it)
        emptyPreferences()
    }
)

/**
 * 心动模式「不喜欢」名单。
 *
 * 为什么是本地数据而不是官方数据：网易云没有「给某首歌打不喜欢」的通用接口。
 * 实际探测到的两个相近接口语义都不对——`/api/v2/discovery/recommend/dislike`
 * 是「每日推荐不感兴趣」、`/api/radio/trash/add` 是「私人FM垃圾桶」，
 * 都不能表达「心动模式不要推这首」。所以名单只能自己存。
 *
 * 为什么用 DataStore 而不是 Room：名单量级只有几十到几百条，没有 SQL 查询需求；
 * 而 Room 加表要把数据库版本从 20 升到 21、登记迁移、导出 schema、补两套迁移测试，
 * 一旦漏登会让老用户升级后打不开数据库（见 `NeriUserDataDatabase` 的注释警告）。
 * 用 DataStore 存一个 JSON 数组是零迁移风险的做法，项目里的搜索历史也是这么做的。
 *
 * 键的生成**不在这里**：本类只存不透明字符串，由调用方统一用
 * `HeartbeatSongIdentity.identityKey(song)` 生成，保证「标记时」与「选歌时」算的是同一个键。
 * `modules/local` 不依赖 `playback/logic`（域依赖门禁），所以不能在这里引用评分器。
 */
class DislikedSongRepository(context: Context) {
    private val appContext = context.applicationContext

    /** 当前名单，供 UI 观察（用于把菜单项显示成「已标记」状态）。 */
    val dislikedKeysFlow: Flow<Set<String>> = appContext.dislikedSongDataStore.data
        .map { prefs -> decodeEntries(prefs).mapNotNullTo(mutableSetOf()) { it.key } }

    /**
     * 完整条目（含策略），供管理界面与选歌链路使用。
     *
     * 与 [dislikedKeysFlow] 的关系：后者是前者的键视图，保留给既有调用点，
     * 两者读的是同一份底层数据，不会出现状态分裂。
     */
    val entriesFlow: Flow<List<DislikeEntry>> = appContext.dislikedSongDataStore.data
        .map { prefs -> decodeEntries(prefs) }

    /**
     * 一次性快照，供选歌链路同步取用。
     *
     * 用 `first()` 只取第一帧而不是 `collect`：DataStore 的 data 是热流，
     * 持续收集会一直挂着不返回。
     */
    suspend fun snapshot(): Set<String> =
        appContext.dislikedSongDataStore.data
            .map { prefs -> decodeEntries(prefs).mapNotNullTo(mutableSetOf()) { it.key } }
            .first()

    /** 条目快照，语义同 [snapshot]，用于需要策略的调用方。 */
    suspend fun snapshotEntries(): List<DislikeEntry> =
        appContext.dislikedSongDataStore.data
            .map { prefs -> decodeEntries(prefs) }
            .first()

    /**
     * 写入或替换一条条目。
     *
     * 同键覆盖而不是追加：用户在详情面板改策略时要落到原条目上，
     * 追加会让同一首歌出现两条互相冲突的记录。
     *
     * 首次写入即把 v1 迁移结果落盘到 v2，之后 v1 不再被读取。
     */
    suspend fun upsert(entry: DislikeEntry) {
        val key = entry.key.trim()
        if (key.isEmpty()) return
        appContext.dislikedSongDataStore.edit { prefs ->
            val current = decodeEntries(prefs)
            val replaced = current.filterNot { existing ->
                existing.key == key && existing.kind == entry.kind
            }
            val next = trimDislikeEntries(replaced + entry.copy(key = key))
            prefs[DislikedKeyV2] = encodeDislikeEntries(next)
            // 迁移完成后清掉 v1，避免以后 v2 被清空时旧标记复活
            prefs.remove(DislikedKey)
        }
    }

    /**
     * 多选批量套用策略。
     *
     * 与单条详情面板同一套互斥规则：永久拉黑清空日期与次数上限；
     * 日期按天数换算成绝对截止时刻；日期未勾选时写 null 而不是保留旧值，
     * 否则「取消日期拉黑」在批量场景下会失效。
     */
    suspend fun applyPolicy(
        refs: Collection<Pair<String, DislikeKind>>,
        suppressCount: Int?,
        blockDays: Int?,
        permanent: Boolean,
    ) {
        if (refs.isEmpty()) return
        val targets = refs.toSet()
        val nowMs = System.currentTimeMillis()
        appContext.dislikedSongDataStore.edit { prefs ->
            val current = decodeEntries(prefs)
            val updated = current.map { entry ->
                if ((entry.key to entry.kind) !in targets) {
                    entry
                } else {
                    entry.copy(
                        suppressCount = if (permanent) null else suppressCount,
                        blockUntilMs = when {
                            permanent -> null
                            blockDays != null && blockDays > 0 -> nowMs + blockDays.toLong() * DAY_MS
                            else -> null
                        },
                        permanent = permanent,
                        updatedAtMs = nowMs,
                        exhaustedAtMs = if (permanent) null else entry.exhaustedAtMs,
                    )
                }
            }
            prefs[DislikedKeyV2] = encodeDislikeEntries(updated)
            prefs.remove(DislikedKey)
        }
    }

    /**
     * 按 (key, kind) 完整身份删除。
     *
     * 为什么不能只传 key：歌曲与歌手可能使用同一段文本作为 key，
     * 只按 key 匹配会同时删掉另一类型并写双份墓碑，同步后两边一起消失。
     * 参数形状与 [markSuppressUsedBatch] 保持一致。
     */
    suspend fun removeRefs(refs: Collection<Pair<String, DislikeKind>>) {
        if (refs.isEmpty()) return
        val targets = refs.toSet()
        val current = snapshotEntries()
        removeWithTombstones(current.filter { (it.key to it.kind) in targets })
    }

    /**
     * 批量移除，供管理界面的多选删除使用。
     *
     * 同时写删除墓碑：同步是合并而不是覆盖，光删本地条目，
     * 另一台设备的旧快照下次同步又会把它并回来。
     *
     * @deprecated 会同时删除同文本 key 的另一类型条目，新代码请用 [removeRefs]。
     */
    suspend fun remove(keys: Set<String>) {
        if (keys.isEmpty()) return
        val current = snapshotEntries()
        removeWithTombstones(current.filter { it.key in keys })
    }

    /**
     * 记录一次「抑制策略命中并放行」，用于把 [DislikeEntry.suppressUsed] 累加。
     *
     * 只影响抑制次数，不改动日期与永久拉黑：后两者由时间与用户操作决定。
     */
    suspend fun markSuppressUsed(key: String, kind: DislikeKind) {
        val nowMs = System.currentTimeMillis()
        val effectiveCount = defaultSuppressCount()
        appContext.dislikedSongDataStore.edit { prefs ->
            val current = decodeEntries(prefs)
            val target = current.firstOrNull { it.key == key && it.kind == kind } ?: return@edit
            val updated = incrementSuppressUsed(target, nowMs, effectiveCount)
            val next = current - target + updated
            prefs[DislikedKeyV2] = encodeDislikeEntries(next)
        }
    }

    /**
     * 写入一批删除墓碑并从名单里移除对应条目。
     *
     * 淘汰（超上限丢最旧）与自动清理（失效满宽限期）走的也是删除路径，
     * 它们与用户手动删除在同步层面必须一视同仁：**都必须写墓碑**。
     * 否则本机清理掉之后，另一台设备的快照在下次合并时会把条目原样并回来，
     * 用户会看到「明明清掉了又出现」——这是双设备场景最典型的复活 bug。
     */
    private suspend fun removeWithTombstones(entries: Collection<DislikeEntry>) {
        if (entries.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        val targets = entries.mapTo(HashSet<Pair<String, DislikeKind>>()) { it.key to it.kind }
        appContext.dislikedSongDataStore.edit { prefs ->
            val plan = removalPlanOf(decodeEntries(prefs), targets)
            prefs[DislikedKeyV2] = encodeDislikeEntries(plan.kept)
            prefs[DislikedDeletionKey] = encodeDislikeDeletions(
                SyncDislikeMergePolicy.mergeDeletions(
                    decodeDislikeDeletions(prefs[DislikedDeletionKey]),
                    tombstonesOf(plan.removed, nowMs),
                )
            )
            prefs.remove(DislikedKey)
        }
    }

    /**
     * B3：批量选歌路径一次性累加多条抑制使用次数。
     *
     * 单事务完成，避免循环里逐条 suspend 写盘：批量拒绝可能命中十几条，
     * 逐条写要开十几次 DataStore 事务，还会让 UI 观察到中间态。
     */
    suspend fun markSuppressUsedBatch(keys: Set<Pair<String, DislikeKind>>) {
        if (keys.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        val effectiveCount = defaultSuppressCount()
        appContext.dislikedSongDataStore.edit { prefs ->
            val current = decodeEntries(prefs)
            val updated = current.map { entry ->
                if ((entry.key to entry.kind) !in keys) entry
                else incrementSuppressUsed(entry, nowMs, effectiveCount)
            }
            prefs[DislikedKeyV2] = encodeDislikeEntries(updated)
        }
    }

    /** 全局默认抑制次数；未设置时取 [DEFAULT_SUPPRESS_COUNT]。 */
    suspend fun defaultSuppressCount(): Int =
        appContext.dislikedSongDataStore.data
            .map { prefs -> prefs[DislikedDefaultSuppressKey]?.toIntOrNull() ?: DEFAULT_SUPPRESS_COUNT }
            .first()

    /** 设置全局默认抑制次数，超出范围时钳制到合法区间。 */
    suspend fun setDefaultSuppressCount(count: Int) {
        val clamped = count.coerceIn(MIN_SUPPRESS_COUNT, MAX_SUPPRESS_COUNT)
        appContext.dislikedSongDataStore.edit { prefs ->
            prefs[DislikedDefaultSuppressKey] = clamped.toString()
        }
    }

    /**
     * 全局默认日期拉黑天数；0 表示新标记条目不默认带日期拉黑。
     *
     * 与「默认抑制次数」「默认永久拉黑」一起构成默认策略模板：
     * 新标记的条目按模板初始化，用户不必逐条进去设日期。
     */
    suspend fun defaultBlockDays(): Int =
        appContext.dislikedSongDataStore.data
            .map { prefs -> prefs[DislikedDefaultBlockDaysKey] ?: 0 }
            .first()

    /** 设置全局默认日期拉黑天数，钳制到 0..[MAX_BLOCK_DAYS]；0 表示不启用。 */
    suspend fun setDefaultBlockDays(days: Int) {
        val clamped = days.coerceIn(0, MAX_BLOCK_DAYS)
        appContext.dislikedSongDataStore.edit { prefs ->
            prefs[DislikedDefaultBlockDaysKey] = clamped
        }
    }

    /** 全局默认模板里是否启用「抑制次数」这一行；默认启用。 */
    suspend fun defaultSuppressEnabled(): Boolean =
        appContext.dislikedSongDataStore.data
            .map { prefs -> prefs[DislikedDefaultSuppressEnabledKey] ?: true }
            .first()

    /** 设置全局默认模板的「抑制次数」开关。 */
    suspend fun setDefaultSuppressEnabled(enabled: Boolean) {
        appContext.dislikedSongDataStore.edit { prefs ->
            prefs[DislikedDefaultSuppressEnabledKey] = enabled
        }
    }

    /** 全局默认永久拉黑；为真时新标记条目直接永久拉黑，日期与次数不再生效。 */
    suspend fun defaultPermanent(): Boolean =
        appContext.dislikedSongDataStore.data
            .map { prefs -> prefs[DislikedDefaultPermanentKey] ?: false }
            .first()

    /** 设置全局默认永久拉黑。 */
    suspend fun setDefaultPermanent(enabled: Boolean) {
        appContext.dislikedSongDataStore.edit { prefs ->
            prefs[DislikedDefaultPermanentKey] = enabled
        }
    }

    /**
     * 同步快照：把本地名单转成同步协议形态，并带上待传播的删除墓碑。
     *
     * 墓碑存在本地同一个 DataStore 里而不是单独一个：两者永远一起读一起写，
     * 分两个文件反而要处理「条目写成功、墓碑写失败」的半成品状态。
     */
    suspend fun syncSnapshot(): HeartbeatDislikeSyncSnapshot {
        val prefs = appContext.dislikedSongDataStore.data.first()
        val entries = decodeEntries(prefs).map { it.toSyncDislikeEntry() }
        val deletions = decodeDislikeDeletions(prefs[DislikedDeletionKey])
        return HeartbeatDislikeSyncSnapshot(entries = entries, deletions = deletions)
    }

    /**
     * 把合并后的远端名单落回本地。
     *
     * B2：必须在 edit{} 事务内读当前 prefs 再合并——事务外捕获的快照可能在
     * 写入前被用户在详情面板改过策略，整份覆盖会把这些编辑悄悄冲掉。
     * 合并规则按 key+kind：updatedAtMs 新者胜、suppressUsed 取大；
     * 删除按墓碑处理，只在墓碑时间晚于条目修改时间时移除，绝不整份替换。
     */
    suspend fun applySyncedEntries(
        entries: List<DislikeEntry>,
        deletions: List<SyncDislikeDeletion>,
    ) {
        appContext.dislikedSongDataStore.edit { prefs ->
            val local = decodeEntries(prefs).map { it.toSyncDislikeEntry() }
            val localDeletions = decodeDislikeDeletions(prefs[DislikedDeletionKey])
            val mergedDeletions = SyncDislikeMergePolicy.mergeDeletions(localDeletions, deletions)
            val mergedEntries = SyncDislikeMergePolicy.mergeEntries(
                local = local,
                // 远端条目转成协议形态再合并，保留双方各自的 suppressUsed
                remote = entries.map { it.toSyncDislikeEntry() },
                deletions = mergedDeletions,
            )
            prefs[DislikedKeyV2] = encodeDislikeEntries(
                trimDislikeEntries(mergedEntries.map { it.toDislikeEntry() })
            )
            prefs[DislikedDeletionKey] = encodeDislikeDeletions(mergedDeletions)
            prefs.remove(DislikedKey)
        }
    }

    /** 读取并统一迁移：优先 v2，缺失或损坏时回退 v1。 */
    private fun decodeEntries(prefs: androidx.datastore.preferences.core.Preferences): List<DislikeEntry> =
        decodeDislikeEntries(rawV2 = prefs[DislikedKeyV2], rawV1 = prefs[DislikedKey])

    /**
     * 切换一首歌的标记状态，返回切换后是否处于「不喜欢」。
     *
     * 做成 toggle 而不是分开的 add/remove：UI 只有一个菜单项，
     * 两次点击之间名单可能被别处改过，用一次性读-改-写更不容易出现状态打架。
     *
     * 写入 v2 结构；[disliked] 默认不启用抑制策略，由全局默认值接管，
     * 与改造前的重试次数口径一致。
     */
    suspend fun toggle(identityKey: String): Boolean = toggle(identityKey, DislikeKind.SONG)

    /** 带类型的切换，供「不喜欢这位歌手」入口使用。 */
    suspend fun toggle(identityKey: String, kind: DislikeKind): Boolean {
        val key = identityKey.trim()
        if (key.isEmpty()) return false
        val current = snapshotEntries()
        val existing = current.firstOrNull { it.key == key && it.kind == kind }
        if (existing != null) {
            removeWithTombstones(listOf(existing))
            return false
        }
        // 超上限时淘汰最旧的，而不是丢弃新条目：把新标记追加到末尾后，
        // trimDislikeEntries 按标记时间保留最新的，刚点的这首一定会留下。
        val nowMs = System.currentTimeMillis()
        // A1：DislikeEviction 声明顺序是 (kept, evicted)，写反会让超上限时
        // 刚标记的歌被当成淘汰项写墓碑，旧条目反而留下。
        // 新条目继承全局默认策略模板。四种组合分别映射到 DislikeEntry 的分支：
        // - 只抑制：suppressCount=null、无日期 → isBlockingAt 走 else 支，按全局默认次数
        // - 只日期：suppressCount=null、有日期 → 走「仅日期」支，次数不参与
        // - 抑制+日期：两者都要生效，必须把次数写成显式值，否则会落进「仅日期」支
        // - 永久：permanent=true，另两项清空
        val defaultDays = defaultBlockDays()
        val defaultPermanent = defaultPermanent()
        val suppressEnabledInTemplate = defaultSuppressEnabled()
        val explicitSuppressCount = if (suppressEnabledInTemplate && defaultDays > 0) {
            // 两项同时启用时写显式次数，让判定走「与」分支
            defaultSuppressCount()
        } else {
            null
        }
        val inheritedBlockUntilMs = if (defaultPermanent || defaultDays <= 0) {
            null
        } else {
            nowMs + defaultDays.toLong() * DAY_MS
        }
        val (kept, evicted) = evictionOf(current + DislikeEntry(
            key = key,
            kind = kind,
            suppressCount = explicitSuppressCount,
            blockUntilMs = inheritedBlockUntilMs,
            permanent = defaultPermanent,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        ))
        appContext.dislikedSongDataStore.edit { prefs ->
            prefs[DislikedKeyV2] = encodeDislikeEntries(kept)
            prefs[DislikedDeletionKey] = encodeDislikeDeletions(
                SyncDislikeMergePolicy.mergeDeletions(
                    decodeDislikeDeletions(prefs[DislikedDeletionKey]),
                    // 被淘汰的旧条目同样要留墓碑：否则另一台设备的旧快照
                    // 下次合并会把它并回来，又挤掉刚标记的新条目
                    evicted.map {
                        SyncDislikeDeletion(key = it.key, kind = it.kind.name, deletedAt = nowMs)
                    },
                )
            )
            prefs.remove(DislikedKey)
        }
        return true
    }

    /**
     * 清空整份名单。
     *
     * 保留在代码里是为了兼容旧调用点；新界面不再提供「一键清空」入口，
     * 清空必须走多选 + 二次确认。
     *
     * 每条被清掉的条目都补一个墓碑：不补的话，另一台设备下次同步
     * 会把整份名单又推回来，用户会以为清空没生效。
     */
    suspend fun clear() {
        removeWithTombstones(snapshotEntries())
    }
}

/**
 * 名单上限：歌曲与歌手分别计量。
 *
 * 取这两个数而不是无上限：整份名单以单个 JSON 存在 DataStore 里，每次读取都要
 * 全量解码，写入要整块覆盖；条数越多，解码开销与写放大都越明显。
 *
 * 歌手上限远小于歌曲：一条歌手条目会连带屏蔽该歌手的全部作品，
 * 实际使用中很少需要比歌曲更多的歌手配额。
 */
internal const val MAX_SONG_ENTRIES = 1000
internal const val MAX_ARTIST_ENTRIES = 200

/**
 * 迁移兼容用：旧代码里的统一上限名字。
 *
 * 保留常量名是为了让既有测试与调用点零改动，取值等同歌曲上限。
 */
internal const val DEFAULT_DISLIKED_LIMIT = MAX_SONG_ENTRIES

/** 同步快照：条目与删除墓碑成对取，保证两者出自同一次读取。 */
data class HeartbeatDislikeSyncSnapshot(
    val entries: List<SyncDislikeEntry> = emptyList(),
    val deletions: List<SyncDislikeDeletion> = emptyList(),
)

/**
 * 一次按身份删除的计算结果。
 *
 * 与 [DislikeEviction] 的 kept/evicted 形状保持一致：调用方拿 [kept] 落盘、
 * 拿 [removed] 写墓碑，两个动作不会各算一遍而出现分歧。
 */
internal data class DislikeRemovalPlan(
    val kept: List<DislikeEntry>,
    val removed: List<DislikeEntry>,
)

internal fun decodeDislikedKeys(raw: String?): Set<String> {
    if (raw.isNullOrBlank()) return emptySet()
    return runCatching {
        dislikeJsonShared.decodeFromString<List<String>>(raw)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .take(DEFAULT_DISLIKED_LIMIT)
            .toSet()
    }.getOrElse { error ->
        NPLogger.w(TAG, "decode disliked keys failed: ${error.message}")
        emptySet()
    }
}

/**
 * 解码删除墓碑。
 *
 * 损坏时返回空列表而不是抛异常：墓碑丢失只会让个别已删条目在极端情况下复活，
 * 而抛异常会让整次同步失败，代价更大。
 */
internal fun decodeDislikeDeletions(raw: String?): List<SyncDislikeDeletion> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        dislikeJsonShared.decodeFromString<List<SyncDislikeDeletion>>(raw)
            .filter { it.key.isNotBlank() }
    }.getOrElse { error ->
        NPLogger.w(TAG, "decode dislike deletions failed: ${error.message}")
        emptyList()
    }
}

/** 编码删除墓碑；墓碑本身也做一次合并去重，避免同一 key 堆多条。 */
internal fun encodeDislikeDeletions(deletions: List<SyncDislikeDeletion>): String =
    dislikeJsonShared.encodeToString(SyncDislikeMergePolicy.mergeDeletions(deletions, emptyList()))

/**
 * A3：累加抑制次数后的失效时刻。
 *
 * 次数判定统一走 effectiveSuppressCount：null 条目跟随全局默认。
 * 已有失效时刻保持原值，避免后续写回把宽限期起点推后。
 */
internal fun exhaustedAtAfterUse(
    entry: DislikeEntry,
    used: Int,
    nowMs: Long,
    defaultSuppressCount: Int,
): Long? {
    entry.exhaustedAtMs?.let { return it }
    val limit = entry.effectiveSuppressCount(defaultSuppressCount) ?: return null
    return nowMs.takeIf { used >= limit }
}

/** B3：批量累加时对单条的计算，供纯逻辑测试直接验证。 */
internal fun incrementSuppressUsed(
    entry: DislikeEntry,
    nowMs: Long,
    defaultSuppressCount: Int,
): DislikeEntry {
    val used = entry.suppressUsed + 1
    return entry.copy(
        suppressUsed = used,
        exhaustedAtMs = exhaustedAtAfterUse(entry, used, nowMs, defaultSuppressCount),
    )
}

/**
 * 计算按 (key, kind) 精确删除后的留存与移除清单。
 *
 * 为什么把筛选从 DataStore 事务里抽出来：删除的判定必须能单独测试。
 * 同文本 key 的歌曲与歌手是两类条目，只按 key 过滤会把另一类一起删掉，
 * 还会写出一条本不该存在的墓碑，同步后两台设备一起消失。
 *
 * 用 `partition` 一次遍历同时得到两侧结果，避免「算留存」与「算墓碑」
 * 各写一遍过滤条件，日后改了一处漏了另一处。
 */
internal fun removalPlanOf(
    current: List<DislikeEntry>,
    targets: Set<Pair<String, DislikeKind>>,
): DislikeRemovalPlan {
    val (kept, removed) = current.partition { (it.key to it.kind) !in targets }
    return DislikeRemovalPlan(kept = kept, removed = removed)
}

/**
 * 把被移除的条目转成删除墓碑。
 *
 * 墓碑必须与被删条目一一对应：多写会把没删的类型也从对端抹掉，
 * 少写会让真正删掉的条目在下次同步时复活。抽成函数是为了让
 * 「删了什么」与「写了哪些墓碑」共用同一份输入，不会各算一遍。
 */
internal fun tombstonesOf(
    entries: Collection<DislikeEntry>,
    deletedAtMs: Long,
): List<SyncDislikeDeletion> = entries.map {
    SyncDislikeDeletion(key = it.key, kind = it.kind.name, deletedAt = deletedAtMs)
}
