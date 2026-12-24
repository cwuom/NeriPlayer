package moe.ouom.neriplayer.mod.audio

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 歌曲在应用与模组之间的 JSON 格式
 *
 * 这是公开契约：字段只增不改名。应用内部的歌曲结构怎么变都在这里消化，模组看不到。
 * 本地路径、服务器地址和带凭据的链接不会交给模组
 */
object ModSongs {
    const val SOURCE_NETEASE = "netease"
    const val SOURCE_BILIBILI = "bilibili"
    const val SOURCE_YOUTUBE = "youtube"
    const val SOURCE_SERVER = "server"
    const val SOURCE_LOCAL = "local"
    private const val MAX_TEXT_CHARS = 512
    private const val MAX_ARTISTS = 20
    private const val MAX_BADGES = 3
    private const val MAX_BADGE_CHARS = 16
    private const val MAX_TONE_CHARS = 32
    private const val MAX_REASON_CHARS = 200
    private const val MAX_DURATION_MILLIS = 7.0 * 24 * 60 * 60 * 1000
    private val localSchemes = listOf("content://", "file://", "android.resource://", "/")

    fun describe(song: SongItem): JsonObject {
        val source = sourceOf(song)
        return buildJsonObject {
            put("id", idOf(song, source))
            put("source", source)
            if (source == SOURCE_BILIBILI) song.subAudioId?.let { put("partId", it) }
            put("title", song.customName ?: song.name)
            put("artist", song.customArtist ?: song.artist)
            put("album", albumOf(song, source))
            song.modInfo?.let { describe(it) }
            put("durationMs", song.durationMs)
            put("coverUrl", publicCover(song.customCoverUrl ?: song.coverUrl))
        }
    }

    /** 文字还放在 artist 和 album 里，以前的脚本读到的和原来一样 */
    private fun JsonObjectBuilder.describe(info: ModSongInfo) {
        if (info.artists.isNotEmpty()) putJsonArray("artists") {
            info.artists.forEach { artist ->
                addJsonObject {
                    put("id", artist.id)
                    put("name", artist.name)
                }
            }
        }
        info.albumId?.let { put("albumId", it) }
    }

    /** 换源得到的音频按原来的歌单独缓存 */
    internal fun identity(song: SongItem): String =
        "${sourceOf(song)}-${song.audioId ?: song.id}" + song.subAudioId?.let { "-$it" }.orEmpty()

    /** 内置平台用平台名，模组歌曲用模组标识 */
    fun sourceOf(song: SongItem): String {
        ModSongRef.from(song)?.let { return it.modId }
        val media = song.mediaUri.orEmpty()
        return when {
            song.isServerSong() -> SOURCE_SERVER
            isLocal(song, media) -> SOURCE_LOCAL
            song.channelId == ListenTogetherChannels.YOUTUBE_MUSIC || media.startsWith("ytmusic://") ||
                media.startsWith("https://music.youtube.com/") -> SOURCE_YOUTUBE
            song.channelId == ListenTogetherChannels.BILIBILI ||
                song.album.startsWith(SongSourceTags.BILIBILI) -> SOURCE_BILIBILI
            else -> SOURCE_NETEASE
        }
    }

    private fun isLocal(song: SongItem, media: String): Boolean =
        song.channelId == ListenTogetherChannels.LOCAL || song.localFilePath != null || song.localFileName != null ||
            localSchemes.any(media::startsWith)

    private fun idOf(song: SongItem, source: String): String = when (source) {
        SOURCE_NETEASE -> song.audioId ?: song.id.toString()
        SOURCE_BILIBILI, SOURCE_YOUTUBE -> song.audioId ?: song.id.toString()
        SOURCE_SERVER, SOURCE_LOCAL ->
            ModManifestParser.sha256Hex("${song.id}|${song.album}|${song.mediaUri}").take(LOCAL_ID_CHARS)
        else -> ModSongRef.from(song)?.songId.orEmpty()
    }

    private fun albumOf(song: SongItem, source: String): String = when (source) {
        SOURCE_NETEASE -> song.album.removePrefix(SongSourceTags.NETEASE).trim(' ', '-', ':', '_', '|')
        SOURCE_BILIBILI -> song.album.takeUnless { it.startsWith(SongSourceTags.BILIBILI) }.orEmpty()
        else -> song.album
    }

    internal fun publicCover(url: String?): String? = url?.takeIf {
        val host = it.toHttpUrlOrNull()?.host ?: return@takeIf false
        host != ServerSongRef.RESOURCE_HOST
    }?.let(ModMedia::withoutFragment)

    /** 模组返回的一首歌；缺少编号或标题时返回 null */
    internal fun read(mod: InstalledMod, value: JsonElement): SongItem? {
        val song = value as? JsonObject ?: return null
        val id = song.text("id")?.takeIf(ModSongRef::isUsableId) ?: return null
        val title = song.text("title")?.takeIf(String::isNotBlank) ?: return null
        val ref = ModSongRef(mod.id, id)
        return SongItem(
            id = ref.numericId,
            name = title.take(MAX_TEXT_CHARS),
            artist = artistText(song),
            album = albumTitle(song),
            albumId = 0L,
            durationMs = durationMillis(song),
            coverUrl = cover(mod, song),
            mediaUri = ref.mediaUri,
            channelId = ModSongRef.CHANNEL,
            audioId = ref.audioId,
            modInfo = info(song)
        )
    }

    /** 内置平台的歌只要编号就能重新得到，自己存过编号的模组下次启动还能用。其他来源认不出来 */
    internal fun platformTrack(mod: InstalledMod, song: JsonObject): ListenTogetherTrack? {
        val source = song.text("source")
        val platform = platforms.firstOrNull { it.source == source } ?: return null
        val id = song.text("id")?.takeIf(platform.id::matches) ?: return null
        val part = song.text("partId")?.takeIf { source == SOURCE_BILIBILI && numericId.matches(it) }
        return ListenTogetherTrack(
            stableKey = listOfNotNull(platform.channel, id, part).joinToString(":"),
            channelId = platform.channel,
            audioId = id,
            subAudioId = part,
            name = song.text("title")?.takeIf(String::isNotBlank)?.take(MAX_TEXT_CHARS) ?: return null,
            artist = artistText(song),
            album = albumTitle(song),
            durationMs = durationMillis(song),
            coverUrl = platformCover(platform.covers, song) ?: cover(mod, song)
        )
    }

    /**
     * 平台自己的图片服务器收不到任何对模组有用的信息，不必写进联网名单
     *
     * 只认专门放图片的主机和标准端口。同一个域名下还有谁都能租用的服务器，不能整个放行
     */
    private fun platformCover(hosts: List<Regex>, song: JsonObject): String? = song.text("coverUrl")?.takeIf { url ->
        val address = url.toHttpUrlOrNull() ?: return@takeIf false
        address.port == HttpUrl.defaultPort(address.scheme) && address.username.isEmpty() && address.password.isEmpty() &&
            hosts.any { it.matches(address.host) }
    }

    /** 给应用里已有的歌换封面，内置平台的图片和自己联网名单里的地址都可以 */
    internal fun usableCover(mod: InstalledMod, value: JsonObject): String? =
        platformCover(platforms.flatMap(Platform::covers), value) ?: cover(mod, value)

    private class Platform(val source: String, val channel: String, val id: Regex, val covers: List<Regex>)

    private val numericId = Regex("\\d{1,18}")
    private val videoId = Regex("\\d{1,18}|BV[0-9A-Za-z]{10}")
    private val platforms = listOf(
        Platform(SOURCE_NETEASE, ListenTogetherChannels.NETEASE, numericId, listOf(Regex("[a-z0-9-]+\\.music\\.126\\.net"))),
        Platform(SOURCE_BILIBILI, ListenTogetherChannels.BILIBILI, videoId, listOf(Regex("[a-z0-9-]+\\.hdslb\\.com"))),
        Platform(
            SOURCE_YOUTUBE, ListenTogetherChannels.YOUTUBE_MUSIC, Regex("[A-Za-z0-9_-]{6,20}"),
            listOf(Regex("[a-z0-9-]+\\.ytimg\\.com"), Regex("(lh|yt)\\d+\\.(googleusercontent|ggpht)\\.com"))
        )
    )

    private fun info(song: JsonObject): ModSongInfo? = ModSongInfo(
        artists = artistLinks(song),
        albumId = linkId((song["album"] as? JsonObject)?.text("id") ?: song.text("albumId")),
        badges = badges(song),
        disabled = song.text("disabled")?.takeIf { it.isNotBlank() && song["disabled"].isText }?.take(MAX_REASON_CHARS)
    ).orNull()

    /** `artist` 是显示的文字，没写时用 `artists` 里的名字。两个都可以是一串，里面可以是文字或 { id, name } */
    internal fun artistText(song: JsonObject): String =
        namesOf(song["artist"]).ifBlank { namesOf(song["artists"]) }.take(MAX_TEXT_CHARS)

    private fun namesOf(value: JsonElement?): String = when (value) {
        is JsonArray -> value.mapNotNull { nameOf(it)?.ifBlank { null } }.joinToString(" / ")
        null -> ""
        else -> nameOf(value).orEmpty()
    }

    private fun nameOf(value: JsonElement): String? =
        if (value is JsonObject) value.text("name") else (value as? JsonPrimitive)?.contentOrNull

    /** 有编号的才能打开歌手页 */
    internal fun artistLinks(song: JsonObject): List<ModArtistLink> =
        listOfNotNull(song["artists"], song["artist"]).flatMap { it as? JsonArray ?: listOf(it) }
            .mapNotNull { value ->
                val artist = value as? JsonObject ?: return@mapNotNull null
                val name = artist.text("name")?.ifBlank { null } ?: return@mapNotNull null
                linkId(artist.text("id"))?.let { ModArtistLink(it, name.take(MAX_TEXT_CHARS)) }
            }.distinctBy(ModArtistLink::id).take(MAX_ARTISTS)

    private fun albumTitle(song: JsonObject): String =
        ((song["album"] as? JsonObject)?.text("title") ?: song.text("album")).orEmpty().take(MAX_TEXT_CHARS)

    /** 小标签，文字全由模组定，应用只管放得下 */
    internal fun badges(value: JsonObject): List<ModBadge> = (value["badges"] as? JsonArray).orEmpty().mapNotNull { badge ->
        val text = (if (badge is JsonObject) badge.text("text") else (badge as? JsonPrimitive)?.contentOrNull)?.trim()?.ifEmpty { null }
        text?.let { ModBadge(it.take(MAX_BADGE_CHARS), (badge as? JsonObject)?.text("tone")?.take(MAX_TONE_CHARS)) }
    }.distinct().take(MAX_BADGES)

    private fun linkId(id: String?): String? = id?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT_CHARS }

    private val JsonElement?.isText: Boolean get() = (this as? JsonPrimitive)?.isString == true

    internal fun durationMillis(value: JsonObject): Long =
        (value["durationMs"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..MAX_DURATION_MILLIS }?.toLong() ?: 0L

    /** 封面由应用去下载，地址同样能把信息带出去，所以和联网请求用同一份主机名单 */
    internal fun cover(mod: InstalledMod, value: JsonObject): String? = picture(mod, value.text("coverUrl"))

    internal fun picture(mod: InstalledMod, url: String?): String? =
        url?.takeIf { ModStreams.isAllowed(mod, it) }?.let { ModMedia.markOwner(it, mod.id) }

    internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    private const val LOCAL_ID_CHARS = 32
}
