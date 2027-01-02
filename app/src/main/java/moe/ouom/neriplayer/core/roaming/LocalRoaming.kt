package moe.ouom.neriplayer.core.roaming

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlaybackUserNotice
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.data.traffic.isOfflineModeNow

private const val TAG = "NERI-LocalRoaming"

/** 一次放这么多首：后面看得到接下来是什么，改主意时队列里也不会剩一长串 */
private const val LOCAL_ROAMING_BATCH = 10

internal typealias LocalRoamingStation = RoamingStation<RoamingChoice>

/** 本地漫游：从分析过的歌里挑，不用登录，也不用联网 */
internal object LocalRoaming {
    val library: LocalRoamingLibrary by lazy { LocalRoamingLibrary.create() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val memory by lazy { LocalRoamingMemory(AppContainer.applicationContext) }
    val choice: StateFlow<RoamingChoice> get() = memory.choice

    val station: LocalRoamingStation by lazy {
        localRoamingStation(scope, PlayerManagerRoamingPort, ::pick) { failure, error ->
            NPLogger.w(TAG, "local roaming failed: $failure, error=${error?.message}")
            PlaybackUserNotice.show(AppContainer.applicationContext.getString(failure.localMessage()))
        }
    }

    private val follower by lazy { LocalRoamingFollower(scope, station) }

    /** 记下来；正在漫游时跟着换歌 */
    fun choose(choice: RoamingChoice) {
        val before = memory.choice.value
        memory.save(choice)
        follower.follow(before, choice)
    }

    private suspend fun pick(choice: RoamingChoice): List<SongItem> = withContext(Dispatchers.Default) {
        val songs = library.current(choice.sources).shuffled(choice)
        if (AppContainer.applicationContext.isOfflineModeNow()) songs.filter { it.isLocalSong() || GlobalDownloadManager.hasDownloadedSongCached(it) } else songs
    }
}

/**
 * 用不到账号，换号、退出都不影响它。
 *
 * 补歌时不给已经在队列里的：漫游过的歌单又被整个拿来播放时，队列仍算电台的，不能再接一遍
 */
internal fun localRoamingStation(
    scope: CoroutineScope,
    port: RoamingPlayerPort,
    pick: suspend (RoamingChoice) -> List<SongItem>,
    onFailure: (NeteaseRoamingFailure, Throwable?) -> Unit
): LocalRoamingStation {
    lateinit var station: LocalRoamingStation
    station = LocalRoamingStation(
        scope = scope,
        port = port,
        fetchBatch = { choice ->
            val songs = pick(choice)
            if (station.state.value.starting) songs else {
                val queued = port.queue.value.mapTo(HashSet()) { it.id }
                songs.filterNot { it.id in queued }
            }
        },
        onFailure = { _, failure, error -> onFailure(failure, error) },
        accountOf = { null },
        batchSize = LOCAL_ROAMING_BATCH
    )
    return station
}

/** 正在漫游时改了选择就换歌。类型可以连着点好几个，等点完再换，不然每点一下都换一首 */
internal class LocalRoamingFollower(private val scope: CoroutineScope, private val station: LocalRoamingStation) {
    private var waiting: Job? = null

    fun follow(before: RoamingChoice, choice: RoamingChoice) {
        waiting?.cancel()
        val running = station.state.value.mode ?: return
        val onlyKinds = before.copy(kinds = choice.kinds) == choice
        if (!onlyKinds) return station.start(choice)
        waiting = scope.launch {
            delay(KINDS_SETTLE_MILLIS)
            // 等的时候可能结束了漫游，或者从别处开始了另一个；又点回原样也不用换
            if (station.state.value.mode == running && choice != running) station.start(choice)
        }
    }

    private companion object {
        const val KINDS_SETTLE_MILLIS = 900L
    }
}

private fun NeteaseRoamingFailure.localMessage(): Int = when (this) {
    NeteaseRoamingFailure.EMPTY -> CoreCommonR.string.local_roaming_empty
    NeteaseRoamingFailure.ALL_DISLIKED -> CoreCommonR.string.roaming_failed_disliked
    NeteaseRoamingFailure.START_FAILED, NeteaseRoamingFailure.NOT_PLAYED -> CoreCommonR.string.local_roaming_failed
}

/** 记着上次选的心情、场景、类型和范围 */
internal class LocalRoamingMemory(context: Context) {
    private val stored = context.getSharedPreferences("local_roaming", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(read())
    val choice: StateFlow<RoamingChoice> = current.asStateFlow()

    fun save(choice: RoamingChoice) {
        current.value = choice
        stored.edit {
            putString(FEELING, choice.feeling?.name)
            putString(SCENE, choice.scene?.name)
            putStringSet(KINDS, choice.kinds.mapTo(HashSet()) { it.key })
            putStringSet(SOURCES, choice.sources)
        }
    }

    private fun read() = RoamingChoice(
        feeling = stored.getString(FEELING, null)?.let { name -> RoamingFeeling.entries.firstOrNull { it.name == name } },
        scene = stored.getString(SCENE, null)?.let { name -> RoamingScene.entries.firstOrNull { it.name == name } },
        kinds = RoamingKind.of(stored.getStringSet(KINDS, null).orEmpty()),
        sources = stored.getStringSet(SOURCES, null).orEmpty().toSet()
    )

    private companion object {
        const val FEELING = "feeling"
        const val SCENE = "scene"
        const val KINDS = "kinds"
        const val SOURCES = "sources"
    }
}
