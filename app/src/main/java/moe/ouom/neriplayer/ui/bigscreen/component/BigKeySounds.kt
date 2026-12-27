package moe.ouom.neriplayer.ui.bigscreen.component

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/** 轻敲木头的声音，由 tools_pub/key-sounds/make.py 生成 */
internal enum class BigKeySound(@param:RawRes val res: Int) {
    Move(AppR.raw.tv_key_move),
    Select(AppR.raw.tv_key_select),
    Back(AppR.raw.tv_key_back)
}

/**
 * 决定什么时候出声
 *
 * 焦点自己跳走（换页、关面板、内容加载完）不出声，只有按了方向键、焦点真的动了才响。
 * 走到头按不动时没有声音，听得出来到边了
 */
internal class BigKeySounds(private val now: () -> Long = SystemClock::uptimeMillis, private val play: (BigKeySound, Float) -> Unit) {
    private var arrowAt = NEVER
    private var movedAt = NEVER

    fun onArrow() {
        arrowAt = now()
    }

    fun onFocusMoved() {
        val time = now()
        if (time - arrowAt > ARROW_WINDOW_MILLIS || time - movedAt < MOVE_GAP_MILLIS) return
        val rapid = time - movedAt < RAPID_MILLIS
        movedAt = time
        play(BigKeySound.Move, if (rapid) RAPID_LEVEL else 1f)
    }

    /** 界面要自己挪焦点了，刚按过的方向键不算数 */
    fun onJump() {
        arrowAt = NEVER
    }

    fun onSelect() {
        // 点下去以后焦点会自己换地方，不能再跟着响一声移动
        arrowAt = NEVER
        play(BigKeySound.Select, 1f)
    }

    fun onBack() {
        arrowAt = NEVER
        play(BigKeySound.Back, 1f)
    }

    private companion object {
        /** 按下方向键后，焦点最晚这么久以内会动 */
        const val ARROW_WINDOW_MILLIS = 300L

        /** 按住不放时一下子跳过很多项，隔开一点才不会糊成一片 */
        const val MOVE_GAP_MILLIS = 70L

        /** 一路按过去时，后面的声音放轻，听着才不吵 */
        const val RAPID_MILLIS = 180L
        const val RAPID_LEVEL = 0.5f
        const val NEVER = Long.MIN_VALUE / 2
    }
}

/** 关掉按键音时为空 */
internal val LocalBigKeySounds = staticCompositionLocalOf<BigKeySounds?> { null }

/** 放在电视和车机界面最外面，里面的按钮用遥控器或旋钮操作时才有声音，手指点没有 */
@Composable
internal fun BigKeySoundHost(content: @Composable () -> Unit) {
    MuteSystemKeySounds()
    val setting = AutoSettingsSchema.general.tvKeySoundEnabled
    val enabled by remember { AppContainer.settingsRepo.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = false)
    val sounds = if (enabled) rememberBigKeySounds() else null
    CompositionLocalProvider(LocalBigKeySounds provides sounds) {
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key.movesFocus) sounds?.onArrow()
            false
        }) { content() }
    }
}

/** 系统自带的按键音不跟着这里的开关走，两边一起响也乱 */
@Composable
private fun MuteSystemKeySounds() {
    val view = LocalView.current
    DisposableEffect(view) {
        val before = view.isSoundEffectsEnabled
        view.isSoundEffectsEnabled = false
        onDispose { view.isSoundEffectsEnabled = before }
    }
}

@Composable
private fun rememberBigKeySounds(): BigKeySounds {
    val context = LocalContext.current.applicationContext
    val player = remember(context) { BigKeySoundPlayer(context) }
    DisposableEffect(player) { onDispose { player.release() } }
    return remember(player) { BigKeySounds(play = player::play) }
}

/** 走系统提示音的声道，不抢音乐的焦点；设备静音时它也静音 */
private class BigKeySoundPlayer(context: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(MAX_STREAMS).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val ids = BigKeySound.entries.associateWith { pool.load(context, it.res, 1) }
    private var moves = 0

    fun play(sound: BigKeySound, level: Float) {
        val rate = if (sound == BigKeySound.Move) MOVE_RATES[moves++ % MOVE_RATES.size] else 1f
        pool.play(ids.getValue(sound), VOLUME * level, VOLUME * level, 1, 0, rate)
    }

    fun release() = pool.release()

    private companion object {
        const val MAX_STREAMS = 3
        const val VOLUME = 0.6f

        /** 真的敲东西，每一下都差一点点；一模一样地重复才像机器 */
        val MOVE_RATES = floatArrayOf(1f, 0.992f, 1.008f, 0.996f, 1.012f, 0.988f, 1.004f)
    }
}

/** 方向键、旋钮和 Tab，按了焦点会走 */
internal val Key.movesFocus: Boolean
    get() = this == Key.DirectionUp || this == Key.DirectionDown || this == Key.DirectionLeft || this == Key.DirectionRight ||
        this == Key.NavigatePrevious || this == Key.NavigateNext || this == Key.Tab

/** 界面里的返回都走这里，按返回键时带一声提示 */
@Composable
internal fun BigBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val sounds = LocalBigKeySounds.current
    val input = LocalInputModeManager.current
    BackHandler(enabled && !LocalBigLeaving.current) {
        if (input.inputMode == InputMode.Keyboard) sounds?.onBack()
        onBack()
    }
}
