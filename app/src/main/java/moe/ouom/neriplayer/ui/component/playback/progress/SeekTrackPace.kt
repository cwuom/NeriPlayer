package moe.ouom.neriplayer.ui.component.playback.progress

/** 每次至少移动四分之一像素才重画，抗锯齿的边缘看上去仍是连续推进 */
private const val STEPS_PER_PIXEL = 4f
private const val MAX_REST_MS = 250L

/**
 * 扁平进度条播放时该多久重画一次
 *
 * 它没有波浪，画面只随播放头移动，一首四分钟的歌每秒只走几个像素，按屏幕刷新率重画都是同一幅图
 */
internal class SeekTrackPace {
    private var stepsAcross = 0f

    /** 绘制时记下轨道宽度；[moving] 表示轮廓还在随节奏起伏，需要逐帧重画 */
    fun onDraw(widthPx: Float, moving: Boolean) {
        stepsAcross = if (moving) 0f else widthPx * STEPS_PER_PIXEL
    }

    /** 到下一次看得出变化之前可以歇多久，0 表示照常逐帧 */
    fun restMs(durationMs: Long, playbackSpeed: Float): Long {
        if (stepsAcross <= 0f || durationMs <= 0L || !playbackSpeed.isFinite() || playbackSpeed <= 0f) return 0L
        return (durationMs / (stepsAcross * playbackSpeed)).toLong().coerceIn(0L, MAX_REST_MS)
    }
}
