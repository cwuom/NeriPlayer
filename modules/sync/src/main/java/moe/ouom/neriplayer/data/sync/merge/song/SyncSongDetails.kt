package moe.ouom.neriplayer.data.sync.merge.song

import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.identity.identity

/**
 * 歌曲的指纹到这首歌的信息先后是什么样子，最后一个是现在的；没改过信息的歌不在里面。
 * 一个歌单可能有几千首补全过的歌，所以只记很短的指纹
 */
private typealias SongDetails = Map<String, List<String>>

/**
 * 自定义歌名、歌手、封面和歌词偏移听哪一边的，规则与桌面端 song_details.rs 相同，要改就两端一起改
 *
 * 拖动歌单会刷新全部歌单的修改时间，看歌单时间选，会把另一台设备刚改的歌名换回去。
 * 所以每个同步目标都记着改过信息的歌上次同步后是什么样子，和它不一样的那一边才是真的改过
 */
internal object SyncSongDetails {
    // 现在的样子，加上换成它之前的 4 个
    private const val VERSION_LIMIT = 5
    private const val UNEDITED = ""

    // 和任何指纹都不相等，两边都会算作改过
    private const val UNKNOWN = "?"

    /**
     * 先让两边的歌曲信息一致，后面不管歌单听哪边、歌曲用哪一份，结果都相同。
     * 没有记录（更新后第一次同步）或本来就一样时原样返回，仍按原来的规则合并。
     * [publishing] 是上传过、还不知道远端有没有收到的样子
     */
    fun agree(
        local: SyncPlaylist,
        remote: SyncPlaylist,
        recorded: SongDetails?,
        publishing: SongDetails? = null
    ): Pair<SyncPlaylist, SyncPlaylist> {
        if (recorded == null) return local to remote
        val others = firstCopies(remote.songs)
        val later = local.modifiedAt.compareTo(remote.modifiedAt)
        val fromLocal = HashMap<SongIdentity, SyncSong>()
        val fromRemote = HashMap<SongIdentity, SyncSong>()
        for ((identity, own) in firstCopies(local.songs)) {
            val other = others[identity]?.takeIf { disputed(own, it) } ?: continue
            val key = keyOf(identity)
            if (remoteWins(own, other, recorded[key], publishing?.get(key), later)) {
                fromRemote[identity] = other
            } else {
                fromLocal[identity] = own
            }
        }
        return local.withDetails(fromRemote) to remote.withDetails(fromLocal)
    }

    // 远端正是本机上传过的样子：那次其实成功了，本机和它不同就是后来又改过，听本机的。
    // 这里不看歌单时间，别的设备收到以后只要拖动过歌单，时间就会更晚
    private fun remoteWins(own: SyncSong, other: SyncSong, versions: List<String>?, sent: List<String>?, later: Int): Boolean {
        val theirs = fingerprint(other)
        if (theirs in sent.orEmpty()) return false
        val order = SyncPayloadOrder.details.compare(own, other)
        return takesRemote(fingerprint(own), theirs, versions.orEmpty(), later, order)
    }

    // 旧版写出的歌曲没有这些字段，空着不等于去掉，留给补全旧字段的规则
    private fun disputed(own: SyncSong, other: SyncSong): Boolean =
        minOf(own.syncMetadataVersion, other.syncMetadataVersion) >= CURRENT_SYNC_METADATA_VERSION &&
            SyncPayloadOrder.details.compare(own, other) != 0 && fingerprint(own) != fingerprint(other)

    /**
     * 只有一边改过就听那一边；两边都改过时歌单时间较晚的赢，时间相同就按固定的次序 [order] 选，各设备才会选出同一个。
     * 旧版在时间相同时也按这个次序选，和它混用才不会来回上传
     */
    fun takesRemote(own: String, other: String, versions: List<String>, later: Int, order: Int): Boolean {
        val current = versions.lastOrNull() ?: UNEDITED
        return when {
            own == current -> true
            other == current && !(later == 0 && alternates(own, versions)) -> false
            later == 0 -> order < 0
            else -> later < 0
        }
    }

    // 这个目标现在的样子和本机的样子都轮到过，两边时间又相同：本机没有新的改动，
    // 只是同时开着的两个同步目标在互相覆盖，不能再听本机的
    private fun alternates(own: String, versions: List<String>): Boolean {
        val earlier = versions.dropLast(1)
        return own in earlier && (versions.lastOrNull() ?: UNEDITED) in earlier
    }

    /** 同步后记下每首歌的信息；[previous] 是这个目标上一次的记录 */
    fun record(songs: List<SyncSong>, previous: SongDetails?): SongDetails = buildMap {
        for ((identity, song) in firstCopies(songs)) {
            val version = fingerprint(song)
            if (version == UNEDITED && previous.isNullOrEmpty()) continue
            val key = keyOf(identity)
            val versions = previous?.get(key)
            if (versions != null || version != UNEDITED) put(key, followedBy(versions, version))
        }
    }

    /**
     * 上传已经生效、本机却没有写回时，两边一样的歌曲信息先记下。
     * 以前没有记录时，不一样的只能记成不清楚，下次仍看歌单时间
     */
    fun confirm(recorded: SongDetails?, local: List<SyncSong>, published: List<SyncSong>): SongDetails {
        val details = recorded.orEmpty().toMutableMap()
        for ((key, shared) in sharedVersions(recorded.orEmpty(), local, published)) {
            val current = shared ?: if (recorded == null) UNKNOWN else continue
            details[key] = followedBy(details[key], current)
        }
        return details
    }

    /** 上传前把和上次同步后不一样的歌曲信息加进 [sent]；连着几次没等到结果时都留着，什么都没有时返回 null */
    fun publishing(recorded: SongDetails?, sent: SongDetails?, local: List<SyncSong>, published: List<SyncSong>): SongDetails? {
        if (recorded == null) return sent
        val next = sent.orEmpty().toMutableMap()
        for ((key, shared) in sharedVersions(recorded, local, published)) {
            if (shared == null || shared == (recorded[key]?.lastOrNull() ?: UNEDITED)) continue
            next[key] = followedBy(next[key], shared)
        }
        return next.ifEmpty { null }
    }

    // 每首改过信息的歌在本机和要上传的两份里是不是同一个样子；不一样时为 null，要上传的来自远端，本机还没有写回
    private fun sharedVersions(recorded: SongDetails, local: List<SyncSong>, published: List<SyncSong>): Map<String, String?> {
        val own = record(local, null)
        val sent = record(published, null)
        return (recorded.keys + own.keys + sent.keys).associateWith { key ->
            if (own[key] == sent[key]) own[key]?.last() ?: UNEDITED else null
        }
    }

    fun followedBy(versions: List<String>?, version: String): List<String> = when {
        versions == null -> listOf(version)
        versions.lastOrNull() == version -> versions
        else -> (versions + version).takeLast(VERSION_LIMIT)
    }

    // 同一首歌有两份时以第一份为准，与合并时去重一致
    private fun firstCopies(songs: List<SyncSong>): Map<SongIdentity, SyncSong> = buildMap {
        for (song in songs) {
            val identity = song.identity()
            if (identity !in this) put(identity, song)
        }
    }

    private fun SyncPlaylist.withDetails(sources: Map<SongIdentity, SyncSong>): SyncPlaylist =
        if (sources.isEmpty()) this else copy(songs = songs.map { song -> sources[song.identity()]?.let { song.withDetailsOf(it) } ?: song })

    /** 只看用户自己能改的几项，都没改过时为空；算法与桌面端相同 */
    fun fingerprint(song: SyncSong): String {
        val texts = listOf(song.customName, song.customArtist, song.customCoverUrl)
            .map { text -> text?.takeUnless(String::isBlank).orEmpty() }
        if (song.userLyricOffsetMs == 0L && texts.all(String::isEmpty)) return UNEDITED
        return SyncPlaylistBaseline.shortDigest((texts + song.userLyricOffsetMs.toString()).joinToString("\u0000"))
    }

    // 检查点里不留可读的专辑名和媒体地址
    private fun keyOf(identity: SongIdentity): String = SyncPlaylistBaseline.shortDigest(identity.stableKey())
}

private fun SyncSong.withDetailsOf(source: SyncSong): SyncSong = copy(
    customName = source.customName,
    customArtist = source.customArtist,
    customCoverUrl = source.customCoverUrl,
    originalName = source.originalName,
    originalArtist = source.originalArtist,
    originalCoverUrl = source.originalCoverUrl,
    userLyricOffsetMs = source.userLyricOffsetMs
)
