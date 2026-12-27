package moe.ouom.neriplayer.core.player.playback.start

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.google.gson.Gson
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.PlayerManagerPlaybackWiring
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistencePort
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublication
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackSongHydration
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartPrefetch
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressPort
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.withSettings
import org.mockito.invocation.Invocation
import org.mockito.invocation.InvocationOnMock
import org.robolectric.RuntimeEnvironment

/**
 * 起播要碰的每一样东西都换成会记录的替身，存状态的那几样仍是真的
 *
 * [calls] 按发生的先后记下每一次改动，例如 `ExoPlayer.setMediaItem(https://a)`，只读的不记
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SongPlaybackStartFixture(val scope: TestScope, songs: List<SongItem>) {
    val calls = CopyOnWriteArrayList<String>()

    /** 按“类名.方法名”指定替身怎么回答，没指定的返回默认值 */
    val answers = HashMap<String, (InvocationOnMock) -> Any?>()
    var url: suspend () -> SongUrlResult = { SongUrlResult.Success("https://a") }
    var mods: ModGate? = null

    val nowPlaying = watched(NowPlayingStateOwner())
    val queue = watched(PlayerQueueStateStore(AppQueueSongIdentity).apply { publish(songs, 0) })
    val attempt = watched(PlaybackAttemptOwner(Any()) { 0L })
    val resume = watched(PlaybackResumeOwner {})
    val currentMedia = watched(CurrentPlaybackMediaOwner())
    val preferences = PlayerPreferencesOwner()
    val progress = watched(
        PlaybackProgressOwner(mock(PlaybackProgressPort::class.java), { song, other -> song.sameIdentityAs(other) }, { 0L })
    )
    private val status = watched(PlaybackStatusOwner())
    private val events = watched(PlayerEventChannels())
    private val player = replaced<ExoPlayer>()
    private val engine = replaced<PlayerEngineHandles>()
    private val session = replaced<PlayerRuntimeSession>()
    private val transport = replaced<PlaybackTransportOwner>()
    private val listenTogether = replaced<ListenTogetherPlaybackGate>()

    val start: SongPlaybackStart

    init {
        answers["PlayerEngineHandles.getApplication"] = { RuntimeEnvironment.getApplication() }
        answers["PlayerEngineHandles.getPlayer"] = { player }
        answers["PlayerRuntimeSession.getIoScope"] = { scope }
        answers["PlayerRuntimeSession.getMainScope"] = { scope }
        answers["PlayerRuntimeSession.getPlaybackTransportOwner"] = { transport }
        answers["PlaybackMediaItems.computeCacheKey"] = { "cache-${it.getArgument<SongItem>(0).id}" }
        answers["PlaybackMediaItems.buildMediaItem"] = { MediaItem.fromUri(it.getArgument<String>(1)) }
        answers["PlaybackCacheDescriptors.synchronizeCachedPlaybackDescriptor"] =
            { CachedPlaybackDescriptorSynchronizationResult.NO_METADATA }
        answers["ListenTogetherStreams.listenTogetherPreferredQualityKey"] = { "exhigh" }
        answers["ManagedPlaybackStart.resolveCurrentPlaybackStartPlan"] = { PlaybackStartPlan(false, 0L, 1f) }
        answers["PlaybackSongPublicationPort.setCurrentSongForPlayback"] = { nowPlaying.publishCurrentSong(it.getArgument(0)) }
        answers["PlaybackCandidateFailover.configure"] = {
            attempt.installCandidates(it.getArgument<SongUrlResult.Success>(0).playbackCandidates(), it.getArgument(1), it.getArgument(2))
        }
        answers["SongUrlResolver.resolveSongUrl"] = { call -> suspended(call) { url() } }
        start = build()
    }

    fun play(index: Int = 0, positionMs: Long = 0L, source: PlaybackCommandSource = PlaybackCommandSource.LOCAL, startPaused: Boolean = false) {
        start.playAtIndex(index, resumePositionMs = positionMs, commandSource = source, startPaused = startPaused)
        scope.runCurrent()
    }

    /** [names] 是类名；给出的次序不影响结果，只是把无关的挑掉 */
    fun callsTo(vararg names: String): List<String> = calls.filter { it.substringBefore('.') in names }

    fun didCall(name: String): Boolean = calls.any { it.substringBefore('(') == name }

    /** 只有补歌曲信息这一步，文件里读到什么由 [read] 决定 */
    fun hydration(localRepo: LocalPlaylistRepository, read: (SongItem, Boolean) -> SongItem) = PlaybackSongHydration(
        engine, session, nowPlaying, queue, attempt, statePersistence(), SongMetadataMutations(), replaced<SongMetadataPublication>(),
        replaced<PlaybackSongPublicationPort>(), { localRepo }, { replaced<PlayerDownloadAccess>() },
        { _, song, managed -> read(song, managed) }
    )

    fun prefetch() = PlaybackStartPrefetch(engine, nowPlaying, queue, currentMedia, replaced(), replaced(), replaced(), replaced())

    private fun build(): SongPlaybackStart = PlayerManagerPlaybackWiring.createSongPlaybackStart(
        engine = engine,
        runtimeSession = session,
        nowPlaying = nowPlaying,
        playerPreferences = preferences,
        playbackFade = PlaybackFadePreferencesOwner().apply { update { it.copy(crossfadeOutDurationMs = 700L) } },
        playbackVolume = replaced(),
        queueStore = queue,
        playbackStatus = status,
        playbackAttempt = attempt,
        statePersistence = statePersistence(),
        playbackProgressOwner = progress,
        playbackResume = resume,
        playbackStartupWatchdog = replaced(),
        playbackRuntimeWatchdog = replaced(),
        playbackCandidates = replaced<PlaybackCandidateFailover>(),
        urlRefresh = replaced(),
        currentMedia = currentMedia,
        externalLyricOutput = replaced(),
        listenTogetherGate = listenTogether,
        playbackDemand = replaced(),
        youtubePrefetch = replaced(),
        genericUrlPrefetch = replaced(),
        dlnaPlayback = replaced<DlnaPlaybackBridge>(),
        serverRecovery = replaced(),
        urlRefresher = replaced(),
        songUrlResolver = replaced(),
        listenTogetherStreams = replaced<ListenTogetherStreams>(),
        playbackCacheDescriptors = replaced(),
        playbackMediaItems = replaced(),
        lateLongFormResume = replaced(),
        mutations = replaced(),
        metadataPublication = replaced(),
        managedStart = replaced(),
        progressUpdates = replaced(),
        eventChannels = events,
        localRepo = { error("only local songs are looked up in the playlists") },
        downloads = { replaced<PlayerDownloadAccess>() },
        failureRecovery = replaced(),
        modGate = ModPlaybackGate({ song, asks -> calls += "mods.chooseQuality(song${song.id}, $asks)" }) { mods },
        lifecycle = replaced<PlaybackLifecyclePort>(),
        songPublication = replaced<PlaybackSongPublicationPort>(),
        transportPort = replaced<SongPlaybackStartTransportPort>()
    )

    /** 落盘命令的默认参数会直接读播放进度和队列，这几样必须是真的；真正的写盘不发生 */
    private fun statePersistence(): PlayerStatePersistence = watched(
        PlayerStatePersistence(
            engine = engine, runtimeSession = session, nowPlaying = nowPlaying, queueStore = queue,
            queueSessionBindings = mock(PlayerQueueSessionBindings::class.java), playbackStatus = status,
            playbackResume = resume, playbackAttempt = attempt, currentMedia = currentMedia, playerPreferences = preferences,
            listenTogetherGate = listenTogether, statePersistClock = mock(PlaybackStatePersistClock::class.java),
            statePersistenceWriter = mock(PlaybackStateWriter::class.java),
            statePersistenceCoordinator = PlaybackStatePersistenceCoordinator(), heartbeat = mock(PlaybackHeartbeat::class.java),
            listenTogetherStreams = mock(ListenTogetherStreams::class.java),
            downloads = { mock(PlayerDownloadAccess::class.java) }, gson = Gson(), port = mock(PlayerStatePersistencePort::class.java),
        ).apply { replaceScheduleForTest { _, _, _ -> } }
    )

    private inline fun <reified T : Any> replaced(): T = mock(T::class.java, withSettings().defaultAnswer { answer(T::class.java, it) })

    /** 行为照旧，只多记一笔 */
    private inline fun <reified T : Any> watched(real: T): T =
        mock(T::class.java, withSettings().spiedInstance(real).defaultAnswer { call ->
            record(T::class.java, call)
            call.callRealMethod()
        })

    private fun answer(type: Class<*>, call: InvocationOnMock): Any? {
        val name = record(type, call)
        val answer = answers[name]?.invoke(call)
        if (call.method.returnType == Void.TYPE) return null
        return answer ?: defaultAnswer(call)
    }

    /** 挂起函数的返回类型写在回调参数里，Mockito 看不出它要的是布尔值，会答成空 */
    private fun defaultAnswer(call: InvocationOnMock): Any? {
        val callback = call.method.genericParameterTypes.lastOrNull()?.typeName.orEmpty()
        return if (callback.endsWith("Continuation<? super java.lang.Boolean>")) false else RETURNS_DEFAULTS.answer(call)
    }

    private fun record(type: Class<*>, call: InvocationOnMock): String {
        val method = call.method.name.substringBefore('$').substringBefore('-')
        val name = "${type.simpleName}.$method"
        val arguments = call.arguments
        val reads = method in READS || arguments.isEmpty() && READ_PREFIX.containsMatchIn(method)
        if (!reads) calls += arguments.joinToString(prefix = "$name(", postfix = ")", transform = ::describe)
        return name
    }

    private fun describe(value: Any?): String = when (value) {
        is SongItem -> "song${value.id}" + if (value.durationMs > 0L) "/${value.durationMs}" else ""
        is SongUrlResult.Success -> value.url
        is MediaItem -> value.localConfiguration?.uri.toString()
        is PlaybackAudioInfo -> "audio:${value.qualityKey}"
        is Job -> "job"
        is Function<*> -> "block"
        is CoroutineScope -> "scope"
        is List<*> -> value.joinToString(prefix = "[", postfix = "]", transform = ::describe)
        else -> value.toString().takeUnless { it.contains('@') } ?: value!!.javaClass.simpleName
    }

    /** 挂起函数的替身：和真的一样，回答之前可以先等别的事 */
    private fun suspended(call: InvocationOnMock, block: suspend () -> Any?): Any? {
        // Mockito 给出的参数里没有协程的回调，原始参数里才有
        @Suppress("UNCHECKED_CAST") val answer = (call as Invocation).rawArguments.last() as Continuation<Any?>
        CoroutineScope(answer.context).launch { answer.resumeWith(runCatching { block() }) }
        return COROUTINE_SUSPENDED
    }

    companion object {
        private val READ_PREFIX = Regex("^(get|is)[A-Z]")
        private val READS = setOf("snapshot", "currentCandidate", "pendingSeekPositionOrNull", "computeCacheKey", "replaceScheduleForTest")

        /** 主线程换成测试的时钟，队列里先放好 [songs] */
        fun withFixture(vararg songs: SongItem, block: suspend SongPlaybackStartFixture.() -> Unit) = runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            PlayerTestEnvironment.install()
            try {
                SongPlaybackStartFixture(this, songs.toList().ifEmpty { listOf(song(1L), song(2L)) }).block()
            } finally {
                PlayerTestEnvironment.reset()
                Dispatchers.resetMain()
            }
        }

        fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 0L, 0L, null, channelId = "netease")

        fun youtube(id: Long) =
            song(id).copy(channelId = "youtubeMusic", mediaUri = buildYouTubeMusicMediaUri("abcdefghij$id"), album = "YouTube Music")
    }
}
