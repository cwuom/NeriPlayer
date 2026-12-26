package moe.ouom.neriplayer.kmp.app

import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 界面上该亮的红心。[cloud] 是网易云账号里的，只收藏到网易云时才有；播客单集的红心只存本机，不看它 */
data class Hearts(val local: Set<String> = emptySet(), val cloud: Set<String>? = null) {
    fun contains(song: Song): Boolean = song.key in local || cloud != null && song.key in cloud && !song.isEpisode

    /** 点下去马上要显示的样子，这时还没存 */
    internal fun with(song: Song, isLiked: Boolean): Hearts = when {
        !isLiked -> Hearts(local - song.key, cloud?.minus(song.key))
        cloud != null && song.fitsNeteasePlaylist -> copy(cloud = cloud + song.key)
        else -> copy(local = local + song.key)
    }
}

/** 点了红心存到哪里、界面上亮哪些。网易云歌曲按 [target] 来，播客单集不管选了什么都存本机 */
internal class HeartKeeper(
    private val library: LibraryStore,
    private val likes: () -> NeteaseLikes,
    private val isSignedIn: suspend () -> Boolean,
    private val hasAccount: () -> Boolean
) {
    val shown = MutableStateFlow(Hearts())

    @Volatile
    var target = FavoriteTarget.LOCAL

    val isCloudOnly: Boolean get() = target == FavoriteTarget.NETEASE && hasAccount()

    suspend fun refresh() {
        val local = library.favoriteKeys()
        if (!isCloudOnly) {
            shown.value = Hearts(local)
            return
        }
        val episodes = library.neteaseFavorites().filterValues { it }.keys.map { "netease:$it" }
        shown.value = Hearts(local.filterTo(HashSet()) { !it.startsWith("netease:") } + episodes, likes().cloudKeys())
    }

    suspend fun set(song: Song, isLiked: Boolean) {
        // 先改界面状态再落库，点红心立刻有反应；写失败时退回去
        val before = shown.value
        shown.value = before.with(song, isLiked)
        val neteaseId = song.id.toLongOrNull()?.takeIf { song.platform == Platform.NETEASE && target != FavoriteTarget.LOCAL && isSignedIn() }
        val isEpisode: Boolean
        try {
            isEpisode = neteaseId != null &&
                (song.key in library.episodesIn(listOf(song)) || !isLiked && library.neteaseFavorites()[neteaseId] == true)
            if (isCloudOnly && neteaseId != null && !isEpisode) return likes().setCloudOnly(neteaseId, isLiked)
            library.setFavorite(song, isLiked)
        } catch (error: Throwable) {
            shown.value = before
            throw error
        }
        when {
            neteaseId == null -> Unit
            isEpisode -> if (isLiked) likes().keep(neteaseId) else likes().withdraw(neteaseId)
            target == FavoriteTarget.BOTH -> likes().setLiked(neteaseId, isLiked)
        }
    }
}
