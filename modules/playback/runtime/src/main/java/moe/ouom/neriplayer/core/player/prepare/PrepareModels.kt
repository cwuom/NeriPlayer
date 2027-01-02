package moe.ouom.neriplayer.core.player.prepare

import moe.ouom.neriplayer.data.model.SongItem

/** 可以提前算好的一项；名字会存盘，不能改 */
enum class PrepareItem {
    /** 歌词的逐字时间 */
    LYRICS,

    /** 情绪和高潮 */
    MOOD,

    /** 空间音频的摆法 */
    SPATIAL
}

/** 为什么停着不动 */
enum class PrepareHold { POWER_SAVER, HOT }

/** 一批歌做到哪了 */
data class PrepareProgress(
    /** 连同已经做完的一共多少首；为 0 时没有任务 */
    val total: Int = 0,
    val finished: Int = 0,
    /** 做完的里面，有几首取不到音频或读不了 */
    val failed: Int = 0,
    /** 没有下载，要等不按流量计费的网络 */
    val waitingForNetwork: Int = 0,
    /** 网络没问题，是空间音频的模型没下成，过一阵自动再试 */
    val waitingForModel: Int = 0,
    /** 正在处理的歌，停着时为空 */
    val song: SongItem? = null,
    val hold: PrepareHold? = null,
    /** 排在后面的几首，给人看一眼用 */
    val upcoming: List<SongItem> = emptyList()
) {
    val active: Boolean get() = finished < total
    val working: Boolean get() = song != null || hold != null

    /** 名单里还能再加多少首 */
    val room: Int get() = (SongPreparation.MAX_SONGS - (total - finished)).coerceAtLeast(0)
}

/** 一次想排的歌里有几首在名单上了，几首因为名单满了没排上 */
data class PrepareAdmission(val accepted: Int, val refused: Int)

internal class PrepareTask(val song: SongItem, val items: Set<PrepareItem>)

internal enum class PrepareOutcome {
    /** 都有了，或者这首歌用不着 */
    READY,

    /** 没有下载，而现在的网络按流量计费 */
    NEEDS_NETWORK,

    /** 网络可以用，空间音频的模型却没下成 */
    NEEDS_MODEL,

    /** 取不到音频或读不了 */
    FAILED;

    /** 不怪这首歌，留着以后再做 */
    val comesLater: Boolean get() = this == NEEDS_NETWORK || this == NEEDS_MODEL
}
