package moe.ouom.neriplayer.ui.screen.mod.place

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.PlacedCard
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.changingEvery

/** `neri.ui.card` 的 `place` 里能写的地方。歌单、专辑和歌手页用 [ModSubject] 里的名字 */
internal object ModCardPlaces {
    const val HOME = "home"
    const val LIBRARY = "library"
    const val EXPLORE = "explore"
    const val PLAYER = "player"
    const val SETTINGS = "settings"
}

/** 一张卡片背后的那一页，自己保管内容 */
internal class KeptCard(val link: ModPageLink) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    internal var users = 0

    /** 刚建好、还没画出来的不算没人看。换歌时旧的先放手，不能把新的一起收走 */
    internal var seen = false
}

/**
 * 一个界面里放着的卡片
 *
 * 滚出去再滚回来、面板关了再打开，看到的还是原来那份，不用重新问脚本，列表也不会跳。没在看的只留最近几张，
 * 换着歌单看或者一首接一首地放时不会越攒越多。只在主线程上用
 */
internal class ModCardDesk : ViewModel() {
    private val kept = LinkedHashMap<String, KeptCard>(INITIAL, 0.75f, true)
    val size: Int get() = kept.size

    /** [link] 只在第一次用到时才算。歌单的标题和歌曲数后来才载入完时，不必把整页重新打开 */
    fun of(key: String, link: () -> ModPageLink): KeptCard = kept.getOrPut(key) { KeptCard(link()) }

    fun hold(card: KeptCard) {
        card.users++
        card.seen = true
    }

    fun release(card: KeptCard) {
        card.users--
        val idle = kept.entries.filter { it.value.seen && it.value.users == 0 }
        idle.take((idle.size - MAX_IDLE).coerceAtLeast(0)).forEach { (key, one) ->
            kept.remove(key)
            one.viewModelStore.clear()
        }
    }

    override fun onCleared() {
        kept.values.forEach { it.viewModelStore.clear() }
        kept.clear()
    }

    companion object {
        const val MAX_IDLE = 4
        private const val INITIAL = 8
    }
}

/** 同一张卡片在同一个歌单、同一首歌上才是同一页。[signIn] 是那个音源的哪一次登录，换了账号以后同一个编号可能是另一个歌单 */
internal fun cardKey(place: String, card: PlacedCard, about: ModSubject?, signIn: Long? = null): String =
    listOf(place, card.id, ModPageLink(card.modId, card.target).encode(), identityOf(about), "$signIn").joinToString("\n")

/** 标题还没载入出来的不算同一个，不然脚本一直拿着空的标题 */
internal fun identityOf(about: ModSubject?): String = when (about) {
    null -> ""
    is ModSubject.Song -> about.song.stableKey()
    is ModSubject.Songs -> about.songs.joinToString("\n") { it.stableKey() }
    is ModSubject.Collection -> listOf(about.kind, about.platform, about.id, about.title.isBlank()).joinToString("/")
}

/** 卡片只放一页开头的几块，每一块也只留前面几项，其余的到整页里看 */
internal fun cardBlocks(blocks: List<ModBlock>): List<ModBlock> = blocks.take(MAX_BLOCKS).changingEvery(::shortened)

private fun shortened(block: ModBlock): ModBlock = when (block) {
    is ListBlock -> block.copy(items = block.items.take(MAX_ROWS), paging = null)
    is SongsBlock -> block.copy(items = block.items.take(if (block.rows > 0) MAX_SHELF else MAX_ROWS), paging = null)
    is CoversBlock -> block.copy(items = block.items.take(if (block.grid) MAX_GRID else MAX_SHELF), paging = null)
    else -> block
}

private const val MAX_BLOCKS = 4
private const val MAX_ROWS = 5
private const val MAX_GRID = 6
private const val MAX_SHELF = 20
