package moe.ouom.neriplayer.ui.playback

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliCidOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliVideoNumberOrNull

/**
 * 列表里算作正在播放的那一行
 *
 * 同一首歌可能占几行：在线版和下载版，B 站的整条视频和单独收藏的一 P，手机和桌面版各收藏过一次。
 * 只认最接近的那一行，不会几行一起亮
 */
internal fun List<SongItem>.playingRowOf(song: SongItem?): SongItem? =
    if (song == null) null else playingCopyOf(song) ?: playingVideoOf(song)

/**
 * 同一首歌里先认正在播放的那一份，没有这一份才认排在最前的
 *
 * 起播后专辑名和来源可能补全过，和列表里的对不上，所以还要看是不是同一个文件
 */
internal fun List<SongItem>.playingCopyOf(song: SongItem): SongItem? {
    val identity = song.sourceIdentity()
    val sameSong = filter { it.sourceIdentity() == identity }
    return sameSong.firstOrNull { it.isSameCopyAs(song) }
        ?: takeIf { song.isLocalSong() }?.firstOrNull(sameFileAs(song))
        ?: sameSong.firstOrNull { it.isLocalSong() == song.isLocalSong() }
        ?: sameSong.firstOrNull()
}

/** 地址写法变了或者搬过位置也认得出来。来源不同说明文件已经换成别的歌，只是沿用了旧名字 */
private fun sameFileAs(song: SongItem): (SongItem) -> Boolean {
    val keys = LocalSongSupport.localDuplicateKeys(song)
    val identity = song.sourceIdentity()
    return { row ->
        LocalSongSupport.localDuplicateKeys(row).any(keys::contains) &&
            (identity.isUnknownFile() || row.sourceIdentity().let { it.isUnknownFile() || it == identity })
    }
}

/** 重启后恢复的队列没有来源标记，但还留着平台和编号，仍能认出文件是从哪首歌下载的 */
private fun SongItem.sourceIdentity(): SongIdentity =
    identity().let { if (it.isUnknownFile()) remoteDownloadIdentityOrNull() ?: it else it }

private fun SongIdentity.isUnknownFile(): Boolean = album == LocalSongSupport.LOCAL_ALBUM_IDENTITY

/** 正在播放的 B 站视频在哪一行。没有单独收藏这一 P 时认整条视频，下载下来的只有其中一 P，不算整条 */
private fun List<SongItem>.playingVideoOf(song: SongItem): SongItem? {
    val video = song.biliVideoNumberOrNull() ?: return null
    val part = song.biliCidOrNull()
    val sameVideo = filter { it.biliVideoNumberOrNull() == video }
    return sameVideo.firstOrNull { it.biliCidOrNull() == part }
        ?: sameVideo.firstOrNull { it.biliCidOrNull() == null && !it.isLocalSong() }
}

/** 编号、专辑和文件都相同才是同一份，和最近播放分行的依据一致 */
internal fun SongItem.isSameCopyAs(other: SongItem): Boolean =
    id == other.id && album == other.album && (localFilePath ?: mediaUri) == (other.localFilePath ?: other.mediaUri) &&
        sourceIdentity() == other.sourceIdentity()
