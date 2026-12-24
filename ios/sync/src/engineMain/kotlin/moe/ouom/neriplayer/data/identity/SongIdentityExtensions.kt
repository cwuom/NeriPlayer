package moe.ouom.neriplayer.data.identity

import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey

/** 引擎里的歌都由曲库那一侧换算好再传进来，不必像安卓那样从各种旧数据里推断来源 */
fun SongItem.identity(): SongIdentity = SongIdentity(id = id, album = channelId.orEmpty(), mediaUri = mediaUri)

fun SongItem.stableKey(): String = identity().stableKey()
