package moe.ouom.neriplayer.kmp.app

import android.content.Context
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.api.ltw.reconnect.LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.data.ltw.ListenTogetherSessionManager
import moe.ouom.neriplayer.data.ltw.invite.buildListenTogetherInviteUri
import moe.ouom.neriplayer.data.ltw.invite.configuredListenTogetherBaseUrlOrNull
import moe.ouom.neriplayer.data.ltw.invite.isDefaultListenTogetherBaseUrl
import moe.ouom.neriplayer.data.ltw.invite.parseListenTogetherInvite
import moe.ouom.neriplayer.data.ltw.invite.resolveListenTogetherBaseUrl
import moe.ouom.neriplayer.data.ltw.mapping.DefaultListenTogetherSongMapper
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.ltw.platform.ListenTogetherNetworkListener
import moe.ouom.neriplayer.data.ltw.platform.ListenTogetherNetworkMonitor
import moe.ouom.neriplayer.data.ltw.platform.ListenTogetherPlatformHost
import moe.ouom.neriplayer.data.ltw.validation.format
import moe.ouom.neriplayer.data.ltw.validation.sanitizeListenTogetherJoinSecretOrNull
import moe.ouom.neriplayer.data.ltw.validation.validateListenTogetherNickname
import moe.ouom.neriplayer.data.ltw.validation.validateListenTogetherRoomCreation
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomSettings
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherValidationError
import moe.ouom.neriplayer.engine.together.TogetherSessions
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.kmp.together.RoomPlayer
import moe.ouom.neriplayer.kmp.together.RoomSongs
import moe.ouom.neriplayer.listentogether.profile.buildDefaultListenTogetherNickname
import moe.ouom.neriplayer.listentogether.profile.buildListenTogetherUserUuid

enum class TogetherConnection { OFFLINE, CONNECTING, ONLINE }

data class TogetherMember(val id: String, val name: String, val isHost: Boolean, val isMe: Boolean)

/** 房主定的规则，三个都默认开 */
@Serializable
data class TogetherRules(
    /** 听众也能切歌、暂停 */
    val membersControl: Boolean = true,
    /** 有人进出时先暂停 */
    val pausesOnChange: Boolean = true,
    /** 听众放不了的歌用房主的播放地址 */
    val sharesLinks: Boolean = true
)

data class TogetherState(
    /** null 表示没在房间里 */
    val roomId: String? = null,
    val connection: TogetherConnection = TogetherConnection.OFFLINE,
    val isHost: Boolean = false,
    val members: List<TogetherMember> = emptyList(),
    val rules: TogetherRules = TogetherRules(),
    /** 房主暂时掉线，房间还留着等他回来 */
    val hostIsAway: Boolean = false,
    /** 切歌、暂停现在管不管用 */
    val canControl: Boolean = true,
    /** 发给朋友的链接，只有拿得到口令时才有 */
    val inviteLink: String? = null,
    val myName: String = ""
) {
    val isActive: Boolean get() = roomId != null
}

data class TogetherProfile(val nickname: String, val server: String, val usesDefaultServer: Boolean, val rules: TogetherRules)

/** 从链接或剪贴板认出来的邀请 */
@ConsistentCopyVisibility
data class TogetherInvite internal constructor(
    val roomId: String,
    val inviter: String?,
    /** 朋友自己搭的服务器；null 表示用本机设置的那个 */
    val server: String?,
    internal val secret: String?,
    /** 链接里的服务器不是 https 或写错了：不照着连，除非自己已经设了同一台服务器 */
    internal val hasBadServer: Boolean
)

/**
 * 一起听：和朋友同步听同一首歌。和安卓连的是同一种房间，两边可以混着用。
 *
 * 提示都是代码，例如 `@member_joined|小明`，由界面翻译；不认识的原因不带 @，直接给原文。
 * 第一次用到时才建立会话，没用过的人不花任何代价
 */
class ListenTogether internal constructor(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val library: LibraryStore,
    private val resolveOnline: suspend (Song) -> ResolvedStream,
    private val mainDispatcher: CoroutineDispatcher,
    private val isMainThread: () -> Boolean,
    /** 要进房间了，局域网那边的先退出来 */
    private val onJoining: suspend () -> Unit = {},
    /** 正跟着局域网里别人的房间听，退出来以后放的是自己原来的队列 */
    private val isFollowing: () -> Boolean = { false },
    private val onJoined: () -> Unit
) {
    @Serializable
    private data class Saved(val server: String = "", val userId: String = "", val nickname: String = "", val rules: TogetherRules = TogetherRules())

    private val state = MutableStateFlow(TogetherState())
    private val notices = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private val network = Network()
    private val sessions by lazy { TogetherSessions() }
    private var room: RoomPlayer? = null

    internal val isActive: Boolean get() = state.value.isActive

    fun observe(onChange: (TogetherState) -> Unit): Subscription = Subscription(scope.launch { state.collect { onChange(it) } })

    fun observeNotices(onNotice: (String) -> Unit): Subscription = Subscription(scope.launch { notices.collect { onNotice(it) } })

    // region 会话

    private fun open(): RoomPlayer = room ?: RoomPlayer(scope, player, isMainThread, resolveOnline) { notices.tryEmit(it) }.also { opened ->
        opened.mapper = DefaultListenTogetherSongMapper(
            isLocalSong = { it.channelId == ListenTogetherChannels.LOCAL }, localAlbumIdentity = "", resolvedStreamUrls = opened::currentListenTogetherShareableStreamUrls
        )
        opened.session = sessions.open(opened, Platform(network), opened.mapper, mainDispatcher, isMainThread)
        opened.onJoined = onJoined
        room = opened
        player.room = opened
        follow(opened, opened.session)
        opened.session.start()
    }

    private fun follow(room: RoomPlayer, session: ListenTogetherSessionManager) {
        scope.launch {
            var known: Pair<String?, Boolean>? = null
            combine(session.sessionState, session.roomState) { mine, all -> describe(room, mine, all) }.distinctUntilChanged().collect { next ->
                state.value = next
                if (known != next.roomId to next.isHost) room.onRoomChanged()
                known = next.roomId to next.isHost
            }
        }
        scope.launch {
            combine(session.sessionState, session.roomState) { mine, all -> mine.roomNotice?.let { it to all?.version } }
                .distinctUntilChanged().filterNotNull().collect { (notice, _) -> notices.emit(TogetherText.token(notice)) }
        }
        scope.launch {
            // 不认识的多半是断线重连中的技术细节，面板上已经显示“正在重连”
            session.sessionState.map { it.lastError }.distinctUntilChanged().filterNotNull()
                .collect { error -> TogetherText.token(error).takeIf { it.startsWith("@") }?.let { notices.emit(it) } }
        }
    }

    private fun describe(room: RoomPlayer, mine: ListenTogetherSessionState, all: ListenTogetherRoomState?): TogetherState {
        val roomId = mine.roomId?.takeIf { it.isNotBlank() } ?: return TogetherState(myName = mine.nickname.orEmpty())
        val hostId = all?.controllerUserUuid ?: all?.members?.firstOrNull { it.role == "controller" }?.userUuid
        return TogetherState(
            roomId = roomId,
            connection = when (mine.connectionState) {
                ListenTogetherConnectionState.CONNECTED -> TogetherConnection.ONLINE
                ListenTogetherConnectionState.CONNECTING -> TogetherConnection.CONNECTING
                ListenTogetherConnectionState.DISCONNECTED -> TogetherConnection.OFFLINE
            },
            isHost = room.isController,
            members = all?.members.orEmpty().sortedBy { it.joinedAt }
                .map { TogetherMember(it.userUuid, it.nickname, isHost = it.userUuid == hostId, isMe = it.userUuid == mine.userUuid) },
            rules = all?.settings?.let { TogetherRules(it.allowMemberControl, it.autoPauseOnMemberChange, it.shareAudioLinks) } ?: TogetherRules(),
            hostIsAway = all?.roomStatus == ListenTogetherRoomStatuses.CONTROLLER_OFFLINE,
            canControl = room.blockReason() == null,
            inviteLink = inviteLink(mine, roomId),
            myName = mine.nickname.orEmpty()
        )
    }

    private fun inviteLink(mine: ListenTogetherSessionState, roomId: String): String? {
        val secret = sanitizeListenTogetherJoinSecretOrNull(mine.joinSecret) ?: return null
        return runCatching {
            buildListenTogetherInviteUri(roomId, mine.nickname, mine.baseUrl, secret) { it.format(Context) }
        }.getOrNull()
    }

    // endregion

    // region 名字和服务器

    private suspend fun saved(): Saved {
        val stored = library.value(KEY)?.let { text -> runCatching { LenientJson.decodeFromString(Saved.serializer(), text) }.getOrNull() } ?: Saved()
        if (stored.userId.isNotBlank() && stored.nickname.isNotBlank()) return stored
        return stored.copy(
            userId = stored.userId.ifBlank { buildListenTogetherUserUuid() }, nickname = stored.nickname.ifBlank { buildDefaultListenTogetherNickname() }
        ).also { save(it) }
    }

    private suspend fun save(value: Saved) = library.setValue(KEY, LenientJson.encodeToString(Saved.serializer(), value))

    @Throws(NeriException::class, CancellationException::class)
    suspend fun profile(): TogetherProfile = guarded {
        val saved = saved()
        TogetherProfile(saved.nickname, resolveListenTogetherBaseUrl(saved.server), usesDefaultServer = saved.server.isBlank(), rules = saved.rules)
    }

    /** 返回 null 表示改好了，否则是名字不行的原因 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun rename(nickname: String): String? = guarded {
        val name = nickname.trim()
        validateListenTogetherNickname(name)?.let { return@guarded it.format(Context) }
        save(saved().copy(nickname = name))
        null
    }

    /** 空白表示用默认服务器。返回 null 表示记下了 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun useServer(address: String): String? = guarded {
        val text = address.trim()
        val server = if (text.isEmpty() || isDefaultListenTogetherBaseUrl(text)) "" else configuredListenTogetherBaseUrlOrNull(text) ?: return@guarded BAD_ADDRESS
        save(saved().copy(server = server))
        null
    }

    /** 返回 null 表示那边确实是一起听的服务器 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun checkServer(address: String): String? = guarded {
        val server = if (address.isBlank()) resolveListenTogetherBaseUrl(null) else configuredListenTogetherBaseUrlOrNull(address) ?: address.trim()
        when (val problem = sessions.problemWith(server)) {
            null -> null
            "invalid_base_url" -> BAD_ADDRESS
            "invalid_response" -> "@server_invalid_response"
            else -> problem.ifBlank { "@server_unreachable" }
        }
    }

    /** 换一个新的身份，房间里的人会把你当成新来的。在房间里时不能换 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun resetIdentity() = guarded {
        if (!state.value.isActive) save(saved().copy(userId = buildListenTogetherUserUuid()))
    }

    // endregion

    // region 进出房间

    /** 用正在放的队列开一个房间。返回 null 表示成功，否则是原因 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun create(): String? = attempt {
        val room = open()
        // 这首分享不了时先说出来，不能等正在用的 Wi-Fi 房间散了才说
        if (!isFollowing()) problem(room)?.let { return@attempt it }
        onJoining()
        problem(room)?.let { return@attempt it }
        val saved = saved()
        val player = player.current
        val items = room.currentQueueFlow.value
        val song = room.currentSongFlow.value
        room.session.createRoom(
            baseUrl = resolveListenTogetherBaseUrl(saved.server), userUuid = saved.userId, nickname = saved.nickname,
            queue = items, currentIndex = player.queue.index, positionMs = this.player.positionMs(), isPlaying = player.wantsToPlay,
            roomSettings = saved.rules.toSettings(), currentSong = song
        )
        room.session.connectWebSocket()
        null
    }

    /** 现在放的这些能不能拿来开房间 */
    private fun problem(room: RoomPlayer): String? =
        validateListenTogetherRoomCreation(room.currentQueueFlow.value, player.current.queue.index, room.currentSongFlow.value, room.mapper)?.format(Context)

    /** 邀请链接，或者整段分享文字；认不出来就是 null */
    fun readInvite(text: String): TogetherInvite? =
        runCatching { parseListenTogetherInvite(text) }.getOrNull()?.let { TogetherInvite(it.roomId, it.inviterNickname, it.baseUrl, it.joinSecret, it.hasInvalidBaseUrl) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun join(invite: TogetherInvite): String? = attempt {
        val saved = saved()
        if (invite.hasBadServer && saved.server.isBlank()) return@attempt BAD_ADDRESS
        if (state.value.roomId == invite.roomId) return@attempt null
        onJoining()
        val session = open().session
        if (state.value.isActive) session.leaveRoom()
        session.joinRoom(
            baseUrl = configuredListenTogetherBaseUrlOrNull(invite.server) ?: resolveListenTogetherBaseUrl(saved.server),
            roomId = invite.roomId, userUuid = saved.userId, nickname = saved.nickname, joinSecret = invite.secret
        )
        session.connectWebSocket()
        null
    }

    /** 重新要一次房间的状态，连接断了就再连 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun refresh(): String? = attempt {
        val session = room?.session ?: return@attempt null
        val mine = session.sessionState.value
        val roomId = mine.roomId ?: return@attempt null
        if (mine.connectionState == ListenTogetherConnectionState.DISCONNECTED) session.connectWebSocket()
        session.refreshRoomState(mine.baseUrl ?: resolveListenTogetherBaseUrl(null), roomId)
        null
    }

    fun leave() {
        room?.session?.leaveRoom()
    }

    /** 不在房间里时只是记下来，下次开房间用 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun changeRules(rules: TogetherRules): String? = attempt {
        save(saved().copy(rules = rules))
        val session = room?.session
        if (session == null || !state.value.isActive || !state.value.isHost) return@attempt null
        session.updateRoomSettings(rules.toSettings()).let { if (it.ok) null else "@not_connected" }
    }

    private fun TogetherRules.toSettings() = ListenTogetherRoomSettings(membersControl, pausesOnChange, sharesLinks)

    /** 播放器只能在主线程碰，中途查完数据库也要回到主线程接着做 */
    private suspend fun attempt(block: suspend () -> String?): String? = guarded {
        try {
            withContext(mainDispatcher) { block() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NeriException) {
            throw error
        } catch (error: Exception) {
            TogetherText.token(error.message ?: "@action_failed")
        }
    }

    // endregion

    // region 系统状态

    fun onForeground() {
        room?.session?.onApplicationForegrounded()
    }

    fun onBackground() {
        room?.session?.onApplicationBackgrounded()
    }

    fun onNetworkChanged(isOnline: Boolean) = network.change(isOnline)

    /** 播放器取地址时经过这里，不在房间里就直接放行 */
    internal suspend fun resolve(song: Song, own: suspend (allowsReplacement: Boolean) -> ResolvedStream): ResolvedStream {
        val active = room?.takeIf { it.isActive } ?: return own(true)
        return active.resolve(song, own)
    }

    private class Network : ListenTogetherNetworkMonitor {
        private var listener: ListenTogetherNetworkListener? = null
        private var isOnline = true
        private var generation = 0

        /** 换了网络（比如从无线到蜂窝）也会再报一次，每次都算一个新的 */
        fun change(online: Boolean) {
            val target = listener
            if (online) {
                if (isOnline) target?.onDefaultNetworkLost(generation)
                generation++
                isOnline = true
                target?.onDefaultNetworkAvailable(generation)
                target?.onDefaultNetworkValidated(generation)
            } else if (isOnline) {
                isOnline = false
                target?.onDefaultNetworkLost(generation)
            }
        }

        override fun start(listener: ListenTogetherNetworkListener) {
            this.listener = listener
            if (isOnline) listener.onDefaultNetworkAvailable(generation)
        }

        override fun stop() {
            listener = null
        }

        override fun hasDefaultNetwork(): Boolean = isOnline
    }

    private class Platform(override val networkMonitor: ListenTogetherNetworkMonitor) : ListenTogetherPlatformHost {
        override val applicationContext: Context get() = Context
        override fun isInitialized(): Boolean = true
        override fun isPlaybackServiceReady(): Boolean = true
        override fun startForegroundSync(reason: String) = Unit
        override fun message(resourceId: Int): String = R.message(resourceId)
        override fun validationMessage(error: ListenTogetherValidationError): String = error.format(Context)
    }

    // endregion

    private companion object {
        const val KEY = "listen_together"
        const val BAD_ADDRESS = "@server_invalid_address"
    }
}

/** 服务器和会话给的原因换成界面认得的代码，规则和安卓的提示一致 */
internal object TogetherText {
    fun token(message: String): String {
        val text = message.trim()
        val lowered = text.lowercase()
        return when {
            text.startsWith("@") -> text
            text.startsWith("controller_offline:") -> "@notice_controller_offline|${text.substringAfter(':').toLongOrNull()?.coerceIn(0, 999) ?: 10}"
            text.startsWith("member_joined:") -> "@notice_member_joined|${text.substringAfter(':')}"
            text.startsWith("member_left:") -> "@notice_member_left|${text.substringAfter(':')}"
            text == "controller_reconnected" -> "@notice_controller_reconnected"
            text == LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON -> "@reconnect_exhausted"
            lowered == "controller_left" -> "@notice_controller_left"
            text == "controller_timeout" || text == "room_closed" || "room closed" in lowered -> "@notice_room_closed"
            "unauthorized" in lowered || "http=401" in lowered || "(401)" in lowered -> "@unauthorized"
            "room not initialized" in lowered || "not found in do" in lowered -> "@room_not_found"
            "controller offline" in lowered -> "@controller_offline"
            "member control disabled" in lowered -> "@member_control_disabled"
            "listen together" in lowered && "reconnect" in lowered -> "@reconnecting"
            "rejoin" in lowered && "room" in lowered -> "@rejoining"
            else -> text
        }
    }
}
