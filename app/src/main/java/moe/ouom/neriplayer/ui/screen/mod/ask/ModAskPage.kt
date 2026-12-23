package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModAsk
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.ui.screen.mod.page.PageSongPlayer
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.PageUse

/**
 * 弹窗里的内容块，和模组的页面走同一条路
 *
 * 跟着这一次提问走，转屏时留着，弹窗没了就关掉。应用的页面和播放页都在弹窗下面，
 * 所以里面点了要去别处时先收起弹窗，再去做 [leave] 交代的事
 */
@Stable
internal class ModAskPage(link: ModPageLink, mods: AppMods) {
    private val store = ViewModelStore()
    val view: ModPageViewModel = ViewModelProvider.create(
        store, viewModelFactory { initializer { ModPageViewModel(link, mods, PageUse.Dialog) } }
    )[ModPageViewModel::class]

    /** 收起弹窗以后要做的事 */
    var next by mutableStateOf<(() -> Unit)?>(null)
        private set

    private val opener = mods.screen.onOpenPage { wanted -> leave { mods.openPage(wanted.modId, wanted.target) } }

    fun leave(then: () -> Unit) {
        if (next == null) next = then
    }

    /** 放歌会打开播放页，排队不会 */
    fun player(app: PageSongPlayer) = PageSongPlayer(
        play = { songs, index, route -> leave { app.play(songs, index, route) } }, playNow = { song -> leave { app.playNow(song) } },
        playNext = app.playNext, playLast = app.playLast
    )

    fun close() {
        opener.close()
        store.clear()
        next?.invoke()
    }

    companion object {
        /** 没有内容块的弹窗没有它 */
        fun of(ask: ModAsk, mods: AppMods?): ModAskPage? {
            val target = ask.dialog.page ?: return null
            val owner = ask.dialog.owner ?: return null
            return mods?.let { ModAskPage(ModPageLink(owner.id, target), it) }?.also { ask.whenGone(it::close) }
        }
    }
}

/** 看得见的时候脚本才定时更新。脚本自己关掉弹窗时交出它给的结果，没给就是空的 */
@Composable
internal fun ModAskPageEffects(page: ModAskPage, onClose: (JsonElement?) -> Unit) {
    val state by page.view.state.collectAsStateWithLifecycle()
    val close by rememberUpdatedState(onClose)
    LifecycleStartEffect(page) {
        page.view.setShown(page, true)
        onStopOrDispose { page.view.setShown(page, false) }
    }
    val finished = state.finished
    val leaving = page.next != null
    LaunchedEffect(finished, leaving) {
        if (finished) close(page.view.state.value.answer ?: JsonNull) else if (leaving) close(null)
    }
}
