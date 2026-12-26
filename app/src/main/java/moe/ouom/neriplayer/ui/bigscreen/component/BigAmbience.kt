package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** 焦点停在哪张封面上，背景就换成它的颜色 */
@Stable
internal class BigAmbience {
    var cover by mutableStateOf<String?>(null)
        private set

    fun show(url: String?) {
        if (!url.isNullOrBlank()) cover = url
    }
}

/** 外框没给就是不换背景，车机就不给 */
internal val LocalBigAmbience = staticCompositionLocalOf<BigAmbience?> { null }
