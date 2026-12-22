package moe.ouom.neriplayer.ui.animation

import androidx.compose.runtime.compositionLocalOf

/**
 * 所在页面此刻是否会被画出来。标签页离开后仍保留组合，循环动画要靠它停下，
 * 否则看不见的转圈也会一直请求新帧；弹层同样靠它收起，免得盖到别的标签页上
 */
internal val LocalPageOnScreen = compositionLocalOf { true }
