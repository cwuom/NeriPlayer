package moe.ouom.neriplayer.core.player.playback.start

/**
 * 页面想知道自己点的播放有没有真的开始时用它。页面到播放器隔着好几层，中间的都不关心这件事，不逐层传回调。
 *
 * 只在主线程上用
 */
object PlaybackStartWatch {
    private var watching: (() -> Unit)? = null

    /** 执行 [play]。它点的列表真的要放时才调用 [onStarting]，和 [PlaybackStartCommands.playPlaylistImpl] 的同名参数一样 */
    fun during(onStarting: () -> Unit, play: () -> Unit) {
        watching = onStarting
        try {
            play()
        } finally {
            watching = null
        }
    }

    /** 播放器每次要放列表时都拿走，没放成的不会算到下一次头上 */
    fun take(): (() -> Unit)? = watching.also { watching = null }
}
