package moe.ouom.neriplayer.kmp.netease

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.path
import moe.ouom.neriplayer.kmp.net.string

data class SongAward(val title: String, val detail: String)

data class SongCredit(val role: String, val names: List<String>)

/** 一首歌的百科；平台没给的一律留空，不做推断 */
data class SongEncyclopedia(
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val language: String? = null,
    /** 0 表示平台没给 */
    val bpm: Int = 0,
    val credits: List<SongCredit> = emptyList(),
    val awards: List<SongAward> = emptyList(),
    /** 出现过的影视和节目 */
    val appearances: List<String> = emptyList(),
    val album: CollectionRef? = null,
    val albumCompany: String? = null,
    /** 0 表示平台没给 */
    val publishedAt: Long = 0,
    val artist: CollectionRef? = null,
    val artistDescription: String = "",
    val artistSongs: Int = 0,
    val artistAlbums: Int = 0,
    val similarSongs: List<Song> = emptyList(),
    val relatedPlaylists: List<CollectionRef> = emptyList()
)

/** 音乐百科，都不用登录 */
internal class NeteaseEncyclopedia(private val transport: NeteaseTransport, private val api: NeteaseApi) {
    /** 平台没有收录这首歌时返回空 */
    suspend fun load(songId: String): SongEncyclopedia? = coroutineScope {
        val root = transport.api("/song/play/about/block/page", mapOf("songId" to songId)).requireNeteaseOk("encyclopedia")
        val blocks = root["data"].list("blocks").associateBy { it.string("code") }
        val basic = blocks["SONG_PLAY_ABOUT_SONG_BASIC"] ?: return@coroutineScope null
        // 下面几项都是锦上添花，单独失败只少一块内容
        val credits = async { runCatchingApi { credits(songId) }.orEmpty() }
        val detail = async {
            runCatchingApi { transport.api("/song/detail", mapOf("ids" to "[$songId]")).requireNeteaseOk("song detail").list("songs").firstOrNull() }
        }
        val similar = async { runCatchingApi { api.songDetails(resourceIds(blocks["SONG_PLAY_ABOUT_SIMILAR_SONG"], "SONG")) }.orEmpty() }
        val album = detail.await()["album"]
        val artist = detail.await().list("artists").firstOrNull()?.string("id")?.takeIf { it != "0" }?.let { id ->
            runCatchingApi { transport.api("/artist/head/info/get", mapOf("id" to id)).path("data", "artist") }
        }
        summary(basic.list("creatives")).copy(
            credits = credits.await(),
            album = album.toNeteaseAlbum(),
            albumCompany = album.string("company"),
            publishedAt = (album.long("publishTime") ?: detail.await().long("publishTime") ?: 0L).coerceAtLeast(0L),
            artist = artist.toNeteaseArtist(),
            artistDescription = artist.string("briefDesc").orEmpty(),
            artistSongs = artist.int("musicSize") ?: 0,
            artistAlbums = artist.int("albumSize") ?: 0,
            similarSongs = similar.await(),
            relatedPlaylists = blocks["SONG_PLAY_ABOUT_RELATED_PLAYLIST"].resources().mapNotNull { it.toRelatedPlaylist() }.distinctBy { it.key }
        )
    }

    private fun summary(creatives: List<JsonElement>): SongEncyclopedia {
        fun of(type: String) = creatives.filter { it.string("creativeType") == type }
        fun titles(type: String) = of(type).flatMap { it.list("resources") }.mapNotNull { it["uiElement"]["mainTitle"].string("title") }
        fun link(type: String) = of(type).firstNotNullOfOrNull { item -> item["uiElement"].list("textLinks").firstNotNullOfOrNull { it.string("text") } }
        return SongEncyclopedia(
            genres = titles("songTag"),
            tags = titles("songBizTag"),
            language = link("language"),
            bpm = link("bpm")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            awards = of("songAward").flatMap { it.list("resources") }.mapNotNull { award ->
                val element = award["uiElement"]
                element["mainTitle"].string("title")?.let { title ->
                    SongAward(title, element.list("subTitles").mapNotNull { it.string("title") }.joinToString(" "))
                }
            },
            appearances = titles("entertainment")
        )
    }

    private suspend fun credits(songId: String): List<SongCredit> =
        transport.api("/song/creators", mapOf("songId" to songId)).requireNeteaseOk("creators")["data"].list("songCreatorsRoleVos").mapNotNull { role ->
            val names = role.list("creatorMetaVOS").mapNotNull { it.string("artistName") }.distinct()
            role.string("roleName")?.takeIf { names.isNotEmpty() }?.let { SongCredit(it, names) }
        }

    private fun JsonElement?.resources(): List<JsonElement> = list("creatives").flatMap { it.list("resources") }

    private fun resourceIds(block: JsonElement?, type: String): List<Long> =
        block.resources().filter { it.string("resourceType") == type }.mapNotNull { it.long("resourceId") }.distinct()

    private fun JsonElement.toRelatedPlaylist(): CollectionRef? {
        if (string("resourceType") != "PLAYLIST") return null
        val id = string("resourceId") ?: return null
        val element = this["uiElement"]
        return CollectionRef(
            platform = Platform.NETEASE, kind = CollectionKind.PLAYLIST,
            id = id, title = element["mainTitle"].string("title") ?: return null,
            coverUrl = element.list("images").firstOrNull().string("imageUrl")?.replace("http://", "https://"),
            playCount = this["resourceExt"].long("playCount") ?: 0L
        )
    }
}
