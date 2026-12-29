package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import coil.Coil
import kotlin.math.abs
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeck
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmapCache

/** 播放页刚打开、歌刚换过来时先忙正事，过这么久再备前后两首的封面。手指先动起来就不等了 */
private const val PREPARE_DELAY_MILLIS = 350L

/** 连着切歌时，正在滑出去的最多留这么多张 */
private const val LEAVING_KEPT = 3

/** 系统给 2 GB 和 4 GB 手机的堆上限默认正好是这个值，到这里都算内存小，停着时不为看不见的封面多占几兆 */
private const val TIGHT_MEMORY_CLASS_MB = 192

/** 封面怎么取。前后几首和正在放的用同样的边长，换过来时直接接上，不用再解码一遍 */
internal data class NowPlayingCoverLoading(val offlineMode: Boolean, val sizePx: Int, val light: Boolean = false) {
    val targetPx: Int get() = nowPlayingCoverDisplayTargetPx(sizePx)

    /** 只要小播放条那么大的一份，先顶着用 */
    fun lighter(): NowPlayingCoverLoading =
        if (targetPx <= NowPlayingCoverHandoffMaxDimensionPx) this else copy(sizePx = NowPlayingCoverHandoffMaxDimensionPx, light = true)
}

/**
 * 旁边的封面要备多大的。停着时看不到它们，内存紧的手机上先备小的一份，手指一放上来就换成清楚的
 *
 * 模组的过渡停着时也可能露出旁边两张，那时照常备清楚的
 */
@Composable
internal fun sideCoverLoading(loading: NowPlayingCoverLoading, deck: CoverDeck): NowPlayingCoverLoading {
    val context = LocalContext.current.applicationContext
    val tight = remember(context) {
        val memory = context.getSystemService(ActivityManager::class.java)
        memory.isLowRamDevice || memory.memoryClass <= TIGHT_MEMORY_CLASS_MB
    }
    return if (tight && deck.deep && !deck.awake) loading.lighter() else loading
}

/** 提前解码好的一张封面 */
internal class PreparedCover(val frame: NowPlayingCoverFrame, val handoff: NowPlayingCoverHandoff?) {
    fun isSharpAt(targetPx: Int): Boolean = (frame.decodedTargetPx ?: 0) >= targetPx
}

/** 备好的封面。只留眼前这几首的，离开播放页就全部放掉 */
@Stable
internal class NowPlayingCoverShelf(private val owner: NowPlayingCoverOwner) {
    private val covers = mutableStateMapOf<String, PreparedCover>()
    private val preparing = HashMap<String, Mutex>()
    private var base = 0
    private var current: SongOnStage? = null

    /** 刚离开中间的还在往外走，这时它们仍是原来那几首歌，不管队列里现在怎么排。连着切歌时不止一张 */
    var leaving = emptyMap<Int, SongOnStage>()
        private set

    operator fun get(key: String): PreparedCover? = covers[key]

    /** 正在放的那张换到了 [base] 上：旧的封面留给旁边，新的封面交给主封面。[targetPx] 是主封面要的边长 */
    fun turn(base: Int, song: SongOnStage?, targetPx: Int) {
        val before = current
        if (song != null && (base != this.base || song.key != before?.key)) {
            before?.let { left -> owner.preparedCover(left.key)?.let { covers[left.key] = it } }
            val ready = covers[song.key]
            if (base != this.base) {
                leaving = (if (before == null) leaving else leaving + (this.base to before)).filterKeys { it != base && abs(it - base) <= LEAVING_KEPT }
                owner.turnTo(song.key, ready)
            } else if (ready != null && ready.isSharpAt(targetPx)) {
                // 没有滑过来，主封面自己渐变过去。小一号的不交，渐变到一半再换成清楚的，剩下的那半段就没有了
                owner.adopt(song.key, ready)
            }
        }
        this.base = base
        current = song
    }

    fun settle() {
        leaving = emptyMap()
    }

    fun keepOnly(keys: Set<String>) {
        covers.keys.retainAll(keys)
        preparing.keys.retainAll(keys)
    }

    /**
     * 还没有备好时才用 [decode] 备一张
     *
     * 只有两首歌来回循环时两边是同一张封面，先来的那边在备，后来的等它备完直接用
     */
    suspend fun prepare(key: String, coverUrl: String, targetPx: Int, decode: suspend () -> PreparedCover?) {
        preparing.getOrPut(key, ::Mutex).withLock {
            if (!isReady(key, coverUrl, targetPx)) decode()?.let { covers[key] = it }
        }
    }

    fun isReady(key: String, coverUrl: String, targetPx: Int): Boolean {
        val ready = covers[key] ?: return false
        // 从音频里取出来的封面在旁边只用缩略图，这就是它能有的最清楚的一份
        val needed = if (ready.frame.original == null) targetPx else min(targetPx, NowPlayingCoverHandoffMaxDimensionPx)
        return ready.frame.coverUrl == coverUrl && ready.isSharpAt(needed)
    }

    /** 停稳以后旁边的已经看不见了，不用再占着一整张原图。真的换回来时再取 */
    suspend fun dropOriginal(key: String) {
        val cover = covers[key] ?: return
        val small = withContext(Dispatchers.Default) { cover.frame.withoutOriginalPixels() } ?: return
        if (covers[key] === cover) covers[key] = PreparedCover(small, cover.handoff)
    }

    /** 大的那份放掉，只留小的。没有小的就整张放掉，等着重新备一份小的 */
    fun lighten(key: String) {
        val cover = covers[key] ?: return
        if (!cover.isSharpAt(NowPlayingCoverHandoffMaxDimensionPx + 1)) return
        val small = cover.handoff ?: RetainedPlaybackCoverBitmapCache.getExact(key, cover.frame.coverUrl)?.let { NowPlayingCoverHandoff(it.bitmap, it.decodedTargetPx) }
        if (small == null) {
            covers.remove(key)
        } else {
            covers[key] = PreparedCover(cover.frame.copy(decodedBitmap = small.bitmap, decodedTargetPx = small.decodedTargetPx), small)
        }
    }
}

@Composable
internal fun PrepareCover(shelf: NowPlayingCoverShelf, song: SongOnStage, loading: NowPlayingCoverLoading, deck: CoverDeck) {
    val context = LocalContext.current
    val coverUrl = rememberSongDisplayCoverUrl(song.song)
    LaunchedEffect(shelf, song.key, coverUrl, loading) {
        if (loading.light) shelf.lighten(song.key)
        if (coverUrl == null || shelf.isReady(song.key, coverUrl, loading.targetPx)) return@LaunchedEffect
        withTimeoutOrNull(PREPARE_DELAY_MILLIS.milliseconds) { snapshotFlow { deck.awake }.first { it } }
        shelf.prepare(song.key, coverUrl, loading.targetPx) { prepareCover(context, song, coverUrl, loading) }
    }
}

private suspend fun prepareCover(context: Context, song: SongOnStage, coverUrl: String, loading: NowPlayingCoverLoading): PreparedCover? {
    val source = buildNowPlayingCoverSource(
        coverUrl, song.key, listOf(song.key),
        LocalAssetInvalidationBus.rootGenerationFlow.value, LocalAssetInvalidationBus.currentSongRevision(song.song.stableKey()), song.song
    )
    val frame = buildNowPlayingCoverRequest(source.coverUrl, song.key, source.cacheKey, original = source.original)?.frame ?: return null
    val request = nowPlayingCoverImageRequest(context, frame, loading.sizePx, loading.offlineMode)
    val drawable = Coil.imageLoader(context).execute(request).drawable ?: return null
    val displayPx = loading.targetPx
    val bitmap = nowPlayingCoverSourceBitmap(drawable, displayPx) ?: return null
    // 旁边几首不去音频里取原图，真的换过来了再取，不会一次占着好几张大图
    val decoded = withContext(Dispatchers.Default) { decodeNowPlayingCover(frame, bitmap, displayPx) } ?: return null
    // 先备的小份本来就按缩略图那么大取，看不出落盘的是不是缩略图，等备清楚的那份时再认
    val original = decoded.original.takeUnless { loading.light }
    return PreparedCover(
        frame.copy(decodedBitmap = decoded.display, decodedTargetPx = decoded.targetPx, original = original), decoded.handoff
    )
}
