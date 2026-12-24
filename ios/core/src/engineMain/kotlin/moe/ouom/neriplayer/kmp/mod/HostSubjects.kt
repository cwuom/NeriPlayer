package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSubject

private const val HASH_CHARS = 24

/**
 * 正看着的歌单、专辑或歌手，写成交给模组的样子，和安卓写的一致。
 *
 * 自建服务器上的没有能公开的编号，换成一串只用来认出是同一个的字符。稍后再看和云盘是账号自己的，不交出去
 */
internal fun CollectionRef.modSubject(): ModSubject.Collection? {
    val shown = when (kind) {
        CollectionKind.PLAYLIST, CollectionKind.CHART, CollectionKind.FAVORITE_FOLDER, CollectionKind.SEASON, CollectionKind.SERIES -> ModSubject.PLAYLIST
        CollectionKind.ALBUM -> ModSubject.ALBUM
        CollectionKind.ARTIST -> ModSubject.ARTIST
        else -> return null
    }
    val count = trackCount.takeIf { it > 0 }
    val creator = subtitle.takeIf { shown != ModSubject.ARTIST }?.ifBlank { null }
    return when (platform) {
        Platform.MOD -> ModSubject.Collection(shown, id.substringBefore(':'), id.substringAfter(':'), title, coverUrl, creator, count)
        Platform.SUBSONIC -> ModSubject.Collection(shown, ModSongs.SOURCE_SERVER, hashed(shown, id.substringBefore('/'), id.substringAfter('/')), title, null, creator, count)
        else -> platform.sourceForMods?.let { ModSubject.Collection(shown, it, idForMods, title, coverUrl, creator, count) }
    }
}

/** 用户正看着或者选中的东西。点模组的菜单、按钮和卡片时告诉它 */
@ConsistentCopyVisibility
data class ModAbout internal constructor(internal val subject: ModSubject) {
    /** 同一个歌单上的才是同一页。标题还没载入出来的另算，不然脚本一直拿着空的标题 */
    val id: String get() = (subject as? ModSubject.Collection)?.let { "${it.kind}/${it.platform}/${it.id}/${it.title.isBlank()}" } ?: subject.toString()

    companion object {
        fun playlist(id: Long, title: String, songCount: Int) =
            ModAbout(ModSubject.Collection(ModSubject.PLAYLIST, ModSongs.SOURCE_LOCAL, "$id", title, songCount = songCount))

        fun localAlbum(key: String, title: String, artist: String, songCount: Int) =
            ModAbout(ModSubject.Collection(ModSubject.ALBUM, ModSongs.SOURCE_LOCAL, hashed("album", key), title, creator = artist, songCount = songCount))

        fun localArtist(name: String, songCount: Int) =
            ModAbout(ModSubject.Collection(ModSubject.ARTIST, ModSongs.SOURCE_LOCAL, hashed("artist", name), name, songCount = songCount))
    }
}

private fun hashed(vararg parts: String): String = ModManifestParser.sha256Hex(parts.joinToString("\n")).take(HASH_CHARS)
