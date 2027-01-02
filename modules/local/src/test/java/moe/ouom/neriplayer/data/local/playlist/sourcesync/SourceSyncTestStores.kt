package moe.ouom.neriplayer.data.local.playlist.sourcesync

import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.dao.PlaylistSourceSyncDao
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity
import moe.ouom.neriplayer.data.local.playlist.editing.ApplySyncedSongs
import moe.ouom.neriplayer.data.local.playlist.editing.withMissingSubtitle
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.Assert.assertTrue

/** 只在内存里的本地歌单 */
internal class FakeTargetStore(vararg initial: LocalPlaylist) : PlaylistSourceTargetStore {
    private val map = initial.associateBy { it.id }.toMutableMap()
    var initialized: suspend () -> Boolean = { true }

    /** 一次同步写完之后，删掉了哪几首 */
    var onCommitted: (playlistId: Long, removedKeys: Set<String>) -> Unit = { _, _ -> }
    private var insertCounter = 0L
    private var failNextWrite = false
    private val playlistIds = MutableStateFlow(map.keys.toSet())

    fun setSongs(playlistId: Long, vararg songs: SongItem) {
        map[playlistId] = map.getValue(playlistId).copy(songs = songs.toMutableList())
    }

    fun songKeys(playlistId: Long): Set<String> =
        map.getValue(playlistId).songs.mapTo(LinkedHashSet()) { it.stableKey() }

    /** 记下要加的歌之后、写进歌单之前被打断 */
    suspend fun interruptBeforeWriting(sync: suspend () -> Unit) {
        failNextWrite = true
        assertTrue(runCatching { sync() }.exceptionOrNull() is IOException)
        failNextWrite = false
    }

    fun deletePlaylist(playlistId: Long) {
        map.remove(playlistId)
        playlistIds.value = map.keys.toSet()
    }

    fun restorePlaylist(playlist: LocalPlaylist) {
        map[playlist.id] = playlist
        playlistIds.value = map.keys.toSet()
    }

    override suspend fun awaitInitialized(): Boolean = initialized()
    override fun findPlaylist(playlistId: Long): LocalPlaylist? = map[playlistId]
    override fun allPlaylistIds(): Set<Long> = map.keys.toSet()
    override fun observePlaylistIds(): Flow<Set<Long>> = playlistIds
    override fun removedMembershipTokens(playlistId: Long): Set<SyncCausalToken> = emptySet()

    override suspend fun <T> commitSyncedPlaylistUpdate(
        playlistId: Long,
        block: suspend (currentPlaylist: LocalPlaylist?, applySongs: ApplySyncedSongs) -> T
    ): T {
        val removedKeys = LinkedHashSet<String>()
        val result = block(map[playlistId]) { songsToAdd, songsToRemove, subtitles, beforeAdding ->
            removedKeys += songsToRemove.map { it.stableKey() }
            applySongs(playlistId, songsToAdd, songsToRemove, subtitles, beforeAdding)
        }
        onCommitted(playlistId, removedKeys)
        return result
    }

    private suspend fun applySongs(
        playlistId: Long,
        songsToAdd: List<SongItem>,
        songsToRemove: List<SongItem>,
        subtitles: Map<String, String>,
        beforeAdding: suspend (List<SongItem>) -> Unit
    ): Pair<Int, Int> {
        val playlist = map[playlistId] ?: return 0 to 0
        val removeKeys = songsToRemove.mapTo(HashSet()) { it.stableKey() }
        val kept = playlist.songs.filterNot { it.stableKey() in removeKeys }.map { it.withMissingSubtitle(subtitles) }
        val removed = playlist.songs.size - kept.size
        val existingKeys = kept.mapTo(HashSet()) { it.stableKey() }
        // 和真实歌单一样，每次加进来都换一个新的成员标识
        val added = songsToAdd.filter { it.stableKey() !in existingKeys }
            .map { it.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", ++insertCounter))) }
        if (added.isNotEmpty()) beforeAdding(added)
        if (failNextWrite) throw IOException("playlist write failed")
        map[playlistId] = playlist.copy(songs = (added + kept).toMutableList())
        return added.size to removed
    }
}

/** 只在内存里的同步记录，跑几千轮也快；界面订阅用的那几个这里不会变 */
internal class InMemorySourceSyncDao : PlaylistSourceSyncDao {
    private val configs = LinkedHashMap<Long, LocalPlaylistSyncConfigEntity>()
    private val sources = LinkedHashMap<Pair<Long, String>, LocalPlaylistSyncSourceEntity>()
    private val tracks = LinkedHashMap<Triple<Long, String, String>, LocalPlaylistSyncManagedTrackEntity>()

    override fun observeConfigs(): Flow<List<LocalPlaylistSyncConfigEntity>> = flowOf(configs.values.toList())
    override fun observeAllSources(): Flow<List<LocalPlaylistSyncSourceEntity>> = flowOf(sources.values.toList())
    override fun observeConfig(playlistId: Long): Flow<LocalPlaylistSyncConfigEntity?> = flowOf(configs[playlistId])
    override fun observeSourcesForPlaylist(playlistId: Long): Flow<List<LocalPlaylistSyncSourceEntity>> =
        flowOf(sources.values.filter { it.playlistId == playlistId })

    override suspend fun getConfigs(): List<LocalPlaylistSyncConfigEntity> = configs.values.toList()
    override suspend fun getConfig(playlistId: Long): LocalPlaylistSyncConfigEntity? = configs[playlistId]
    override suspend fun getSourcesForPlaylist(playlistId: Long): List<LocalPlaylistSyncSourceEntity> =
        sources.values.filter { it.playlistId == playlistId }.sortedBy { it.sortOrder }

    override suspend fun getManagedTracksForPlaylist(playlistId: Long): List<LocalPlaylistSyncManagedTrackEntity> =
        tracks.values.filter { it.playlistId == playlistId }

    override suspend fun getSourceKeysWithTrackState(playlistId: Long, state: String): List<String> =
        tracks.values.filter { it.playlistId == playlistId && it.state == state }.map { it.sourceKey }.distinct()

    override suspend fun upsertConfig(config: LocalPlaylistSyncConfigEntity) {
        configs[config.playlistId] = config
    }

    override suspend fun upsertSources(sources: List<LocalPlaylistSyncSourceEntity>) {
        sources.forEach { this.sources[it.playlistId to it.sourceKey] = it }
    }

    override suspend fun upsertManagedTracks(tracks: List<LocalPlaylistSyncManagedTrackEntity>) {
        tracks.forEach { this.tracks[Triple(it.playlistId, it.sourceKey, it.identityKey)] = it }
    }

    override suspend fun deleteConfig(playlistId: Long) {
        configs.remove(playlistId)
        deleteAllSourcesForPlaylist(playlistId)
    }

    override suspend fun deleteSource(playlistId: Long, sourceKey: String) {
        sources.remove(playlistId to sourceKey)
        deleteManagedTracksForSource(playlistId, sourceKey)
    }

    override suspend fun deleteSourcesNotIn(playlistId: Long, retainedKeys: List<String>) {
        getSourcesForPlaylist(playlistId).filter { it.sourceKey !in retainedKeys }.forEach { deleteSource(playlistId, it.sourceKey) }
    }

    override suspend fun deleteAllSourcesForPlaylist(playlistId: Long) = deleteSourcesNotIn(playlistId, emptyList())

    override suspend fun deleteManagedTracksForSource(playlistId: Long, sourceKey: String) {
        tracks.values.removeAll { it.playlistId == playlistId && it.sourceKey == sourceKey }
    }

    override suspend fun clearStatusForSourceType(sourceType: String, expectedStatus: String, nextStatus: String) {
        sources.replaceAll { _, source ->
            if (source.sourceType != sourceType || source.lastStatus != expectedStatus) source
            else source.copy(lastStatus = nextStatus, lastErrorMessage = null)
        }
    }
}
