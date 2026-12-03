@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence

import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerStatePersistencePort : PlayerStatePersistencePort {
    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override fun syncExoRepeatMode() =
        PlayerManager.syncExoRepeatMode()

    override fun ensureInitialized() =
        PlayerManager.ensureInitialized()

    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)

    override fun isLocalSong(song: SongItem): Boolean =
        PlayerManager.isLocalSong(song)

    override fun localMediaSourceContext(song: SongItem): ResolvedLocalMediaSource? =
        PlayerManager.localMediaSourceContext(song)

    override fun isReadableLocalMediaUri(mediaUri: String?): Boolean =
        PlayerManager.isReadableLocalMediaUri(mediaUri)

    private var playbackStartForTest: ((Int, Long, Boolean) -> Unit)? = null

    @VisibleForTesting
    fun replacePlaybackStartForTest(start: ((Int, Long, Boolean) -> Unit)?): ((Int, Long, Boolean) -> Unit)? =
        playbackStartForTest.also { playbackStartForTest = start }

    override fun playAtIndex(index: Int, resumePositionMs: Long, forceStartupProtectionFade: Boolean) {
        val start = playbackStartForTest
        if (start != null) {
            start(index, resumePositionMs, forceStartupProtectionFade)
            return
        }
        PlayerManager.songPlaybackStart.playAtIndex(
            index, resumePositionMs = resumePositionMs, forceStartupProtectionFade = forceStartupProtectionFade
        )
    }
}
