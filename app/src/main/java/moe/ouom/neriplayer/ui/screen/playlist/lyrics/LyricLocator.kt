package moe.ouom.neriplayer.ui.screen.playlist.lyrics

import androidx.compose.runtime.staticCompositionLocalOf
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace

/** 从歌词搜索结果打开歌单时，记下要定位的歌。歌单页打开后取走，只用一次 */
internal class LyricLocator {
    private var target: Pair<LyricPlace, LyricHit>? = null

    fun locate(place: LyricPlace, hit: LyricHit) {
        target = place to hit
    }

    /** 打开的是别的歌单时，之前记下的已经没用了，也一起丢掉 */
    fun take(source: String, id: Long): LyricHit? {
        val (place, hit) = target ?: return null
        target = null
        return hit.takeIf { place.source == source && place.id == id }
    }
}

/** 媒体库页面和歌单页面之间隔着导航，默认实例全应用共用 */
internal val LocalLyricLocator = staticCompositionLocalOf { LyricLocator() }
