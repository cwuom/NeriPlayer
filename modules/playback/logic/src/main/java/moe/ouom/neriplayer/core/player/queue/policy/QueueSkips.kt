package moe.ouom.neriplayer.core.player.queue.policy

/** 切歌时要跳过队列里的哪些位置，参数是队列里的序号 */
typealias QueueSkips = (Int) -> Boolean

val NoQueueSkips: QueueSkips = { false }
