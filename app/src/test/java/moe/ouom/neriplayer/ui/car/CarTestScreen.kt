package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.MainScope
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigSpace
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import org.mockito.Mockito.mock

/** 测试用的车机环境，播放动作只记下来不真的执行 */
internal class CarTestEnvironment {
    val application: Application = ApplicationProvider.getApplicationContext()
    val playback: AppPlaybackActions = mock(AppPlaybackActions::class.java)
    val panels = BigPanelState()
    val screen = BigEnvironment(application, MainScope(), BigNavigator(mutableStateOf(BigSection.Home)), panels, playback) {}

    init {
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }
}

internal fun carSong(id: Long, name: String = "Song $id", artist: String = "Artist") = SongItem(id, name, artist, "", 0L, 200_000L, null)

/** 按像素大小搭一块车机屏幕，按钮和字的大小与真的车机一样算 */
@Composable
internal fun CarTestScreen(size: IntSize, environment: CarTestEnvironment, content: @Composable () -> Unit) {
    val density = carDensity(size.width, size.height, Density(1f, 1f))
    CompositionLocalProvider(
        LocalDensity provides density,
        LocalWindowInfo provides object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize = size
        },
        LocalBigSpace provides CarSpace,
        LocalBigScreen provides environment.screen,
        LocalContentColor provides MaterialTheme.colorScheme.onBackground
    ) {
        Box(Modifier.requiredSize(with(density) { size.width.toDp() }, with(density) { size.height.toDp() })) { content() }
    }
}
