package moe.ouom.neriplayer.kmp.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import moe.ouom.neriplayer.core.mod.source.SavedSource
import moe.ouom.neriplayer.core.mod.source.toFavorite
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackCounterShard
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistUsageDeletion
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistUsageStat
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.normalizedSyncCausalTokens
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.merge.stats.SyncPlaybackCounterArithmetic.add
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.policy.isLocalMediaUri
import moe.ouom.neriplayer.kmp.mod.modTarget
import moe.ouom.neriplayer.kmp.mod.ref
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId

/** 最近打开过的一张歌单。[ref] 指向平台页面，本地歌单只有 [playlistId] */
data class RecentCollection(
    val ref: CollectionRef?,
    val playlistId: Long,
    val title: String,
    val coverUrl: String?,
    val trackCount: Int,
    val openedAt: Long
)

internal class SavedCollection(val ref: CollectionRef, val savedAt: Long)

/** 收藏的平台歌单、专辑和歌手，以及最近打开过什么 */
internal class CollectionStore(private val context: LibraryContext) {
    private val database get() = context.database

    /** 取消收藏时拿掉的歌，没过多久又收藏回来就还给它。撤销靠的也是这个。只有收藏已经取消时才算数 */
    private val dropped = mutableMapOf<Pair<String, Long>, Dropped>()

    private class Dropped(val time: Long, val songs: List<SyncSong>)

    /** 收藏里也可能有 iOS 不认得的类型，这些不列出来但仍参与同步 */
    suspend fun saved(): List<CollectionRef> = kept().map { it.ref }

    /** 几十张收藏带着歌和歌词有十几兆，而曲库一有变动界面就会来问一遍，所以记着 */
    suspend fun kept(): List<SavedCollection> = database.use {
        forgetDropped()
        remembered(SAVED) {
            query("SELECT payload FROM saved_collections WHERE is_deleted = 0 ORDER BY sort_order DESC, id") {
                Heading.serializer().unpack(it.getBlob(0))?.let { row -> row.full().toRef()?.let { ref -> SavedCollection(ref, row.addedTime) } }
            }.filterNotNull()
        }
    }

    /** 列出收藏只要这几项，歌曲那一大块不解开 */
    @Serializable
    private class Heading(
        @ProtoNumber(1) val id: Long = 0L,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val coverUrl: String? = null,
        @ProtoNumber(4) val trackCount: Int = 0,
        @ProtoNumber(5) val source: String = "",
        @ProtoNumber(7) val addedTime: Long = 0L,
        @ProtoNumber(11) val browseId: String? = null,
        @ProtoNumber(12) val playlistId: String? = null,
        @ProtoNumber(13) val subtitle: String? = null
    ) {
        fun full() = SyncFavoritePlaylist(
            id = id, name = name, coverUrl = coverUrl, trackCount = trackCount, source = source, addedTime = addedTime,
            browseId = browseId, playlistId = playlistId, subtitle = subtitle
        )
    }

    suspend fun isSaved(ref: CollectionRef): Boolean {
        val place = ref.place() ?: return false
        return database.use { row(place) }?.isDeleted == false
    }

    /** 收藏时一起记下的歌。在安卓上或者由模组收藏的才有 */
    suspend fun songs(ref: CollectionRef): List<Song> {
        val place = ref.place() ?: return emptyList()
        return database.use { row(place) }?.songs.orEmpty().map(SongMapping::toSong)
    }

    /** [songs] 为空时原来记着的那些不动，刚取消的也找得回来 */
    suspend fun setSaved(ref: CollectionRef, saved: Boolean, songs: List<Song>? = null) = setSaved(listOf(ref), saved, songs = songs)

    /** 一起写，要么全成，要么一张也不动。[order] 是写完以后的顺序，见 [reorder] */
    suspend fun setSaved(refs: List<CollectionRef>, saved: Boolean, order: List<String> = emptyList(), songs: List<Song>? = null) {
        val places = refs.mapNotNull { ref -> ref.place()?.let { ref to it } }
        if (places.isEmpty()) return
        context.edit {
            for ((ref, place) in places) write(ref, place, saved, songs, isReturning = order.isNotEmpty())
            if (order.isNotEmpty()) arrange(order)
        }
        // 已经还回去的不用再占着内存。等的时候可能又取消了，那就还要留着
        if (saved) database.use { for ((_, place) in places) if (row(place)?.isDeleted == false) dropped.remove(place.source to place.id) }
    }

    /** 几十张带着歌词有十几兆，早就不会再撤销的不留着 */
    private fun forgetDropped() {
        val time = context.now()
        dropped.entries.removeAll { time - it.value.time > DROPPED_TTL_MS }
    }

    /** [isReturning] 是撤销取消，还排在原来的地方；平时收藏排到最前 */
    private fun Database.Session.write(ref: CollectionRef, place: Place, saved: Boolean, songs: List<Song>?, isReturning: Boolean) {
        val spot = place.source to place.id
        val old = row(place)
        if (!saved && (old == null || old.isDeleted)) return
        val time = context.now()
        // 用过也不拿掉：这一次可能没写成，再试时还要用
        val before = if (saved && (old == null || old.isDeleted)) dropped[spot]?.songs else null
        if (!saved && old != null) {
            forgetDropped()
            dropped[spot] = Dropped(time, old.songs)
        }
        put(
            if (saved) (old ?: SyncFavoritePlaylist(id = place.id, source = place.source, addedTime = time)).copy(
                name = ref.title, coverUrl = ref.coverUrl?.takeIf { it.startsWith("http") } ?: old?.coverUrl,
                trackCount = ref.trackCount.takeIf { it > 0 } ?: old?.trackCount ?: 0, browseId = place.browseId ?: old?.browseId,
                playlistId = place.playlist ?: old?.playlistId, subtitle = ref.subtitle.ifBlank { old?.subtitle }, sortOrder = old?.sortOrder?.takeIf { isReturning } ?: time, modifiedAt = time, isDeleted = false,
                songs = songs?.mapNotNull(SongMapping::toSync) ?: old?.songs.orEmpty().ifEmpty { before.orEmpty() }
            )
            // 删掉的也要留一条记录，同步时别的设备才知道是删了
            else old!!.copy(songs = emptyList(), trackCount = 0, modifiedAt = time, isDeleted = true)
        )
    }

    /** [keys] 是 [CollectionRef.key]，按新顺序从上到下 */
    suspend fun reorder(keys: List<String>) = context.edit { arrange(keys) }

    private fun Database.Session.arrange(keys: List<String>) {
        val rows = query("SELECT payload FROM saved_collections WHERE is_deleted = 0 ORDER BY sort_order DESC, id") { SyncFavoritePlaylist.serializer().unpack(it.getBlob(0)) }
            .filterNotNull().associateBy { it.toRef()?.key }
        val time = context.now()
        val ordered = keys.mapNotNull(rows::get)
        val listed = keys.toSet()
        // 已经是这个顺序就不写。写了会比别的设备刚取消的还新，同步时又把它们收藏回来
        if (ordered == rows.filterKeys { it in listed }.values.toList()) return
        ordered.forEachIndexed { index, item -> put(item.copy(sortOrder = time + ordered.size - index, modifiedAt = time)) }
    }

    private fun Database.Session.row(place: Place): SyncFavoritePlaylist? =
        queryOne("SELECT payload FROM saved_collections WHERE source = ? AND id = ?", place.source, place.id) { it.getBlob(0) }
            ?.let { SyncFavoritePlaylist.serializer().unpack(it) }

    private fun Database.Session.put(item: SyncFavoritePlaylist) = putSavedCollections(listOf(item))

    // region 最近打开

    /** 首页的“继续播放” */
    suspend fun recent(limit: Int): List<RecentCollection> = database.use {
        val playlists = query("SELECT id, name FROM playlists") { it.getLong(0) to it.getText(1) }.toMap()
        syncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer())
            .sortedWith(compareByDescending<SyncPlaylistUsageStat> { it.lastOpenedAt }.thenByDescending { it.openCount }.thenBy { it.id })
            .mapNotNull { usage ->
                val local = usage.source == LOCAL
                // 歌单已经删掉就不该再出现
                if (local && usage.id != Database.LOCAL_FILES_ID && usage.id !in playlists) return@mapNotNull null
                val ref = if (local) null else usage.toRef() ?: return@mapNotNull null
                RecentCollection(ref, if (local) usage.id else 0L, playlists[usage.id].takeIf { local } ?: usage.name, usage.coverUrl, usage.trackCount, usage.lastOpenedAt)
            }.take(limit)
    }

    suspend fun recordOpen(ref: CollectionRef) {
        // 模组平台的和安卓一样，不进“继续播放”
        if (ref.platform == Platform.MOD) return
        val place = ref.place() ?: return
        record(place, ref.title, ref.coverUrl, ref.trackCount, ref.subtitle)
    }

    suspend fun recordOpen(playlist: LocalPlaylist) =
        record(Place(LOCAL, playlist.id), playlist.name, playlist.coverUrl, playlist.songCount, "")

    private suspend fun record(place: Place, name: String, cover: String?, trackCount: Int, subtitle: String) {
        // 空歌单没有可以接着放的内容
        if (trackCount <= 0) return
        context.log {
            val key = place.usageKey
            val time = context.now()
            val device = syncDeviceId()
            val barrier = syncRow(SyncRowKind.USAGE_DELETION, key, SyncPlaylistUsageDeletion.serializer())?.deletionTokens.orEmpty()
            val old = syncRow(SyncRowKind.USAGE, key, SyncPlaylistUsageStat.serializer())
                ?: SyncPlaylistUsageStat(playlistKey = key, source = place.source, id = place.id, subtype = place.subtype, firstOpenedAt = time)
            val mine = old.counterShards.firstOrNull { it.deviceId == device && it.epochStartedAt == 0L } ?: SyncPlaybackCounterShard(device, firstPlayedAt = time)
            val usage = old.copy(
                name = name, coverUrl = cover?.takeIf { it.startsWith("http") } ?: old.coverUrl, trackCount = trackCount,
                subtitle = subtitle.ifBlank { old.subtitle }, browseId = place.browseId ?: old.browseId,
                playlistId = place.playlist ?: old.playlistId, mid = place.mid.takeIf { it > 0 } ?: old.mid,
                lastOpenedAt = maxOf(old.lastOpenedAt, time), openCount = add(old.openCount, 1),
                counterShards = old.counterShards.filterNot { it === mine } + mine.copy(playCount = add(mine.playCount, 1), lastPlayedAt = time),
                // 从首页移除过又重新打开，要表明已经知道那次移除，否则合并时会再被删掉
                observedDeletionTokens = (old.observedDeletionTokens + barrier).normalizedSyncCausalTokens()
            )
            putSyncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer(), listOf(usage), SyncPlaylistUsageStat::playlistKey)
        }
    }

    suspend fun forgetRecent(item: RecentCollection) {
        val key = (item.ref?.place() ?: Place(LOCAL, item.playlistId)).usageKey
        context.edit {
            val token: List<SyncCausalToken> = nextMembershipTokens(1)
            val old = syncRow(SyncRowKind.USAGE_DELETION, key, SyncPlaylistUsageDeletion.serializer()) ?: SyncPlaylistUsageDeletion(key)
            val deletion = old.copy(deletionTokens = (old.deletionTokens + token).normalizedSyncCausalTokens(), deletedAt = context.now())
            putSyncRows(SyncRowKind.USAGE_DELETION, SyncPlaylistUsageDeletion.serializer(), listOf(deletion), SyncPlaylistUsageDeletion::playlistKey)
            removeSyncRows(SyncRowKind.USAGE, listOf(key))
        }
    }

    // endregion

    /** 安卓怎么称呼这类歌单，以及它在那边的编号 */
    private class Place(
        val source: String, val id: Long, val subtype: String? = null, val mid: Long = 0, private val page: String? = null, val playlist: String? = null
    ) {
        val browseId: String? get() = page ?: subtype?.let { "$BILI_REFERENCE$it/0/$mid" }
        val usageKey: String get() = listOfNotNull(source, id.toString(), subtype).joinToString(":")
    }

    private fun CollectionRef.place(): Place? {
        // YouTube 的编号是文字，安卓用它的摘要当数字编号
        if (platform == Platform.YOUTUBE) return when (kind) {
            CollectionKind.ARTIST -> Place(YOUTUBE_ARTIST, stableYouTubeMusicId(id), page = id)
            CollectionKind.PLAYLIST, CollectionKind.ALBUM ->
                Place(YOUTUBE, stableYouTubeMusicId(ownerId.ifBlank { id }), page = id, playlist = ownerId.ifBlank { null })
            else -> null
        }
        // 模组的编号也不一定是数字，来源和编号的写法和安卓用同一份
        modTarget()?.toFavorite()?.let { return Place(it.source, it.id, page = it.browseId) }
        val number = id.toLongOrNull() ?: return null
        return when (platform) {
            Platform.NETEASE -> when (kind) {
                CollectionKind.PLAYLIST, CollectionKind.CHART -> Place(NETEASE, number)
                CollectionKind.ALBUM -> Place(NETEASE_ALBUM, number)
                CollectionKind.ARTIST -> Place(NETEASE_ARTIST, number)
                else -> null
            }
            Platform.BILIBILI -> if (kind == CollectionKind.ARTIST) Place(BILI_ARTIST, number) else biliSubtype()?.let { Place(BILIBILI, number, it, ownerId.toLongOrNull() ?: 0L) }
            else -> null
        }
    }

    private fun CollectionRef.biliSubtype(): String? = when (kind) {
        // 自己建的收藏夹不用记主人
        CollectionKind.FAVORITE_FOLDER -> if (ownerId.isEmpty()) "CREATED_FAVORITE" else "COLLECTED_FAVORITE"
        CollectionKind.SEASON -> "COLLECTION"
        CollectionKind.SERIES -> "SERIES"
        CollectionKind.WATCH_LATER -> "WATCH_LATER"
        else -> null
    }

    private fun SyncFavoritePlaylist.toRef(): CollectionRef? {
        SavedSource.of(source)?.let { saved -> return browseId?.let { ModTarget(saved.modId, saved.kind, it, name, subtitle.orEmpty(), coverUrl, trackCount.takeIf { it > 0 }).ref() } }
        val parts = browseId?.removePrefix(BILI_REFERENCE)?.split('/').orEmpty()
        return (youtubePage(source, browseId, playlistId) ?: reference(source, id, parts.firstOrNull(), parts.getOrNull(2).orEmpty()))
            ?.copy(title = name, subtitle = subtitle.orEmpty(), coverUrl = coverUrl, trackCount = trackCount)
    }

    private fun SyncPlaylistUsageStat.toRef(): CollectionRef? =
        (youtubePage(source, browseId, playlistId) ?: reference(source, id, subtype, mid.toString()))
            ?.copy(title = name, subtitle = subtitle.orEmpty(), coverUrl = coverUrl, trackCount = trackCount)

    private fun youtubePage(source: String, browseId: String?, playlistId: String?): CollectionRef? {
        val list = playlistId.orEmpty()
        val page = browseId?.ifBlank { null } ?: list.ifBlank { null }?.let { YouTubeCatalog.PLAYLIST_PREFIX + it } ?: return null
        return when (source) {
            YOUTUBE_ARTIST -> CollectionRef(Platform.YOUTUBE, CollectionKind.ARTIST, page, "")
            YOUTUBE -> CollectionRef(Platform.YOUTUBE, if (page.startsWith(YOUTUBE_ALBUM)) CollectionKind.ALBUM else CollectionKind.PLAYLIST, page, "", ownerId = list)
            else -> null
        }
    }

    private fun reference(source: String, id: Long, subtype: String?, owner: String): CollectionRef? = when (source) {
        NETEASE -> CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, id.toString(), "")
        NETEASE_ALBUM -> CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, id.toString(), "")
        NETEASE_ARTIST -> CollectionRef(Platform.NETEASE, CollectionKind.ARTIST, id.toString(), "")
        BILI_ARTIST -> CollectionRef(Platform.BILIBILI, CollectionKind.ARTIST, id.toString(), "")
        BILIBILI -> when (subtype) {
            null, "CREATED_FAVORITE" -> CollectionRef(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, id.toString(), "")
            "COLLECTED_FAVORITE" -> CollectionRef(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, id.toString(), "", ownerId = owner)
            "COLLECTION" -> CollectionRef(Platform.BILIBILI, CollectionKind.SEASON, id.toString(), "", ownerId = owner)
            "SERIES" -> CollectionRef(Platform.BILIBILI, CollectionKind.SERIES, id.toString(), "", ownerId = owner)
            "WATCH_LATER" -> CollectionRef(Platform.BILIBILI, CollectionKind.WATCH_LATER, id.toString(), "", ownerId = owner)
            else -> null
        }
        else -> null
    }

    private companion object {
        const val DROPPED_TTL_MS = 10 * 60_000L
        const val LOCAL = "local"
        const val NETEASE = "netease"
        const val NETEASE_ALBUM = "neteaseAlbum"
        const val NETEASE_ARTIST = "neteaseArtist"
        const val BILIBILI = "bili"
        const val BILI_ARTIST = "biliArtist"
        const val YOUTUBE = "youtubeMusic"
        const val YOUTUBE_ARTIST = "youtubeMusicArtist"
        const val YOUTUBE_ALBUM = "MPRE"
        const val BILI_REFERENCE = "bili-playlist/v1/"
    }
}

private const val SAVED = "saved_collections"

internal fun Database.Session.putSavedCollections(items: List<SyncFavoritePlaylist>) {
    executeEach("INSERT OR REPLACE INTO saved_collections(source, id, sort_order, is_deleted, payload) VALUES (?, ?, ?, ?, ?)", items) {
        arrayOf(it.source, it.id, it.sortOrder, it.isDeleted, SyncFavoritePlaylist.serializer().pack(it))
    }
    forget(SAVED)
}

/** [items] 里和存着的不一样的。一张收藏带着整份歌曲，有几百 KB，没变的不重写 */
internal fun Database.Session.changedCollections(items: List<SyncFavoritePlaylist>): List<SyncFavoritePlaylist> =
    items.filterNot { isStored(it) }.mapNotNull { item ->
        val whole = withStoredFiles(item)
        whole.takeUnless { it !== item && isStored(it) }
    }

private fun Database.Session.isStored(item: SyncFavoritePlaylist): Boolean =
    queryOne("SELECT payload FROM saved_collections WHERE source = ? AND id = ? AND sort_order = ? AND is_deleted = ?", item.source, item.id, item.sortOrder, item.isDeleted) { it.getBlob(0) }
        ?.contentEquals(SyncFavoritePlaylist.serializer().pack(item)) == true

/** 旧桌面版传来的电脑文件不再同步，没删过的还留在这台设备的收藏里，放回原来跟着的那首歌后面 */
private fun Database.Session.withStoredFiles(item: SyncFavoritePlaylist): SyncFavoritePlaylist {
    if (item.isDeleted) return item
    val stored = queryOne("SELECT payload FROM saved_collections WHERE source = ? AND id = ? AND is_deleted = 0", item.source, item.id) { it.getBlob(0) }
        ?.let { SyncFavoritePlaylist.serializer().unpack(it) }?.songs.orEmpty()
    if (stored.none { isLocalMediaUri(it.mediaUri) }) return item
    val keys = item.songs.mapTo(HashSet()) { it.stableKey() }
    return item.copy(songs = item.songs.keepingFollowers(stored, { isLocalMediaUri(it.mediaUri) && it.stableKey() !in keys }) { it.stableKey() })
}

/** 把 [current] 里 [stays] 的那些放回合并结果，各自跟在原来前面那首的后面 */
internal fun <T> List<T>.keepingFollowers(current: List<T>, stays: (T) -> Boolean, keyOf: (T) -> String): List<T> {
    if (current.none(stays)) return this
    val keys = mapTo(HashSet(), keyOf)
    val followers = LinkedHashMap<String?, MutableList<T>>()
    var anchor: String? = null
    for (item in current) {
        if (stays(item)) followers.getOrPut(anchor) { ArrayList() } += item else if (keyOf(item) in keys) anchor = keyOf(item)
    }
    return followers[null].orEmpty() + flatMap { listOf(it) + followers.remove(keyOf(it)).orEmpty() }
}

internal fun Database.Session.dropCollectionsExcept(items: List<SyncFavoritePlaylist>) {
    val kept = items.mapTo(HashSet()) { it.source to it.id }
    val gone = query("SELECT source, id FROM saved_collections") { it.getText(0) to it.getLong(1) }.filterNot(kept::contains)
    executeEach("DELETE FROM saved_collections WHERE source = ? AND id = ?", gone) { (source, id) -> arrayOf(source, id) }
    forget(SAVED)
}
