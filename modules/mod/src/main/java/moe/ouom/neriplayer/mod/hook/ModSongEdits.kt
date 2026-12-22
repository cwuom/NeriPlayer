package moe.ouom.neriplayer.mod.hook

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.store.InstalledMod

private const val MAX_TEXT_CHARS = 512

/** 模组可以直接回答一个数组，也可以回答 `{ items }`；别的形状不算数 */
internal fun answeredItems(answer: JsonElement, name: String = "items"): JsonArray? =
    answer as? JsonArray ?: (answer as? JsonObject)?.get(name) as? JsonArray

/** 同一首歌在一份列表里的记号。来源另外比较，因为问题里已经写明时，回答里可以省掉 */
internal fun songKey(song: JsonObject): String = "${song.text("id")}|${song.text("partId").orEmpty()}"

/**
 * 把模组改过的歌名、歌手和封面放回原来那首歌
 *
 * [shown] 是当初交给模组的样子，和它一样的内容就是没改。用户自己改过的名字和封面在显示时优先，不受影响；
 * 专辑参与辨认歌曲，不能改。什么都没改时原样返回同一个对象，界面不用重画。
 * 改过的只拿来显示，存下来的仍是原来的，见 [SongLabels]
 */
internal fun SongItem.edited(mod: InstalledMod, shown: JsonObject, answer: JsonObject): SongItem {
    fun changed(name: String): String? =
        answer.text(name)?.trim()?.takeIf { it.isNotEmpty() && it != shown.text(name) }?.take(MAX_TEXT_CHARS)
    val title = changed("title")
    val artist = changed("artist")
    val cover = if (changed("coverUrl") == null) null else ModSongs.usableCover(mod, answer)
    if (title == null && artist == null && cover == null) return this
    return copy(name = title ?: name, artist = artist ?: this.artist, coverUrl = cover ?: coverUrl).also { SongLabels.remember(this, it) }
}
