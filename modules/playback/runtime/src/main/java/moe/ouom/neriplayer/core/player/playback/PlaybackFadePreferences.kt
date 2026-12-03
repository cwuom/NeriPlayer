package moe.ouom.neriplayer.core.player.playback

import java.util.concurrent.atomic.AtomicReference

private const val DEFAULT_FADE_DURATION_MS = 500L
private const val FADE_STEP_INTERVAL_MS = 40L
private const val MIN_FADE_STEPS = 4
private const val MAX_FADE_STEPS = 30

/** 淡入、淡出与切歌交叉淡化的设置，作为一组不可变值读写 */
internal data class PlaybackFadePreferences(
    val fadeInEnabled: Boolean = true,
    val crossfadeNextEnabled: Boolean = true,
    val fadeInDurationMs: Long = DEFAULT_FADE_DURATION_MS,
    val fadeOutDurationMs: Long = DEFAULT_FADE_DURATION_MS,
    val crossfadeInDurationMs: Long = DEFAULT_FADE_DURATION_MS,
    val crossfadeOutDurationMs: Long = DEFAULT_FADE_DURATION_MS
)

/**
 * 启动偏好与各设置收集器在 IO 线程写入，起播、暂停和切歌在主线程读取；
 * 用原子引用发布整组值，读者不会看到过期值，也能一次拿到同一组设置
 */
internal class PlaybackFadePreferencesOwner {
    private val state = AtomicReference(PlaybackFadePreferences())

    val current: PlaybackFadePreferences
        get() = state.get()

    fun update(transform: (PlaybackFadePreferences) -> PlaybackFadePreferences) {
        state.updateAndGet(transform)
    }
}

internal fun fadeStepsFor(durationMs: Long): Int {
    if (durationMs <= 0L) return 0
    return (durationMs / FADE_STEP_INTERVAL_MS).toInt().coerceIn(MIN_FADE_STEPS, MAX_FADE_STEPS)
}
