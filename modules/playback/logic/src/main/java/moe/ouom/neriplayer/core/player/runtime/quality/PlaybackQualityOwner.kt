package moe.ouom.neriplayer.core.player.runtime.quality

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PreferredQualityKeys
import moe.ouom.neriplayer.data.model.playback.forSource

interface PlaybackQualityPort {
    fun currentAudioSource(): PlaybackAudioSource?

    /** 模组给这首歌选的音质不再算数。返回刚才用的是不是它 */
    fun forgetModChoice(): Boolean
    suspend fun persistPreferredQuality(source: PlaybackAudioSource, key: String)
    suspend fun refreshCurrentSong(source: PlaybackAudioSource, reason: String)
}

class PlaybackQualityOwner(
    private var scope: CoroutineScope,
    private val port: PlaybackQualityPort
) {
    private val mutablePreferredKeys = MutableStateFlow(PreferredQualityKeys())
    val preferredKeys: StateFlow<PreferredQualityKeys> = mutablePreferredKeys
    private val refreshJobs = mutableMapOf<PlaybackAudioSource, Job>()

    val neteasePreferredQuality: String get() = mutablePreferredKeys.value.netease
    val youtubePreferredQuality: String get() = mutablePreferredKeys.value.youtube
    val biliPreferredQuality: String get() = mutablePreferredKeys.value.bili

    fun rebindScope(scope: CoroutineScope) {
        refreshJobs.values.forEach { it.cancel() }
        refreshJobs.clear()
        this.scope = scope
    }

    fun setPreferredQuality(source: PlaybackAudioSource, key: String) {
        val current = mutablePreferredKeys.value
        mutablePreferredKeys.value = when (source) {
            PlaybackAudioSource.NETEASE -> current.copy(netease = key)
            PlaybackAudioSource.YOUTUBE_MUSIC -> current.copy(youtube = key)
            PlaybackAudioSource.BILIBILI -> current.copy(bili = key)
            PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> current
        }
    }

    fun changeCurrentPlaybackQuality(optionKey: String) {
        // 模组自己起的编号分大小写
        val key = optionKey.trim().let { if (ModQualityKey.idOf(it) != null) it else it.lowercase() }
        if (key.isBlank()) return
        val source = port.currentAudioSource() ?: return
        if (source.hasFixedQuality) return
        val chosenByMod = port.forgetModChoice()
        if (key == mutablePreferredKeys.value.forSource(source)) {
            // 设置没有变，但是这首歌正按模组选的音质在放，要换回用户选的
            if (chosenByMod) scheduleRefresh(source, "quality_chosen_by_user")
            return
        }
        NPLogger.d("NERI-PlayerManager", "quality changed by user: source=$source, quality=$key")
        scope.launch { port.persistPreferredQuality(source, key) }
    }

    fun scheduleRefresh(source: PlaybackAudioSource, reason: String) {
        if (source.hasFixedQuality) return
        NPLogger.d("NERI-PlayerManager", "schedule quality refresh: source=$source, reason=$reason")
        refreshJobs.remove(source)?.cancel()
        refreshJobs[source] = scope.launch { port.refreshCurrentSong(source, reason) }
    }
}
