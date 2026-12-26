package moe.ouom.neriplayer.kmp.app

import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 界面上该亮的红心。[cloud] 是网易云账号里的，只收藏到网易云时才有；播客单集的红心只存本机，不看它 */
data class Hearts(val local: Set<String> = emptySet(), val cloud: Set<String>? = null, private val isEpisode: (Song) -> Boolean = Song::isEpisode) {
    fun contains(song: Song): Boolean = song.key in local || cloud != null && song.key in cloud && !isEpisode(song)

    /** 点下去马上要显示的样子，这时还没存 */
    internal fun with(song: Song, isLiked: Boolean): Hearts = when {
        !isLiked -> copy(local = local - song.key, cloud = cloud?.minus(song.key))
        cloud != null && song.platform == Platform.NETEASE && !isEpisode(song) -> copy(cloud = cloud + song.key)
        else -> copy(local = local + song.key)
    }
}

/** 点了红心存到哪里、界面上亮哪些。网易云歌曲按 [target] 来，播客单集不管选了什么都存本机 */
internal class HeartKeeper(
    private val library: LibraryStore,
    edits: SongEditStore,
    private val likes: () -> NeteaseLikes,
    private val isSignedIn: suspend () -> Boolean,
    private val hasAccount: () -> Boolean
) {
    private val isEpisode: (Song) -> Boolean = edits::isEpisode

    val shown = MutableStateFlow(Hearts(isEpisode = isEpisode))

    @Volatile
    var target = FavoriteTarget.LOCAL

    val isCloudOnly: Boolean get() = target == FavoriteTarget.NETEASE && hasAccount()

    suspend fun refresh() {
        val local = library.favoriteKeys()
        if (!isCloudOnly) {
            shown.value = Hearts(local, isEpisode = isEpisode)
            return
        }
        val episodes = library.neteaseFavorites().filterValues { it }.keys.map { "netease:$it" }
        shown.value = Hearts(local.filterTo(HashSet()) { !it.startsWith("netease:") } + episodes, likes().cloudKeys(), isEpisode)
    }

    suspend fun set(song: Song, isLiked: Boolean) {
        // 先改界面状态再落库，点红心立刻有反应；写失败时退回去
        val before = shown.value
        shown.value = before.with(song, isLiked)
        val neteaseId = song.id.toLongOrNull()?.takeIf { song.platform == Platform.NETEASE && target != FavoriteTarget.LOCAL && isSignedIn() }
        val isLocalOnly: Boolean
        try {
            // 从别的页面点进来的，样子可能认不出是单集，本机收藏里存着的那份认得出
            isLocalOnly = neteaseId != null && (isEpisode(song) || !isLiked && library.neteaseFavorites()[neteaseId] == true)
            if (isCloudOnly && neteaseId != null && !isLocalOnly) return likes().setCloudOnly(neteaseId, isLiked)
            library.setFavorite(song, isLiked)
        } catch (error: Throwable) {
            shown.value = before
            throw error
        }
        when {
            neteaseId == null -> Unit
            isLocalOnly -> if (!isLiked) likes().withdraw(neteaseId)
            target == FavoriteTarget.BOTH -> likes().setLiked(neteaseId, isLiked)
        }
    }
}
