package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.data.identity.remoteNeteaseSongIdOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType

internal data class NeteaseLink(val remoteId: Long, val ownerId: Long, val generation: String = UUID.randomUUID().toString())

/** 只记本机主动添加的成员标识。整张歌单做差会把旧歌、恢复的备份和其他来源的歌也发出去 */
internal class NeteaseLinkRecords(open: () -> SharedPreferences) {
    private val prefs by lazy(open)
    private val revision = MutableStateFlow(0)
    val additions = MutableSharedFlow<Long>(extraBufferCapacity = 64)

    fun observe(id: Long) = revision.map { link(id)?.remoteId }.flowOn(Dispatchers.IO)

    @Synchronized
    fun link(id: Long): NeteaseLink? {
        val generation = prefs.getString("link:$id", null) ?: return null
        return NeteaseLink(prefs.getLong("remote:$id", 0), prefs.getLong("owner:$id", 0), generation)
    }

    @Synchronized
    fun set(id: Long, link: NeteaseLink?) {
        prefs.edit {
            if (link == null) {
                remove("link:$id")
                remove("remote:$id")
                remove("owner:$id")
            } else {
                putString("link:$id", link.generation)
                putLong("remote:$id", link.remoteId)
                putLong("owner:$id", link.ownerId)
            }
            remove("pending:$id")
            remove("shared:$id")
            remove("waiting:$id")
            remove("attempts:$id")
        }
        revision.update { it + 1 }
    }

    @Synchronized
    fun record(id: Long, songs: List<SongItem>) {
        if (songs.isEmpty() || link(id) == null) return
        val tokens = songs.mapNotNull { it.uploadToken() }
        if (tokens.isEmpty()) return
        prefs.edit { putStringSet("pending:$id", pending(id) + tokens) }
        additions.tryEmit(id)
    }

    @Synchronized
    fun pending(id: Long): Set<String> = prefs.getStringSet("pending:$id", null).orEmpty()

    /** 两边确实都见过的同一份成员，重加后的新成员要等下次确认 */
    fun sharedKeys(id: Long, songs: List<SongItem>): Set<String> {
        val shared = prefs.getStringSet("shared:$id", null).orEmpty()
        return songs.filter { it.memberToken() in shared }.mapTo(HashSet()) { it.stableKey() }
    }

    /** 用成员标识区分同一首歌先后两次写入，旧写入过期不能清除重加后的撤销保护 */
    fun previousWrites(id: Long): Set<String> = prefs.getStringSet("waiting:$id", null).orEmpty()

    fun rememberShared(
        id: Long,
        songs: List<SongItem>,
        sourceKey: String,
        plan: PlaylistSourceReconcilePlan,
        writesAtStart: Set<String>
    ) {
        val members = plan.nextTracksBySource[sourceKey].orEmpty().keys
        val shared = songs.mapNotNullTo(HashSet()) { song ->
            val key = song.stableKey()
            if (key in members || key in plan.retainedSharedKeys) song.memberToken() else null
        }
        val waiting = previousWrites(id)
        if (waiting.isNotEmpty() || shared != prefs.getStringSet("shared:$id", null).orEmpty()) {
            prefs.edit {
                putStringSet("shared:$id", shared)
                val remaining = (waiting - writesAtStart).filterNotTo(HashSet()) { it.waitingSongKey() in members }
                putStringSet("waiting:$id", remaining)
            }
        }
    }

    private fun attempts(id: Long) = prefs.getStringSet("attempts:$id", null).orEmpty()

    /** 部分读取也可能看到刚上传的歌，在完整核对前不能把它当新歌导回本地 */
    fun waiting(id: Long): Set<String> =
        (previousWrites(id) + attempts(id)).mapTo(HashSet()) { it.waitingSongKey() }

    /** 请求前先保留成员标识，响应丢失或协程取消后仍能核对用户已撤销的歌曲 */
    @Synchronized
    fun prepare(
        id: Long,
        link: NeteaseLink,
        pending: Set<String>,
        candidates: Map<Long, String>,
        remoteIds: Set<Long>
    ): Map<Long, String> {
        if (link(id) != link) return emptyMap()
        val wanted = candidates.filterKeys { it !in remoteIds }
        val sending = wanted.values.toSet()
        val confirmed = (attempts(id) + candidates.values).filter { it.songId() in remoteIds }
        prefs.edit {
            putStringSet("pending:$id", (pending(id) - pending) + sending)
            putStringSet("attempts:$id", sending)
            putStringSet("waiting:$id", previousWrites(id) + confirmed)
        }
        return wanted
    }

    @Synchronized
    fun settle(id: Long, link: NeteaseLink, tokens: Set<String>) {
        if (link(id) != link || tokens.isEmpty()) return
        prefs.edit {
            putStringSet("pending:$id", pending(id) - tokens)
            putStringSet("attempts:$id", attempts(id) - tokens)
            putStringSet("waiting:$id", previousWrites(id) + tokens)
        }
    }

    companion object {
        @Volatile private var instance: NeteaseLinkRecords? = null

        fun get(context: Context): NeteaseLinkRecords = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: NeteaseLinkRecords { app.getSharedPreferences("netease_playlist_links", Context.MODE_PRIVATE) }
                .also { instance = it }
        }
    }
}

private fun String.songId() = substringBefore(':').toLong()

private fun String.waitingSongKey(): String {
    // 旧记录已经是歌曲键，只有新记录才带成员标识
    val remoteId = substringBefore(':').toLongOrNull() ?: return this
    return SongIdentity(remoteId, "netease", null).stableKey()
}

private fun SongItem.memberToken(): String? {
    // 播放兼容层会把来源空白的旧曲目猜成网易云，向账号写入和跟随移除都不能靠猜
    val explicit = if (channelId.isNullOrBlank()) album.startsWith(SongSourceTags.NETEASE) else channelId.equals("netease", true)
    if (!explicit || FavoritesPlaylist.isNeteasePodcastEpisode(this)) return null
    val tokens = syncMembershipTokens.orEmpty()
    if (tokens.size > 1) return null
    val songId = remoteNeteaseSongIdOrNull() ?: return null
    val token = tokens.singleOrNull() ?: return "legacy:$songId"
    return "$songId:${token.deviceId}:${token.counter}"
}

private fun SongItem.uploadToken(): String? {
    if (syncMembershipTokens?.singleOrNull() == null) return null
    return memberToken()
}

internal class NeteaseSourceLink(
    val records: NeteaseLinkRecords,
    val ownerId: suspend (Long) -> Long?,
    private val add: suspend (Long, Long, List<Long>, () -> Boolean) -> Set<Long>
) {
    fun retainEnabled(id: Long, config: PlaylistSyncConfig?) {
        val link = records.link(id) ?: return
        if (config?.canLink(link.remoteId) != true) records.set(id, null)
    }

    suspend fun upload(
        source: PlaylistSyncSource,
        snapshot: PlaylistSourceFetchResult,
        current: () -> LocalPlaylist?,
        onWriteFailed: () -> Unit,
        refresh: suspend () -> PlaylistSourceFetchResult
    ): PlaylistSourceFetchResult {
        if (snapshot !is PlaylistSourceFetchResult.Updated || !snapshot.complete) return snapshot
        val id = source.playlistId
        val link = records.link(id)?.takeIf { it.remoteId == source.remoteId } ?: return snapshot
        val pending = records.pending(id)
        if (pending.isEmpty() || records.link(id) != link) return snapshot
        val remoteIds = snapshot.memberIds()
        val candidates = current()?.songs.orEmpty().pendingSongs(pending)
        val wanted = records.prepare(id, link, pending, candidates, remoteIds)
        if (wanted.isEmpty()) return snapshot
        val sent = runCatchingNonCancellation {
            add(link.remoteId, link.ownerId, wanted.keys.toList()) {
                records.link(id) == link && current()?.songs?.pendingSongs(pending)?.entries?.containsAll(wanted.entries) == true
            }
        }.getOrElse { emptySet() }
        // 写失败不影响刚读到的云端增删
        if (sent.isEmpty()) {
            onWriteFailed()
            return snapshot
        }
        // 云端接受后就不重复写。读回时仍没看到，只提示未同步完整，避免用户刚删的歌又被加回去
        records.settle(id, link, sent.mapNotNullTo(HashSet()) { wanted[it] })
        val latest = refresh()
        if (latest !is PlaylistSourceFetchResult.Updated || !latest.complete) return latest
        val visible = latest.memberIds()
        if (!visible.containsAll(wanted.keys)) onWriteFailed()
        val confirmed = wanted.filterKeys { it !in sent && it in visible }
        records.settle(id, link, confirmed.values.toSet())
        return latest
    }
}

internal fun PlaylistSyncConfig.canLink(remoteId: Long): Boolean = autoSyncEnabled && enabledSources.any {
    it.sourceType == PlaylistSyncSourceType.NETEASE_PLAYLIST && it.remoteId == remoteId && remoteId > 0L
}

private fun PlaylistSourceFetchResult.Updated.memberIds() = (songs + unavailableSongs).mapTo(HashSet()) { it.id }

private fun List<SongItem>.pendingSongs(pending: Set<String>): Map<Long, String> = buildMap {
    for (song in this@pendingSongs) {
        val token = song.uploadToken() ?: continue
        if (token in pending) put(token.songId(), token)
    }
}
