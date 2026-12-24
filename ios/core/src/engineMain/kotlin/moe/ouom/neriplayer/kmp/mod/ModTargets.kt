package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind

/** 歌曲来自哪个模组，不是模组的歌时为 null */
internal val Song.modRef: ModSongRef? get() = if (platform == Platform.MOD) ModSongRef.fromAudioId(id) else null

/** 不是模组平台的歌单、专辑或者歌手时为 null */
internal fun CollectionRef.modTarget(): ModTarget? {
    if (platform != Platform.MOD) return null
    val target = when (kind) {
        CollectionKind.PLAYLIST -> ModTargetKind.Playlist
        CollectionKind.ALBUM -> ModTargetKind.Album
        CollectionKind.ARTIST -> ModTargetKind.Artist
        else -> return null
    }
    return ModTarget(id.substringBefore(':'), target, id.substringAfter(':'), title, subtitle, coverUrl, trackCount.takeIf { it > 0 })
}

internal fun ModTarget.ref(): CollectionRef? {
    val page = when (kind) {
        ModTargetKind.Playlist -> CollectionKind.PLAYLIST
        ModTargetKind.Album -> CollectionKind.ALBUM
        ModTargetKind.Artist -> CollectionKind.ARTIST
        ModTargetKind.Song -> return null
    }
    return CollectionRef(Platform.MOD, page, modItemId(modId, id), title, subtitle, coverUrl, songCount ?: 0)
}
