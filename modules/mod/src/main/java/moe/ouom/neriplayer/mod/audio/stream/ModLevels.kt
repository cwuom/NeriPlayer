package moe.ouom.neriplayer.mod.audio.stream

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.manifest.ModQualityLevel
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec

/**
 * 一档音质：四个通用的，或者模组自己起的
 *
 * [id] 原样交给模组，[key] 是应用里用的键。[like] 是四个通用档位里最接近的一个，用户没有为这个模组单独选过时靠它挑
 */
class ModLevel internal constructor(val id: String, val key: String, val like: ModQuality, val title: String? = null, val detail: String? = null) {
    val option: ModLevelOption get() = ModLevelOption(key, title, detail)
}

/** 一个音源能给的音质，低的在前。没有声明时是空的 */
class ModLevels private constructor(val all: List<ModLevel>) {
    /** 模组自己起过名字。没有起过的照旧跟着应用的音质设置走，界面上也不多出选项 */
    val named: Boolean get() = all.any { it.title != null }

    fun find(id: String?): ModLevel? = all.firstOrNull { it.id == id }

    fun ofKey(key: String): ModLevel? = all.firstOrNull { it.key == key }

    /** 从用户想要的档位开始往下排，来源没有声明的跳过；全都更高时用最低的那一档 */
    fun candidates(key: String): List<ModLevel> {
        if (all.isEmpty()) return listOf(common(wantedOf(key)))
        return all.subList(0, indexFor(key) + 1).asReversed()
    }

    /** 除了 [key] 以外还可能拿到过的档位。模组说得出四个通用的档位，不管自己有没有声明。先往下排，再往上排 */
    fun others(key: String): List<String> {
        val wanted = ofKey(key)?.like ?: wantedOf(key)
        val known = all + ModQuality.entries.map(::common)
        val (below, above) = known.sortedBy(ModLevel::like).partition { it.like <= wanted }
        return (below.asReversed() + above).map(ModLevel::key).distinct() - key
    }

    private fun indexFor(key: String): Int {
        val exact = all.indexOfFirst { it.key == key }
        if (exact >= 0) return exact
        val best = all.map(ModLevel::like).filter { it <= wantedOf(key) }.maxOrNull() ?: return 0
        // 同样接近的有好几档时，通用的那一档优先，其次是最省流量的
        return all.indexOfFirst { it.id == best.id }.takeIf { it >= 0 } ?: all.indexOfFirst { it.like == best }
    }

    /** [available] 是模组说这首歌有的那些，没说就是全部。正在用的 [current] 总在里面 */
    fun options(available: Set<String>?, current: ModLevel): List<ModLevelOption> =
        all.filter { available == null || it.id in available || it.id == current.id }.map(ModLevel::option)

    companion object {
        internal const val MAX_LEVELS = 16
        private const val MAX_TITLE_CHARS = 40
        private const val MAX_DETAIL_CHARS = 80
        private val identifier = Regex("[\\w.-]{1,40}")

        internal fun common(quality: ModQuality) = ModLevel(quality.id, quality.key, quality)

        /** 模组更新以后不见了的自有档位，当作普通的高音质 */
        private fun wantedOf(key: String): ModQuality = ModQuality.ofPreference(if (ModQualityKey.idOf(key) != null) "" else key)

        fun of(source: ModSourceSpec?): ModLevels {
            val named = source?.levels.orEmpty().associateBy(ModQualityLevel::id)
            val levels = ArrayList<ModLevel>()
            for (id in source?.qualities.orEmpty().distinct().take(MAX_LEVELS)) read(id, named[id], levels.lastOrNull()?.like)?.let(levels::add)
            // 只有通用档位的时候高低是定好的，写反了也没关系
            return ModLevels(if (levels.all { it.id == it.like.id }) levels.sortedBy(ModLevel::like) else levels)
        }

        /** [below] 是前一档，模组没有写 like 时就当和它一样 */
        private fun read(id: String, named: ModQualityLevel?, below: ModQuality?): ModLevel? {
            val title = named?.title?.let { oneLine(it, MAX_TITLE_CHARS) }
            val detail = named?.detail?.let { oneLine(it, MAX_DETAIL_CHARS) }
            ModQuality.find(id)?.let { return ModLevel(id, it.key, it, title, detail) }
            if (title == null || !identifier.matches(id)) return null
            return ModLevel(id, ModQualityKey.of(id), ModQuality.find(named.like) ?: below ?: ModQuality.Standard, title, detail)
        }
    }
}

/** 这首模组歌曲用的是哪一档，[key] 是应用里的键 */
fun ModManager.levelOf(song: SongItem, key: String?): ModLevel? {
    val source = ModSongRef.from(song)?.let { find(it.modId) }?.contributions?.source ?: return null
    return key?.let(ModLevels.of(source)::ofKey)
}

private val lineBreaks = Regex("\\s*[\\r\\n]\\s*")

/** 界面上只有一行的地方用。空的时候是 null */
internal fun oneLine(text: String, limit: Int): String? = text.replace(lineBreaks, " ").trim().take(limit).ifEmpty { null }
