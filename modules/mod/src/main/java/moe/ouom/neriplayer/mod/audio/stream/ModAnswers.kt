package moe.ouom.neriplayer.mod.audio.stream

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.extension.ModAudioFormat
import moe.ouom.neriplayer.data.model.extension.ModFileInfo
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 模组随播放地址说的其他内容：是不是试听、文件多大、为什么不能放
 *
 * 都是模组写的，不可信：文字限长，数字和编号合理才收，按钮只能做它本来就做得到的事
 */
internal class ModAnswers(private val mod: InstalledMod, private val note: (String) -> Unit = {}) {
    fun preview(value: JsonElement?): ModPreview? = when {
        (value as? JsonPrimitive)?.booleanOrNull == true -> ModPreview()
        value is JsonObject -> ModPreview(value.number("startMs", MAX_SONG_MILLIS), value.number("endMs", MAX_SONG_MILLIS))
        else -> null
    }

    /** 可以只写一句话，也可以带一个按钮 */
    fun notice(value: JsonElement?): Pair<String?, ModAction?> =
        if (value is JsonObject) message(value["text"]) to action(value["action"]) else message(value) to null

    private fun message(value: JsonElement?): String? =
        (value as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_MESSAGE_CHARS)?.ifEmpty { null }

    fun action(value: JsonElement?): ModAction? {
        val fields = value as? JsonObject ?: return null
        val button = ModAction(mod.id, fields.text("title")?.let { oneLine(it, MAX_TITLE_CHARS) })
        val page = fields.text("page")
        val url = fields.text("url")
        return when {
            (fields["login"] as? JsonPrimitive)?.booleanOrNull == true -> button.copy(login = true).takeIf { signsIn }
            page != null -> button.copy(page = page, params = params(fields["params"])).takeIf { hasPage(page) }
            url != null -> button.copy(url = url).takeIf { url.length <= MAX_URL_CHARS && url.toHttpUrlOrNull() != null }
            else -> null
        } ?: run {
            note("a button was left out: it needs login, page or url, a page that exists, and the permission to open it")
            null
        }
    }

    private val signsIn: Boolean get() = mod.contributions.source?.login != null && mod.isGranted(ModPermission.Account)

    private fun hasPage(id: String) = mod.isGranted(ModPermission.Page) && mod.contributions.pages.any { it.id == id }

    private fun params(value: JsonElement?): String? = (value as? JsonObject)?.toString()?.takeIf { it.length <= MAX_PARAMS_CHARS }

    /** 不是拒绝时返回 null。原因是模组自己的一个词，应用只认得要登录，没有写按钮时替它配上 */
    fun refusal(answer: JsonElement): ModSongRefusedException? {
        val fields = (answer as? JsonObject)?.get("refused") as? JsonObject ?: return null
        val reason = fields.text("reason")?.takeIf(word::matches) ?: UNAVAILABLE
        return ModSongRefusedException(
            reason, message(fields["message"]), action(fields["action"]) ?: loginAction().takeIf { reason == LOGIN },
            tryLower = (fields["tryLower"] as? JsonPrimitive)?.booleanOrNull == true
        )
    }

    /** 登录失效而且续不上了，[message] 是模组写的说明 */
    fun signInExpired(message: String?) = ModSongRefusedException(LOGIN, message?.take(MAX_MESSAGE_CHARS), loginAction())

    private fun loginAction(): ModAction? = ModAction(mod.id, login = true).takeIf { signsIn }

    fun file(fields: JsonObject) = ModFileInfo(
        id = fields.text("fileId")?.takeIf { it.isNotBlank() && it.length <= MAX_ID_CHARS },
        size = fields.number("size", MAX_FILE_BYTES),
        md5 = fields.text("md5")?.lowercase()?.takeIf(digest::matches),
        expiresInMs = fields.number("expiresInMs", MAX_LIFETIME_MILLIS)?.takeIf { it > 0 }
    )

    fun format(fields: JsonObject) = ModAudioFormat(
        codec = fields.text("codec")?.let { oneLine(it, MAX_CODEC_CHARS) },
        bitrateKbps = fields.number("bitrateKbps", MAX_BITRATE_KBPS)?.toInt()?.takeIf { it > 0 },
        sampleRateHz = fields.number("sampleRateHz", MAX_SAMPLE_RATE_HZ)?.toInt()?.takeIf { it > 0 },
        bitDepth = fields.number("bitDepth", MAX_BIT_DEPTH)?.toInt()?.takeIf { it > 0 }
    )

    /** 这首歌有哪几档，没有说时是 null */
    fun available(fields: JsonObject): Set<String>? = (fields["available"] as? JsonArray)
        ?.take(ModLevels.MAX_LEVELS)?.mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull }?.ifEmpty { null }

    private fun JsonObject.number(name: String, max: Long): Long? =
        (this[name] as? JsonPrimitive)?.doubleOrNull?.takeIf { it >= 0 && it <= max }?.toLong()

    private companion object {
        const val LOGIN = "login"
        const val UNAVAILABLE = "unavailable"
        const val MAX_MESSAGE_CHARS = 300
        const val MAX_TITLE_CHARS = 40
        const val MAX_URL_CHARS = 2_000
        const val MAX_PARAMS_CHARS = 4_000
        const val MAX_ID_CHARS = 200
        const val MAX_CODEC_CHARS = 16
        const val MAX_FILE_BYTES = 8L shl 30
        const val MAX_SONG_MILLIS = 7L * 24 * 60 * 60 * 1000
        const val MAX_LIFETIME_MILLIS = MAX_SONG_MILLIS
        const val MAX_BITRATE_KBPS = 100_000L
        const val MAX_SAMPLE_RATE_HZ = 1_000_000L
        const val MAX_BIT_DEPTH = 64L
        val word = Regex("[A-Za-z][\\w-]{0,31}")
        val digest = Regex("[0-9a-f]{32}")
    }
}
