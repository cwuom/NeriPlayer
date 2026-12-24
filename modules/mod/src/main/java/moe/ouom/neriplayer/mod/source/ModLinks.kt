package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 一个链接指的是什么 */
sealed interface ModLinked {
    data class Track(val song: SongItem) : ModLinked
    data class Collection(val target: ModTarget) : ModLinked
}

/**
 * 模组平台的链接：分享时向它要一个，用户贴进来的交给认得的模组
 *
 * 模组只看得到自己在 `linkHosts` 里写了的网站的链接，内置平台的网站谁都不能认领
 */
class ModLinks(private val manager: ModManager) {
    private val calls = SourceCalls(manager)

    fun canLink(target: ModTarget): Boolean = calls.find(target.modId, "link") != null

    /** 给不出来时是空的，分享照样用名字 */
    suspend fun link(target: ModTarget): String? {
        val mod = calls.find(target.modId, "link") ?: return null
        val answer = calls.ask(mod, "link") { put("target", target.describe()) }
        val url = ((if (answer is JsonObject) answer["url"] else answer) as? JsonPrimitive)?.contentOrNull ?: return null
        return url.takeIf { it.length <= MAX_URL_CHARS && it.toHttpUrlOrNull()?.let(::isPlain) == true }
    }

    /** 有没有模组认这个链接 */
    fun recognizes(url: String): Boolean = owners(url).isNotEmpty()

    /** 几个模组都认时先问先装的，都说不是自己的就返回 null */
    suspend fun open(url: String): ModLinked? {
        var failure: IOException? = null
        for (mod in owners(url)) {
            try {
                read(mod, calls.ask(mod, "open") { put("url", url) })?.let { return it }
            } catch (error: IOException) {
                failure = failure ?: error
            }
        }
        failure?.let { throw it }
        return null
    }

    private fun owners(url: String): List<InstalledMod> {
        val address = url.takeIf { it.length <= MAX_URL_CHARS }?.toHttpUrlOrNull()?.takeIf(::isPlain) ?: return emptyList()
        if (isBuiltIn(address.host)) return emptyList()
        return manager.mods.value.filter { it.offers("open") && claims(it, address) }
    }

    /** 写 `*` 等于要看用户贴的每一个链接，不算数 */
    private fun claims(mod: InstalledMod, url: HttpUrl): Boolean =
        mod.contributions.source?.linkHosts.orEmpty().take(MAX_HOSTS).mapNotNull(NetworkRule::parse)
            .any { !it.matchesEverything && it.matches(url.host, url.port) }

    /** 带着用户名和密码的地址谁也不给 */
    private fun isPlain(url: HttpUrl): Boolean = url.username.isEmpty() && url.password.isEmpty()

    private fun read(mod: InstalledMod, answer: JsonElement): ModLinked? {
        val found = answer as? JsonObject ?: return null
        found[ModTargetKind.Song.id]?.let { value -> ModSongs.read(mod, value)?.let { return ModLinked.Track(it) } }
        return ModTargetKind.entries.filter(ModTargetKind::savable)
            .firstNotNullOfOrNull { kind -> ModTarget.read(mod, kind, found[kind.id]) }?.let(ModLinked::Collection)
    }

    companion object {
        private const val MAX_URL_CHARS = 2_048
        private const val MAX_HOSTS = 20
        private val builtIn = listOf(
            "music.163.com", "163cn.tv", "bilibili.com", "b23.tv", "youtube.com", "youtu.be", "youtube-nocookie.com"
        )

        /** 内置平台的网站，它们的链接由应用自己认 */
        fun isBuiltIn(host: String): Boolean = builtIn.any { host == it || host.endsWith(".$it") }
    }
}
