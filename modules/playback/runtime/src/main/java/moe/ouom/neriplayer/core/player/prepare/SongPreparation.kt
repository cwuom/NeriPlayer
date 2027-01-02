package moe.ouom.neriplayer.core.player.prepare

import android.content.Context
import android.os.SystemClock
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.insight.AppLocalInsightPort
import moe.ouom.neriplayer.core.player.insight.PlayerManagerPlayingMediaPort
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.prefetch.isOnFreeNetwork
import moe.ouom.neriplayer.core.player.prefetch.isOnMobileData
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import java.io.File
import java.time.LocalDate

private const val DIRECTORY = "song-prepare"

/** 让系统安排后台任务；测试里换成假的 */
internal interface PrepareSchedule {
    /** 正在做的那次会接着做新加的，没有在做就马上开始 */
    fun start()
    fun cancel()
}

/** 安排、查看和停下预处理；队列存在磁盘上，退出应用以后还在 */
class SongPreparationController internal constructor(
    private val queue: PrepareQueue,
    private val schedule: PrepareSchedule,
    private val scope: CoroutineScope
) {
    val progress: StateFlow<PrepareProgress> = queue.progress

    init {
        scope.launch { queue.load() }
    }

    /** 排好以后告诉调用方排上了几首；等的那一边不在了也会排完 */
    suspend fun start(songs: List<SongItem>, items: Set<PrepareItem>): PrepareAdmission {
        if (songs.isEmpty() || items.isEmpty()) return PrepareAdmission(accepted = 0, refused = 0)
        return scope.async {
            queue.add(songs.map { PrepareTask(it, items) }).also { schedule.start() }
        }.await()
    }

    fun resume() {
        schedule.start()
    }

    /** 停下来，没做的还留着 */
    fun pause() {
        schedule.cancel()
    }

    /** 不做了；已经算好的结果不受影响 */
    fun clear() {
        schedule.cancel()
        scope.launch { queue.clear() }
    }
}

/** 应用还没初始化完（例如只渲染单个组件的测试）时返回 null */
object SongPreparation {
    /** 一次能排多少首，多出来的不会加进去 */
    const val MAX_SONGS: Int = PrepareQueue.MAX_SONGS

    private class Parts(context: Context) {
        private val directory = File(context.noBackupFilesDir, DIRECTORY)
        val queue = PrepareQueue(PrepareQueueFiles(directory, Gson()))
        val log = AutoPrepareLog(File(directory, "automatic")) { item ->
            when (item) {
                PrepareItem.LYRICS -> LyricWordAlignment.preparerOrNull()?.evictedUntilDay()
                PrepareItem.SPATIAL -> SpatialAudio.store.evictedUntilDay()
                PrepareItem.MOOD -> null
            }
        }
        val controller = SongPreparationController(
            queue, SongPrepareWorker.schedule(context), CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1, "song-prepare"))
        )
    }

    private val parts by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { Parts(PlayerDependencies.applicationContext) }

    private val mutableAutomatic = MutableStateFlow<SongItem?>(null)

    /** 后台正在自动处理的歌，没有在做时为空 */
    val automatic: StateFlow<SongItem?> = mutableAutomatic.asStateFlow()

    /** 刚停下的那次可能还没退完，新的一次等它让出队列 */
    private val turn = Mutex()

    fun controllerOrNull(): SongPreparationController? = if (PlayerDependencies.isInitialized()) parts.controller else null

    /** 做完或者不宜再做时才返回；模型没有准备好时为空 */
    internal suspend fun run(context: Context): PrepareEnd? {
        val preparer = preparer(context) ?: return null
        val runner = PrepareRunner(parts.queue, context::isOnFreeNetwork, PrepareConditions(context)::hold, preparer::prepare)
        return turn.withLock { runner.run() }
    }

    /** 充电并连着 Wi-Fi 时自动做一点；用户自己排的随时可以插进来，最多等它做完手上这一首 */
    internal suspend fun runAutomatically(context: Context): AutoPrepareEnd? {
        val preparer = preparer(context) ?: return null
        val began = SystemClock.elapsedRealtime()
        val hold = PrepareConditions(context)::hold
        val runner = AutoPrepareRunner(
            log = parts.log,
            today = { LocalDate.now().toEpochDay() },
            mayStart = {
                SystemClock.elapsedRealtime() - began < AutoPrepareRunner.START_WITHIN_MS && !turn.isLocked && hold() == null && !context.isOnMobileData()
            },
            mayGoOn = { hold() == null },
            prepare = { task ->
                turn.withLock {
                    mutableAutomatic.value = task.song
                    preparer.prepare(task)
                }
            }
        )
        return try {
            runner.run(AutoPrepareSongs(context).all(), AutoPrepareSongs.items())
        } finally {
            mutableAutomatic.value = null
        }
    }

    /** 马上要放的这首，趁现在把空间摆法算好；没有在手机上的，只在不花流量时另取 */
    internal suspend fun placeAhead(context: Context, song: SongItem) {
        preparer(context)?.prepare(PrepareTask(song, setOf(PrepareItem.SPATIAL)))
    }

    /** [song] 的这一项结果坏了，已经删掉；下次自动预处理时重做 */
    internal fun redo(song: String, item: PrepareItem) = parts.log.forget(logKey(song), item)

    /** 自动算好了多少首，后台又算好时会变；收的时候要读文件，不能在主线程上 */
    fun automaticallyPrepared(): Flow<Int> = if (PlayerDependencies.isInitialized()) parts.log.prepared else flowOf(0)

    private fun preparer(context: Context): SongPreparer? {
        val lyrics = LyricWordAlignment.preparerOrNull() ?: return null
        val insight = AppLocalInsightPort(
            context = { context },
            repository = { TrackInsightRepository.getInstance(context) },
            durationMs = { null },
            readLyrics = { song, allowNetwork ->
                val media = PlayerManagerPlayingMediaPort
                media.storedLyrics(song).ifEmpty { if (allowNetwork) media.lyrics(song) else emptyList() }
            }
        )
        return SongPreparer(PlayerManagerSongPreparePort(context), lyrics, insight, AppLocalInsightPort.analysisDispatcher, SpatialAudio.preparer)
    }
}
