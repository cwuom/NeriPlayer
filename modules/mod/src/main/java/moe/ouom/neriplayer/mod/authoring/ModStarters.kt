package moe.ouom.neriplayer.mod.authoring

import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.script.headerEnd
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 新建页里按想做的事分组 */
enum class ModStarterGroup { Music, Behaviour, Looks, Empty }

/**
 * 新建模组时填写的内容
 *
 * [icon] 为空表示沿用起点自己的图标，空字符串表示不要图标、显示名字的第一个字。
 * [icons] 是给导航栏等位置换的图标，为空表示留着起点里的例子，空表表示一个都不换
 */
data class ModIdentity(
    val id: String,
    val name: String,
    val author: String = "",
    val description: String = "",
    val hosts: List<String> = emptyList(),
    val icon: String? = null,
    val color: String? = null,
    val icons: Map<String, ModIconChoice>? = null
)

/**
 * 一个能直接运行的起点。名字和说明写在它自己的清单里，两种语言的注释写在同一个文件里
 *
 * [files] 是 `starters/<key>/` 里的文字文件，[readme] 是说明文件里标题下面的部分，只有一个文件的起点没有说明
 */
class ModStarter internal constructor(
    val key: String, private val files: Map<String, String>, private val readme: String?, private val chinese: Boolean
) {
    private val source = files.getValue(PackPaths.ENTRY)
    val manifest: ModManifest = ModManifestParser.parse(source, if (chinese) "zh" else "en")

    /** 要连接一个事先知道的网站，新建时需要问是哪个 */
    val asksForHosts: Boolean get() = files.values.any { EXAMPLE_HOST in it } && manifest.kind == ModKind.Neri

    val permissions: Set<ModPermission> get() = manifest.requestedPermissions

    val group: ModStarterGroup get() = GROUPS.entries.first { key in it.value }.key

    /** 装好以后会看到什么 */
    val result: String = guide("result").joinToString("\n")

    /** 动手之前要准备好的东西，没有就不用准备 */
    val needs: List<String> = guide("needs")

    /** 导航图标可以在新建时就挑好 */
    val asksForIcons: Boolean get() = ICONS_START in source

    /** 洛雪脚本的清单里没有图标 */
    val hasIcon: Boolean get() = manifest.kind == ModKind.Neri

    /** 只给新建引导看的说明，不会写进新模组 */
    private fun guide(tag: String): List<String> {
        val prefix = " * @$tag${if (chinese) "" else ":en"} "
        return source.substring(0, headerEnd(source)).lines().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
    }

    /** 新模组默认就是一个包，随时能往里加文件。洛雪脚本只能是单个文件 */
    fun build(identity: ModIdentity): ModPackage {
        val end = headerEnd(source)
        val hosts = identity.hosts.map { it.substringAfter("://").substringBefore('/').trim() }.filter(String::isNotEmpty)
        fun finished(path: String, text: String) = localize(path, text).let { if (hosts.isEmpty()) it else it.replace(EXAMPLE_HOST, hosts.first()) }
        val body = finished(PackPaths.ENTRY, withIcons(source.substring(end), identity.icons))
        if (manifest.kind == ModKind.Lx) return ModPackage.ofScript(lxHeader(identity) + body)
        val texts = files.mapValues { (path, text) -> finished(path, text) } +
            (PackPaths.ENTRY to neriHeader(source.substring(0, end), identity, hosts) + body) + described(identity)
        return ModPackage.of(texts.mapValues { it.value.toByteArray() })
    }

    /** 说明文件的标题是新模组的名字 */
    private fun described(identity: ModIdentity): Map<String, String> {
        val text = readme ?: return emptyMap()
        val about = clean(identity.description).ifEmpty { manifest.description }
        return mapOf(README to "# ${clean(identity.name)}\n\n$about\n\n$text")
    }

    /** 保留权限、设置和图标，换掉名字和标识 */
    private fun neriHeader(header: String, identity: ModIdentity, hosts: List<String>): String {
        val own = mapOf("icon" to identity.icon, "color" to identity.color)
        val kept = header.lines().filter { line -> KEPT_TAGS.any { line.startsWith(" * @$it ") } }
            .filterNot { line -> own.any { (tag, value) -> value != null && line.startsWith(" * @$tag ") } }
            .map { if (hosts.isEmpty()) it else it.replace(EXAMPLE_HOST, hosts.joinToString(" ")) }
        val looks = own.filterValues { !it.isNullOrEmpty() }.map { (tag, value) -> "$tag $value" }
        val first = listOf("neri ${ModManifestParser.API_LEVEL}", "id ${identity.id}") + named(identity) + looks
        return (listOf("/**") + first.map { " * @$it" } + kept + " */").joinToString("\n")
    }

    /** 起点里有一段换图标的例子，挑好了图标就换成挑的那些 */
    private fun withIcons(body: String, icons: Map<String, ModIconChoice>?): String {
        val start = body.indexOf(ICONS_START)
        if (start < 0) return body
        val end = body.indexOf(ICONS_END)
        val example = body.substring(start + ICONS_START.length, end)
        val chosen = icons?.entries?.joinToString("") { (slot, icon) -> icon.script(slot) + "\n" } ?: example
        return body.substring(0, start) + chosen + body.substring(end + ICONS_END.length)
    }

    private fun lxHeader(identity: ModIdentity): String =
        (listOf("/**") + named(identity).map { " * @$it" } + " */").joinToString("\n")

    private fun named(identity: ModIdentity) = listOf(
        "name ${clean(identity.name)}", "version 1.0.0", "author ${clean(identity.author)}", "description ${clean(identity.description)}"
    ).filterNot { it.endsWith(' ') }

    /** 填写的内容要放进注释里，不能让它提前结束注释或者多出一行 */
    private fun clean(value: String): String = value.replace("*/", "").replace(Regex("\\s+"), " ").trim()

    private fun localize(path: String, text: String): String {
        val wanted = if (chinese) "//zh " else "//en "
        val other = if (chinese) "//en " else "//zh "
        val comment = if (PackPaths.extension(path) in MARKUP) "" else "// "
        return text.lineSequence().filterNot { it.trimStart().startsWith(other) }
            .joinToString("\n") { it.replaceFirst(wanted, comment) }
            .replace(BILINGUAL) { match -> match.groupValues[if (chinese) 1 else 2] }
    }

    companion object {
        private val GROUPS = mapOf(
            ModStarterGroup.Music to listOf("source", "login", "platform", "lx"),
            ModStarterGroup.Behaviour to listOf("menu", "page", "home", "playlist", "lyrics", "search", "resolve", "events", "server", "sound"),
            ModStarterGroup.Looks to listOf("theme", "background", "effect", "spectrum", "icons", "holiday"),
            ModStarterGroup.Empty to listOf("blank")
        )

        /** 新建页里的排列顺序 */
        val KEYS = GROUPS.values.flatten()
        private const val EXAMPLE_HOST = "api.example.com"
        private const val ICONS_START = "//icons\n"
        private const val ICONS_END = "//end\n"
        private const val README = "README.md"

        /** 注释不是用两个斜杠写的，标记后面自己带着注释的写法 */
        private val MARKUP = setOf("html", "svg", "css")
        private val KEPT_TAGS = listOf("permission", "setting", "icon", "color")
        private val BILINGUAL = Regex("""\{\{(.*?)\|(.*?)\}\}""")

        /** 标识只能用小写字母和数字，中文名字写不进去，所以跟着时间走，保证不和已有的重复 */
        fun newId(nowMillis: Long): String = "my.mod-${(nowMillis / 1000).toString(36)}"
    }
}
