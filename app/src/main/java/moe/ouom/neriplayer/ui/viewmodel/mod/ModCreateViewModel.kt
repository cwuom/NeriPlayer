package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModIdentity
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.authoring.script.OutlineItem
import moe.ouom.neriplayer.mod.authoring.script.OutlineKind
import moe.ouom.neriplayer.mod.authoring.script.ScriptOutline
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 新建模组时填的内容。[icon]、[color] 和 [icons] 为空时用起点自己的，[icon] 是空字符串时显示名字的第一个字 */
internal data class ModCreateForm(
    val id: String,
    val name: String = "",
    val author: String = "",
    val description: String = "",
    val hosts: String = "",
    val icon: String? = null,
    val color: String? = null,
    val icons: Map<String, ModIconChoice>? = null
) {
    val idIsValid: Boolean get() = ModManifestParser.isValidId(id)
    val hostsAreValid: Boolean get() = hostList().all { NetworkRule.parse(it) != null }
    val isReady: Boolean get() = idIsValid && hostsAreValid

    /** 这一步填的东西能不能用。别的步骤里填错的，不拦着人往回走去改 */
    fun allows(step: ModCreateStep): Boolean = when (step) {
        ModCreateStep.Name -> idIsValid
        ModCreateStep.Site -> hostsAreValid
        ModCreateStep.Review -> isReady
        else -> true
    }

    /** 没填名字时先用起点的名字，不拦着人往下走 */
    fun identity(starter: ModStarter) = ModIdentity(
        id, name.trim().ifEmpty { starter.manifest.name }, author.trim(), description.trim(), hostList(), icon, color, icons
    )

    /** 直接贴一个网址进来也认，只留下主机和端口 */
    fun hostList(): List<String> = hosts.replace('。', '.').split(' ', ',', '，', '、', '\n').filter(String::isNotBlank)
        .map { it.substringAfter("://").substringBefore('/').lowercase() }.distinct()

    /** 作者名能当网址用时，按大家习惯的写法给一个好认的标识 */
    fun suggestedId(starter: ModStarter): String? {
        val owner = slug(author).ifEmpty { return null }
        return "io.github.$owner.${slug(name).ifEmpty { starter.key }}".takeIf(ModManifestParser::isValidId)
    }

    private fun slug(text: String): String =
        if (text.any { it.code > ASCII_END }) "" else text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** 做出来以后在列表里的样子 */
    fun manifest(starter: ModStarter): ModManifest = starter.manifest.run {
        copy(
            id = this@ModCreateForm.id, name = this@ModCreateForm.name.ifBlank { name }, author = this@ModCreateForm.author,
            description = this@ModCreateForm.description.ifBlank { description }, icon = this@ModCreateForm.icon ?: icon,
            color = this@ModCreateForm.color ?: color
        )
    }

    private companion object {
        const val ASCII_END = 127
    }
}

internal enum class ModCreateStep { Start, About, Name, Look, Icons, Site, Review }

/** 用不到的步骤不出现 */
internal fun modCreateSteps(starter: ModStarter): List<ModCreateStep> = buildList {
    add(ModCreateStep.About)
    add(ModCreateStep.Name)
    if (starter.hasIcon) add(ModCreateStep.Look)
    if (starter.asksForIcons) add(ModCreateStep.Icons)
    if (starter.asksForHosts) add(ModCreateStep.Site)
    add(ModCreateStep.Review)
}

/** 新建引导：选一个起点，再一步一步填好 */
internal class ModCreateViewModel(
    private val authoring: ModAuthoring = AppContainer.mods.authoring,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis
) : ViewModel() {
    var open by mutableStateOf(false)
        private set
    var starters by mutableStateOf<List<ModStarter>>(emptyList())
        private set
    var glyphs by mutableStateOf<List<ModGlyph>>(emptyList())
        private set
    var chinese by mutableStateOf(true)
        private set
    var chosen by mutableStateOf<ModStarter?>(null)
        private set
    var step by mutableStateOf(ModCreateStep.Start)
        private set
    var form by mutableStateOf(ModCreateForm(id = ""))

    /** 当前起点要走的步骤，不含选起点那一步 */
    val steps: List<ModCreateStep> get() = chosen?.let(::modCreateSteps).orEmpty()

    fun show() {
        step = ModCreateStep.Start
        chosen = null
        form = ModCreateForm(ModStarter.newId(now()), author = form.author)
        open = true
        // 每次都重新读，换过界面语言以后说明也跟着换
        viewModelScope.launch {
            starters = withContext(io) { authoring.starters() }
            chinese = authoring.chinese
            glyphs = withContext(io) { authoring.glyphs() }
        }
    }

    /** 换一个起点时，名字和作者留着，图标跟着新的起点走 */
    fun choose(starter: ModStarter) {
        if (chosen?.key != starter.key) form = form.copy(icon = null, color = null, icons = null)
        chosen = starter
        step = ModCreateStep.About
    }

    fun next() {
        val steps = steps
        step = steps.getOrElse(steps.indexOf(step) + 1) { step }
    }

    /** 回到走过的某一步，还没走到的不能跳过去 */
    fun goTo(target: ModCreateStep) {
        if (target < step) step = target
    }

    /** 第一步再返回就离开 */
    fun back() {
        if (step == ModCreateStep.Start) open = false
        else step = steps.getOrElse(steps.indexOf(step) - 1) { ModCreateStep.Start }
    }

    fun close() {
        open = false
    }

    /** 名字和填好的模组。还没填完整时为空 */
    fun build(): Pair<String, ModPackage>? {
        val starter = chosen ?: return null
        if (!form.isReady) return null
        val identity = form.identity(starter)
        return identity.name to starter.build(identity)
    }

    /** 创建以后要改的几处，提前给人看 */
    fun todos(): List<OutlineItem> = build()?.let { (_, code) ->
        // 清单所在的文件排在最前面
        ScriptProject.of(code).texts.entries.sortedBy { it.key != PackPaths.ENTRY }
            .flatMap { ScriptOutline.of(it.value) }.filter { it.kind == OutlineKind.Todo }
    }.orEmpty()
}
