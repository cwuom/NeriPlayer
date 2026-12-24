package moe.ouom.neriplayer.ui.playback.visual.mod

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.core.player.audio.reactive.AudioReactive
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.ui.ModColors
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.mod.ui.ShaderUniforms
import moe.ouom.neriplayer.ui.animation.AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS
import moe.ouom.neriplayer.ui.animation.isNewAmbientFrameSlot

/**
 * 编译好的模组着色器和它的时钟
 *
 * 构造时就编译，写错的源码在这里抛 IllegalArgumentException。绘制时读 [prepare]，
 * 每一帧只让用到它的那一层重画，不会触发重组
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class ModShader(effect: ModEffect) {
    private val declared = ShaderUniforms(effect.shader)
    // 封面效果直接作用在封面的图层上，没有单独的画布可以缩小
    private val effectScales = effect.slot != ModEffect.SLOT_COVER
    private var appliedUniforms: JsonObject? = null
    private val seconds = mutableFloatStateOf(0f)
    private var startNanos = 0L
    private var level = 0f
    private var beat = 0f
    val shader = RuntimeShader(effect.shader)
    private val sound = ModLiveTextures.of(shader, declared)
    val brush = ShaderBrush(shader)

    /** 相对于正常画布的比例，掉帧时先降它，比降帧率更不容易看出来 */
    var detail by mutableFloatStateOf(1f)
        private set

    /** 刚打开时淡入，避免突然跳出来 */
    val opacity: Float get() = (seconds.floatValue / FADE_SECONDS).coerceIn(0f, 1f)

    init {
        update(effect)
        // 封面效果必须声明 image 输入，提前创建一次，缺了就当作编译失败处理
        if (effect.slot == ModEffect.SLOT_COVER) renderEffect()
    }

    fun renderEffect(): RenderEffect = RenderEffect.createRuntimeShaderEffect(shader, "image")

    fun update(effect: ModEffect) {
        if (appliedUniforms == effect.uniforms && appliedUniforms != null) return
        appliedUniforms = effect.uniforms
        declared.values(effect.uniforms).forEach { (name, value) -> shader.setFloatUniform(name, value) }
    }

    fun setAccent(argb: Int) {
        when (val size = declared.sizeOf("accent")) {
            3, 4 -> shader.setFloatUniform("accent", ModColors.floats(argb).copyOf(size))
            else -> Unit
        }
    }

    /** 雪花、花瓣在浅色页面上需要换一种颜色才看得见 */
    fun setDark(dark: Boolean) = setScalar("dark", if (dark) 1f else 0f)

    fun prepare(size: Size) {
        val now = seconds.floatValue
        if (declared.sizeOf("resolution") == 2) shader.setFloatUniform("resolution", size.width, size.height)
        setScalar("time", now)
        setScalar("level", level)
        setScalar("beat", beat)
    }

    /** 停在某一刻，画一张不动的图时用 */
    fun freeze(seconds: Float, level: Float, beat: Float) {
        this.seconds.floatValue = seconds
        this.level = level
        this.beat = beat
        sound?.freeze(seconds, level, beat)
    }

    private fun setScalar(name: String, value: Float) {
        if (declared.sizeOf(name) == 1) shader.setFloatUniform(name, value)
    }

    /** 一直运行到掉帧保护要求停下为止；离开页面时由协程取消。只有着色器真的用到声音时才去听 */
    suspend fun animate(patience: Int, onSmooth: () -> Unit) = coroutineScope {
        val listening = sound?.let { launch { it.listen() } }
        run(patience, onSmooth)
        listening?.cancel()
    }

    private suspend fun run(patience: Int, onSmooth: () -> Unit) {
        val guard = ModFrameGuard(patience)
        var interval = AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS
        var renderedNanos = 0L
        var verdict = ModFrameGuard.Verdict.Running
        while (verdict != ModFrameGuard.Verdict.Stop) {
            withFrameNanos { now ->
                verdict = guard.onFrame(now)
                if (isNewAmbientFrameSlot(renderedNanos, now, interval)) {
                    renderedNanos = now
                    advance(now)
                }
            }
            if (verdict == ModFrameGuard.Verdict.SlowDown) {
                if (detail == 1f && effectScales) detail = REDUCED_DETAIL
                else interval = AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS * 2
            }
            if (verdict == ModFrameGuard.Verdict.Smooth) onSmooth()
        }
    }

    private fun advance(now: Long) {
        if (startNanos == 0L) startNanos = now
        sound?.advance(now)
        level += (AudioReactive.level.value.coerceIn(0f, 1f) - level) * LEVEL_SMOOTHING
        // 节拍立刻起、慢慢落，和内置背景的观感一致
        beat = maxOf(AudioReactive.beat.value.coerceIn(0f, 1f), beat * BEAT_DECAY)
        // 归零以后从淡入结束的地方接着走，不会每小时闪一次
        val elapsed = now - startNanos
        seconds.floatValue = (if (elapsed < TIME_WRAP_NANOS) elapsed else FADE_NANOS + elapsed % TIME_WRAP_NANOS) / 1_000_000_000f
    }

    private companion object {
        const val REDUCED_DETAIL = 0.6f
        const val FADE_SECONDS = 0.8f
        const val FADE_NANOS = 800_000_000L
        const val LEVEL_SMOOTHING = 0.12f
        const val BEAT_DECAY = 0.88f

        /** 着色器里的浮点数精度有限，时间每小时从零开始 */
        const val TIME_WRAP_NANOS = 3_600_000_000_000L
    }
}

/**
 * 编译的时候显卡驱动也可能出错。这时还没有画到屏幕上，和真的在画分开记
 *
 * 从记下试运行到编译好，这一笔一直都在。中间空着的话，正好崩溃时会以为是它画坏的，其实画着的是同一个模组的另一个效果
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private suspend fun compiled(effect: OwnedEffect, begin: suspend () -> Boolean): ModShader? = ModCrashWatch.during(ModWork.Compile, effect.modId) {
    if (!begin()) return null
    withContext(Dispatchers.Default) { ModCrashWatch.compiling(effect.modId) { ModShader(effect.effect) } }
}

/** 编译、试运行并驱动一个效果。返回 null 表示还没准备好或已经被停用，什么都不画 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
internal fun rememberModShader(effect: OwnedEffect, watch: ModEffectWatch, patience: Int): ModShader? {
    var shader by remember(effect.key) { mutableStateOf<ModShader?>(null) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(effect.key, watch, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 记录可能已经写进磁盘、页面却在这时离开，所以记没记上一定要等到结果，记上了才收尾
            var begun = false
            val begin: suspend () -> Boolean = { withContext(NonCancellable) { watch.begin(effect).also { begun = it } } }
            try {
                ModCrashWatch.during(ModWork.Shader, effect.modId) {
                    val active = (if (shader == null) compiled(effect, begin) else shader?.takeIf { begin() }) ?: return@repeatOnLifecycle
                    ModCrashWatch.settle()
                    shader = active
                    active.animate(patience) { watch.finish(effect, passed = true) }
                }
                watch.stop(effect, "it kept dropping frames")
                shader = null
            } catch (error: IllegalArgumentException) {
                watch.stop(effect, error.message.orEmpty())
            } finally {
                if (begun) watch.finish(effect, passed = false)
            }
        }
    }
    DisposableEffect(effect.key) { onDispose { shader = null } }
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ready = shader ?: return null
    // 页面停在后面时不再动，但还看得见，也还会重画。完全看不见了才算没在用
    LifecycleStartEffect(ready) {
        ModCrashWatch.enter(ModWork.Shader, effect.modId)
        onStopOrDispose { ModCrashWatch.leave(ModWork.Shader, effect.modId) }
    }
    SideEffect {
        ready.update(effect.effect)
        ready.setAccent(accent)
        ready.setDark(dark)
    }
    return ready
}
