package moe.ouom.neriplayer.mod.manifest

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs

/**
 * 用户在应用自己的页面上点模组加的东西时，说的是哪一样
 *
 * 一首歌、一组歌，或者歌单、专辑和歌手。后三种写成的几项和 `neri.library.save` 收的一样，脚本可以直接接着用
 */
sealed interface ModSubject {
    val kind: String

    /** 里面的内容来自哪些平台或模组 */
    val sources: Set<String>

    /** 交给脚本的样子。歌从 [book] 出去，模组交回来时才认得出是哪一首 */
    fun describe(book: ModSongBook): JsonElement

    data class Song(val song: SongItem) : ModSubject {
        override val kind get() = SONG
        override val sources get() = setOf(ModSongs.sourceOf(song))
        override fun describe(book: ModSongBook): JsonElement = book.describe(song)
    }

    data class Songs(val songs: List<SongItem>) : ModSubject {
        override val kind get() = SONGS
        override val sources by lazy { songs.mapTo(HashSet(), ModSongs::sourceOf) }
        override fun describe(book: ModSongBook): JsonElement = book.describe(songs.take(MAX_SONGS))
    }

    /** [kind] 是 [PLAYLIST]、[ALBUM] 或 [ARTIST] */
    data class Collection(
        override val kind: String, val platform: String, val id: String, val title: String,
        val coverUrl: String? = null, val creator: String? = null, val songCount: Int? = null
    ) : ModSubject {
        override val sources get() = setOf(platform)

        /** 本地文件和自建服务器的封面地址不能交出去，后者里面带着登录信息 */
        override fun describe(book: ModSongBook): JsonElement = JsonObject(
            buildMap {
                put("platform", JsonPrimitive(platform))
                put("kind", JsonPrimitive(kind))
                put("id", JsonPrimitive(id))
                put("title", JsonPrimitive(title))
                ModSongs.publicCover(coverUrl)?.takeIf { platform != ModSongs.SOURCE_SERVER }?.let { put("coverUrl", JsonPrimitive(it)) }
                creator?.takeIf(String::isNotBlank)?.let { put("creator", JsonPrimitive(it)) }
                songCount?.let { put("songCount", JsonPrimitive(it)) }
            }
        )
    }

    companion object {
        const val SONG = "song"
        const val SONGS = "songs"
        const val PLAYLIST = "playlist"
        const val ALBUM = "album"
        const val ARTIST = "artist"
        val COLLECTIONS = listOf(PLAYLIST, ALBUM, ARTIST)

        /** 一次最多交出去多少首，再多只会让脚本处理不过来 */
        const val MAX_SONGS = 1_000
    }
}
