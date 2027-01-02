package moe.ouom.neriplayer.mod.runtime

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.ModEnvironment
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModWords
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateScript
import moe.ouom.neriplayer.mod.sandbox.ModIsolate
import moe.ouom.neriplayer.mod.store.InstalledMod

private val MOD_RUNTIME = listOf("core.js", "web.js", "pages.js", "surfaces.js", "source.js", "neri.js")
private val LX_RUNTIME = listOf("core.js", "web.js", "lx.js")

/** 启动 [mod] 要交给隔离环境的东西：运行库、模组自己的代码，和它一开始就要知道的事 */
internal fun ModEnvironment.boot(mod: InstalledMod, code: ModCode, settings: Map<String, JsonPrimitive>): IsolateBoot {
    val runtimeScripts = if (mod.manifest.kind == ModKind.Lx) LX_RUNTIME else MOD_RUNTIME
    return IsolateBoot(
        bootJson = bootJson(mod, code, settings).toString(),
        scripts = runtimeScripts.map { IsolateScript("neri:$it", readRuntimeScript(it)) } + IsolateScript(PackPaths.ENTRY, code.script),
        // 洛雪脚本不是模块，按模块执行会多出严格模式，有些就跑不起来了
        files = code.importable().takeIf { mod.manifest.kind == ModKind.Neri }
    )
}

private fun ModEnvironment.bootJson(mod: InstalledMod, code: ModCode, settings: Map<String, JsonPrimitive>): JsonObject = buildJsonObject {
    val manifest = mod.manifest
    put("hostApi", ModManifestParser.API_LEVEL)
    put("api", manifest.api)
    put("appVersion", appVersion)
    put("language", language())
    put("startedAt", startedAt)
    put("minimumInterval", ModIsolate.MINIMUM_INTERVAL_MILLIS)
    putJsonObject("mod") {
        put("id", manifest.id)
        put("name", manifest.name)
        put("version", manifest.version)
    }
    put("settings", JsonObject(settings))
    if (mod.isPackage) {
        putJsonArray("files") { mod.files.forEach(::add) }
        putJsonObject("words") { ModWords.read(code, language()).forEach { (key, text) -> put(key, text) } }
    }
    if (manifest.kind == ModKind.Lx) putJsonObject("script") {
        put("name", manifest.name)
        put("description", manifest.description)
        put("version", manifest.version)
        put("author", manifest.author)
        put("homepage", manifest.homepage)
        put("rawScript", code.script)
    }
}
