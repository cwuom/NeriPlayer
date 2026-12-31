package moe.ouom.neriplayer.data.model.extension

import java.io.IOException

/** 为什么来要播放地址，[id] 是交给模组的名字 */
enum class ModUrlReason(val id: String) {
    Play("play"),

    /** 提前取下一首的 */
    Next("next"),

    /** 正在放的地址过期了，或者服务器不认了 */
    Refresh("refresh"),
    Download("download"),
    Cast("cast")
}

/** 刚才放不出来的那个地址。[status] 是服务器的回答，没连上时是 null */
data class ModRejectedUrl(val url: String, val status: Int? = null)

data class ModUrlRequest(val reason: ModUrlReason = ModUrlReason.Play, val rejected: ModRejectedUrl? = null)

/** 音质用在哪里，用户可以分开选 */
enum class ModQualityUse { Stream, Cellular, Download }

/**
 * 一首模组歌曲可以选的一档音质
 *
 * [key] 是应用里用的键：四个通用档位沿用网易云的，模组自己的带前缀，不会和平台的档位重名。
 * [title] 只有模组自己的档位才有，通用的由界面翻译
 */
data class ModLevelOption(val key: String, val title: String? = null, val detail: String? = null)

/** 一个模组音源能挑的全部档位，低的在前。[current] 是不挑时会用的那一档的键 */
data class ModSourceLevels(val modId: String, val name: String, val options: List<ModLevelOption>, val current: String)

/** 模组自己的音质档位在应用里的键 */
object ModQualityKey {
    private const val PREFIX = "mod:"

    fun of(id: String): String = PREFIX + id

    /** 不是模组自己的档位时是 null */
    fun idOf(key: String?): String? = key?.takeIf { it.startsWith(PREFIX) }?.substring(PREFIX.length)
}

/** 模组写在提示旁边的按钮。[page]、[url] 和 [login] 只有一个有内容，[params] 是一段 JSON */
data class ModAction(
    val modId: String,
    /** 空的时候由界面按要做的事取名 */
    val title: String? = null,
    val page: String? = null,
    val params: String? = null,
    val url: String? = null,
    val login: Boolean = false
)

/** 只有一段试听。时间是在整首歌里的位置，模组没有说时是 null */
data class ModPreview(val startMs: Long? = null, val endMs: Long? = null)

/** 模组和平台都可能不让放，或者只给一段试听。[reason] 是来源自己的一个词，[message] 给用户看 */
data class PlaybackLimit(
    val kind: Kind, val reason: String? = null, val message: String? = null, val preview: ModPreview? = null
) {
    enum class Kind(val id: String) { Preview("preview"), Refused("refused") }
}

/** 模组答的，一首受限的歌接下来怎么办。[id] 是模组写的名字 */
enum class ModLimitAnswer(val id: String) {
    Play("play"), Skip("skip"), Stop("stop");

    companion object {
        fun find(id: String?): ModLimitAnswer? = entries.firstOrNull { it.id == id }
    }
}

/** 歌曲所属的模组没有安装，或者被停用、收回了音源权限 */
class ModUnavailableException : IOException("mod is not available")

/** 模组连不上它的服务器，过一会儿可能就好了 */
class ModNetworkException(message: String) : IOException(message)

/** 模组说这首歌不能放。[reason] 是模组自己的说法，应用不去理解它，只有要登录时会带用户去登录 */
class ModSongRefusedException(
    val reason: String, val userMessage: String? = null, val action: ModAction? = null, val tryLower: Boolean = false
) : IOException(userMessage ?: "refused: $reason") {
    val limit: PlaybackLimit get() = PlaybackLimit(PlaybackLimit.Kind.Refused, reason, userMessage)
}
