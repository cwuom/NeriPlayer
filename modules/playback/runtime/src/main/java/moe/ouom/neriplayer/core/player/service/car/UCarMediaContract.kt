package moe.ouom.neriplayer.core.player.service.car

import android.os.Bundle

/**
 * UCar（ICCOA）车联宿主对普通媒体会话的扩展约定。
 *
 * OPPO Car+ 等宿主同时承载 CarLife 的融合投屏：车机媒体卡片直接读取手机上的活动会话，
 * 元数据里带有 [UCAR_METADATA_COLLECT_STATE] 时才显示收藏按钮，点击后向会话发送
 * [UCAR_ACTION_COLLECT]，并在 [UCAR_EXTRA_COLLECT_STATE] 里给出目标状态。
 */
internal const val UCAR_METADATA_COLLECT_STATE = "ucar.media.metadata.COLLECT_STATE"
internal const val UCAR_ACTION_COLLECT = "ucar.media.action.COLLECT"
internal const val UCAR_EXTRA_COLLECT_STATE = "ucar.media.bundle.COLLECT_STATE"

private const val UCAR_COLLECTED = "1"
private const val UCAR_NOT_COLLECTED = "0"

/** 当前曲目不能从外部界面直接收藏时返回 null，宿主据此隐藏收藏按钮 */
internal fun ucarCollectState(canToggleFavorite: Boolean, favorite: Boolean): String? = when {
    !canToggleFavorite -> null
    favorite -> UCAR_COLLECTED
    else -> UCAR_NOT_COLLECTED
}

/** 跨进程的 extras 可能带有无法反序列化的内容，读取失败按未指定目标状态处理 */
internal fun ucarRequestedCollectState(extras: Bundle?): String? =
    runCatching { extras?.getString(UCAR_EXTRA_COLLECT_STATE) }.getOrNull()

/**
 * 宿主给出的是目标状态而不是切换指令，返回应设成的收藏状态：
 * 连续点击或卡片状态滞后时重复投递同一目标，按目标设置才不会把收藏反向切掉。
 * 未带目标状态时按一次切换处理，无法识别的取值返回 null，不改收藏。
 */
internal fun ucarCollectTarget(requestedState: String?, favorite: Boolean): Boolean? =
    when (requestedState) {
        null -> !favorite
        UCAR_COLLECTED -> true
        UCAR_NOT_COLLECTED -> false
        else -> null
    }
