package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.ui.i18n.UiText

private const val TAG = "PlaylistSourcePicker"

/** 每个平台各记各的候选歌单。取消了的请求可能很久以后才结束，那时不能再改别的平台，也不能改同一平台后来的那次 */
@Stable
internal class PlaylistSourceCandidateLoads {
    private val loaded = mutableStateMapOf<PlaylistSyncSourceType, List<PlaylistSyncSourceCandidate>>()
    private val errors = mutableStateMapOf<PlaylistSyncSourceType, UiText>()
    private val requests = mutableStateMapOf<PlaylistSyncSourceType, Any>()

    fun candidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> = loaded[type].orEmpty()

    fun error(type: PlaylistSyncSourceType): UiText? = errors[type]

    fun isLoading(type: PlaylistSyncSourceType): Boolean = type in requests

    fun forget(type: PlaylistSyncSourceType) {
        loaded.remove(type)
    }

    suspend fun load(type: PlaylistSyncSourceType, fetch: suspend (PlaylistSyncSourceType) -> List<PlaylistSyncSourceCandidate>) {
        if (type in loaded) return
        val request = Any()
        requests[type] = request
        errors.remove(type)
        try {
            val candidates = fetch(type)
            if (requests[type] === request) loaded[type] = candidates
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "Failed to load candidates for $type", error)
            if (requests[type] === request) errors[type] = candidateLoadErrorText(error)
        } finally {
            if (requests[type] === request) requests.remove(type)
        }
    }
}
