package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.scriptLine
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText

/**
 * 正在编辑的一份源码
 *
 * [modId] 为空表示正在写一个还没安装的模组，[draft] 是它的草稿存在哪里。[load] 变了才需要把 [source] 重新放进编辑框，保存以后不变
 */
internal class ModEditorSession(
    val modId: String?, val name: String, val source: String, val load: Int, val guided: Boolean = false, val draft: String = checkNotNull(modId)
)

/** 写到一半还没安装的模组 */
internal class ModUnfinished(val draft: String, val name: String)

/** [line] 从 1 开始，脚本里没有位置信息时为空 */
internal class ModEditorNotice(val text: UiText, val isError: Boolean, val line: Int? = null)

/** 在应用里写模组。保存就是重新安装一次，权限核对与从文件安装完全一样 */
internal class ModEditorViewModel(
    private val manager: ModManager = AppContainer.mods.manager,
    private val authoring: ModAuthoring = AppContainer.mods.authoring,
    private val drafts: ModDrafts = AppContainer.mods.drafts,
    private val trials: ModTrials = AppContainer.mods.trials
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

    private val mutableUnfinished = MutableStateFlow<List<ModUnfinished>>(emptyList())

    /** 写到一半还没安装的模组，最近改过的在前面 */
    val unfinished = mutableUnfinished.asStateFlow()

    val code = ModCodeDesk(viewModelScope, authoring::desk, manager::checkSyntax)
    val trial = ModTrialDesk(viewModelScope, trials) { PlayerManager.currentSongFlow.value }

    val chinese: Boolean get() = authoring.chinese

    suspend fun glyphs(): List<ModGlyph> = withContext(Dispatchers.IO) { authoring.glyphs() }

    suspend fun manual(): ApiManual = withContext(Dispatchers.IO) { authoring.manual() }

    /** 代码的字号，关掉编辑页再打开还是这么大 */
    var textSize = DEFAULT_TEXT_SP

    /** 界面重建时从这里取回内容和位置 */
    var kept: ModKeptCode? = null

    /** 编辑框里的最新内容，写草稿时用 */
    private var latest = ""
    private var drafting: Job? = null

    /** 草稿的写入和删除排着队来，先开始的旧写入不会盖过后来的内容，也不会把删掉的草稿又写回来 */
    private val draftTurn = Mutex()
    private var watching: Job? = null
    private var loads = 0

    private val messageQueue = Channel<UiText>(Channel.BUFFERED)

    /** 编辑页还没打开时出的问题，用普通提示告诉用户 */
    val messages = messageQueue.receiveAsFlow()

    // ---------- 打开 ----------

    fun open(mod: InstalledMod) = begin {
        val saved = manager.source(mod.id)
        val draft = withContext(Dispatchers.IO) { drafts.read(mod.id) }?.takeIf { it != saved }
        ModEditorSession(mod.id, mod.manifest.name, draft ?: saved, ++loads) to (draft != null)
    }

    /** 从新建引导进来，[code] 已经填好名字和权限 */
    fun create(name: String, code: ModPackage) = begin {
        val source = code.script
        val draft = ModDrafts.newKey(System.currentTimeMillis())
        withContext(Dispatchers.IO) { drafts.write(draft, source) }
        ModEditorSession(null, name, source, ++loads, guided = true, draft) to false
    }

    fun resume(unfinished: ModUnfinished) = begin {
        val source = withContext(Dispatchers.IO) { drafts.read(unfinished.draft) } ?: throw IOException("the draft is gone")
        ModEditorSession(null, unfinished.name, source, ++loads, guided = true, unfinished.draft) to false
    }

    fun deleteUnfinished(unfinished: ModUnfinished) {
        viewModelScope.launch {
            deleteDraft(unfinished.draft)
            refreshUnfinished()
        }
    }

    fun refreshUnfinished() {
        viewModelScope.launch {
            mutableUnfinished.value = withContext(Dispatchers.IO) { drafts.unfinished().map { ModUnfinished(it.key, nameOf(it.source)) } }
        }
    }

    private fun begin(read: suspend () -> Pair<ModEditorSession, Boolean>) = run {
        try {
            val (session, restored) = read()
            if (!isEditable(session.source)) return@run messageQueue.send(feedbackText(CoreCommonR.string.mod_editor_unsuitable))
            start(session, restored)
        } catch (error: IOException) {
            messageQueue.send(modFailureText(error, CoreCommonR.string.mod_load_failed))
        }
    }

    private fun start(session: ModEditorSession, restored: Boolean) {
        code.clear()
        trial.clear()
        kept = null
        latest = session.source
        mutableSession.value = session
        mutableDirty.value = restored
        mutableNotice.value = if (restored) ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_draft_restored), isError = false) else null
        watch(session.modId)
    }

    // ---------- 修改 ----------

    /** 每次修改都会调用。补全和检查交给 [code]，草稿等停下来再写 */
    fun edited(revision: Int, text: String, caret: Int) {
        code.read(revision, text, caret)
        // 刚放进编辑框的内容也会走到这里，那不算修改
        if (text == latest) return
        latest = text
        mutableDirty.value = true
        mutableNotice.value = null
        draftLater(mutableSession.value?.draft ?: return, text)
    }

    private fun draftLater(draft: String, text: String) {
        drafting?.cancel()
        drafting = viewModelScope.launch {
            delay(DRAFT_DELAY_MILLIS)
            writeDraft(draft, text)
        }
    }

    private suspend fun writeDraft(draft: String, text: String) = draftTurn.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            try {
                drafts.write(draft, text)
            } catch (error: IOException) {
                NPLogger.w("ModEditor", "draft could not be written", error)
            }
        }
    }

    private suspend fun deleteDraft(draft: String) = draftTurn.withLock {
        withContext(Dispatchers.IO + NonCancellable) { drafts.delete(draft) }
    }

    /** [keepDraft] 为 false 时放弃没保存的修改 */
    fun close(keepDraft: Boolean) {
        val draft = mutableSession.value?.draft ?: return
        val text = latest.takeIf { keepDraft && mutableDirty.value }
        drafting?.cancel()
        watching?.cancel()
        code.clear()
        trial.clear()
        kept = null
        mutableSession.value = null
        mutableNotice.value = null
        mutableConsent.value = null
        mutableDirty.value = false
        viewModelScope.launch {
            if (text != null) writeDraft(draft, text)
            else if (!keepDraft) deleteDraft(draft)
            refreshUnfinished()
        }
    }

    /** 放弃修改，但留在编辑页里 */
    fun revert() {
        val session = mutableSession.value ?: return
        val modId = session.modId ?: return
        begin {
            drafting?.cancel()
            val source = manager.source(modId)
            deleteDraft(modId)
            ModEditorSession(modId, session.name, source, ++loads) to false
        }
    }

    // ---------- 保存 ----------

    fun save(source: String) = run {
        val editing = mutableSession.value ?: return@run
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
        val before = mutableSession.value ?: return
        val seen = manager.logs.of(preview.manifest.id).lastOrNull()?.sequence ?: 0L
        val mod = try {
            manager.install(preview, grants).also { trials.checkLooks(it) }
        } catch (error: IOException) {
            mutableNotice.value = ModEditorNotice(modFailureText(error, CoreCommonR.string.mod_load_failed), isError = true)
            return
        }
        // 先换成装好的这一个再收拾旧草稿，收拾的时候打的字才会记在它名下
        mutableSession.value = ModEditorSession(mod.id, mod.manifest.name, preview.script, before.load, before.guided)
        // 安装期间又改了几个字，那几个字仍然算没保存
        val unchanged = latest == preview.script
        mutableDirty.value = !unchanged
        if (unchanged) drafting?.cancel() else draftLater(mod.id, latest)
        if (unchanged || before.draft != mod.id) deleteDraft(before.draft)
        watch(mod.id)
        mutableNotice.value = outcome(mod, seen)
    }

    private fun outcome(mod: InstalledMod, seen: Long): ModEditorNotice {
        val failure = manager.logs.of(mod.id).firstOrNull { it.sequence > seen && it.level == 'e' }?.message
        return when {
            failure != null -> ModEditorNotice(
                feedbackText(CoreCommonR.string.mod_editor_saved_with_error, failure.lineSequence().first()), isError = true, scriptLine(failure)
            )
            mod.running -> ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_saved), isError = false)
            else -> ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_saved_off), isError = false)
        }
    }

    // ---------- 别处的修改 ----------

    /** 电脑上的 AI 工具也能改同一个模组。没有自己的修改就跟着更新，有的话只提醒一句 */
    private fun watch(modId: String?) {
        watching?.cancel()
        if (modId == null) return
        val known = manager.find(modId)?.sha256
        watching = viewModelScope.launch {
            manager.mods.map { mods -> mods.firstOrNull { it.id == modId }?.sha256 }.distinctUntilChanged().collect { current ->
                if (current != null && current != known && !mutableSaving.value) changedElsewhere(modId)
            }
        }
    }

    private suspend fun changedElsewhere(modId: String) {
        val session = mutableSession.value ?: return
        if (mutableDirty.value) {
            mutableNotice.value = ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_changed_elsewhere), isError = true)
            return
        }
        val source = manager.source(modId)
        // 读文件的工夫可能又开始打字，或者关掉了这一页
        if (mutableDirty.value || mutableSession.value !== session) return
        latest = source
        mutableSession.value = ModEditorSession(modId, session.name, source, ++loads, session.guided)
        mutableNotice.value = ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_reloaded), isError = false)
        // 自己再启动一次监听，不能在这里直接等待，否则会取消正在执行的这一段
        viewModelScope.launch { watch(modId) }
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
        const val DRAFT_DELAY_MILLIS = 800L
        const val DEFAULT_TEXT_SP = 13f
    }
}

/** 界面重建前的内容和位置 */
internal class ModKeptCode(val source: String, val caret: Int, val scroll: Int)

/** 压缩过的脚本整个是一行，手机上既看不了也改不动，排版一次就要卡上好几秒 */
internal fun isEditable(source: String): Boolean =
    source.length <= MAX_EDITABLE_CHARS && source.lineSequence().all { it.length <= MAX_LINE_CHARS }

private const val MAX_EDITABLE_CHARS = 300_000
private const val MAX_LINE_CHARS = 4_000

private val NAME_TAG = Regex("""^\s*\*\s*@name\s+(.+)$""", RegexOption.MULTILINE)

/** 草稿不一定能通过检查，只把名字找出来，找不到就空着 */
internal fun nameOf(source: String): String = NAME_TAG.find(source)?.groupValues?.get(1)?.trim().orEmpty()
