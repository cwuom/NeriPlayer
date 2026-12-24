package moe.ouom.neriplayer.kmp.library

import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.engine.BiliVideoIds
import moe.ouom.neriplayer.data.sync.engine.ServerSongs
import moe.ouom.neriplayer.data.sync.engine.YouTubeSongs
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi

/**
 * iOS 的歌和安卓同步数据里的歌互相换算。
 *
 * 安卓用数字编号认歌，B 站是 av 号，YouTube 和自建服务器是算出来的数字；iOS 用平台自己的标识
 */
internal object SongMapping {
    /** 本地文件只在本机有意义，没有对应的同步记录 */
    fun toSync(song: Song): SyncSong? = when (song.platform) {
        Platform.LOCAL -> null
        Platform.NETEASE -> song.id.toLongOrNull()?.let { id ->
            song.base(id).copy(albumId = song.albumId?.toLongOrNull() ?: 0L, channelId = NETEASE, audioId = song.id)
        }
        Platform.BILIBILI -> BiliVideoIds.toAid(song.id)?.let { aid ->
            val part = song.partId.takeIf { it > 0 }?.toString()
            song.base(aid).copy(album = "$BILI_ALBUM${part.orEmpty()}|${song.id}", channelId = BILIBILI, audioId = aid.toString(), subAudioId = part)
        }
        Platform.YOUTUBE -> song.base(YouTubeSongs.numericId(song.id))
            .copy(mediaUri = YouTubeSongs.mediaUri(song.id), channelId = YOUTUBE, audioId = song.id)
        Platform.SUBSONIC -> if (song.isStation) station(song) else ServerSongs.reference(song.id.substringBefore('/'), song.id.substringAfter('/'))?.let { ref ->
            song.base(ref.numericId).copy(
                coverUrl = song.coverUrl?.let(::toServerCover), mediaUri = ref.mediaUri, channelId = SERVER, audioId = ref.audioId
            )
        }
        Platform.MOD -> ModSongRef.fromAudioId(song.id)?.let { ref ->
            song.base(ref.numericId).copy(mediaUri = ref.mediaUri, channelId = ModSongRef.CHANNEL, audioId = ref.audioId)
        }
    }

    private fun station(song: Song): SyncSong? {
        val place = song.id.removePrefix(Song.STATION)
        val item = ServerSongs.station(place.substringBefore('/'), place.substringAfter('/'), song.title, song.artist, song.coverUrl?.let(::toServerCover))
            ?: return null
        return song.base(item.id).copy(coverUrl = item.coverUrl, durationMs = 0, mediaUri = item.mediaUri, channelId = SERVER, audioId = item.audioId)
    }

    fun toSong(sync: SyncSong): Song {
        val shown = Song(
            platform = Platform.LOCAL,
            id = "$UNSUPPORTED${sync.stableKey()}",
            title = sync.customName.orIfBlank(sync.name),
            artist = sync.customArtist.orIfBlank(sync.artist),
            album = sync.album,
            durationMs = sync.durationMs,
            coverUrl = sync.customCoverUrl.orIfBlank(sync.coverUrl.orEmpty()).ifBlank { null }
        )
        (ModSongRef.fromAudioId(sync.audioId.takeIf { sync.channelId == ModSongRef.CHANNEL }) ?: ModSongRef.fromMediaUri(sync.mediaUri))?.let {
            return shown.copy(platform = Platform.MOD, id = it.audioId)
        }
        ServerSongs.find(sync.mediaUri, sync.audioId.takeIf { sync.channelId == SERVER })?.let { (profile, id) ->
            return shown.copy(platform = Platform.SUBSONIC, id = "$profile/$id", coverUrl = shown.coverUrl?.let(::fromServerCover))
        }
        ServerSongs.findStation(sync.mediaUri)?.let { (profile, id) ->
            return shown.copy(platform = Platform.SUBSONIC, id = "${Song.STATION}$profile/$id", durationMs = 0, coverUrl = shown.coverUrl?.let(::fromServerCover))
        }
        YouTubeSongs.videoId(sync.mediaUri, sync.audioId.takeIf { sync.channelId == YOUTUBE })?.let { videoId ->
            return shown.copy(platform = Platform.YOUTUBE, id = videoId)
        }
        if (sync.channelId == BILIBILI || sync.album.startsWith("Bilibili")) return bilibili(sync, shown) ?: shown
        val neteaseId = when {
            sync.channelId == NETEASE -> sync.audioId?.toLongOrNull() ?: sync.id
            // 早期版本不写来源，没有地址的歌都来自网易云
            sync.channelId.isNullOrBlank() && sync.mediaUri.isNullOrBlank() -> sync.id
            else -> 0L
        }
        if (neteaseId <= 0L) return shown
        return shown.copy(
            platform = Platform.NETEASE, id = neteaseId.toString(),
            album = sync.album.removePrefix("Netease").trimStart(' ', '-', ':', '_', '|'),
            albumId = sync.albumId.takeIf { it > 0 }?.toString()
        )
    }

    private fun bilibili(sync: SyncSong, shown: Song): Song? {
        val parts = sync.album.split('|')
        val named = listOfNotNull(sync.audioId, parts.getOrNull(2)).firstOrNull { it.startsWith("BV") }
        val bvid = named ?: BiliVideoIds.toBvid(sync.audioId?.toLongOrNull() ?: sync.id) ?: return null
        val part = sync.subAudioId?.toLongOrNull() ?: parts.getOrNull(1)?.toLongOrNull() ?: 0L
        return shown.copy(platform = Platform.BILIBILI, id = bvid, album = "", partId = part.coerceAtLeast(0L))
    }

    fun toSong(stat: SyncTrackStat): Song = toSong(
        SyncSong(id = stat.id, name = stat.name, artist = stat.artist, album = stat.album, albumId = stat.albumId,
            durationMs = stat.durationMs, coverUrl = stat.coverUrl, mediaUri = stat.mediaUri, channelId = channelOf(stat.identityKey))
    )

    fun toSong(bucket: SyncPlaybackStatBucket): Song = toSong(
        SyncTrackStat(identityKey = bucket.identityKey, id = bucket.id, name = bucket.name, artist = bucket.artist, album = bucket.album,
            albumId = bucket.albumId, durationMs = bucket.durationMs, coverUrl = bucket.coverUrl, mediaUri = bucket.mediaUri)
    )

    /** 统计按这个键归到同一首歌；本地文件用自己的键，不会和同步来的撞上 */
    fun identityKey(song: Song): String = toSync(song)?.stableKey() ?: song.key

    fun isUnsupported(song: Song): Boolean = song.platform == Platform.LOCAL && song.id.startsWith(UNSUPPORTED)

    /** 键的格式是 `编号|来源|地址`，早期数据的第二段是专辑名 */
    private fun channelOf(identityKey: String): String? =
        identityKey.substringAfter('|', "").substringBefore('|').takeIf { it in setOf(NETEASE, BILIBILI, YOUTUBE, SERVER, ModSongRef.CHANNEL) }

    private fun Song.base(id: Long) = SyncSong(
        id = id, name = title, artist = artist, album = album, durationMs = durationMs,
        coverUrl = coverUrl?.takeIf { it.startsWith("http") }, syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION
    )

    /** 从安卓同步来的封面本来就是网址，原样还回去 */
    private fun toServerCover(reference: String): String? {
        val body = reference.removePrefix(SubsonicApi.COVER_SCHEME).takeIf { it != reference } ?: return reference.takeIf { it.startsWith("http") }
        return ServerSongs.coverUrl(body.substringBefore('/'), body.substringAfter('/'))
    }

    private fun fromServerCover(url: String): String =
        ServerSongs.findCover(url)?.let { (profile, id) -> "${SubsonicApi.COVER_SCHEME}$profile/$id" } ?: url

    private fun String?.orIfBlank(other: String): String = if (isNullOrBlank()) other else this

    private const val NETEASE = "netease"
    private const val BILIBILI = "bilibili"
    private const val YOUTUBE = "youtube_music"
    private const val SERVER = "subsonic"
    private const val BILI_ALBUM = "Bilibili|"
    private const val UNSUPPORTED = "sync-"
}
