package moe.ouom.neriplayer.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf

/** 120 Hz 下的一帧。颜色每走一步都要重算整棵界面，放不进一帧就会连着掉帧 */
internal const val PaletteFrameBudgetNanos = 8_000_000L

internal val LocalPaletteClock = staticCompositionLocalOf<() -> Long> { System::nanoTime }

/**
 * Whether this phone can afford to fade from one palette to the next.
 *
 * Material keeps its colours in a static composition local, so every step of the fade recomposes
 * the whole tree. Where one step outlasts a frame, the fade is ten dropped frames in a row and a
 * plain switch looks smoother. The cost is measured on the phone itself, because neither the chip
 * nor the memory says how much is on screen or whether the code is compiled yet. A switch is
 * measured as well, so the fade comes back once recomposing has become cheap enough.
 *
 * Only a new song's colours are given up that easily. Going from light to dark always fades: it is
 * rare, someone asked for it, and a whole screen jumping from white to black is worse than a few
 * dropped frames.
 */
internal class PaletteFadeBudget(private val nanoTime: () -> Long) {
    private var composed = false
    private var measuring = false
    private var startedAt = 0L
    private var lastCost = 0L
    private var costBefore = 0L
    private var dark: Boolean? = null
    private var switchesBrightness = false

    /** 偶尔一次变慢多半是回收内存或别的任务插队，连着两次都慢才算数 */
    val affordsFade: Boolean
        get() = minOf(lastCost, costBefore) <= PaletteFrameBudgetNanos

    val fades: Boolean
        get() = switchesBrightness || affordsFade

    /** 换了一套配色，[dark] 是新配色的明暗。明暗还在渐变时来了封面取色，剩下的一段也要走完 */
    fun newPalette(dark: Boolean) {
        if (this.dark?.let { it != dark } == true) switchesBrightness = true
        this.dark = dark
        paletteChanges()
    }

    /** 显示的颜色已经到了目标值 */
    fun arrived() {
        switchesBrightness = false
    }

    /** 新颜色马上要传下去。第一次组合是在搭界面，不算换色 */
    fun paletteChanges() {
        if (!composed) return
        startedAt = nanoTime()
        measuring = true
    }

    /** 整棵界面已经按新颜色算完 */
    fun recomposed() {
        composed = true
        if (!measuring) return
        measuring = false
        costBefore = lastCost
        lastCost = nanoTime() - startedAt
    }
}
