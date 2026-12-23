package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 列表里装的是什么，[id] 就是脚本里写的 `type` */
enum class ModListType(val id: String) {
    Songs("songs"), Albums("albums"), Artists("artists"), Playlists("playlists");

    companion object {
        fun of(id: String?): ModListType? = entries.firstOrNull { it.id == id }
    }
}

val ModListKind.listType: ModListType get() = ModListType.of(type) ?: ModListType.Songs

/**
 * [editable] 为假的是别人的歌单，只能听不能改。[saved] 为 null 说明模组没说有没有收藏，
 * [group] 是模组给的分组，例如自己建的和收藏的
 */
data class ModPlaylist(
    val modId: String,
    val id: String,
    val title: String,
    val description: String = "",
    val coverUrl: String? = null,
    val songCount: Int? = null,
    val editable: Boolean = true,
    val creator: String = "",
    val playCount: Long? = null,
    val saved: Boolean? = null,
    val group: String = ""
) {
    /** 打开这个歌单需要的几项，写进页面地址 */
    fun link(): JsonObject = buildJsonObject {
        put("id", id)
        put("title", title)
        put("description", description)
        put("coverUrl", coverUrl?.let(ModMedia::withoutFragment))
        put("songCount", songCount)
        put("editable", editable)
        put("creator", creator)
    }
}

data class ModAlbum(
    val modId: String,
    val id: String,
    val title: String,
    val artist: String = "",
    val artists: List<ModArtistLink> = emptyList(),
    val coverUrl: String? = null,
    val description: String = "",
    val songCount: Int? = null,
    val date: String = "",
    val badges: List<ModBadge> = emptyList()
) {
    fun link(): JsonObject = buildJsonObject {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("coverUrl", coverUrl?.let(ModMedia::withoutFragment))
        put("songCount", songCount)
        put("date", date)
    }
}

/** [detail] 是名字下面的一行小字 */
data class ModArtist(
    val modId: String, val id: String, val name: String, val coverUrl: String? = null, val detail: String = ""
) {
    fun link(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("coverUrl", coverUrl?.let(ModMedia::withoutFragment))
        put("detail", detail)
    }
}

/** 歌手页的头部。[facts] 是名字下面的几项数字，[tabs] 是下面能切换的内容 */
data class ModArtistPage(
    val artist: ModArtist,
    val backdropUrl: String? = null,
    val description: String = "",
    val facts: List<String> = emptyList(),
    val followed: Boolean? = null,
    val tabs: List<ModListKind> = emptyList()
)

/** 一页内容，四种里平时只有一种 */
data class ModItems(
    val songs: List<SongItem> = emptyList(),
    val albums: List<ModAlbum> = emptyList(),
    val artists: List<ModArtist> = emptyList(),
    val playlists: List<ModPlaylist> = emptyList()
) {
    val isEmpty: Boolean get() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()

    /** 有的来源前后两页会重复几个，按编号去掉 */
    operator fun plus(more: ModItems) = ModItems(
        (songs + more.songs).distinctBy(SongItem::audioId), (albums + more.albums).distinctBy(ModAlbum::id),
        (artists + more.artists).distinctBy(ModArtist::id), (playlists + more.playlists).distinctBy(ModPlaylist::id)
    )

    /** 翻页时用来判断有没有新内容 */
    val ids: List<String?> get() = songs.map { it.audioId } + albums.map { "album:${it.id}" } +
        artists.map { "artist:${it.id}" } + playlists.map { "playlist:${it.id}" }
}

data class ModPage(val items: ModItems, val hasMore: Boolean) {
    val songs: List<SongItem> get() = items.songs
}

/** 歌单或专辑里的一页歌。[playlist] 和 [album] 是脚本顺便补全了标题、封面和简介的那一个 */
data class ModSongPage(
    val songs: List<SongItem>, val hasMore: Boolean, val playlist: ModPlaylist? = null, val album: ModAlbum? = null
)

/** 探索页和首页的一个分区，四种内容里只有 [type] 说的那一种。[more] 说明还能打开完整的一页 */
data class ModExploreSection(
    val title: String,
    val items: ModItems = ModItems(),
    val id: String = title,
    val type: ModListType = ModListType.Playlists,
    val more: Boolean = false
) {
    val playlists: List<ModPlaylist> get() = items.playlists
    val songs: List<SongItem> get() = items.songs

    /** 分区完整的一页，写进页面地址 */
    fun link(): JsonObject = buildJsonObject {
        put("id", id)
        put("title", title)
        put("type", type.id)
    }

    companion object {
        /** 从页面地址还原，内容要打开以后再问 */
        fun of(link: JsonObject): ModExploreSection? {
            val id = link.text("id")?.ifEmpty { null } ?: return null
            return ModExploreSection(link.text("title").orEmpty(), id = id, type = ModListType.of(link.text("type")) ?: return null)
        }
    }
}

data class ModExplorePage(val sections: List<ModExploreSection>, val hasMore: Boolean)

/**
 * 把脚本返回的内容认成歌曲、专辑、歌手和歌单
 *
 * 内容来自模组，长度和数量都有上限；图片地址要在联网名单里；认不出来的那一项跳过，不影响其他的
 */
internal class ModListings(private val mod: InstalledMod) {
    fun songs(answer: JsonElement): List<SongItem> =
        items(answer).mapNotNull { ModSongs.read(mod, it) }.distinctBy(SongItem::audioId)

    fun songPage(answer: JsonElement): ModSongPage = songs(answer).let { ModSongPage(it, it.isNotEmpty() && hasMore(answer)) }

    fun of(type: ModListType, answer: JsonElement): ModItems = when (type) {
        ModListType.Songs -> ModItems(songs = songs(answer))
        ModListType.Albums -> ModItems(albums = items(answer).mapNotNull(::album).distinctBy(ModAlbum::id))
        ModListType.Artists -> ModItems(artists = items(answer).mapNotNull(::artist).distinctBy(ModArtist::id))
        ModListType.Playlists -> ModItems(playlists = items(answer).mapNotNull(::playlist).distinctBy(ModPlaylist::id))
    }

    /** 空的一页后面不会再有了，不然滚到底会一直问下去 */
    fun page(type: ModListType, answer: JsonElement): ModPage = of(type, answer).let { ModPage(it, !it.isEmpty && hasMore(answer)) }

    fun playlist(value: JsonElement): ModPlaylist? {
        val fields = value as? JsonObject ?: return null
        val id = fields.id() ?: return null
        val title = fields.line("title").ifBlank { return null }
        return fill(ModPlaylist(mod.id, id, title), fields)
    }

    /** 歌单内容里也可以带上歌单自己的介绍，写了的才换掉 */
    fun fill(playlist: ModPlaylist, fields: JsonObject): ModPlaylist = playlist.copy(
        title = fields.line("title").ifBlank { playlist.title },
        description = fields.paragraph("description").ifBlank { playlist.description },
        coverUrl = ModSongs.cover(mod, fields) ?: playlist.coverUrl,
        songCount = fields.count("songCount") ?: playlist.songCount,
        editable = fields.flag("editable") ?: playlist.editable,
        creator = nameOf(fields["creator"]).ifBlank { playlist.creator },
        playCount = (fields["playCount"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..MAX_COUNT }?.toLong() ?: playlist.playCount,
        saved = fields.flag("saved") ?: playlist.saved,
        group = fields.text("group").orEmpty().trim().take(MAX_GROUP_CHARS).ifEmpty { playlist.group }
    )

    fun album(value: JsonElement): ModAlbum? {
        val fields = value as? JsonObject ?: return null
        val id = fields.id() ?: return null
        val title = fields.line("title").ifBlank { return null }
        return fill(ModAlbum(mod.id, id, title), fields)
    }

    fun fill(album: ModAlbum, fields: JsonObject): ModAlbum = album.copy(
        title = fields.line("title").ifBlank { album.title },
        artist = ModSongs.artistText(fields).ifBlank { album.artist },
        artists = ModSongs.artistLinks(fields).ifEmpty { album.artists },
        coverUrl = ModSongs.cover(mod, fields) ?: album.coverUrl,
        description = fields.paragraph("description").ifBlank { album.description },
        songCount = fields.count("songCount") ?: album.songCount,
        date = fields.line("date").take(MAX_DATE_CHARS).ifBlank { album.date },
        badges = ModSongs.badges(fields).ifEmpty { album.badges }
    )

    fun artist(value: JsonElement): ModArtist? {
        val fields = value as? JsonObject ?: return null
        val id = fields.id() ?: return null
        val name = fields.line("name").ifBlank { return null }
        return ModArtist(mod.id, id, name, ModSongs.cover(mod, fields), fields.line("detail"))
    }

    /** 脚本只写了一部分时，名字和图片用打开这一页之前就知道的 */
    fun artistPage(known: ModArtist, answer: JsonElement): ModArtistPage {
        val fields = answer as? JsonObject ?: throw IOException("artist must return an object")
        val artist = known.copy(
            name = fields.line("name").ifBlank { known.name },
            coverUrl = ModSongs.cover(mod, fields) ?: known.coverUrl,
            detail = fields.line("detail").ifBlank { known.detail }
        )
        return ModArtistPage(
            artist,
            backdropUrl = ModSongs.picture(mod, fields.text("backdropUrl")),
            description = fields.paragraph("description"),
            facts = (fields["facts"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.take(MAX_FACT_CHARS) }
                .filter(String::isNotBlank).take(MAX_FACTS),
            followed = fields.flag("followed"),
            tabs = tabs(fields["tabs"])
        )
    }

    private fun tabs(value: JsonElement?): List<ModListKind> {
        if (mod.contributions.source?.supports("artistItems") != true) return emptyList()
        val given = value as? JsonArray ?: return defaultTabs
        return given.mapNotNull(::tab).distinctBy(ModListKind::id).take(MAX_TABS)
    }

    private fun tab(value: JsonElement): ModListKind? = when (value) {
        is JsonPrimitive -> ModListType.of(value.contentOrNull)?.let { ModListKind(it.id) }
        is JsonObject -> value.id()?.let { id ->
            ModListKind(id, value.line("title").ifBlank { null }, (ModListType.of(value.text("type")) ?: ModListType.of(id) ?: ModListType.Songs).id)
        }
        else -> null
    }

    /** 编号重复的后面补上序号，两个都留着 */
    fun sections(answer: JsonElement): List<ModExploreSection> {
        val used = HashMap<String, Int>()
        return items(answer).filterIsInstance<JsonObject>().take(MAX_SECTIONS).map(::section).filterNot { it.items.isEmpty }.map { section ->
            val count = (used[section.id] ?: 0) + 1
            used[section.id] = count
            if (count == 1) section else section.copy(id = "${section.id}#$count", more = false)
        }
    }

    /** 没写种类的一直都是歌单，早先的模组这样写 */
    private fun section(fields: JsonObject): ModExploreSection {
        val title = fields.line("title")
        val type = ModListType.of(fields.text("type")) ?: ModListType.Playlists
        val id = fields.id()
        return ModExploreSection(
            title, of(type, fields), id = id ?: "${type.id}:$title", type = type,
            // 没有编号就没法告诉脚本要看的是哪一个
            more = id != null && fields.flag("more") == true && mod.contributions.source?.supports("exploreMore") == true
        )
    }

    companion object {
        const val MAX_ITEMS = 1000
        const val MAX_SECTIONS = 20
        const val MAX_SUGGESTIONS = 20
        private const val MAX_TEXT_CHARS = 512
        private const val MAX_PARAGRAPH_CHARS = 5_000
        private const val MAX_DATE_CHARS = 40
        private const val MAX_GROUP_CHARS = 60
        private const val MAX_FACT_CHARS = 64
        private const val MAX_FACTS = 6
        private const val MAX_TABS = 8
        private const val MAX_COUNT = 1e15
        private val defaultTabs = listOf(ModListKind(ModListType.Songs.id), ModListKind(ModListType.Albums.id))

        /** 可以直接返回数组，也可以返回 { items } */
        fun items(answer: JsonElement): List<JsonElement> = when (answer) {
            is JsonArray -> answer
            is JsonObject -> (answer["items"] as? JsonArray).orEmpty()
            JsonNull -> emptyList()
            else -> throw IOException("expected a list")
        }.take(MAX_ITEMS)

        fun hasMore(answer: JsonElement): Boolean = (answer as? JsonObject)?.flag("hasMore") == true

        /** 搜索建议，可以是文字，也可以是 { text } */
        fun suggestions(answer: JsonElement): List<String> = items(answer).mapNotNull {
            when (it) {
                is JsonPrimitive -> it.contentOrNull
                is JsonObject -> it.text("text")
                else -> null
            }?.take(MAX_FACT_CHARS)?.trim()?.ifEmpty { null }
        }.distinct().take(MAX_SUGGESTIONS)

        private fun nameOf(value: JsonElement?): String =
            ((value as? JsonObject)?.text("name") ?: (value as? JsonPrimitive)?.contentOrNull).orEmpty().take(MAX_TEXT_CHARS)

        private fun JsonObject.id(): String? = text("id")?.takeIf(ModSongRef::isUsableId)
        private fun JsonObject.line(name: String): String = text(name).orEmpty().take(MAX_TEXT_CHARS)
        private fun JsonObject.paragraph(name: String): String = text(name).orEmpty().take(MAX_PARAGRAPH_CHARS).trim()
        private fun JsonObject.count(name: String): Int? = (this[name] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
        private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull
    }
}
