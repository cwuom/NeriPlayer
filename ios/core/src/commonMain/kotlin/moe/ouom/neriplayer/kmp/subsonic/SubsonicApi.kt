package moe.ouom.neriplayer.kmp.subsonic

import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.kmp.crypto.Md5
import moe.ouom.neriplayer.kmp.crypto.secureRandomHex
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.model.albumPosition
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.appendQuery
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.net.string

/** 密码只存在系统钥匙串里，这个对象不写进数据库 */
@Serializable
data class ServerAccount(
    val id: String,
    val name: String,
    val baseUrl: String,
    val username: String,
    val password: String
) {
    // 不让密码跟着日志或调试输出跑出去
    override fun toString(): String = "ServerAccount(id=$id, name=$name)"
}

/** Navidrome、Subsonic 等自建音乐服务器 */
internal class SubsonicApi(private val http: HttpTransport) {
    private val lock = Mutex()
    private var accounts: List<ServerAccount> = emptyList()

    suspend fun setAccounts(value: List<ServerAccount>) = lock.withLock { accounts = value }

    private suspend fun account(id: String): ServerAccount =
        lock.withLock { accounts.firstOrNull { it.id == id } }
            ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "music server account is gone")

    suspend fun ping(account: ServerAccount) {
        call(account, "ping")
    }

    suspend fun search(accountId: String, keyword: String, kind: SearchKind, page: Int): SearchPage {
        val account = account(accountId)
        fun window(target: SearchKind, name: String) = mapOf(
            "${name}Count" to (if (kind == target) PAGE_SIZE else 0).toString(),
            "${name}Offset" to (if (kind == target) page * PAGE_SIZE else 0).toString()
        )
        val result = call(
            account, "search3",
            mapOf("query" to keyword) + window(SearchKind.SONGS, "song") +
                window(SearchKind.ALBUMS, "album") + window(SearchKind.ARTISTS, "artist")
        )["searchResult3"]
        val songs = result.list("song").mapNotNull { it.toSong(account) }
        val collections = when (kind) {
            SearchKind.ALBUMS -> result.list("album").mapNotNull { it.toAlbum(account) }
            SearchKind.ARTISTS -> result.list("artist").mapNotNull { it.toArtist(account) }
            else -> emptyList()
        }
        return SearchPage(songs, collections, hasMore = maxOf(songs.size, collections.size) >= PAGE_SIZE)
    }

    suspend fun albums(accountId: String, type: String, page: Int = 0, size: Int = 30): List<CollectionRef> {
        val account = account(accountId)
        return call(
            account, "getAlbumList2",
            mapOf("type" to type, "size" to size.toString(), "offset" to (page * size).toString())
        )["albumList2"].list("album").mapNotNull { it.toAlbum(account) }
    }

    suspend fun artists(accountId: String): List<CollectionRef> {
        val account = account(accountId)
        return call(account, "getArtists")["artists"].list("index").flatMap { it.list("artist") }.mapNotNull { it.toArtist(account) }
    }

    suspend fun randomSongs(accountId: String, size: Int = 30): List<Song> {
        val account = account(accountId)
        return call(account, "getRandomSongs", mapOf("size" to size.toString()))["randomSongs"]
            .list("song").mapNotNull { it.toSong(account) }
    }

    /** 在服务器上加了星标的歌 */
    suspend fun favorites(accountId: String): List<Song> {
        val account = account(accountId)
        return call(account, "getStarred2")["starred2"].list("song").mapNotNull { it.toSong(account) }.distinctBy { it.id }
    }

    suspend fun playlists(accountId: String): List<CollectionRef> {
        val account = account(accountId)
        return call(account, "getPlaylists")["playlists"].list("playlist").mapNotNull { item ->
            CollectionRef(
                platform = Platform.SUBSONIC,
                kind = CollectionKind.PLAYLIST,
                id = "${account.id}/${item.string("id") ?: return@mapNotNull null}",
                title = item.string("name") ?: return@mapNotNull null,
                subtitle = item.string("owner").orEmpty(),
                coverUrl = coverReference(account, item.string("coverArt")),
                trackCount = item.int("songCount") ?: 0
            )
        }
    }

    suspend fun detail(ref: CollectionRef): CollectionDetail {
        val account = account(ref.id.substringBefore('/'))
        val id = mapOf("id" to ref.id.substringAfter('/'))
        return when (ref.kind) {
            CollectionKind.ARTIST -> {
                val artist = call(account, "getArtist", id)["artist"]
                CollectionDetail(
                    artist.toArtist(account) ?: ref,
                    sections = listOf(DetailSection(SectionKind.ALBUMS, artist.list("album").mapNotNull { it.toAlbum(account) }))
                )
            }
            CollectionKind.PLAYLIST -> {
                val playlist = call(account, "getPlaylist", id)["playlist"]
                CollectionDetail(ref, playlist.string("comment").orEmpty(), playlist.list("entry").mapNotNull { it.toSong(account) }.distinctBy { it.id })
            }
            else -> {
                val album = call(account, "getAlbum", id)["album"]
                CollectionDetail(album.toAlbum(account) ?: ref, songs = album.list("song").mapNotNull { it.toSong(account) })
            }
        }
    }

    suspend fun resolve(song: Song): ResolvedStream {
        val account = account(song.id.substringBefore('/'))
        val songId = song.id.substringAfter('/')
        val info = call(account, "getSong", mapOf("id" to songId))["song"]
        val suffix = info.string("suffix")?.lowercase() ?: "mp3"
        // 系统播放器解不了的格式让服务器转成 MP3，其余一律要原文件
        val transcode = suffix !in PLAYABLE_SUFFIXES
        return ResolvedStream(
            url = authorizedUrl(
                account, "stream",
                mapOf("id" to songId) + if (transcode) mapOf("format" to "mp3", "maxBitRate" to "320") else mapOf("format" to "raw")
            ),
            mimeType = if (transcode) "audio/mpeg" else info.string("contentType"),
            fileExtension = if (transcode) "mp3" else suffix,
            contentLength = if (transcode) 0L else info.long("size") ?: 0L,
            bitrateKbps = if (transcode) 320 else info.int("bitRate") ?: 0,
            cacheKey = "subsonic-${song.id.replace('/', '-')}-${info.long("size") ?: 0}${if (transcode) "-mp3" else ""}",
            resolvedAtMs = Clock.System.now().toEpochMilliseconds()
        )
    }

    /** 记到服务器的最近播放和常听里，[playedAtMs] 是开始听的时刻 */
    suspend fun scrobble(song: Song, playedAtMs: Long) {
        val account = account(song.id.substringBefore('/'))
        call(account, "scrobble", mapOf("id" to song.id.substringAfter('/'), "submission" to "true", "time" to playedAtMs.toString()))
    }

    /** 返回可直接交给歌词解析器的 LRC 文本 */
    suspend fun lyrics(song: Song): String? {
        val account = account(song.id.substringBefore('/'))
        val tracks = call(account, "getLyricsBySongId", mapOf("id" to song.id.substringAfter('/')))["lyricsList"]
            .list("structuredLyrics")
        val track = tracks.firstOrNull { it.string("synced") == "true" } ?: tracks.firstOrNull() ?: return null
        val synced = track.string("synced") == "true"
        val offset = track.long("offset") ?: 0L
        return track.list("line").joinToString("\n") { line ->
            val text = line.string("value").orEmpty()
            if (synced) "[${lrcTimestamp(((line.long("start") ?: 0L) - offset).coerceAtLeast(0L))}]$text" else text
        }.takeIf { it.isNotBlank() }
    }

    /** 封面地址里不能存登录令牌，存成 `subsonic-cover:` 引用，显示时再换成真正的地址 */
    suspend fun coverUrl(reference: String, size: Int): String? {
        val body = reference.removePrefix(COVER_SCHEME).takeIf { it != reference } ?: return null
        val account = lock.withLock { accounts.firstOrNull { it.id == body.substringBefore('/') } } ?: return null
        return authorizedUrl(account, "getCoverArt", mapOf("id" to body.substringAfter('/'), "size" to size.toString()))
    }

    private fun coverReference(account: ServerAccount, id: String?): String? = id?.let { "$COVER_SCHEME${account.id}/$it" }

    private suspend fun call(account: ServerAccount, method: String, params: Map<String, String> = emptyMap()): JsonObject =
        withContext(Dispatchers.Default) {
            val response = http.execute(HttpRequest(authorizedUrl(account, method, params))).requireSuccess("music server")
            val root = parseJsonObject(response.text())["subsonic-response"] as? JsonObject
                ?: throw NeriException(ErrorKind.BAD_RESPONSE, "not a Subsonic server")
            if (root.string("status") == "ok") return@withContext root
            val code = root["error"].int("code") ?: -1
            val kind = when (code) {
                40, 41, 42, 43, 44, 50 -> ErrorKind.BAD_CREDENTIALS
                70 -> ErrorKind.UNAVAILABLE
                else -> ErrorKind.BAD_RESPONSE
            }
            throw NeriException(kind, "music server $method: code=$code")
        }

    private fun authorizedUrl(account: ServerAccount, method: String, params: Map<String, String>): String {
        val salt = secureRandomHex(8)
        val auth = mapOf(
            "u" to account.username,
            "t" to Md5.hex(account.password + salt),
            "s" to salt,
            "v" to "1.16.1",
            "c" to "NeriPlayer",
            "f" to "json"
        )
        return appendQuery("${account.baseUrl}/rest/$method.view", auth + params)
    }

    private fun JsonElement?.toSong(account: ServerAccount): Song? {
        val artist = string("artist").orEmpty()
        return Song(
            platform = Platform.SUBSONIC,
            id = "${account.id}/${string("id") ?: return null}",
            title = string("title") ?: return null,
            artist = artist,
            album = string("album").orEmpty(),
            durationMs = (long("duration") ?: 0L) * 1000L,
            coverUrl = coverReference(account, string("coverArt")),
            artists = string("artistId")?.let { listOf(ArtistRef("${account.id}/$it", artist)) }.orEmpty(),
            albumId = string("albumId")?.let { "${account.id}/$it" },
            albumPosition = albumPosition(int("discNumber"), int("track"))
        )
    }

    private fun JsonElement?.toAlbum(account: ServerAccount): CollectionRef? = CollectionRef(
        platform = Platform.SUBSONIC,
        kind = CollectionKind.ALBUM,
        id = "${account.id}/${string("id") ?: return null}",
        title = string("name") ?: return null,
        subtitle = string("artist").orEmpty(),
        coverUrl = coverReference(account, string("coverArt")),
        trackCount = int("songCount") ?: 0
    )

    private fun JsonElement?.toArtist(account: ServerAccount): CollectionRef? = CollectionRef(
        platform = Platform.SUBSONIC,
        kind = CollectionKind.ARTIST,
        id = "${account.id}/${string("id") ?: return null}",
        title = string("name") ?: return null,
        coverUrl = coverReference(account, string("coverArt")),
        trackCount = int("albumCount") ?: 0
    )

    companion object {
        const val COVER_SCHEME = "subsonic-cover:"
        private const val PAGE_SIZE = 30
        private val PLAYABLE_SUFFIXES = setOf("mp3", "m4a", "mp4", "aac", "flac", "wav", "alac", "aif", "aiff", "caf")

        /** 补全协议并去掉末尾斜杠；不认识的写法返回 null */
        fun normalizeBaseUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            val scheme = withScheme.substringBefore("://").lowercase()
            val rest = withScheme.substringAfter("://")
            if (scheme !in setOf("http", "https") || rest.substringBefore('/').isEmpty() || '?' in rest || '@' in rest) return null
            return "$scheme://$rest".removeSuffix("/rest")
        }
    }
}

internal fun lrcTimestamp(ms: Long): String {
    fun pad(value: Long, width: Int) = value.toString().padStart(width, '0')
    return "${pad(ms / 60_000, 2)}:${pad(ms / 1000 % 60, 2)}.${pad(ms % 1000, 3)}"
}
