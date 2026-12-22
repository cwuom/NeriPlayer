package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText

/** [modId] 为空表示正在写一个还没安装的模组 */
internal class ModEditorSession(val modId: String?, val name: String, val source: String)

/** [line] 从 1 开始，脚本里没有位置信息时为空 */
internal class ModEditorNotice(val text: UiText, val isError: Boolean, val line: Int? = null)

/** 在应用里查看和修改模组源码。保存就是重新安装一次，权限核对与从文件安装完全一样 */
internal class ModEditorViewModel(
    private val manager: ModManager = AppContainer.mods.manager,
    private val readTemplate: () -> String = AppContainer.mods::readTemplate
) : ViewModel() {
    private val mutableSession = MutableStateFlow<ModEditorSession?>(null)
    val session = mutableSession.asStateFlow()

    private val mutableNotice = MutableStateFlow<ModEditorNotice?>(null)
    val notice = mutableNotice.asStateFlow()

    private val mutableConsent = MutableStateFlow<ModInstallPreview?>(null)

    /** 新模组，或者修改后要了新的权限、主机，需要用户再确认一次 */
    val consent = mutableConsent.asStateFlow()

    private val mutableSaving = MutableStateFlow(false)
    val saving = mutableSaving.asStateFlow()

    private val mutableDirty = MutableStateFlow(false)
    val dirty = mutableDirty.asStateFlow()

    /** 界面重建时从这里取回还没保存的内容 */
    var draft: String? = null
    private var edits = 0
    private var savingEdits = 0

    private val messageQueue = Channel<UiText>(Channel.BUFFERED)

    /** 编辑页还没打开时出的问题，用普通提示告诉用户 */
    val messages = messageQueue.receiveAsFlow()

    fun open(mod: InstalledMod) = begin { ModEditorSession(mod.id, mod.manifest.name, manager.source(mod.id)) }

    fun create() = begin {
        val source = newModSource(withContext(Dispatchers.IO) { readTemplate() }, System.currentTimeMillis())
        ModEditorSession(null, "", source)
    }

    private fun begin(read: suspend () -> ModEditorSession) = run {
        try {
            val session = read()
            if (isEditable(session.source)) mutableSession.value = session
            else messageQueue.send(feedbackText(CoreCommonR.string.mod_editor_unsuitable))
        } catch (error: IOException) {
            messageQueue.send(modFailureText(error, CoreCommonR.string.mod_load_failed))
        }
    }

    fun edited() {
        edits++
        mutableDirty.value = true
        mutableNotice.value = null
    }

    fun close() {
        mutableSession.value = null
        mutableNotice.value = null
        mutableConsent.value = null
        mutableDirty.value = false
        draft = null
    }

    fun save(source: String) = run {
        val editing = mutableSession.value ?: return@run
        savingEdits = edits
        try {
            val preview = withContext(Dispatchers.Default) {
                if (editing.modId == null) manager.inspect(source) else manager.inspectEdit(editing.modId, source)
            }
            if (preview.needsConsent) mutableConsent.value = preview else write(preview, currentGrants(preview))
        } catch (error: ManifestException) {
            mutableNotice.value = ModEditorNotice(modManifestText(error), isError = true, line = HEADER_LINE)
        }
    }

    fun confirm(preview: ModInstallPreview, grants: Set<ModPermission>) {
        mutableConsent.value = null
        run { write(preview, grants) }
    }

    fun dismissConsent() {
        mutableConsent.value = null
    }

    private fun currentGrants(preview: ModInstallPreview): Set<ModPermission> =
        preview.manifest.requestedPermissions.filterTo(HashSet()) { preview.installed?.isGranted(it) == true }

    private suspend fun write(preview: ModInstallPreview, grants: Set<ModPermission>) {
        val seen = manager.logs.of(preview.manifest.id).lastOrNull()?.sequence ?: 0L
        val mod = try {
            manager.install(preview, grants)
        } catch (error: IOException) {
            mutableNotice.value = ModEditorNotice(modFailureText(error, CoreCommonR.string.mod_load_failed), isError = true)
            return
        }
        mutableSession.value = ModEditorSession(mod.id, mod.manifest.name, preview.script)
        // 保存要几秒，期间又改过的话那些改动还没有存下
        if (edits == savingEdits) {
            mutableDirty.value = false
            draft = null
        }
        val failure = manager.logs.of(mod.id).firstOrNull { it.sequence > seen && it.level == 'e' }?.message
        mutableNotice.value = when {
            failure != null -> ModEditorNotice(
                feedbackText(CoreCommonR.string.mod_editor_saved_with_error, failure.lineSequence().first()), isError = true, scriptLine(failure)
            )
            mod.running -> ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_saved), isError = false)
            else -> ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_saved_off), isError = false)
        }
    }

    private fun run(action: suspend () -> Unit) {
        if (!mutableSaving.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                action()
            } finally {
                mutableSaving.value = false
            }
        }
    }

    private companion object {
        const val HEADER_LINE = 1
    }
}

/** 压缩过的脚本整个是一行，手机上既看不了也改不动，排版一次就要卡上好几秒 */
internal fun isEditable(source: String): Boolean =
    source.length <= MAX_EDITABLE_CHARS && source.lineSequence().all { it.length <= MAX_LINE_CHARS }

private const val MAX_EDITABLE_CHARS = 300_000
private const val MAX_LINE_CHARS = 4_000

private val scriptPosition = Regex("""mod\.js:(\d+)""")

/** 报错里第一个落在模组脚本里的行号，应用自己的脚本不算 */
internal fun scriptLine(failure: String): Int? = scriptPosition.find(failure)?.groupValues?.get(1)?.toIntOrNull()

/** 模板的标识人人相同，直接用会互相覆盖，新建时换成随时间变化的一个 */
internal fun newModSource(template: String, nowMillis: Long): String = template.lineSequence()
    .filterNot { it.startsWith(" * @homepage") }
    .joinToString("\n") { line ->
        when {
            line.startsWith(" * @id ") -> " * @id my.mod-${(nowMillis / 1000).toString(36)}"
            else -> line
        }
    }
