package moe.ouom.neriplayer.data.sync.engine

import moe.ouom.neriplayer.platform.bilibili.api.client.BiliVideoIdCodec

/** 安卓的同步数据按 av 号认哔哩哔哩的歌，iOS 按 BV 号，两种编号可以互相换算 */
object BiliVideoIds {
    fun toAid(bvid: String): Long? = runCatching { BiliVideoIdCodec.bvidToAid(bvid) }.getOrNull()?.takeIf { it > 0L }
    fun toBvid(aid: Long): String? = if (aid <= 0L) null else runCatching { BiliVideoIdCodec.aidToBvid(aid) }.getOrNull()
}
