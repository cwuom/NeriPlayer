package moe.ouom.neriplayer.kmp.library

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.heartbeat.DislikeDisplay
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.data.model.heartbeat.purgeExpiredEntries
import moe.ouom.neriplayer.data.model.heartbeat.toDislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.toSyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeMergePolicy
import moe.ouom.neriplayer.data.model.sync.evictionDeletion
import moe.ouom.neriplayer.data.model.sync.partitionDislikeEntries
import moe.ouom.neriplayer.data.model.sync.pruneDislikeDeletions
import moe.ouom.neriplayer.kmp.library.DislikeRules.ArtistMark
import moe.ouom.neriplayer.kmp.library.DislikeRules.Companion.artistKey
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.Subscription

/** 多久之后恢复推荐。次数和天数都写了时，任意一项到了就恢复；0 表示不看这一项 */
data class DislikeRule(val isPermanent: Boolean, val skips: Int, val days: Int)

/** 不喜欢名单里的一项 */
data class Dislike(
    val key: String,
    val isArtist: Boolean,
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val rule: DislikeRule,
    /** 已经替用户跳过几次 */
    val skipped: Int,
    /** 0 表示不按天数恢复 */
    val blockedUntilMs: Long,
    val markedAtMs: Long,
    val isBlocking: Boolean
) {
    val id: String get() = refOf(key, if (isArtist) DislikeKind.ARTIST else DislikeKind.SONG)
}

/** 屏蔽次数用完、这次又放回来的那首，界面提示一次 */
data class DislikeRelease(val song: Song, val skipped: Int, val artist: String?)

private fun refOf(key: String, kind: DislikeKind) = "${kind.name}|$key"

/** 不想再听到的歌和歌手。规则和同步格式与安卓是同一份代码 */
class Dislikes internal constructor(private val context: LibraryContext, private val scope: CoroutineScope) {
    private val current = MutableStateFlow(DislikeRules(emptyList()))
    internal val rules: StateFlow<DislikeRules> = current.asStateFlow()
    private val releases = MutableStateFlow<List<DislikeRelease>>(emptyList())

    fun observe(onChange: (List<Dislike>) -> Unit): Subscription = Subscription(scope.launch {
        rules.collect { list -> onChange(list.entries.sortedByDescending { it.createdAtMs }.map { it.shown(context.now()) }) }
    })

    /** 屏蔽次数用完、刚放回来的歌，界面提示后调用 [consumeReleases] */
    fun observeReleases(onChange: (List<DislikeRelease>) -> Unit): Subscription = Subscription(scope.launch { releases.collect { onChange(it) } })

    fun consumeReleases() {
        releases.value = emptyList()
    }

    /** 返回标记之后是不是不喜欢 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun toggle(song: Song): Boolean = guarded {
        val display = ShownLabels.original(song).run { DislikeDisplay(title, artist, coverUrl) }
        toggle(song.key, DislikeKind.SONG, display)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun toggle(artist: ArtistRef, coverUrl: String?): Boolean = guarded {
        toggle(artistKey(artist), DislikeKind.ARTIST, DislikeDisplay(artist.name, null, coverUrl))
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun toggleArtist(artist: ArtistRef, song: Song): Boolean = guarded {
        val mark = ArtistMark(artist, song.platform)
        val display = DislikeDisplay(artist.name, null, song.coverUrl.takeIf { song.artists.size == 1 })
        toggle(mark.key, DislikeKind.ARTIST, display, mark::matches)
    }

    fun isArtistMarked(artist: ArtistRef, song: Song): Boolean =
        rules.value.entries.any(ArtistMark(artist, song.platform)::matches)

    fun isMarked(song: Song): Boolean = rules.value.entries.any { it.kind == DislikeKind.SONG && it.key == song.key }

    fun isMarked(artist: ArtistRef): Boolean = rules.value.entries.any { it.kind == DislikeKind.ARTIST && it.key == artistKey(artist) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun remove(ids: List<String>) = guarded {
        change { book, now ->
            val (removed, kept) = book.entries.partition { it.ref in ids }
            book.copy(entries = kept, deletions = book.deletions + removed.map { it.tombstone(now) })
        }
    }

    /** 改了规则，已经跳过的次数从头算 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun apply(rule: DislikeRule, ids: List<String>) = guarded {
        val policy = rule.toTemplate()
        change { book, now ->
            book.copy(entries = book.entries.map { entry ->
                if (entry.ref !in ids) entry
                else policy.applyTo(entry, now).copy(updatedAtMs = revisionAfter(now, entry.effectiveUpdatedAtMs()))
            })
        }
    }

    /** 以后新标记的默认处理方式，只在这台设备上有效 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun defaultRule(): DislikeRule = guarded { context.database.use { template() }.toRule() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setDefaultRule(rule: DislikeRule) = guarded {
        context.database.transaction { setValue(KEY_RULE, LenientJson.encodeToString(DislikePolicyTemplate.serializer(), rule.toTemplate())) }
    }

    private suspend fun toggle(
        key: String, kind: DislikeKind, display: DislikeDisplay,
        matches: (DislikeEntry) -> Boolean = { it.kind == kind && it.key == key }
    ): Boolean {
        var added = false
        change { book, now ->
            val (removed, kept) = book.entries.partition(matches)
            if (removed.isNotEmpty()) {
                added = false
                return@change book.copy(entries = kept, deletions = book.deletions + removed.map { it.tombstone(now) })
            }
            added = true
            val deletedAt = book.deletions.filter { it.key == key && it.kind == kind.name }.maxOfOrNull { it.deletedAt }
            val entry = template().newEntry(key, kind, now, display)
            // 刚取消又标记时，新的标记要晚于那条删除记录，否则同步后又没了
            book.copy(entries = kept + entry.copy(updatedAtMs = deletedAt?.let { revisionAfter(now, it) } ?: now))
        }
        return added
    }

    private suspend fun change(edit: Database.Session.(DislikeBook, Long) -> DislikeBook) {
        val changed = context.edit {
            val book = dislikeBook()
            val next = edit(book, context.now())
            if (next == book) null else next.trimmed().also(::saveDislikeBook)
        }
        changed?.let { current.value = DislikeRules(it.entries) }
    }

    // region 启动、同步和筛歌

    /** 失效超过两天的顺便清掉 */
    internal suspend fun load() {
        val now = context.now()
        val book = context.database.use { dislikeBook() }
        val kept = purgeExpiredEntries(book.entries.map { it.withExhaustionTime(now) }, now)
        if (kept.size == book.entries.size) {
            current.value = DislikeRules(book.entries)
            return
        }
        change { fresh, time ->
            val stamped = fresh.entries.map { it.withExhaustionTime(time) }
            val left = purgeExpiredEntries(stamped, time)
            fresh.copy(entries = left, deletions = fresh.deletions + (stamped - left.toSet()).map { it.tombstone(time) })
        }
    }

    /** 筛一批歌，每首都按那一刻的名单筛，取歌要等网络，等的时候名单可能变。结果真的用上了才算数，见 [Screening.accept] */
    internal fun screen(rulesNow: () -> DislikeRules = rules::value, now: () -> Long = context.now): Screening = Screening(rulesNow, now)

    internal inner class Screening(private val rulesNow: () -> DislikeRules, private val now: () -> Long) {
        private val rejected = HashSet<DislikeEntryRevision>()
        private val released = HashMap<String, DislikeEntryRevision>()

        fun allows(song: Song): Boolean {
            val matching = rulesNow().matching(song)
            val time = now()
            val blocking = matching.firstOrNull { it.isBlockingAt(time) }
            if (blocking != null) {
                if (!blocking.permanent && blocking.suppressCount != null) rejected += blocking.revision
                return false
            }
            matching.firstOrNull { it.countExhausted && !it.releaseAnnounced }?.let { released[song.key] = it.revision }
            return true
        }

        /** 这次拦下的条目里，[counted] 已经有的不再算跳过，没有的记进去 */
        fun countOnce(counted: MutableSet<DislikeEntryRevision>) {
            rejected.removeAll { !counted.add(it) }
        }

        /** 记下这一批跳过了谁，[songs] 是真正用上的。屏蔽次数用完、这次放回来的歌提示一次 */
        suspend fun accept(songs: List<Song>) {
            val back = songs.mapNotNull { song -> released[song.key]?.let { it to song } }.distinctBy { it.first }.toMap()
            if (rejected.isEmpty() && back.isEmpty()) return
            val notices = ArrayList<DislikeRelease>()
            change { book, time ->
                notices.clear()
                book.copy(entries = book.entries.map { entry ->
                    val count = entry.suppressCount ?: return@map entry
                    val song = back[entry.revision]
                    when {
                        entry.revision in rejected && !entry.countExhausted ->
                            entry.copy(suppressUsed = entry.suppressUsed + 1).withExhaustionTime(time)
                        song != null && entry.suppressUsed == count -> {
                            notices += DislikeRelease(song, count, entry.title.takeIf { entry.kind == DislikeKind.ARTIST })
                            entry.copy(suppressUsed = count + 1).withExhaustionTime(time)
                        }
                        else -> entry
                    }
                })
            }
            if (notices.isNotEmpty()) releases.update { it + notices }
        }
    }

    // endregion

    private fun Database.Session.template(): DislikePolicyTemplate = value(KEY_RULE)
        ?.let { runCatching { LenientJson.decodeFromString(DislikePolicyTemplate.serializer(), it) }.getOrNull() }?.normalized()
        ?: DislikePolicyTemplate.DEFAULT

    private fun DislikeRule.toTemplate() =
        DislikePolicyTemplate(isPermanent, skips.takeIf { it > 0 }, days.takeIf { it > 0 }).normalized()

    private fun DislikePolicyTemplate.toRule() = DislikeRule(permanent, suppressCount ?: 0, blockDays ?: 0)

    private fun DislikeEntry.shown(now: Long) = Dislike(
        key = key,
        isArtist = kind == DislikeKind.ARTIST,
        title = title.orEmpty(),
        subtitle = subtitle.orEmpty(),
        coverUrl = coverUrl,
        rule = DislikePolicyTemplate.fromEntry(this, now).toRule(),
        skipped = skippedCount,
        blockedUntilMs = blockUntilMs ?: 0L,
        markedAtMs = createdAtMs,
        isBlocking = isBlockingAt(now)
    )

    private companion object {
        const val KEY_RULE = "dislike_rule"
    }
}

/** 名单和删除记录存成一份，条数有上限，整份读写就够快 */
@Serializable
internal data class DislikeBook(
    val entries: List<DislikeEntry> = emptyList(),
    @Serializable(DeletionListSerializer::class) val deletions: List<SyncDislikeDeletion> = emptyList()
) {
    /** 超过上限时丢掉最早标记的，并留下删除记录 */
    fun trimmed(): DislikeBook {
        val (kept, evicted) = partitionDislikeEntries(entries, { it.kind.name }, { it.createdAtMs }, { it.key })
        val all = deletions + evicted.map { it.toSyncDislikeEntry().evictionDeletion() }
        return DislikeBook(kept, pruneDislikeDeletions(all, kept.map { it.toSyncDislikeEntry() }))
    }

    /** 只添上这里没有的。已经在名单里的照现在的规则，不能被备份里限时的换掉 */
    fun adding(saved: List<SyncDislikeEntry>, removed: List<SyncDislikeDeletion>, now: Long): DislikeBook {
        val own = entries.mapTo(HashSet()) { it.key to it.kind.name }
        return merging(saved.filter { it.key to it.kind !in own }, removed.filter { it.key to it.kind !in own }, now)
    }

    /** 别的设备的改动并进来；封面和失效时刻是本机的，要留着 */
    fun merging(remote: List<SyncDislikeEntry>, removed: List<SyncDislikeDeletion>, now: Long): DislikeBook {
        val merged = SyncDislikeMergePolicy.mergeSections(entries.map { it.toSyncDislikeEntry() }, remote, deletions, removed)
        val own = entries.associateBy { it.ref }
        return DislikeBook(
            entries = merged.entries.map { synced ->
                val entry = synced.toDislikeEntry()
                val local = own[entry.ref]
                entry.copy(exhaustedAtMs = local?.takeIf { it.revision == entry.revision }?.exhaustedAtMs, coverUrl = local?.coverUrl)
                    .withExhaustionTime(now)
            },
            deletions = merged.deletions
        ).trimmed()
    }
}

private object DeletionListSerializer : KSerializer<List<SyncDislikeDeletion>>
    by kotlinx.serialization.builtins.ListSerializer(SyncDislikeDeletion.serializer())

internal fun Database.Session.dislikeBook(): DislikeBook =
    value(KEY_BOOK)?.let { runCatching { LenientJson.decodeFromString(DislikeBook.serializer(), it) }.getOrNull() } ?: DislikeBook()

internal fun Database.Session.saveDislikeBook(book: DislikeBook) =
    setValue(KEY_BOOK, LenientJson.encodeToString(DislikeBook.serializer(), book))

private const val KEY_BOOK = "dislikes"

private val DislikeEntry.ref: String get() = refOf(key, kind)

private fun DislikeEntry.withExhaustionTime(now: Long): DislikeEntry =
    if (countExhausted && exhaustedAtMs == null) copy(exhaustedAtMs = now) else this

/** 时钟被调慢过也要保证后改的更新 */
private fun revisionAfter(now: Long, previous: Long): Long = maxOf(now, previous + 1)

private fun DislikeEntry.tombstone(now: Long) = SyncDislikeDeletion(key, kind.name, revisionAfter(now, effectiveUpdatedAtMs()))
