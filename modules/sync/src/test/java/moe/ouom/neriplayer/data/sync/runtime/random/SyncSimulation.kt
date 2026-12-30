package moe.ouom.neriplayer.data.sync.runtime.random

import java.io.IOException
import kotlin.random.Random
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncSystemPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.sync.merge.dataset.SyncDatasetMerger
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongDetails
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.playlist.normalizedForDisplayOrder
import moe.ouom.neriplayer.data.sync.runtime.SyncBackend
import moe.ouom.neriplayer.data.sync.runtime.SyncLocalDataStore
import moe.ouom.neriplayer.data.sync.runtime.SyncSession
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetRemoteSnapshot
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackBucketOrder
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackCursor
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSink
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSource
import moe.ouom.neriplayer.data.sync.runtime.dataset.readForTest

internal enum class Action { ADD, REMOVE, CLEAR, REORDER, REORDER_PLAYLISTS, RENAME, DELETE_PLAYLIST, SYNC, SYNC_AFTER_LOST_RACE, SYNC_INTERRUPTED, SYNC_UNANSWERED, SYNC_NOT_SENT, EDIT_SONG, RESET_SONG }

/** 一步操作只带编号，设备上没有对应内容时什么也不做，所以删掉任意几步后剩下的仍能重放 */
internal data class Step(val device: Int, val action: Action, val playlist: Int, val song: Int) {
    override fun toString() = "Step($device, Action.$action, $playlist, $song)"
}

internal fun randomSteps(random: Random, devices: Int, count: Int, actions: List<Action>): List<Step> = List(count) {
    Step(random.nextInt(devices), actions.random(random), random.nextInt(PLAYLISTS), random.nextInt(SONGS))
}

/** 停止编辑以后，每一轮按什么次序同步 */
internal enum class SyncOrder {
    /** 每轮都重新打乱 */
    SHUFFLED,
    /** 自动同步总是先 GitHub 后 WebDAV，一台做完再轮到下一台 */
    IN_TURN,
    /** 每台仍是先 GitHub 后 WebDAV，但几台设备交错在一起，每轮的交错都一样 */
    INTERLEAVED
}

/** 逐步去掉与失败无关的操作，留下的就是能直接写成普通测试的最短重现 */
internal suspend fun shrink(steps: List<Step>, fails: suspend (List<Step>) -> Boolean): List<Step> {
    var current = steps
    var chunk = current.size / 2
    while (chunk > 0) {
        var start = 0
        while (start < current.size) {
            val shorter = current.take(start) + current.drop(start + chunk)
            if (fails(shorter)) current = shorter else start += chunk
        }
        chunk /= 2
    }
    return current
}

/** 几台设备共用远端，合并、上传、冲突重试和落地都走正式的 [SyncSession]；两个远端相当于同时开了 GitHub 和 WebDAV */
internal class SyncSimulation(deviceCount: Int, targetCount: Int = 1, outdatedDevices: Int = 0) {
    private var now = 1_000L
    private val remotes = List(targetCount) { Remote() }
    val devices = List(deviceCount) { Device("device-$it", outdated = it < outdatedDevices) }

    // 每次加入歌单都有独立标记，删除只针对当时看得见的标记
    private val added = HashMap<SyncCausalToken, Addition>()
    private val removed = HashSet<SyncCausalToken>()
    private val playlistDeletedAt = HashMap<Long, Long>()
    private val playlistEditedAt = HashMap<Long, Long>()
    private var titles = 0
    private val replacedTitles = HashSet<String>()

    private data class Addition(val playlist: Long, val song: Long, val at: Long)

    suspend fun run(steps: List<Step>) = steps.forEach { devices[it.device].perform(it) }

    /** 停止编辑后轮流同步，直到每台设备都见过其他设备的最后一次改动 */
    suspend fun settle(random: Random, order: SyncOrder = SyncOrder.SHUFFLED) {
        if (order == SyncOrder.SHUFFLED) return repeat(SETTLE_ROUNDS) {
            devices.shuffled(random).forEach { device -> remotes.indices.shuffled(random).forEach { device.sync(it) } }
        }
        val inTurn = devices.flatMap { device -> remotes.map { device } }
        val turns = if (order == SyncOrder.INTERLEAVED) inTurn.shuffled(random) else inTurn
        val round = turns.mapIndexed { index, device -> device to turns.take(index).count { it == device } }
        // 不同的版本要在两个目标之间轮过一遍才认得出来，比打乱次序需要更多轮
        repeat(FIXED_ORDER_ROUNDS) { round.forEach { (device, target) -> device.sync(target) } }
    }

    fun remoteVersions() = remotes.map(Remote::version)

    fun remotePlaylists(): List<List<SyncPlaylist>> = remotes.map { it.data?.playlists.orEmpty() }

    /** 删除和修改谁晚听谁的，不看是哪台设备做的 */
    fun expectedPlaylists(): Set<Long> = playlistEditedAt.filter { (id, at) -> at > (playlistDeletedAt[id] ?: 0L) }.keys

    fun returnedSongs(library: List<SyncPlaylist>): Set<SyncCausalToken> = present(library).keys intersect removed

    /** 最后一次删除歌单之后加入、又没被删掉的歌，必须还在原来的歌单里 */
    fun missingSongs(library: List<SyncPlaylist>): Set<SyncCausalToken> {
        val present = present(library)
        return added.filter { (token, addition) ->
            token !in removed && addition.at > (playlistDeletedAt[addition.playlist] ?: 0L) &&
                present[token] != addition.playlist to addition.song
        }.keys
    }

    /** 看着某个歌名把它改掉或去掉之后，那个歌名不能再回来 */
    fun returnedTitles(library: List<SyncPlaylist>): Set<String> =
        library.flatMap(SyncPlaylist::songs).mapNotNull(SyncSong::customName).toSet() intersect replacedTitles

    private fun present(library: List<SyncPlaylist>): Map<SyncCausalToken, Pair<Long, Long>> = buildMap {
        for (playlist in library) for (song in playlist.songs) song.syncMembershipTokens.forEach { put(it, playlist.id to song.id) }
    }

    // 拖动会让整个歌单的加入时间依次相差 1 毫秒，步长要比歌曲数大
    private fun tick(): Long {
        now += 10
        return now
    }

    private inner class TargetState {
        var lastSync = 0L
        var knownVersion: Int? = null
        var checkpoint: String? = null
    }

    /** 旧版设备只记下当时的名称和成员，更新后才记历史版本和歌曲信息 */
    inner class Device(private val id: String, var outdated: Boolean) {
        private var data = SyncData(deviceId = id, lastModified = 0L)
        private var mutations = 0L
        private var tokens = 0L
        private val targets = remotes.map { TargetState() }
        private var beforeUpload: suspend () -> Unit = {}
        private var duringApply: () -> Unit = {}
        private var written: Boolean? = null

        fun playlists(): List<SyncPlaylist> = data.playlists

        /** 从没有这份检查点的旧版更新上来，之后的第一次同步 */
        fun forgetCheckpoint() = targets.forEach { it.checkpoint = null }

        suspend fun perform(step: Step) {
            when (step.action) {
                Action.ADD -> add(step.playlist, step.song)
                Action.REMOVE -> remove(step.playlist) { it.id == songId(step.song) }
                Action.CLEAR -> remove(step.playlist) { true }
                Action.REORDER -> dragSong(step.playlist)
                Action.REORDER_PLAYLISTS -> reorderPlaylists()
                Action.RENAME -> edit(step.playlist) { it.copy(name = "$id renamed ${step.song}") }
                Action.DELETE_PLAYLIST -> deletePlaylist(step.playlist)
                Action.SYNC -> sync(target(step))
                Action.SYNC_AFTER_LOST_RACE -> syncAfterLosingTo(devices[(devices.indexOf(this) + 1) % devices.size], target(step))
                Action.SYNC_INTERRUPTED -> syncWhileEditing(target(step)) { add(step.playlist, step.song) }
                Action.SYNC_UNANSWERED -> syncWithoutAnswer(target(step), written = true)
                Action.SYNC_NOT_SENT -> syncWithoutAnswer(target(step), written = false)
                Action.EDIT_SONG -> editSong(step.playlist, step.song, "title ${++titles}")
                Action.RESET_SONG -> editSong(step.playlist, step.song, null)
            }
        }

        private fun target(step: Step) = step.song % remotes.size

        private fun add(playlist: Int, song: Int) {
            val at = tick()
            val existing = active(playlist)
            if (existing?.songs.orEmpty().any { it.id == songId(song) }) return
            val token = SyncCausalToken(id, ++tokens)
            added[token] = Addition(playlistId(playlist), songId(song), at)
            val entry = SyncSong(
                id = songId(song), name = "song $song", album = "netease", addedAt = at,
                syncMembershipTokens = listOf(token), syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION
            )
            val base = existing ?: SyncPlaylist(id = playlistId(playlist), name = "playlist $playlist", createdAt = at)
            replace(base.copy(songs = listOf(entry) + base.songs, modifiedAt = at))
        }

        private fun remove(playlist: Int, matches: (SyncSong) -> Boolean) {
            val existing = active(playlist) ?: return
            val gone = existing.songs.filter(matches)
            if (gone.isEmpty()) return
            val at = tick()
            gone.forEach { removed += it.syncMembershipTokens }
            data = data.copy(playlistSongDeletions = data.playlistSongDeletions + gone.map { song ->
                val identity = song.identity()
                SyncPlaylistSongDeletion(existing.id, identity.id, identity.album, identity.mediaUri, at, id, song.syncMembershipTokens)
            })
            replace(existing.copy(songs = existing.songs - gone.toSet(), modifiedAt = at))
        }

        // 和应用一样，拖动会按新位置重写加入时间，显示顺序由它决定
        private fun dragSong(playlist: Int) {
            val existing = active(playlist)?.takeIf { it.songs.size > 1 } ?: return
            val at = tick()
            val songs = (existing.songs.drop(1) + existing.songs.take(1)).mapIndexed { index, song -> song.copy(addedAt = at - index) }
            replace(existing.copy(songs = songs, modifiedAt = at))
        }

        private fun editSong(playlist: Int, song: Int, title: String?) {
            val before = active(playlist)?.songs?.firstOrNull { it.id == songId(song) } ?: return
            if (before.customName == title) return
            before.customName?.let { replacedTitles += it }
            edit(playlist) { it.copy(songs = it.songs.map { song -> if (song == before) song.copy(customName = title) else song }) }
        }

        private fun edit(playlist: Int, change: (SyncPlaylist) -> SyncPlaylist) {
            val existing = active(playlist) ?: return
            replace(change(existing).copy(modifiedAt = tick()))
        }

        // 和应用一样，拖动排序会刷新所有歌单的修改时间，删除记录不受影响
        private fun reorderPlaylists() {
            val (deleted, active) = data.playlists.partition { it.isDeleted }
            if (active.size < 2) return
            val at = tick()
            data = data.copy(playlists = (active.drop(1) + active.take(1)).map { it.copy(modifiedAt = at) } + deleted)
            active.forEach { playlistEditedAt[it.id] = at }
            mutations++
        }

        private fun deletePlaylist(playlist: Int) {
            val existing = active(playlist) ?: return
            val at = tick()
            playlistDeletedAt[existing.id] = at
            // 应用删除整张歌单时会一起清掉它的逐首删除记录，歌单若被别的设备留下，这些歌可以回来
            val (forgotten, kept) = data.playlistSongDeletions.partition { it.playlistId == existing.id }
            forgotten.forEach { removed -= it.removedMembershipTokens.orEmpty().toSet() }
            data = data.copy(playlistSongDeletions = kept)
            replace(tombstone(existing.id, at))
        }

        // 应用只记下编号和时间，名称和歌曲不会留在删除记录里
        private fun tombstone(id: Long, deletedAt: Long) =
            SyncPlaylist(id = id, modifiedAt = deletedAt, isDeleted = true, songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION)

        private fun active(playlist: Int) = data.playlists.firstOrNull { it.id == playlistId(playlist) && !it.isDeleted }

        private fun replace(playlist: SyncPlaylist) {
            val current = playlist.copy(songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION)
            val exists = data.playlists.any { it.id == playlist.id }
            data = data.copy(playlists = if (exists) data.playlists.map { if (it.id == playlist.id) current else it } else data.playlists + current)
            if (!playlist.isDeleted) playlistEditedAt[playlist.id] = playlist.modifiedAt
            mutations++
        }

        suspend fun sync(target: Int) {
            tick()
            SyncSession(
                local = Local(), merger = SyncDataMerger(Messages) { now }, datasetStore = NoPlayback, noChangeMessage = "unchanged",
                initialUploadMessage = "initial", inProgressError = { IllegalStateException("busy") }, nowMs = { now }, deferredMessage = "pending"
            ).execute { Backend(remotes[target], targets[target]) }.onFailure { throw it }
        }

        /** 合并完准备上传时，另一台设备抢先传了一份，这次上传必须读回新内容再合并 */
        private suspend fun syncAfterLosingTo(other: Device, target: Int) {
            beforeUpload = {
                beforeUpload = {}
                other.uploadOutsideSession(remotes[target], other.targets[target])
            }
            try { sync(target) } finally { beforeUpload = {} }
        }

        // 正式的会话不允许两次同步重叠，抢先的那台按同样的规则合并、判断和上传，但还没来得及落地
        private suspend fun uploadOutsideSession(remote: Remote, state: TargetState) {
            val current = NoPlayback.fromLegacy(remote.data ?: return)
            tick()
            val merger = SyncDatasetMerger(SyncDataMerger(Messages) { now }, NoPlayback)
            val baseline = SyncPlaylistBaseline(state.knownVersion == remote.version, state.checkpoint)
            val merged = merger.merge(NoPlayback.fromLegacy(data), current, state.lastSync, baseline)
            if (!merger.changed(current, merged.publication, requiresMigration = false)) return
            val published = merged.publication.readForTest()
            remote.replace(published)
            baseline.afterPublication(data.playlists, published.playlists, merged.syncResult, SyncSongDetails::confirm)?.let { save(it, state) }
        }

        private fun save(checkpoint: String, state: TargetState) {
            state.checkpoint = if (outdated) checkpoint.replace(SONG_DETAILS, "") else checkpoint
        }

        /** 远端已经写好，但落地前用户又改了歌单，这台设备下次要从旧检查点重新合并 */
        private suspend fun syncWhileEditing(target: Int, edit: () -> Unit) {
            duringApply = edit
            try { sync(target) } finally { duringApply = {} }
        }

        /** 上传没等到结果就断了网，本机只知道失败；[written] 是远端其实有没有写成 */
        private suspend fun syncWithoutAnswer(target: Int, written: Boolean) {
            this.written = written
            try { sync(target) } catch (_: NoAnswer) { } finally { this.written = null }
        }

        private inner class Local : SyncLocalDataStore {
            override suspend fun awaitInitialized() = true
            override fun mutationVersion() = mutations
            override suspend fun snapshot(): SyncDataset = NoPlayback.fromLegacy(data)
            override suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean {
                duringApply()
                if (mutations != expectedMutationVersion) return false
                val merged = dataset.readForTest()
                val (deleted, active) = merged.playlists.partition { it.isDeleted }
                data = merged.copy(deviceId = id, playlists = active.map(SyncPlaylist::normalizedForDisplayOrder) + deleted.map { tombstone(it.id, it.modifiedAt) })
                return true
            }
        }

        private inner class Backend(private val remote: Remote, private val state: TargetState) : SyncBackend<Int> {
            override val isFirstSync get() = state.knownVersion == null
            override val lastSyncTime get() = state.lastSync
            override val mutationConflictMessage = "local edited"
            override suspend fun fetch() = Result.success(snapshot())
            override suspend fun refetch(version: Int) = Result.success(snapshot())
            private suspend fun snapshot() = SyncDatasetRemoteSnapshot(remote.data?.let { NoPlayback.fromLegacy(it) }, remote.version)
            override suspend fun upload(data: SyncDataset, version: Int): Result<Int> {
                beforeUpload()
                if (version != remote.version) return Result.failure(LostRace())
                if (written != false) remote.replace(data.readForTest())
                return if (written == null) Result.success(remote.version) else Result.failure(NoAnswer())
            }
            // 和两个正式后端一样，从没同步过时只算首次同步，不算远端有变化
            override fun remoteChanged(version: Int) = state.knownVersion?.let { it != version } ?: false
            override fun isConflict(error: Throwable?) = error is LostRace
            override fun saveRemoteVersion(version: Int) { state.knownVersion = version }
            override fun saveSyncTime(timestamp: Long) { state.lastSync = timestamp }
            override fun playlistCheckpoint() = state.checkpoint
            override fun savePlaylistCheckpoint(checkpoint: String) = save(checkpoint, state)
            override fun saveCompletedSyncTime(timestamp: Long) = true
            override fun scheduleFollowUp() = Unit
            override fun onFailure(error: Throwable) = throw error
        }
    }

    private class Remote {
        var data: SyncData? = null
            private set
        var version = 0
            private set

        // 读取远端时会按加入时间重新排好歌曲，这里在写入时就排
        fun replace(next: SyncData) {
            data = next.copy(playlists = next.playlists.map(SyncPlaylist::normalizedForDisplayOrder))
            version++
        }
    }

    /** 收听统计有自己的合并测试，这里不放数据，省去每次同步都写临时文件 */
    private object NoPlayback : SyncPlaybackDatasetStore, SyncPlaybackSink, SyncPlaybackSource {
        override fun newSink(): SyncPlaybackSink = this
        override suspend fun appendTracks(page: List<SyncTrackStat>) = check(page.isEmpty())
        override suspend fun appendBuckets(page: List<SyncPlaybackStatBucket>) = check(page.isEmpty())
        override suspend fun seal(): SyncPlaybackSource = this
        override fun openTracks(): SyncPlaybackCursor<SyncTrackStat> = Empty()
        override fun openBuckets(order: SyncPlaybackBucketOrder): SyncPlaybackCursor<SyncPlaybackStatBucket> = Empty()
        override fun close() = Unit

        private class Empty<T> : SyncPlaybackCursor<T> {
            override suspend fun nextPage(): List<T> = emptyList()
            override fun close() = Unit
        }
    }

    private class LostRace : IOException("another device uploaded first")
    private class NoAnswer : IOException("the connection broke before the answer arrived")

    private object Messages : SyncMergeHost {
        override val favoritesPlaylistId = -1001L
        override val mergeSuccessMessage = "merged"
        override val initialUploadMessage = "initial"
        override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = null
        override fun localRenameMessage(name: String) = name
        override fun remoteRenameMessage(name: String) = name
    }

    companion object {
        private const val SETTLE_ROUNDS = 4
        private const val FIXED_ORDER_ROUNDS = 10
        private val SONG_DETAILS = Regex(""","(details|publishing)":\{[^}]*\}""")
        fun playlistId(index: Int) = 100L + index
        fun songId(index: Int) = 1L + index
    }
}

internal const val PLAYLISTS = 3
internal const val SONGS = 5
