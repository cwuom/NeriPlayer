@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.hold

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.data.local.library.isFileOpenOnVolume
import moe.ouom.neriplayer.data.local.library.isStorageVolumeMounted
import moe.ouom.neriplayer.data.local.library.isStorageVolumeNamed
import moe.ouom.neriplayer.data.local.library.mediaStoreVolumeName
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerStorageHoldPort : PlaybackStorageHoldPort {
    private val playingVolume = PlayingSongVolume { url ->
        withContext(Dispatchers.IO) { mediaStoreVolumeName(PlayerManager.application, url) }
    }

    suspend fun followPlayingSong() = playingVolume.follow(PlayerManager.currentMedia.mediaUrl)

    override val currentSong: SongItem? get() = PlayerManager.currentSongFlow.value

    /** 切歌解析途中这里还是上一首的地址，不能当成现在这首的 */
    override val playingUrl: String?
        get() = PlayerManager.currentMedia.mediaUrl.value.takeUnless { PlayerManager.playbackAttempt.isPendingMediaLoadActive() }

    override val queue: List<SongItem> get() = PlayerManager.currentPlaylist

    override fun isVolumeMounted(root: String): Boolean = isStorageVolumeMounted(PlayerManager.application, root)

    override fun isPlayingFromVolume(song: SongItem, volumeRoot: String): Boolean =
        playingVolume.nameOf(playingUrl)?.let { isStorageVolumeNamed(volumeRoot, it) }
            ?: isFileOpenOnVolume(volumeRoot, song.localFileName)

    override suspend fun isSourceReadable(song: SongItem): Boolean {
        val playing = playingUrl
        return withContext(Dispatchers.IO) {
            PlayerManager.isReadableLocalMediaUri(playing) ||
                PlayerManager.isReadableLocalMediaUri(PlayerManager.localMediaSourceContext(song)?.reference)
        }
    }

    /** 一次性的重试位置，和“保留上次进度”设置无关 */
    override fun rememberPosition(song: SongItem, positionMs: Long) =
        PlayerManager.urlRefresh.rememberServerRecoveryPosition(AppQueueSongIdentity.stableKey(song), positionMs)
}
