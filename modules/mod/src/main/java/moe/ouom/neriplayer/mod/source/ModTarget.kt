package moe.ouom.neriplayer.mod.source

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.store.InstalledMod

enum class ModTargetKind(val id: String) {
    Song("song"), Playlist("playlist"), Album("album"), Artist("artist");

    /** 歌曲进的是「我喜欢的音乐」，其余的进收藏 */
    val savable: Boolean get() = this != Song
}

/**
 * 模组平台上的一首歌、一个歌单、一张专辑或者一位歌手。收藏、分享和评论都用它说明是哪一个
 *
 * [id] 是平台自己的编号，应用只负责原样交回去
 */
data class ModTarget(
    val modId: String,
    val kind: ModTargetKind,
    val id: String,
    val title: String = "",
    val subtitle: String = "",
    val coverUrl: String? = null,
    val songCount: Int? = null
) {
    internal fun describe(): JsonObject = buildJsonObject {
        put("type", kind.id)
        put("id", id)
        put("title", title)
    }

    fun toPlaylist(): ModPlaylist = ModPlaylist(modId, id, title, subtitle, coverUrl, songCount, editable = false)

    fun toAlbum(): ModAlbum = ModAlbum(modId, id, title, artist = subtitle, coverUrl = coverUrl, songCount = songCount)

    fun toArtist(): ModArtist = ModArtist(modId, id, title, coverUrl, detail = subtitle)

    companion object {
        fun of(playlist: ModPlaylist): ModTarget = with(playlist) {
            ModTarget(modId, ModTargetKind.Playlist, id, title, description, coverUrl, songCount)
        }

        fun of(album: ModAlbum): ModTarget = with(album) { ModTarget(modId, ModTargetKind.Album, id, title, artist, coverUrl, songCount) }

        fun of(artist: ModArtist): ModTarget = with(artist) { ModTarget(modId, ModTargetKind.Artist, id, name, detail, coverUrl) }

        /** 不是模组音源的歌时返回 null */
        fun of(song: SongItem): ModTarget? = ModSongRef.from(song)?.let {
            ModTarget(it.modId, ModTargetKind.Song, it.songId, song.name, song.artist, song.coverUrl)
        }

        /** 模组交来的一个歌单、一张专辑或者一位歌手，没有编号或名字的不要。歌手的名字写在 name 里 */
        internal fun read(mod: InstalledMod, kind: ModTargetKind, value: JsonElement?): ModTarget? {
            val fields = value as? JsonObject ?: return null
            return ModTarget(
                modId = mod.id, kind = kind, id = fields.identifier() ?: return null,
                title = fields.words("title").ifBlank { fields.words("name") }.ifBlank { return null },
                subtitle = subtitle(kind, fields), coverUrl = ModSongs.cover(mod, fields),
                songCount = fields.amount("songCount")?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
            )
        }

        private fun subtitle(kind: ModTargetKind, fields: JsonObject): String = when (kind) {
            ModTargetKind.Playlist -> fields.names("creator").ifBlank { fields.words("description") }
            ModTargetKind.Artist -> fields.words("detail")
            else -> fields.names("artists").ifBlank { fields.names("artist") }
        }
    }
}
