package moe.ouom.neriplayer.ui.playback.visual.mod

import android.content.Context
import android.content.res.Resources
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.authoring.AppText
import moe.ouom.neriplayer.mod.authoring.LookProblem
import moe.ouom.neriplayer.mod.authoring.ModStage
import moe.ouom.neriplayer.mod.authoring.StageLight
import moe.ouom.neriplayer.mod.authoring.StagePicture
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModScheduledLayer
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.mod.ui.ShaderUniforms
import moe.ouom.neriplayer.mod.ui.TextOverrides

/** 开发模组时才用得上的那部分外观：保存以后核对一遍，或者给 AI 画一张图。平时什么也不占 */
internal class AppModStage(private val context: Context, private val manager: ModManager) : ModStage {
    override suspend fun problems(mod: InstalledMod): List<LookProblem> = withContext(Dispatchers.Default) {
        val ui = mod.contributions.ui
        val always = ModScheduledLayer(emptyList(), ui.background, ui.effects, ui.texts, ui.icons, ui.theme, ui.coverMotion)
        val looks = listOf(always) + ui.schedule
        val shaders = looks.flatMap { look ->
            look.effects.toList() + listOfNotNull(
                look.background?.let { background -> background.shader?.let { "background" to ModEffect(it, ModEffect.SLOT_BACKGROUND, background.uniforms) } }
            )
        }
        val icons = looks.flatMap { look -> look.icons.map { "icon ${it.key}" to it.value } } +
            mod.contributions.menu.mapNotNull { item -> item.icon?.let { "icon of menu item ${item.id}" to it } }
        shaders.distinct().flatMap { (id, effect) -> shaderProblems(mod.id, id, effect) } +
            icons.mapNotNull { (name, icon) -> iconProblem(name, icon) } +
            textProblems(looks.flatMap { look -> look.texts.values.flatMap { it.entries } }.map { it.key to it.value }.distinct())
    }

    private fun shaderProblems(modId: String, id: String, effect: ModEffect): List<LookProblem> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
        try {
            ModCrashWatch.during(ModWork.Shader, modId) { ModShader(effect) }
        } catch (error: IllegalArgumentException) {
            return listOf(LookProblem("effect $id does not compile: ${error.message.orEmpty().trim()}", effect.shader))
        }
        val declared = ShaderUniforms(effect.shader)
        val usable = declared.values(effect.uniforms)
        val offered = setOfNotNull(ModLiveTextures.SPECTRUM, ModLiveTextures.WAVEFORM, "image".takeIf { effect.slot == ModEffect.SLOT_COVER })
        val unknown = (declared.inputs - offered).map { name ->
            LookProblem("effect $id: the app has no input called $name, use one of ${offered.joinToString()}", effect.shader)
        }
        return unknown + effect.uniforms.orEmpty().keys.filterNot(usable::containsKey).map { name ->
            val reason = if (declared.declares(name)) "does not have the type or size that the shader declares" else "is not declared in the shader"
            LookProblem("effect $id: the uniform $name $reason, so it is ignored", effect.shader)
        }
    }

    private fun iconProblem(name: String, icon: ModIcon): LookProblem? = try {
        ModIconArt(icon)
        null
    } catch (error: IllegalArgumentException) {
        LookProblem("$name is not usable: ${error.message.orEmpty()}")
    }

    private fun textProblems(texts: List<Pair<String, String>>): List<LookProblem> {
        if (texts.isEmpty()) return emptyList()
        val known = strings().associate { it.name to it.text }
        return texts.mapNotNull { (name, text) ->
            val original = known[name]
            when {
                TextOverrides.isProtected(name) -> LookProblem("text $name cannot be changed by mods")
                original == null -> LookProblem("text $name does not exist in this version of the app")
                !TextOverrides.isUsable(original, text) ->
                    LookProblem("text $name is not used: keep the same placeholders as \"$original\" and at most ${TextOverrides.MAX_CHARS} characters")
                else -> null
            }
        }
    }

    override suspend fun texts(query: String): List<AppText> = withContext(Dispatchers.Default) {
        val wanted = query.trim()
        strings().filter { !TextOverrides.isProtected(it.name) && (it.text.contains(wanted, ignoreCase = true) || it.name.contains(wanted, ignoreCase = true)) }
            .sortedBy { it.text.length }
    }

    private fun strings(): List<AppText> {
        val resources = LanguageManager.applyLanguage(context).resources
        return numbered(CoreCommonR.string.app_name and TYPE_MASK) { resources.appText(it) }
    }

    @Suppress("DiscouragedApi")
    private fun Resources.appText(id: Int): AppText? = try {
        AppText(getResourceEntryName(id), getString(id))
    } catch (_: Resources.NotFoundException) {
        null
    }

    override suspend fun picture(mod: InstalledMod, light: StageLight): StagePicture {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) throw IOException("Pictures need Android 13 or later")
        return withContext(Dispatchers.Default) { sketch(mod, light) }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun sketch(mod: InstalledMod, light: StageLight): StagePicture {
        val look = manager.lookOf(mod, light.date)
        // 着色器在应用自己的进程里画，写坏了可能连应用一起崩溃，所以和真正显示时一样先记一笔
        val effects = listOfNotNull(look.background?.shader, look.cover) + look.layers
        val begun = ArrayList<OwnedEffect>()
        try {
            // 记上以后才取消的话，不撤掉这一笔，下次打开应用时会以为是它弄崩的
            withContext(NonCancellable) { effects.filterTo(begun) { manager.beginEffectTrial(it) } }
            currentCoroutineContext().ensureActive()
            return ModSketch(look, light, begun).draw()
        } finally {
            begun.forEach { manager.finishEffectTrial(it, passed = false) }
        }
    }

    internal companion object {
        /** 资源编号的高 16 位是包和类型 */
        private const val TYPE_MASK = 0xFFFF0000.toInt()

        /** 正式包去掉了没用到的资源，编号中间会有空缺，连着这么多个都没有才算到头 */
        private const val LONGEST_GAP = 1_024

        /** 从 [first] 开始一个一个往后数 */
        fun <T : Any> numbered(first: Int, read: (Int) -> T?): List<T> {
            val found = ArrayList<T>()
            var id = first
            var missing = 0
            while (missing < LONGEST_GAP) {
                val value = read(id++)
                if (value == null) missing++ else {
                    missing = 0
                    found += value
                }
            }
            return found
        }
    }
}
