package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.engine.VocalSeparator
import java.io.IOException

/** 播放要用同一个加速处理器，这首要换个模型从头算 */
internal class VocalsTakenException : IOException("The accelerator is needed for playback")

/**
 * 给没在播放的歌分离人声；第一次要用时才载入模型
 *
 * 播放侧急着用时，算完手上这个窗口就让出来：在 CPU 上算的等它载入以后接着算，加速处理器直接交给它
 */
internal class BackgroundVocals(
    private val model: KaraokeModelSpec,
    private val shouldYield: () -> Boolean,
    private val open: (KaraokeModelSpec) -> VocalSeparator?
) : VocalWindows, AutoCloseable {
    private var separator: VocalSeparator? = null
    private var prepared: KaraokeStftLayout? = null
    private val used = mutableSetOf<Int>()

    /** 到现在为止用过的线程数，要迁就已经载入的模型，不一定是想要的；让给播放以后可能换一个。加速处理器上算的为空 */
    val threads: Set<Int> get() = used

    override val layout: KaraokeStftLayout get() = model.layout

    override fun separate(layout: KaraokeStftLayout, input: FloatArray, validFrames: Int, output: FloatArray) {
        if (shouldYield()) {
            close()
            if (model.accelerated != null) throw VocalsTakenException()
        }
        val current = separator ?: load() ?: throw IOException("Vocal model could not be loaded")
        if (prepared != layout) {
            if (!current.useLayout(layout)) throw IOException("Vocal model does not take this sample rate")
            prepared = layout
        }
        current.separate(input, validFrames, output)
    }

    private fun load(): VocalSeparator? = open(model)?.also { loaded ->
        separator = loaded
        loaded.threads?.let(used::add)
    }

    override fun close() {
        separator?.close()
        separator = null
        prepared = null
    }
}
