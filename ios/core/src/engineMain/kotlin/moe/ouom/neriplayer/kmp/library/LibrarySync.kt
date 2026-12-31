package moe.ouom.neriplayer.kmp.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import moe.ouom.neriplayer.data.model.heartbeat.toSyncDislikeEntry
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncBiliVideoSkipRule
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackBucket
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackStat
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistUsageDeletion
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistUsageStat
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.engine.SyncSystemPlaylists
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.merge.history.SyncRecentPlayDeletionIndex
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.merge.stats.SyncPlaybackStatsMergePolicy
import moe.ouom.neriplayer.data.sync.merge.stats.SyncPlaylistUsageStatsMergePolicy
import moe.ouom.neriplayer.data.sync.playlist.normalizedForDisplayOrder
import moe.ouom.neriplayer.data.sync.policy.describesLocalFile
import moe.ouom.neriplayer.data.sync.policy.isLocalMediaUri
import moe.ouom.neriplayer.data.sync.policy.keepingFollowers
import moe.ouom.neriplayer.data.sync.policy.withoutLocalPath
import moe.ouom.neriplayer.data.sync.runtime.SyncLocalDataStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackCursor
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSink
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.Database.Companion.LOCAL_FILES_ID
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 把曲库交给同步，再把合并结果写回来 */
internal class LibrarySync(
    private val context: LibraryContext,
    private val datasets: SyncPlaybackDatasetStore,
    private val deviceName: String
) : SyncLocalDataStore {
    private val database get() = context.database

    override suspend fun awaitInitialized(): Boolean = true

    override fun mutationVersion(): Long = context.mutationVersion

    // region 读出

    override suspend fun snapshot(): SyncDataset {
        // 编号第一次用到时要写进库里，只读的那边写不了
        database.use { syncDeviceId() }
        val data = database.readAside { readData() }.value
        val sink = datasets.newOrderedSink()
        try {
            copyStatistics(sink)
            return SyncDataset(SyncSongLyricMergePolicy.prepareLegacy(data.withoutLocalFiles()), sink.seal())
        } finally {
            sink.close()
        }
    }

    private fun Database.Session.readData(): SyncData {
        val carried = carriedSync()
        val dislikes = dislikeBook()
        return carried.copy(
            dislikeEntries = dislikes.entries.map { it.toSyncDislikeEntry() },
            dislikeDeletions = dislikes.deletions,
            deviceId = syncDeviceId(),
            deviceName = deviceName,
            lastModified = context.now(),
            playlists = readPlaylists() + readDeletedPlaylists(),
            favoritePlaylists = query("SELECT payload FROM saved_collections ORDER BY sort_order DESC, source, id") { SyncFavoritePlaylist.serializer().unpack(it.getBlob(0)) }.filterNotNull(),
            recentPlays = readHistory(),
            recentPlayDeletions = syncRows(SyncRowKind.PLAY_DELETION, SyncRecentPlayDeletion.serializer()),
            playbackStatsClearedAt = statsClearedAt(),
            playlistSongDeletions = syncRows(SyncRowKind.SONG_DELETION, SyncPlaylistSongDeletion.serializer()),
            playlistUsageStats = syncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer()),
            playlistUsageDeletions = syncRows(SyncRowKind.USAGE_DELETION, SyncPlaylistUsageDeletion.serializer()),
            localPlaylistPlaybackStats = syncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer()),
            localPlaylistPlaybackBuckets = syncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer())
        )
    }

    private fun Database.Session.readPlaylists(): List<SyncPlaylist> =
        query("SELECT id, name, created_at, updated_at FROM playlists ORDER BY is_favorites DESC, position, id") { row ->
            SyncPlaylist(
                id = row.getLong(0), name = row.getText(1), createdAt = row.getLong(2), modifiedAt = row.getLong(3),
                songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
            )
        }.map { playlist -> playlist.copy(songs = readItems(playlist.id).mapNotNull { syncSong(it) }) }

    private fun Database.Session.readDeletedPlaylists(): List<SyncPlaylist> =
        query("SELECT playlist_id, deleted_at FROM playlist_deletions WHERE playlist_id NOT IN (SELECT id FROM playlists) ORDER BY playlist_id") { row ->
            SyncPlaylist(id = row.getLong(0), modifiedAt = row.getLong(1), isDeleted = true, songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION)
        }

    private fun Database.Session.readItems(playlistId: Long): List<Item> = query(
        "SELECT CASE WHEN i.sync IS NULL THEN s.payload END, i.song_key, s.platform, i.position, i.added_at, i.tokens, i.sync " +
            "FROM playlist_items i JOIN songs s ON s.song_key = i.song_key WHERE i.playlist_id = ? ORDER BY i.position",
        playlistId
    ) { row ->
        Item(
            key = row.getText(1), isLocal = row.getText(2) == Platform.LOCAL.name, position = row.getLong(3), addedAt = row.getLong(4), tokens = row.getText(5),
            payload = row.blobOrNull(6), song = if (row.isNull(0)) null else readSong(row)
        )
    }

    /** 歌单里的一首。有同步记录 [payload] 时就用它，曲库里存的 [song] 不用读出来 */
    private class Item(
        val key: String, val isLocal: Boolean, val position: Long, val addedAt: Long, val tokens: String, val payload: ByteArray?, val song: Song?
    ) {
        /** 旧桌面版传来的电脑文件也算，它不再同步，但用户没删就还留在歌单里 */
        val isLocalOnly: Boolean by lazy(LazyThreadSafetyMode.NONE) {
            if (payload == null) isLocal else SyncSong.serializer().unpack(payload)?.let { it.withoutLocalPath() == null } == true
        }

        fun sameAs(other: Item): Boolean = key == other.key && addedAt == other.addedAt && tokens == other.tokens &&
            (payload === other.payload || (payload != null && other.payload != null && payload.contentEquals(other.payload)))
    }

    private fun Database.Session.syncSong(item: Item): SyncSong? =
        (item.payload?.let { SyncSong.serializer().unpack(it) ?: storedSong(item.key) } ?: item.song?.let(SongMapping::toSync))?.copy(
            addedAt = item.addedAt, syncMembershipTokens = item.tokens.toMembershipTokens(), syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION
        )

    /** 同步记录万一解不开，就用曲库里存的那份。少了这首歌的话，别的设备会当成被删掉了 */
    private fun Database.Session.storedSong(key: String): SyncSong? =
        query("SELECT payload FROM songs WHERE song_key = ?", key) { readSong(it) }.singleOrNull()?.let(SongMapping::toSync)

    private fun Database.Session.readHistory(): List<SyncRecentPlay> {
        val device = syncDeviceId()
        return query(
            "SELECT CASE WHEN h.sync IS NULL THEN s.payload END, h.last_played_at, h.resume_ms, h.sync, h.song_key " +
                "FROM history h JOIN songs s ON s.song_key = h.song_key ORDER BY h.last_played_at DESC, h.song_key"
        ) { row ->
            val packed = row.blobOrNull(3)
            val song = if (packed == null) readSong(row)?.let(SongMapping::toSync) else SyncSong.serializer().unpack(packed) ?: storedSong(row.getText(4))
            song?.let { SyncRecentPlay(it.id, it, row.getLong(1), device, row.getLong(2)) }
        }.filterNotNull()
    }

    /** 统计可能有几万行，一页一页搬，不会全部堆在内存里。本地文件的统计只留在本机 */
    private suspend fun copyStatistics(sink: SyncPlaybackSink) {
        var identity = ""
        while (true) {
            val page = database.use {
                withOwnMoods(query("SELECT song_key, payload FROM track_stats WHERE identity > ? AND identity NOT LIKE 'local:%' ORDER BY identity LIMIT $PAGE", identity) {
                    it.getText(0) to (SyncTrackStat.serializer().unpack(it.getBlob(1)) ?: error("unreadable statistics row"))
                })
            }
            if (page.isEmpty()) break
            sink.appendTracks(page.filterNot { describesLocalFile(it.identityKey, it.id, it.album, it.mediaUri) })
            identity = page.last().identityKey
        }
        var day = Long.MIN_VALUE
        identity = ""
        while (true) {
            val page = database.use {
                query("SELECT payload FROM day_stats WHERE (day_start, identity) > (?, ?) AND identity NOT LIKE 'local:%' ORDER BY day_start, identity LIMIT $PAGE", day, identity) {
                    SyncPlaybackStatBucket.serializer().unpack(it.getBlob(0)) ?: error("unreadable statistics row")
                }
            }
            if (page.isEmpty()) break
            sink.appendBuckets(page.filterNot { describesLocalFile(it.identityKey, it.id, it.album, it.mediaUri) })
            day = page.last().dayStartAt
            identity = page.last().identityKey
        }
    }

    // endregion

    // region 写回

    override suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean =
        applyWithPlaylistCheckpoint(dataset, remoteChanged, expectedMutationVersion) {}

    override suspend fun applyWithPlaylistCheckpoint(
        dataset: SyncDataset,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit
    ): Boolean {
        if (context.mutationVersion != expectedMutationVersion) return false
        // 把恢复回来的排到那些删除之后，这次的结果作废，马上会再合并一次：既留得下来，也传得出去
        database.use { overruledDeletions(dataset.data) }?.let { found ->
            context.edit { found.write(this) }
            return false
        }
        val planned = plan(dataset.data)
        var isChanged = false
        var keepsOwnEdits = false
        val applied = database.transaction {
            // 合并期间用户又改了歌单，合并结果已经过时，留给下一次同步
            if (context.mutationVersion != expectedMutationVersion) return@transaction false
            val changes = if (planned.isCurrent(this)) planned.value else changes(dataset.data)
            val ownEdits = takeOwnEdits(dataset.data)
            isChanged = modifies {
                writeData(dataset.data, changes)
                // 和合并结果一起存，中间被打断也不会只剩云端的旧样子
                keepsOwnEdits = losesAny(ownEdits)
                if (keepsOwnEdits) {
                    putBack(ownEdits, context.now())
                    context.countEdit()
                }
            }
            true
        }
        if (!applied) return false
        // 算一次新的改动，紧接着再同步一轮，别的设备才收得到
        if (keepsOwnEdits) context.noteChange()
        try {
            onPlaylistsApplied()
            // 统计的合并只取较大值，写到一半中断也没关系，下次接着合并
            if (dataset.playbackOffersMoods || !dataset.playbackMatchesCaptured) {
                dataset.playback.openTracks().forEachPage { page -> if (database.transaction { modifies { mergeTracks(page) } }) isChanged = true }
            }
            if (!dataset.playbackMatchesCaptured) {
                dataset.playback.openBuckets().forEachPage { page -> if (database.transaction { modifies { mergeDays(page) } }) isChanged = true }
            }
        } finally {
            // 大多数时候两边本来就一样，不用让每个页面都重读一遍。写进去的要当场说，后面出了错也一样：下次同步已经没有东西要写了
            if (isChanged) context.notifyChanged()
        }
        return true
    }

    /** 要把整个曲库读一遍来比，几千首歌得花上一会儿，所以不占着界面也在用的那条队列。比的时候又有变动就再比一次 */
    private suspend fun plan(data: SyncData): Database.Aside<Changes> {
        val first = database.readAside { changes(data) }
        return if (database.use { first.isCurrent(this) }) first else database.readAside { changes(data) }
    }

    private suspend fun <T> SyncPlaybackCursor<T>.forEachPage(action: suspend (List<T>) -> Unit) {
        try {
            while (true) action(nextPage().ifEmpty { return })
        } finally {
            close()
        }
    }

    /** 合并结果里和库里不一样的，只写这些 */
    private class Changes(
        val playlists: List<PlaylistChange>,
        /** 歌单里的全部歌，同一首在几张歌单里可能一份改过一份没改，取改过的那份 */
        val songs: List<Pair<SyncSong, Song>>,
        val collections: List<SyncFavoritePlaylist>,
        val plays: List<Pair<SyncRecentPlay, Song>>,
        /** [plays] 里要写的 */
        val changedPlays: Set<String>,
        /** 可能在别的设备上从历史里删掉了的，写完再核对 */
        val forgottenPlays: Set<String>,
        val lyricOverrides: List<Pair<SyncSong, Song>>,
        val carried: ByteArray?,
        /** 本机现有的歌曲改动 */
        val edits: MutableMap<String, StoredEdit>
    )

    private fun Database.Session.changes(data: SyncData): Changes {
        val plays = data.recentPlays.map { it to SongMapping.toSong(it.song) }
        val carried = SyncData.serializer().pack(SyncData(lastModified = 0L, biliVideoSkipRules = data.biliVideoSkipRules, lyricOverrides = data.lyricOverrides))
        return Changes(
            playlists = changedPlaylists(data.playlists.filterNot { it.isDeleted || it.id == LOCAL_FILES_ID }),
            songs = data.playlists.filterNot { it.isDeleted }.flatMap { it.songs }.map { it to SongMapping.toSong(it) }.groupBy { it.second.key }.values
                .map { copies -> copies.maxWith(compareBy({ it.first.lyricSyncRevision }, { StoredEdit.isIn(it.first) })) },
            collections = changedCollections(data.favoritePlaylists),
            plays = plays,
            changedPlays = changedPlays(plays),
            forgottenPlays = forgottenPlays(plays, data.recentPlayDeletions),
            lyricOverrides = data.lyricOverrides.map { it to SongMapping.toSong(it) },
            carried = carried.takeUnless { it.contentEquals(packedCarriedSync()) },
            edits = storedEdits()
        )
    }

    private fun Database.Session.writeData(data: SyncData, changes: Changes) {
        writePlaylists(data, changes)
        dropCollectionsExcept(data.favoritePlaylists)
        putSavedCollections(changes.collections)
        writeHistory(changes, data.recentPlayDeletions)
        adoptEdits(changes.lyricOverrides, onlyMissing = true, changes.edits)
        replaceSyncRows(SyncRowKind.SONG_DELETION, SyncPlaylistSongDeletion.serializer(), data.playlistSongDeletions, SyncPlaylistSongDeletion::rowKey)
        replaceSyncRows(SyncRowKind.PLAY_DELETION, SyncRecentPlayDeletion.serializer(), data.recentPlayDeletions, SyncRecentPlayDeletion::stableKey)
        writeUsage(data)
        saveDislikeBook(dislikeBook().merging(data.dislikeEntries, data.dislikeDeletions, context.now()))
        changes.carried?.let { putCarriedSync(it) }
        applyStatsClear(data.playbackStatsClearedAt)
    }

    private class PlaylistChange(val id: Long, val row: SyncPlaylist, val place: Int, val songs: List<Song>, val current: List<Item>, val items: List<Item>) {
        val changesItems = items.size != current.size || items.indices.any { !items[it].sameAs(current[it]) }

        /** 歌没变的只写名字和先后。拖动会改到每一张歌单，全部连着歌词留到写完的话，要多占几十兆 */
        fun withoutUnchangedItems() = if (changesItems) this else PlaylistChange(id, row, place, emptyList(), emptyList(), emptyList())

        /**
         * 每首歌的位置。只看先后，中间空着几个数没关系，所以从后往前尽量沿用原来的数：
         * 别的设备在最上面加了一首时，只有它自己要写
         */
        fun positions(): LongArray {
            val known = current.associate { it.key to it.position }
            var next = (current.maxOfOrNull { it.position } ?: 0L) + 2
            val result = LongArray(items.size)
            for (index in items.indices.reversed()) {
                next = known[items[index].key]?.takeIf { it < next } ?: (next - 1)
                result[index] = next
            }
            return result
        }
    }

    private fun Database.Session.changedPlaylists(playlists: List<SyncPlaylist>): List<PlaylistChange> {
        val known = query("SELECT id, name, position, updated_at FROM playlists") { it.getLong(0) to Triple(it.getText(1), it.getLong(2).toInt(), it.getLong(3)) }.toMap()
        return playlists.withIndex().associateBy { (_, row) -> if (SyncSystemPlaylists.isFavorites(row.id, row.name)) FAVORITES_ID else row.id }.mapNotNull { (id, placed) ->
            val (place, row) = placed
            val songs = row.normalizedForDisplayOrder().songs.map { it to SongMapping.toSong(it) }.distinctBy { it.second.key }
            val current = readItems(id)
            val items = keepLocalOnly(songs.map { (sync, song) ->
                Item(song.key, song.platform == Platform.LOCAL, 0L, sync.addedAt, sync.syncMembershipTokens.toText(), SyncSong.serializer().pack(sync), song)
            }, current)
            PlaylistChange(id, row, place, songs.map { it.second }, current, items)
                .takeIf { it.changesItems || known[id] != Triple(row.name, place, row.modifiedAt) }?.withoutUnchangedItems()
        }
    }

    private fun Database.Session.writePlaylists(data: SyncData, changes: Changes) {
        val (deleted, kept) = data.playlists.partition { it.isDeleted }
        val touched = changes.playlists.map { it.id } + deleted.map { it.id }
        val before = playlistStates(touched)
        for (change in changes.playlists) {
            execute(
                "INSERT INTO playlists(id, name, position, created_at, updated_at, is_favorites) VALUES (?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT(id) DO UPDATE SET name = excluded.name, position = excluded.position, updated_at = excluded.updated_at",
                change.id, change.row.name, change.place, change.row.createdAt, change.row.modifiedAt, change.id == FAVORITES_ID
            )
            if (change.changesItems) writeItems(change)
        }
        adoptEdits(changes.songs, onlyMissing = false, changes.edits)
        executeEach("DELETE FROM playlist_deletions WHERE playlist_id = ?", kept) { arrayOf(it.id) }
        executeEach("DELETE FROM playlists WHERE id = ? AND is_favorites = 0", deleted) { arrayOf(it.id) }
        executeEach(
            "INSERT INTO playlist_deletions(playlist_id, deleted_at) VALUES (?, ?) " +
                "ON CONFLICT(playlist_id) DO UPDATE SET deleted_at = excluded.deleted_at WHERE deleted_at != excluded.deleted_at",
            deleted
        ) { arrayOf(it.id, it.modifiedAt) }
        recordChange(before, playlistStates(touched), context.now(), fromSync = true)
    }

    /** 只写变了的几首。别处加了一首歌就把几千首带歌词的记录全部重写的话，要写十几兆 */
    private fun Database.Session.writeItems(change: PlaylistChange) {
        val known = change.current.associateBy { it.key }
        addMissingSongs(change.songs.filter { it.key !in known })
        val kept = change.items.mapTo(HashSet()) { it.key }
        executeEach("DELETE FROM playlist_items WHERE playlist_id = ? AND song_key = ?", known.keys.filterNot(kept::contains)) { arrayOf(change.id, it) }
        val positions = change.positions()
        executeEach(
            // 加进来的时间只在第一次写，之后不跟着变
            "INSERT INTO playlist_items(playlist_id, song_key, position, added_at, joined_at, tokens, sync) VALUES (?, ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT(playlist_id, song_key) DO UPDATE SET position = excluded.position, added_at = excluded.added_at, tokens = excluded.tokens, sync = excluded.sync",
            change.items.withIndex().filter { (index, item) -> known[item.key].let { it == null || it.position != positions[index] || !item.sameAs(it) } }
        ) { (index, item) -> arrayOf(change.id, item.key, positions[index], item.addedAt, item.addedAt, item.tokens, item.payload) }
    }

    /** 歌单里的本地文件不同步，合并后放回它原来跟着的那首歌后面 */
    private fun keepLocalOnly(merged: List<Item>, current: List<Item>): List<Item> {
        val keys = merged.mapTo(HashSet()) { it.key }
        // 先看合并结果里有没有，绝大多数歌都有，不用把几千首的记录解开来看
        return merged.keepingFollowers(current, { it.key !in keys && it.isLocalOnly }, Item::key)
    }

    /** 同一个视频有两种编号时会来两份，留下的是时间新的那份，只拿它来比 */
    private fun Database.Session.changedPlays(plays: List<Pair<SyncRecentPlay, Song>>): Set<String> = plays.groupBy { it.second.key }.values.map { copies ->
        copies.reduce { kept, next -> if (next.first.playedAt >= kept.first.playedAt) next else kept }
    }.filterNot { (play, song) ->
        queryOne("SELECT sync FROM history WHERE song_key = ? AND last_played_at = ? AND resume_ms = ?", song.key, play.playedAt, play.resumePositionMs) { listOf(it.blobOrNull(0)) }
            ?.single()?.contentEquals(SyncSong.serializer().pack(play.song)) == true
    }.mapTo(HashSet()) { it.second.key }

    private fun Database.Session.forgottenPlays(plays: List<Pair<SyncRecentPlay, Song>>, deletions: List<SyncRecentPlayDeletion>): Set<String> {
        val index = SyncRecentPlayDeletionIndex(deletions)
        val latest = deletions.maxOfOrNull { it.deletedAt } ?: return emptySet()
        val own = query("SELECT song_key FROM history WHERE last_played_at <= ?", latest) { it.getText(0) }.map { key ->
            key to queryOne("SELECT s.payload, h.sync FROM history h JOIN songs s ON s.song_key = h.song_key WHERE h.song_key = ?", key) { listOf(it.syncSong(1)) }?.single()
        }
        return (own + plays.map { (play, song) -> song.key to play.song }).filter { (_, song) -> song != null && index.of(song).isNotEmpty() }.mapTo(HashSet()) { it.first }
    }

    private fun Database.Session.writeHistory(changes: Changes, deletions: List<SyncRecentPlayDeletion>) {
        // 歌要先在曲库里，改过的名字才写得进去
        addMissingSongs(changes.plays.filter { it.second.key in changes.changedPlays }.map { it.second })
        val changed = changes.changedPlays + adoptEdits(changes.plays.map { (play, song) -> play.song to song }, onlyMissing = true, changes.edits)
        val written = changes.plays.filter { it.second.key in changed }
        executeEach(
            "INSERT INTO history(song_key, last_played_at, resume_ms, sync) VALUES (?, ?, ?, ?) " +
                // 同步期间刚放过的歌，本机的时间更新，不能被盖回去
                "ON CONFLICT(song_key) DO UPDATE SET last_played_at = excluded.last_played_at, resume_ms = excluded.resume_ms, sync = excluded.sync " +
                "WHERE excluded.last_played_at >= history.last_played_at",
            written
        ) { (play, song) -> arrayOf(song.key, play.playedAt, play.resumePositionMs, SyncSong.serializer().pack(play.song)) }
        // 同一个视频可能有两种编号，两边又只留时间新的那份，所以删的是不是它，要看最后留下的那行
        val index = SyncRecentPlayDeletionIndex(deletions)
        val gone = changes.forgottenPlays.filter { key ->
            queryOne("SELECT s.payload, h.sync, h.last_played_at FROM history h JOIN songs s ON s.song_key = h.song_key WHERE h.song_key = ?", key) { row ->
                row.syncSong(1)?.let(index::of).orEmpty().any { it.deletedAt >= row.getLong(2) }
            } == true
        }
        executeEach("DELETE FROM history WHERE song_key = ?", gone) { arrayOf(it) }
    }

    /** 打开次数和歌单播放次数在同步期间也可能增加，和最新的本机数据再合并一次 */
    private fun Database.Session.writeUsage(data: SyncData) {
        val policy = SyncPlaylistUsageStatsMergePolicy
        val usage = policy.mergePlaylistUsageStats(syncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer()), data.playlistUsageStats, data.playlistUsageDeletions)
        replaceSyncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer(), usage, SyncPlaylistUsageStat::playlistKey)
        replaceSyncRows(SyncRowKind.USAGE_DELETION, SyncPlaylistUsageDeletion.serializer(), data.playlistUsageDeletions, SyncPlaylistUsageDeletion::playlistKey)
        val plays = policy.mergeLocalPlaylistPlaybackStats(
            syncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer()), data.localPlaylistPlaybackStats
        )
        replaceSyncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer(), plays) { it.playlistId.toString() }
        val days = policy.mergeLocalPlaylistPlaybackBuckets(
            syncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer()), data.localPlaylistPlaybackBuckets
        )
        replaceSyncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer(), days) { "${it.dayStartAt}|${it.playlistId}" }
    }

    private fun Database.Session.applyStatsClear(clearedAt: Long) {
        if (clearedAt <= statsClearedAt()) return
        setStatsClearedAt(clearedAt)
        // 清空之后又听过的行留着，里面清空前的部分由合并规则扣掉
        execute("DELETE FROM track_stats WHERE last_played_at < ?", clearedAt)
        execute("DELETE FROM day_stats WHERE last_played_at < ?", clearedAt)
    }

    /**
     * 恢复备份时，本机后来清空过的也要回来，所以清空时间退回到备份那时。
     *
     * 只在写入时绕过它不够：下一次同步或者再听一次，恢复的部分又会被当成清空之前的扣掉
     */
    internal suspend fun restoreStatistics(tracks: List<SyncTrackStat>, days: List<SyncPlaybackStatBucket>, clearedAt: Long) {
        database.transaction { reopenStatsClearedAfter(clearedAt) }
        tracks.chunked(PAGE).forEach { page -> database.transaction { mergeTracks(page) } }
        days.chunked(PAGE).forEach { page -> database.transaction { mergeDays(page) } }
        context.notifyChanged()
    }

    // 清空时间每一页都重新读：写到一半时用户可能刚点了清空
    private fun Database.Session.mergeTracks(page: List<SyncTrackStat>) {
        val clearedAt = statsClearedAt()
        for (incoming in page) {
            val current = trackStat(incoming.identityKey)
            val merged = SyncPlaybackStatsMergePolicy.mergeTrack(current, incoming, clearedAt) ?: continue
            if (merged != current) putTrackStat(songKeyOf(merged.identityKey) { SongMapping.toSong(merged) }, merged)
        }
        learnMoods(page.map { it.identityKey }, context.now())
    }

    private fun Database.Session.mergeDays(page: List<SyncPlaybackStatBucket>) {
        val clearedAt = statsClearedAt()
        for (incoming in page) {
            val current = dayStat(incoming.dayStartAt, incoming.identityKey)
            val merged = SyncPlaybackStatsMergePolicy.mergeBucket(current, incoming, clearedAt) ?: continue
            if (merged != current) putDayStat(songKeyOf(merged.identityKey) { SongMapping.toSong(merged) }, merged)
        }
    }

    private fun Database.Session.songKeyOf(identity: String, create: () -> Song): String =
        queryOne("SELECT song_key FROM track_stats WHERE identity = ?", identity) { it.getText(0) }
            ?: create().also { addMissingSongs(listOf(it)) }.key

    // endregion

    private companion object {
        const val PAGE = 256
    }
}

/** 旧桌面版上传过的电脑文件路径可能还存在本机。云端那份读进来时已经去掉，这边不去掉就会每次都当成有改动 */
private fun SyncData.withoutLocalFiles(): SyncData = copy(
    playlists = playlists.map { it.copy(songs = it.songs.withoutLocalFiles()) },
    favoritePlaylists = favoritePlaylists.map { it.copy(songs = it.songs.withoutLocalFiles()) },
    recentPlays = recentPlays.mapNotNull { play -> play.song.withoutLocalPath()?.let { if (it === play.song) play else play.copy(song = it) } },
    recentPlayDeletions = recentPlayDeletions.mapNotNull { if (!isLocalMediaUri(it.mediaUri)) it else it.copy(mediaUri = null).takeIf { deleted -> deleted.songId != 0L } },
    playlistSongDeletions = playlistSongDeletions.mapNotNull { if (!isLocalMediaUri(it.mediaUri)) it else it.copy(mediaUri = null).takeIf { deleted -> deleted.songId != 0L } },
    lyricOverrides = lyricOverrides.withoutLocalFiles()
)

private fun List<SyncSong>.withoutLocalFiles(): List<SyncSong> = if (none { isLocalMediaUri(it.mediaUri) }) this else mapNotNull { it.withoutLocalPath() }

/** 没有单独建表的同步内容，整份存着、原样带着走 */
internal fun Database.Session.carriedSync(): SyncData = packedCarriedSync()?.let { SyncData.serializer().unpack(it) } ?: SyncData(lastModified = 0L)

private fun Database.Session.packedCarriedSync(): ByteArray? = queryOne("SELECT payload FROM sync_rows WHERE kind = ?", CARRIED) { it.getBlob(0) }

/** 放每个视频都会来问，同一份里的歌词表有好几兆，不解开它 */
internal fun Database.Session.carriedSkipRules(): List<SyncBiliVideoSkipRule> = packedCarriedSync()?.let { SkipRulesOnly.serializer().unpack(it) }?.rules.orEmpty()

@Serializable
private class SkipRulesOnly(@ProtoNumber(17) val rules: List<SyncBiliVideoSkipRule> = emptyList())

internal fun Database.Session.putCarriedSync(data: SyncData) = putCarriedSync(SyncData.serializer().pack(data))

private fun Database.Session.putCarriedSync(packed: ByteArray) = execute("INSERT OR REPLACE INTO sync_rows(kind, row_key, payload) VALUES (?, '', ?)", CARRIED, packed)

private const val CARRIED = "CARRIED"
