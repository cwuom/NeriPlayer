package moe.ouom.neriplayer.mod.hook

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.ModRecovery
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.describe
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.runtime.ModStoppedException

/** 模组没让播放或下载一首歌。[title] 是用户看到的歌名 */
class ModRefusal(val modName: String, val hook: ModHook, val title: String)

/** 通知、锁屏和车机上显示的两行字，null 表示这一行照旧 */
class ShownText(val title: String?, val subtitle: String?)

/**
 * 放不放、下一首放什么、队列怎么排，以及正在播放的歌显示成什么样
 *
 * 拦下一首歌时会告诉 [onRefused]，用户才知道不是应用出了问题
 */
class ModPlayback(private val manager: ModManager, private val onRefused: (ModRefusal) -> Unit = {}) : ModGate {
    override val asksBeforePlay: Boolean get() = manager.hooks.isActive(ModHook.BeforePlay)
    override val asksBeforeDownload: Boolean get() = manager.hooks.isActive(ModHook.BeforeDownload)
    override val choosesQuality: Boolean get() = manager.hooks.isActive(ModHook.ChooseQuality)
    override val asksAfterFailure: Boolean get() = manager.hooks.isActive(ModHook.RecoverPlayback)
    override val changesTags: Boolean get() = manager.hooks.isActive(ModHook.DownloadTags)
    override val asksWhenLimited: Boolean get() = manager.hooks.isActive(ModHook.PlaybackLimited)

    override suspend fun mayPlay(song: SongItem): Boolean = isAllowed(ModHook.BeforePlay, song, PLAY_MILLIS)

    override suspend fun mayDownload(song: SongItem): Boolean = isAllowed(ModHook.BeforeDownload, song, DOWNLOAD_MILLIS)

    override fun downloaded(song: SongItem) = manager.hooks.emit(ModHook.DownloadFinished) { about(song) }

    /** 要不要记进最近播放。不记也不影响用户正在做的事，只写进模组的日志 */
    suspend fun mayRemember(song: SongItem): Boolean = isAllowed(ModHook.RecordHistory, song, HISTORY_MILLIS, tellsUser = false)

    private suspend fun isAllowed(hook: ModHook, song: SongItem, timeoutMillis: Long, tellsUser: Boolean = true): Boolean {
        val refusedBy = manager.hooks.firstAnswer(hook, about(song), timeoutMillis) { modId, answer ->
            modId.takeIf { refuses(answer) }
        } ?: return true
        val title = song.customName ?: song.name
        manager.logs.append(refusedBy, 'i', "${hook.id} refused: $title")
        if (tellsUser) onRefused(ModRefusal(manager.find(refusedBy)?.manifest?.name.orEmpty(), hook, title))
        return false
    }

    private fun refuses(answer: JsonElement): Boolean {
        val allowed = if (answer is JsonObject) answer["allow"] else answer
        return (allowed as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == false
    }

    /** 接下来该放的歌，null 表示照原来的顺序。[next] 是照原来的顺序会放的那一首 */
    suspend fun next(song: SongItem, next: SongItem?): SongItem? {
        val question = JsonObject(about(song) + ("next" to (next?.let(manager.book::describe) ?: JsonNull)))
        return manager.hooks.firstAnswer(ModHook.BeforeNext, question, NEXT_MILLIS) { modId, answer ->
            val chosen = (answer as? JsonObject)?.let { it["song"] ?: it } ?: throw IOException("expected a song")
            manager.songsOf(modId, listOf(chosen)).firstOrNull() ?: throw IOException("unknown song")
        }
    }

    /** 队列放到最后一首 [song] 时接着放的歌，没有就是空的。[size] 是队列里一共有几首 */
    suspend fun more(song: SongItem, size: Int): List<SongItem> {
        if (!manager.hooks.isActive(ModHook.QueueEnding)) return emptyList()
        val question = JsonObject(about(song) + ("size" to JsonPrimitive(size)))
        return manager.hooks.firstAnswer(ModHook.QueueEnding, question, NEXT_MILLIS) { modId, answer ->
            val chosen = answeredItems(answer, "songs") ?: throw IOException("expected a list of songs")
            manager.songsOf(modId, chosen.take(MAX_MORE_SONGS)).ifEmpty { null }
        }.orEmpty()
    }

    override suspend fun quality(song: SongItem, preferred: String, network: TrafficNetworkType): String? {
        if (!choosesQuality) return null
        val usual = ModQuality.ofPreference(preferred)
        val question = buildJsonObject {
            put("song", manager.book.describe(song))
            put("quality", usual.id)
            put("network", (if (network == TrafficNetworkType.WIFI) ModNetwork.Wifi else ModNetwork.Cellular).id)
        }
        // 选了和设置里一样的档位就是没有改，用户选的如果是更细的档位，照旧用它
        return manager.hooks.firstAnswer(ModHook.ChooseQuality, question, QUALITY_MILLIS) { _, answer ->
            ModQuality.find(plain(answer, "quality")) ?: throw IOException("unknown quality")
        }?.takeIf { it != usual }?.key
    }

    override suspend fun recover(song: SongItem, failure: ModFailure, attempt: Int): ModRecovery? {
        if (!asksAfterFailure) return null
        val question = buildJsonObject {
            put("song", manager.book.describe(song))
            put("reason", failure.id)
            put("attempt", attempt)
        }
        return manager.hooks.firstAnswer(ModHook.RecoverPlayback, question, RECOVER_MILLIS) { _, answer ->
            ModRecovery.find(plain(answer, "action")) ?: throw IOException("expected 'retry', 'skip' or 'stop'")
        }
    }

    override suspend fun limited(song: SongItem, limit: PlaybackLimit): ModLimitAnswer? {
        if (!asksWhenLimited) return null
        val question = buildJsonObject {
            put("song", manager.book.describe(song))
            put("kind", limit.kind.id)
            describe(limit)
        }
        return manager.hooks.firstAnswer(ModHook.PlaybackLimited, question, LIMITED_MILLIS) { _, answer ->
            ModLimitAnswer.find(plain(answer, "action")) ?: throw IOException("expected 'play', 'skip' or 'stop'")
        }
    }

    /** [line] 是正在唱的一行，没有在唱时是 null。两行字都不改时返回 null */
    suspend fun shownText(song: SongItem, line: SungLine?, output: ModOutput): ShownText? {
        if (!manager.hooks.isActive(ModHook.NotificationText)) return null
        val question = buildJsonObject {
            put("song", manager.book.describe(song))
            put("line", line?.let { JsonPrimitive(it.text) } ?: JsonNull)
            put("translation", line?.translation?.let(::JsonPrimitive) ?: JsonNull)
            put("output", output.id)
        }
        return manager.hooks.firstAnswer(ModHook.NotificationText, question, SHOWN_MILLIS) { _, answer ->
            val subtitle = (answer as? JsonObject)?.let { oneLine(plain(it, "subtitle")) }
            ShownText(oneLine(plain(answer, "title")), subtitle).takeIf { it.title != null || it.subtitle != null }
        }
    }

    private fun oneLine(text: String?): String? =
        text?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)?.joinToString(" ")?.take(MAX_SHOWN_CHARS)?.ifEmpty { null }

    /** 分享出去的文字。[url] 是歌曲的链接，没有时是 null */
    suspend fun sharedText(song: SongItem, text: String, url: String?): String =
        manager.hooks.fold(ModHook.ShareText, text, SHARE_MILLIS, { current ->
            buildJsonObject {
                put("song", manager.book.describe(song))
                put("text", current)
                put("url", url?.takeIf(String::isNotBlank)?.let(::JsonPrimitive) ?: JsonNull)
            }
        }) { _, current, answer -> plain(answer, "text")?.trim()?.take(MAX_SHARED_CHARS)?.ifEmpty { null } ?: current }

    override suspend fun tagged(song: SongItem): SongItem = improve(ModHook.DownloadTags, song, TAGS_MILLIS) { it as? JsonObject }

    /** 只有一个内容的回答可以直接给出来，不用包成对象 */
    private fun plain(answer: JsonElement, name: String): String? {
        val value = if (answer is JsonObject) answer[name] else answer
        return (value as? JsonPrimitive)?.contentOrNull
    }

    /** 整个队列换成模组排好的样子。没有改动时返回传进来的那个列表 */
    suspend fun arrange(songs: List<SongItem>, index: Int): List<SongItem> {
        // 模组自己音源的歌交回来以后是重新认出来的，收藏时间之类的不一样，所以不比整首
        val playing = ModSongs.identity(songs[index])
        fun placeIn(queue: List<SongItem>) = queue.indexOfFirst { ModSongs.identity(it) == playing }
        return manager.hooks.fold(ModHook.ArrangeQueue, songs, QUEUE_MILLIS, { current ->
            buildJsonObject {
                put("songs", manager.book.describe(current))
                // 点的那首歌已经在放了，前一个模组动过顺序以后要重新找它
                put("index", placeIn(current))
            }
        }) { modId, current, answer ->
            val chosen = answeredItems(answer, "songs") ?: throw IOException("expected a list of songs")
            val arranged = manager.songsOf(modId, chosen.take(MAX_SONGS)).ifEmpty { current }
            // 模组可以不写正在放的歌。马上放回最前面，下一个模组才找得到它
            if (placeIn(arranged) >= 0) arranged else listOf(songs[index]) + arranged
        }
    }

    /** 修正歌名、歌手和封面。没有改动时返回同一个对象 */
    suspend fun details(song: SongItem): SongItem {
        val named = improve(ModHook.LoadMetadata, song) { it as? JsonObject }
        return improve(ModHook.LoadCover, named) { answer ->
            if (answer is JsonObject) answer
            else (answer as? JsonPrimitive)?.contentOrNull?.let { JsonObject(mapOf("coverUrl" to JsonPrimitive(it))) }
        }
    }

    private suspend fun improve(
        hook: ModHook, song: SongItem, timeoutMillis: Long = DETAILS_MILLIS, read: (JsonElement) -> JsonObject?
    ): SongItem = manager.hooks.fold(hook, song, timeoutMillis, ::about) { modId, current, answer ->
        val mod = manager.find(modId) ?: throw ModStoppedException("mod is not installed")
        val fields = read(answer) ?: return@fold current
        // 换封面的钩子只能换封面，写标签的钩子不管封面
        val allowed = when (hook) {
            ModHook.LoadCover -> JsonObject(fields.filterKeys { it == "coverUrl" })
            ModHook.DownloadTags -> JsonObject(fields.filterKeys { it != "coverUrl" })
            else -> fields
        }
        current.edited(mod, ModSongs.describe(current), allowed)
    }

    private fun about(song: SongItem): JsonObject = buildJsonObject { put("song", manager.book.describe(song)) }

    private companion object {
        const val PLAY_MILLIS = 3_000L
        const val DOWNLOAD_MILLIS = 5_000L
        const val NEXT_MILLIS = 15_000L
        const val QUEUE_MILLIS = 10_000L
        const val DETAILS_MILLIS = 15_000L
        const val QUALITY_MILLIS = 2_000L
        const val RECOVER_MILLIS = 5_000L
        const val LIMITED_MILLIS = 3_000L
        const val HISTORY_MILLIS = 5_000L
        const val SHOWN_MILLIS = 2_000L
        const val SHARE_MILLIS = 3_000L
        const val TAGS_MILLIS = 10_000L
        const val MAX_SONGS = 5_000
        const val MAX_MORE_SONGS = 200
        const val MAX_SHOWN_CHARS = 200
        const val MAX_SHARED_CHARS = 4_000
    }
}
