package moe.ouom.neriplayer.core.player.prefetch

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

internal object PlayerManagerServerMediaPrefetchPort : ServerMediaPrefetchPort {
    override fun subsonicRepository(): SubsonicRepository? = PlayerDependencies.repositories.subsonicRepository

    override fun isPlayerInitialized(): Boolean = PlayerManager.isPlayerInitialized()

    override fun player(): ExoPlayer = PlayerManager.player

    override fun repeatMode(): Int = PlayerManager.repeatModeSetting

    override fun currentIndex(): Int = PlayerManager.currentIndex

    override fun currentPlaylist(): List<SongItem> = PlayerManager.currentPlaylist

    override fun context(): Context = PlayerManager.application
}
