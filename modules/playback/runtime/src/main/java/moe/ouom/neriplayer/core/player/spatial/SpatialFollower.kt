package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.core.player.prepare.guarded
import moe.ouom.neriplayer.data.model.SongItem

/** 正在放的这首歌拆开了没有 */
enum class SpatialSong {
    /** 没有在用空间音频放歌 */
    OFF,

    /** 等整首歌缓冲完 */
    BUFFERING,
    COMPUTING,
    PLACED,

    /** 拆开了，不过原曲本来就宽，选自动时原样铺开 */
    WIDE,

    /** 试听、电台和太长的不拆 */
    UNAVAILABLE
}

/** 正在放的那份录音，试听片段没有 [recording]；[ready] 为空表示还没有整首都在手机上 */
internal class SpatialSource(val recording: String?, val ready: TrackAudio?)

internal interface SpatialFollowPort {
    val isPlaying: Flow<Boolean>

    /** 接着要放的那首 */
    val next: Flow<SongItem?>

    /** 播放器还没换到这首时为空 */
    suspend fun source(song: SongItem): SpatialSource?

    /** 不知道多长时不大于 0 */
    fun lengthMs(song: SongItem): Long

    /** 另取一份最低音质，用完要关闭；会花流量时为空 */
    suspend fun fetch(song: SongItem): FetchedAudio?

    /** 存着的摆法宽不宽，没有时为空 */
    suspend fun isWide(recording: String): Boolean?

    /** 手机发烫时等它凉下来 */
    suspend fun awaitCool()

    /** 模型还没下成就一直等 */
    suspend fun model(): ByteArray

    suspend fun prepareAhead(song: SongItem)
}

/** 边放边算：整首歌一到手机上就在后台算，算好由 [SpatialPlayback] 当场换上，再把下一首也备好 */
internal class SpatialFollower(private val port: SpatialFollowPort, private val preparer: SpatialPreparer) {
    private val mutableState = MutableStateFlow(SpatialSong.OFF)
    val state: StateFlow<SpatialSong> = mutableState.asStateFlow()

    /** [songs] 是正在放的歌，用不上空间音频时为空 */
    suspend fun follow(songs: Flow<SongItem?>) = songs.collectLatest { song ->
        if (song == null) {
            mutableState.value = SpatialSong.OFF
            return@collectLatest
        }
        val recording = settle(song)
        coroutineScope {
            launch { port.next.collectLatest { next -> if (next != null) port.prepareAhead(next) } }
            recheck(song, recording)
        }
    }

    /** 换音源时地址先变、播放器后换，刚开始看到的可能还是旧的那份录音 */
    private suspend fun recheck(song: SongItem, first: String?) {
        var settled = first
        repeat(RECHECKS) {
            delay(POLL_MS)
            val now = port.source(song)?.recording
            if (now != null && now != settled) settled = settle(song)
        }
    }

    /** 拆好了，或者确定不能拆时才返回；返回的是放的哪份录音 */
    private suspend fun settle(song: SongItem): String? {
        var waited = 0L
        while (true) {
            val source = port.source(song)
            val recording = source?.recording
            if (recording != null && show(recording)) return recording
            if (isOutOfReach(source, port.lengthMs(song), waited)) return recording.also { give(SpatialSong.UNAVAILABLE) }
            if (recording != null && work(song, recording, source.ready, waited)) return recording
            give(SpatialSong.BUFFERING)
            port.isPlaying.first { it }
            delay(POLL_MS)
            waited += POLL_MS
        }
    }

    /** 有整首就算，等了一阵还没有就另取一份试一次；返回这首是不是有结论了 */
    private suspend fun work(song: SongItem, recording: String, ready: TrackAudio?, waited: Long): Boolean {
        if (ready == null && waited != FETCH_AFTER_MS) return false
        if (compute(song, recording, ready)) return true
        if (ready != null) give(SpatialSong.UNAVAILABLE)
        return ready != null
    }

    private fun isOutOfReach(source: SpatialSource?, lengthMs: Long, waited: Long): Boolean = when {
        lengthMs > LONGEST_MS -> true
        source == null -> waited >= GIVE_UP_AFTER_MS
        else -> source.recording == null || (lengthMs <= 0L && waited >= GIVE_UP_AFTER_MS)
    }

    private suspend fun show(recording: String): Boolean {
        val wide = port.isWide(recording) ?: return false
        give(if (wide) SpatialSong.WIDE else SpatialSong.PLACED)
        return true
    }

    private fun give(state: SpatialSong) {
        mutableState.value = state
    }

    /** [ready] 为空时另取一份 */
    private suspend fun compute(song: SongItem, recording: String, ready: TrackAudio?): Boolean {
        give(SpatialSong.COMPUTING)
        val model = port.model()
        port.awaitCool()
        var copy: FetchedAudio? = null
        try {
            return guarded {
                preparer.prepare(recording, model) { ready ?: port.fetch(song).also { copy = it }?.audio }
            } && show(recording)
        } finally {
            copy?.close()
        }
    }

    internal companion object {
        /** 多久看一次缓冲完了没有 */
        const val POLL_MS = 2_000L

        /** 这么久还没缓冲完，才值得另取一份小的 */
        const val FETCH_AFTER_MS = 6_000L
        const val GIVE_UP_AFTER_MS = 10_000L

        /** 开始放以后再看这么多次，是不是又换了音源 */
        const val RECHECKS = 5
        const val LONGEST_MS = TrackInsightAnalyzer.MAX_SECONDS * 1_000L
    }
}
