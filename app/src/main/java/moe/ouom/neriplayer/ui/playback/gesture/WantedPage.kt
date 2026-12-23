package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.mod.broker.AppPage
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

/** 播放页打开要一点时间。过了还没打开的就算了，不能等到以后突然弹出来 */
private const val WAIT_MILLIS = 3_000L

@Composable
private fun wantedPage(): MutableStateFlow<AppPage?>? = LocalSongMenuMods.current?.screen?.wantedPage

/** 模组要看的四页都在播放页里，先把它打开。封面和队列由 [OpenWantedCover] 和 [OpenWantedQueue] 接着打开 */
@Composable
internal fun OpenWantedPage(
    show: MutableState<Boolean>, showLyrics: MutableState<Boolean>, wanted: MutableStateFlow<AppPage?>? = wantedPage()
) {
    if (wanted == null) return
    LaunchedEffect(wanted) {
        wanted.collectLatest { page ->
            if (page == null) return@collectLatest
            show.value = true
            when (page) {
                AppPage.Player -> showLyrics.value = false
                AppPage.Lyrics -> showLyrics.value = true
                AppPage.Cover, AppPage.Queue -> delay(WAIT_MILLIS.milliseconds)
            }
            wanted.compareAndSet(page, null)
        }
    }
}

/** [open] 打不开时返回假，比如这首歌没有封面 */
@Composable
internal fun OpenWantedCover(key: Any?, wanted: MutableStateFlow<AppPage?>? = wantedPage(), open: () -> Boolean) {
    if (wanted == null) return
    // 两首歌的封面可能是同一张，这时 [key] 不变，要打开的却是新的那一首
    val latest by rememberUpdatedState(open)
    LaunchedEffect(wanted, key) { wanted.collectLatest { if (it == AppPage.Cover && latest()) wanted.compareAndSet(it, null) } }
}

/** 打开播放队列，[shown] 是它有没有打开 */
@Composable
internal fun OpenWantedQueue(shown: MutableState<Boolean>, wanted: MutableStateFlow<AppPage?>? = wantedPage()) {
    if (wanted == null) return
    LaunchedEffect(wanted) {
        while (true) {
            wanted.first { it == AppPage.Queue }
            shown.value = true
            wanted.compareAndSet(AppPage.Queue, null)
        }
    }
}
