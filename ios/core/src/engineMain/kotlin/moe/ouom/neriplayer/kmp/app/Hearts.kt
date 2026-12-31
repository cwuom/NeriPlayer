package moe.ouom.neriplayer.kmp.app

import kotlin.concurrent.Volatile
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.isSameVideo
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/**
 * 界面上该亮的红心。[cloud] 是网易云账号里的，只收藏到网易云时才有；播客单集的红心只存本机，不看它。
 * [videos] 是 [local] 里的视频，同一个视频的两种编号都要亮
 */
data class Hearts(
    val local: Set<String> = emptySet(), val cloud: Set<String>? = null, private val isEpisode: (Song) -> Boolean = Song::isEpisode, private val videos: List<Song> = emptyList()
) {
    fun contains(song: Song): Boolean = song.key in local || cloud != null && song.key in cloud && !isEpisode(song) ||
        song.platform == Platform.BILIBILI && videos.any { it.isSameVideo(song) }

    /** 点下去马上要显示的样子，这时还没存 */
    internal fun with(song: Song, isLiked: Boolean): Hearts = when {
        !isLiked -> videos.partition { it.key == song.key || it.isSameVideo(song) }.let { (gone, left) ->
            copy(local = local - song.key - gone.mapTo(HashSet()) { it.key }, cloud = cloud?.minus(song.key), videos = left)
        }
        cloud != null && song.platform == Platform.NETEASE && !isEpisode(song) -> copy(cloud = cloud + song.key)
        else -> copy(local = local + song.key, videos = if (song.platform == Platform.BILIBILI) videos + song else videos)
    }
}

/** 一次收藏很多首的结果，拿着它可以撤销。[cloudOnly] 只存进了网易云，[failed] 首它没有收，[reason] 是它给的说法 */
class FavoritesAdded internal constructor(
    val added: Int, val failed: Int, val reason: String, val cloudOnly: List<Song>,
    internal val change: Long, internal val songs: List<Song>, internal val account: Long?
)

/** 点了红心存到哪里、界面上亮哪些。网易云歌曲按 [target] 来，播客单集不管选了什么都存本机 */
internal class HeartKeeper(
    private val library: LibraryStore,
    edits: SongEditStore,
    private val likes: () -> NeteaseLikes,
    private val isSignedIn: suspend () -> Boolean,
    /** 网易云登录的是谁，没有登录时为空 */
    private val account: () -> Long?
) {
    private val isEpisode: (Song) -> Boolean = edits::isEpisode

    val shown = MutableStateFlow(Hearts(isEpisode = isEpisode))

    /** [target] 和 [account] 是点的时候选的地方、登录着的那个人。轮到它时换了人就不能再改网易云，更不能改存到本机去 */
    private class Tap(val song: Song, val isLiked: Boolean, val target: FavoriteTarget, val account: Long?) {
        val isCloudOnly: Boolean get() = target == FavoriteTarget.NETEASE && account != null

        /** 存好了，或者没存成 */
        val saved = Job()
    }

    /** 点了还没存好的，按点的先后。别的红心存好了重新读一遍时，它们仍照点下去的样子显示 */
    private val taps = MutableStateFlow<List<Tap>>(emptyList())

    /** 点了还没全办完的，带到另一边的那一步也算 */
    private val unsettled = MutableStateFlow<List<Tap>>(emptyList())

    @Volatile
    var target = FavoriteTarget.LOCAL

    val isCloudOnly: Boolean get() = target == FavoriteTarget.NETEASE && account() != null

    /** 正在办的网易云歌曲。两边同步时要让开它们，以点的为准 */
    fun unsettledIds(): Set<Long> = unsettled.value.mapNotNullTo(HashSet()) { tap -> tap.song.id.toLongOrNull()?.takeIf { tap.song.platform == Platform.NETEASE } }

    suspend fun refresh() {
        val local = library.favoriteKeys()
        val videos = library.favoriteVideos()
        val saved = if (!isCloudOnly) Hearts(local, isEpisode = isEpisode, videos = videos) else {
            val episodes = library.neteaseFavorites().filterValues { it }.keys.map { "netease:$it" }
            Hearts(local.filterTo(HashSet()) { !it.startsWith("netease:") } + episodes, likes().cloudKeys(), isEpisode, videos)
        }
        shown.value = taps.value.filter(::belongs).fold(saved) { hearts, tap -> hearts.with(tap.song, tap.isLiked) }
    }

    /** 点了以后换了人，或者改成收藏到别处，网易云歌曲的那一下就和现在亮的红心无关了 */
    private fun belongs(tap: Tap): Boolean =
        tap.song.platform != Platform.NETEASE || isEpisode(tap.song) || tap.isCloudOnly == isCloudOnly && (!isCloudOnly || tap.account == account())

    suspend fun set(song: Song, isLiked: Boolean) {
        val tap = Tap(song, isLiked, target, account())
        unsettled.update { it + tap }
        try { settle(tap) } finally { unsettled.update { it - tap } }
    }

    /** 一次收藏很多首，已经收藏过的不再加一遍。存到哪里和一首首点一样；两边一致时由调用方接着同步 */
    suspend fun addAll(songs: List<Song>): FavoritesAdded {
        taps.value.map { it.saved }.joinAll()
        val owner = account()
        val (inCloud, local) = songs.distinctBy { it.key }.partition { isCloudOnly && it.fitsNeteasePlaylist && !isEpisode(it) }
        val cloud = if (inCloud.isEmpty()) CloudHearts() else likes().likeAllCloudOnly(inCloud.mapNotNull { it.id.toLongOrNull() }, owner)
        val (added, change) = if (local.isEmpty()) 0 to 0L else library.addFavorites(local)
        refresh()
        val accepted = cloud.added.toSet()
        return FavoritesAdded(cloud.added.size + added, cloud.failed, cloud.reason, inCloud.filter { it.id.toLongOrNull() in accepted }, change, local, owner)
    }

    /** [undo] 撤销歌单里的那一次操作。之后又收藏的、别的设备也收藏了的要留着 */
    suspend fun takeBack(hearts: FavoritesAdded, undo: suspend (Long) -> Unit) {
        if (hearts.change != 0L) {
            undo(hearts.change)
            val kept = library.neteaseFavorites().keys
            val gone = hearts.songs.filter { it.fitsNeteasePlaylist && !isEpisode(it) }.mapNotNullTo(HashSet()) { it.id.toLongOrNull() } - kept
            if (target == FavoriteTarget.BOTH) likes().withdrawLater(gone, hearts.account)
        }
        if (hearts.cloudOnly.isNotEmpty()) likes().unlikeAllCloudOnly(hearts.cloudOnly.map { it.id.toLong() }, hearts.account)
        refresh()
    }

    private suspend fun settle(tap: Tap) {
        // 先改界面状态再落库，点红心立刻有反应；写失败时退回去
        val earlier = taps.getAndUpdate { it + tap }.filter { it.song.key == tap.song.key }
        shown.update { it.with(tap.song, tap.isLiked) }
        val carryOver = try {
            // 同一首歌点得快时要按先后存，不然先点的可能最后才存，盖掉后点的
            earlier.map { it.saved }.joinAll()
            save(tap)
        } catch (error: Throwable) {
            taps.update { it - tap }
            // 这时可能还有别的红心正在存，不能连它们一起退回去，所以照存着的重新读
            withContext(NonCancellable) { runCatching { refresh() } }
            throw error
        } finally {
            tap.saved.complete()
        }
        taps.update { it - tap }
        if (!belongs(tap)) refresh()
        // 又点过一次的，由后面那次带过去
        if (unsettled.value.last { it.song.key == tap.song.key } === tap) carryOver()
    }

    /** 存到本机或者账号里，返回接着要带到另一边的 */
    private suspend fun save(tap: Tap): suspend () -> Unit {
        val song = tap.song
        val isLiked = tap.isLiked
        val neteaseId = song.id.toLongOrNull()?.takeIf {
            // 点的时候没有登录的只动本机，后来登录的那个人没有点过它
            song.platform == Platform.NETEASE && tap.target != FavoriteTarget.LOCAL && tap.account != null && (tap.isCloudOnly || isSignedIn())
        }
        // 从别的页面点进来的，样子可能认不出是单集，本机收藏里存着的那份认得出
        val isLocalOnly = neteaseId != null && (isEpisode(song) || !isLiked && library.neteaseFavorites()[neteaseId] == true)
        if (tap.isCloudOnly && neteaseId != null && !isLocalOnly) {
            likes().setCloudOnly(neteaseId, isLiked, tap.account)
            return {}
        }
        library.setFavorite(song, isLiked)
        return {
            when {
                neteaseId == null -> Unit
                isLocalOnly -> if (!isLiked) likes().withdraw(neteaseId, tap.account)
                tap.target == FavoriteTarget.BOTH -> likes().setLiked(neteaseId, isLiked, tap.account)
            }
        }
    }
}
