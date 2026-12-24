package moe.ouom.neriplayer.mod.authoring

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.pack.PackPaths

/**
 * 写模组时用到的全部资料，都随安装包附带
 *
 * 读文件和解析都在第一次用到时进行，应在后台线程调用。[language] 是界面语言，换语言后下一次取到的就是新的
 */
class ModAuthoring(private val read: (String) -> String, private val language: () -> String) {
    private val api by lazy { ScriptApi.parse(read("api.json")) }
    private val glyphs by lazy { ModGlyph.parse(read("glyphs.json")) }
    val chinese: Boolean get() = language().startsWith("zh", ignoreCase = true)

    /** 由几个文件组成的起点，每个有哪些文件。没有写在里面的只有一个 `mod.js` */
    private val starterFiles by lazy {
        (Json.parseToJsonElement(read("starters/files.json")) as JsonObject).mapValues { (_, files) -> files.jsonArray.map { it.jsonPrimitive.content } }
    }

    fun desk(): ScriptDesk = ScriptDesk(api, chinese, language())

    fun starters(): List<ModStarter> = ModStarter.KEYS.map(::starter)

    fun starter(key: String): ModStarter {
        require(key in ModStarter.KEYS) { "unknown starter $key" }
        val files = starterFiles[key] ?: return ModStarter(key, mapOf(PackPaths.ENTRY to read("starters/$key/${PackPaths.ENTRY}")), null, chinese)
        val end = if (chinese) "zh.md" else "en.md"
        val readme = read("starters/$key/README.$end") + read("starters/share.$end")
        return ModStarter(key, files.associateWith { read("starters/$key/$it") }, readme, chinese)
    }

    fun glyphs(): List<ModGlyph> = glyphs

    /** 全部接口和每个接口下面能做什么 */
    fun manual(chinese: Boolean = this.chinese): ApiManual =
        ApiManual(ScriptDesk(api, chinese, language()), read("manual.json"), chinese)

    /** 类型声明，电脑上的编辑器和 AI 都认得 */
    fun declarations(): String = read("neri-mod.d.ts")

    /** 和代码放在一起，在电脑上打开这个文件夹就有补全和检查 */
    fun editorFiles(): Map<String, String> = mapOf("neri-mod.d.ts" to declarations(), "jsconfig.json" to JS_CONFIG)

    fun prompt(): AssistantPrompt = AssistantPrompt(api, declarations(), manual(), read("assistant/${if (chinese) "zh" else "en"}.md"))

    /** 结构完整、处处都有检查的范本，给 AI 当例子 */
    fun example(): String = read("template.js")

    private companion object {
        val JS_CONFIG = """
            {
              "compilerOptions": {
                "checkJs": true,
                "target": "ES2023",
                "module": "ES2022",
                "moduleResolution": "bundler",
                "resolveJsonModule": true,
                "lib": ["ES2023"],
                "types": []
              },
              "include": ["**/*.js", "neri-mod.d.ts"]
            }
        """.trimIndent() + "\n"
    }
}
