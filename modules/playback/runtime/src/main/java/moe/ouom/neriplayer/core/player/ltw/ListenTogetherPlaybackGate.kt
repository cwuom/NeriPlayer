package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.data.ltw.mapping.buildStableTrackKey
import moe.ouom.neriplayer.data.ltw.playback.authoritativeStreamUrlForCurrentTrack
import moe.ouom.neriplayer.data.ltw.playback.currentStableKey
import moe.ouom.neriplayer.data.ltw.playback.normalizedDirectStreamUrl
import moe.ouom.neriplayer.data.ltw.playback.shouldAwaitListenTogetherSharedStreamFallback
import moe.ouom.neriplayer.data.ltw.playback.shouldHoldListenTogetherPlaybackForSafetyPause
import moe.ouom.neriplayer.data.ltw.playback.shouldMuteListenTogetherListenerForAudioRouteLoss
import moe.ouom.neriplayer.data.ltw.session.membership.resolveListenTogetherSessionRole
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState

/** 闸门需要的外部状态；每次调用都现读，房间、局域网绑定和起播状态随时会变 */
internal interface ListenTogetherPlaybackGatePort {
    val listenTogether: PlayerListenTogetherAccess
    fun isLanSessionActive(): Boolean
    fun isLanHost(): Boolean
    fun isPendingMediaLoadActive(): Boolean
    fun isPlayJobActive(): Boolean
    fun currentSong(): SongItem?
}

internal fun SongItem.listenTogetherStableKeyOrNull(): String? {
    val channel = resolvedChannelId() ?: return null
    val audioId = resolvedAudioId() ?: return null
    return buildStableTrackKey(
        channelId = channel,
        audioId = audioId,
        subAudioId = resolvedSubAudioId(),
        playlistContextId = resolvedPlaylistContextId()
    )
}

/**
 * 一起听对本机播放的约束：当前身份、是否等待房主的权威音频流，以及听众安全暂停后的恢复。
 * 安全暂停的两个标记由房间会话回调和主线程分别读写，保持 @Volatile
 */
internal class ListenTogetherPlaybackGate(private val port: ListenTogetherPlaybackGatePort) {
    @Volatile
    private var safetyPausePendingResume = false

    @Volatile
    private var safetyResumeInFlight = false

    fun roomState(): ListenTogetherRoomState? = port.listenTogether.roomState.value

    fun sessionState(): ListenTogetherSessionState = port.listenTogether.sessionState.value

    fun isActive(): Boolean {
        if (port.isLanSessionActive()) return true
        return !sessionState().roomId.isNullOrBlank()
    }

    fun isCurrentUserController(): Boolean {
        if (port.isLanSessionActive()) return port.isLanHost()
        val session = sessionState()
        val room = roomState()
        return resolveListenTogetherSessionRole(
            sessionUserId = session.userUuid,
            fallbackRole = session.role,
            state = room
        ) == "controller"
    }

    fun shouldMuteListenerForAudioRouteLoss(): Boolean {
        return shouldMuteListenTogetherListenerForAudioRouteLoss(
            listenTogetherActive = isActive(),
            isCurrentUserController = isCurrentUserController()
        )
    }

    @Synchronized
    fun markSafetyPausePendingResume() {
        safetyPausePendingResume = true
        safetyResumeInFlight = false
    }

    fun isSafetyPauseResumeInFlight(): Boolean = safetyResumeInFlight

    fun shouldHoldPlaybackForSafetyPause(causeType: String?): Boolean {
        return shouldHoldListenTogetherPlaybackForSafetyPause(
            safetyPausePendingResume = safetyPausePendingResume,
            causeType = causeType
        )
    }

    fun requestSafetyPauseResume(): Boolean {
        if (!safetyPausePendingResume) return false
        if (!isActive() || isCurrentUserController()) {
            clearSafetyPause()
            return false
        }
        if (safetyResumeInFlight) return true
        safetyResumeInFlight = true
        port.listenTogether.resumeListenerAfterSafetyPause()
        return true
    }

    /**
     * 只结算仍在途的那次恢复：恢复期间又登记了新的安全暂停时，在途标记已被重置，
     * 旧请求的结果不能把新暂停一并清掉
     */
    @Synchronized
    fun completeSafetyPauseResume() {
        if (!safetyResumeInFlight) return
        safetyPausePendingResume = false
        safetyResumeInFlight = false
    }

    @Synchronized
    fun retrySafetyPauseResume() {
        safetyResumeInFlight = false
    }

    @Synchronized
    fun clearSafetyPause() {
        safetyPausePendingResume = false
        safetyResumeInFlight = false
    }

    fun targetStableKey(): String? {
        val room = roomState() ?: return null
        return room.currentStableKey()
    }

    private fun targetStreamUrl(): String? {
        val room = roomState() ?: return null
        return room.authoritativeStreamUrlForCurrentTrack()
    }

    private fun hasDirectTargetStream(): Boolean = normalizedDirectStreamUrl(targetStreamUrl()) != null

    fun shouldWaitForAuthoritativeStream(song: SongItem): Boolean {
        if (!isAuthoritativeStreamTarget(song)) return false
        if (isAuthoritativeStreamConfirmedUnavailable(song)) return false
        return !hasDirectTargetStream()
    }

    fun shouldAwaitSharedStreamFallback(
        song: SongItem,
        localResolutionRequiresSharedStream: Boolean
    ): Boolean {
        return shouldAwaitListenTogetherSharedStreamFallback(
            listenerAudioLinkSharingActive = isAudioLinkFallbackEnabled(),
            localResolutionRequiresSharedStream = localResolutionRequiresSharedStream,
            controllerLinkConfirmedUnavailable = isAuthoritativeStreamConfirmedUnavailable(song),
            hasAuthoritativeStream = hasDirectTargetStream()
        )
    }

    fun isAudioLinkFallbackEnabled(): Boolean {
        if (!isActive()) return false
        if (isCurrentUserController()) return false
        val room = roomState() ?: return false
        return room.settings.shareAudioLinks && room.roomStatus == "active"
    }

    fun isLocalResolutionPendingFor(song: SongItem): Boolean {
        val targetStableKey = song.listenTogetherStableKeyOrNull() ?: return false
        return port.isPendingMediaLoadActive() &&
            port.isPlayJobActive() &&
            port.currentSong()?.listenTogetherStableKeyOrNull() == targetStableKey
    }

    fun isAuthoritativeStreamTarget(song: SongItem): Boolean {
        if (!isAudioLinkFallbackEnabled()) return false
        roomState() ?: return false
        val targetStableKey = targetStableKey() ?: return false
        val songStableKey = song.listenTogetherStableKeyOrNull() ?: return false
        return songStableKey == targetStableKey
    }

    fun isAuthoritativeStreamConfirmedUnavailable(song: SongItem): Boolean {
        if (!isAuthoritativeStreamTarget(song)) return false
        val room = roomState() ?: return false
        val songStableKey = song.listenTogetherStableKeyOrNull() ?: return false
        return port.listenTogether.isControllerAudioLinkUnavailable(
            roomId = room.roomId,
            stableKey = songStableKey
        )
    }
}
