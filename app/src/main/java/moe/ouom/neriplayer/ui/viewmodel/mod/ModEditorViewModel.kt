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
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.project.ScriptMoves
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingChanges
import moe.ouom.neriplayer.mod.pack.WorkingCopy
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText

/**
 * 正在编辑的模组
 *
 * [modId] 为空表示正在写一个还没安装的模组，[draft] 是它的草稿存在哪里。编辑框里显示的是 [path]，[source] 是刚打开它时的内容，后来打的字在 [ModFileDesk.content] 里。
 * [load] 变了就全部重新放进编辑框，只换文件和保存以后都不变
 */
internal class ModEditorSession(
    val modId: String?, val name: String, val source: String, val load: Int, val guided: Boolean = false, val draft: String = checkNotNull(modId),
    val path: String = PackPaths.ENTRY
) {
    fun showing(path: String, source: String) = ModEditorSession(modId, name, source, load, guided, draft, path)
}

/** 写到一半还没安装的模组 */
internal class ModUnfinished(val draft: String, val name: String)

/** [at] 是出错的地方，不知道时为空 */
internal class ModEditorNotice(val text: UiText, val isError: Boolean, val at: ScriptPosition? = null) {
    val line: Int? get() = at?.line
}

/** 准备打开的一份内容。[restored] 表示里面有上次没保存的修改 */
private class ModOpening(
    val session: ModEditorSession, val content: WorkingCopy, val installed: WorkingCopy?, val restored: Boolean = false, val keepPlaces: Boolean = false
)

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

    /** 全部文件，和编辑框里正在写的是哪一个 */
    val files = ModFileDesk()
    val code = ModCodeDesk(viewModelScope, authoring::desk, manager::checkSyntax)
    val trial = ModTrialDesk(viewModelScope, trials) { PlayerManager.currentSongFlow.value }

    val chinese: Boolean get() = authoring.chinese

    suspend fun glyphs(): List<ModGlyph> = withContext(Dispatchers.IO) { authoring.glyphs() }

    suspend fun manual(): ApiManual = withContext(Dispatchers.IO) { authoring.manual() }

    /** 代码的字号，关掉编辑页再打开还是这么大 */
    var textSize = DEFAULT_TEXT_SP

    /** 编辑框里那份内容是第几版，加减文件以后要按它重新检查 */
    private var revision = -1

    /** 正在保存的那一份。等用户答应、安装期间又改了的字不在里面 */
    private var saved = files.content
    private var drafting: Job? = null

    @Volatile
    private var draftWarned = false

    /** 草稿的写入和删除排着队来，先开始的旧写入不会盖过后来的内容，也不会把删掉的草稿又写回来 */
    private val draftTurn = Mutex()
    private var watching: Job? = null
    private var loads = 0

    private val messageQueue = Channel<UiText>(Channel.BUFFERED)

    /** 编辑页还没打开时出的问题，用普通提示告诉用户 */
    val messages = messageQueue.receiveAsFlow()

    // ---------- 打开 ----------

    fun open(mod: InstalledMod) = begin {
        val installed = WorkingCopy.of(manager.code(mod.id))
        val draft = withContext(Dispatchers.IO) { drafts.open(mod.id) }?.let(installed::with)
            ?.takeIf { PackPaths.ENTRY in it.paths && !it.isSame(installed) }
        val content = draft ?: installed
        ModOpening(ModEditorSession(mod.id, mod.manifest.name, content.script, ++loads), content, installed, restored = draft != null)
    }

    /** 从新建引导进来，[code] 已经填好名字和权限 */
    fun create(name: String, code: ModPackage) = begin {
        val content = WorkingCopy.of(code)
        val draft = ModDrafts.newKey(System.currentTimeMillis())
        withContext(Dispatchers.IO) { drafts.write(draft, content.changesFrom(null)) }
        ModOpening(ModEditorSession(null, name, content.script, ++loads, guided = true, draft), content, installed = null)
    }

    fun resume(unfinished: ModUnfinished) = begin {
        val content = withContext(Dispatchers.IO) { drafts.open(unfinished.draft) }?.let(WorkingCopy::of)?.takeIf { PackPaths.ENTRY in it.paths }
            ?: throw IOException("the draft is gone")
        ModOpening(ModEditorSession(null, unfinished.name, content.script, ++loads, guided = true, unfinished.draft), content, installed = null)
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

    private fun begin(read: suspend () -> ModOpening) = run {
        try {
            val opening = withContext(Dispatchers.Default) { read() }
            val path = withContext(Dispatchers.Default) { firstEditable(opening.content, files.open.takeIf { opening.keepPlaces }) }
                ?: return@run messageQueue.send(feedbackText(CoreCommonR.string.mod_editor_unsuitable))
            start(opening, path)
        } catch (error: IOException) {
            messageQueue.send(modFailureText(error, CoreCommonR.string.mod_load_failed))
        }
    }

    private fun start(opening: ModOpening, path: String) {
        code.clear()
        if (!opening.keepPlaces) trial.clear()
        draftWarned = false
        val session = opening.session.showing(path, opening.content.text(path).orEmpty())
        files.start(opening.content, opening.installed, path, opening.keepPlaces)
        mutableSession.value = session
        mutableDirty.value = opening.restored
        mutableNotice.value =
            if (opening.restored) ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_draft_restored), isError = false) else null
        watch(session.modId)
    }

    // ---------- 修改 ----------

    /** 每次修改都会调用。补全和检查交给 [code]，草稿等停下来再写 */
    fun edited(revision: Int, text: String, caret: Int) {
        val isEdit = files.write(files.open, text)
        look(revision, caret)
        // 刚放进编辑框的内容也会走到这里，那不算修改
        if (isEdit) touched()
    }

    /** 没有显示着的那个文件改了，例如它引用的文件换了名字 */
    fun editedAside(path: String, text: String) {
        if (path !in files.content.paths || !files.write(path, text)) return
        touched()
        recheck()
    }

    /** 编辑框换到了另一个文件，或者用户主动要补全 */
    fun look(revision: Int, caret: Int, explicit: Boolean = false) {
        if (mutableSession.value == null) return
        this.revision = revision
        code.read(ModCodeSpot(revision, files.content, files.open, caret), explicit)
    }

    /** 换到另一个文件。大小和行长都合适的才能放进编辑框，见 [isEditable] */
    fun show(path: String) {
        val session = mutableSession.value ?: return
        val text = files.content.text(path)
        if (text == null || path == session.path) return
        files.enter(path)
        files.refresh()
        code.dismissSuggestions()
        mutableSession.value = session.showing(path, text)
    }

    /** 不经过编辑框的改动：加文件、换图片，或者改没有打开的文件 */
    fun put(changed: Map<String, WorkingFile>) = rearrange { changed.entries.fold(files.content) { copy, (path, file) -> copy.with(path, file) } }

    fun remove(path: String) {
        if (path == PackPaths.ENTRY) return
        val next = files.leave(path)
        if (path == files.open) show(next)
        rearrange { files.content.without(path) }
    }

    /** 改名和换文件夹。写着它的地方由 [rewrite] 去改，路径按改名以前的算，全部改完才真正搬走 */
    fun move(from: String, to: String, rewrite: (Map<String, List<ScriptEdit>>) -> Unit) {
        viewModelScope.launch {
            var before = files.content
            var edits = references(before, from, to)
            // 找的时候又打了字，位置就对不上了
            while (files.content !== before) {
                before = files.content
                edits = references(before, from, to)
            }
            rewrite(edits)
            files.move(from, to)
            mutableSession.value?.let { if (it.path == from) mutableSession.value = it.showing(to, files.content.text(to).orEmpty()) }
            touched()
            recheck()
        }
    }

    private suspend fun references(copy: WorkingCopy, from: String, to: String): Map<String, List<ScriptEdit>> =
        withContext(Dispatchers.Default) { ScriptMoves.edits(ScriptProject.of(copy), from, to) }

    /** 回到之前的一份内容，全部重新放进编辑框。撤销删除和 AI 的改动时用 */
    fun restore(content: WorkingCopy) {
        val session = mutableSession.value ?: return
        val path = files.open.takeIf { it in content.paths } ?: PackPaths.ENTRY
        files.replace(content)
        files.enter(path)
        mutableSession.value = ModEditorSession(session.modId, session.name, content.text(path).orEmpty(), ++loads, session.guided, session.draft, path)
        touched()
    }

    private fun rearrange(change: () -> WorkingCopy) {
        if (mutableSession.value == null) return
        files.replace(change())
        touched()
        recheck()
    }

    /** 编辑框里的字没有变，旁边的文件变了 */
    private fun recheck() = look(revision, caret = -1)

    private fun touched() {
        mutableDirty.value = true
        mutableNotice.value = null
        draftLater(mutableSession.value?.draft ?: return)
    }

    /**
     * 变成由几个文件组成的包，成功以后执行 [then]
     *
     * 包里的脚本是模块，规矩比单个脚本严。先请引擎看一遍，过不了就说明原因，什么都不改
     *
     * [added] 是接着就要写进来的文件，一起核对
     */
    fun becomePackage(added: Map<String, WorkingFile> = emptyMap(), then: () -> Unit) = run {
        val session = mutableSession.value ?: return@run
        val failure = manager.checkSyntax(files.content.asPackage().with(WorkingChanges(isPackage = true, added)))
        if (mutableSession.value !== session) return@run
        if (failure != null) {
            val reason = failure.lineSequence().first()
            mutableNotice.value = ModEditorNotice(feedbackText(CoreCommonR.string.mod_pack_convert_failed, reason), isError = true, ScriptPosition.find(failure))
            return@run
        }
        rearrange { files.content.asPackage() }
        then()
    }

    private fun draftLater(draft: String) {
        drafting?.cancel()
        drafting = viewModelScope.launch {
            delay(DRAFT_DELAY_MILLIS)
            writeDraft(draft, files.content, files.installed)
        }
    }

    private suspend fun writeDraft(draft: String, content: WorkingCopy, installed: WorkingCopy?) = draftTurn.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            try {
                drafts.write(draft, content.changesFrom(installed))
            } catch (error: IOException) {
                NPLogger.w("ModEditor", "draft could not be written", error)
                warnAboutDraft()
            }
        }
    }

    /** 每停一下就会写一次，提醒一次就够了 */
    private fun warnAboutDraft() {
        val text = feedbackText(CoreCommonR.string.mod_draft_failed)
        if (mutableSession.value == null) messageQueue.trySend(text)
        else if (!draftWarned) mutableNotice.value = ModEditorNotice(text, isError = true)
        draftWarned = true
    }

    private suspend fun deleteDraft(draft: String) = draftTurn.withLock {
        withContext(Dispatchers.IO + NonCancellable) { drafts.delete(draft) }
    }

    /** [keepDraft] 为 false 时放弃没保存的修改 */
    fun close(keepDraft: Boolean) {
        val draft = mutableSession.value?.draft ?: return
        val (content, installed) = files.content to files.installed
        val isKept = keepDraft && mutableDirty.value
        drafting?.cancel()
        watching?.cancel()
        code.clear()
        trial.clear()
        mutableSession.value = null
        mutableNotice.value = null
        mutableConsent.value = null
        mutableDirty.value = false
        files.clear()
        saved = files.content
        viewModelScope.launch {
            if (isKept) writeDraft(draft, content, installed)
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
            val installed = WorkingCopy.of(manager.code(modId))
            deleteDraft(modId)
            ModOpening(ModEditorSession(modId, session.name, installed.script, ++loads), installed, installed, keepPlaces = true)
        }
    }

    // ---------- 保存 ----------

    fun save() = run {
        val editing = mutableSession.value ?: return@run
        saved = files.content
        try {
            val preview = withContext(Dispatchers.Default) {
                val whole = saved.toPackage()
                if (editing.modId == null) manager.inspect(whole) else manager.inspectEdit(editing.modId, whole)
            }
            if (preview.needsConsent) mutableConsent.value = preview else write(preview, currentGrants(preview))
        } catch (error: ManifestException) {
            mutableNotice.value = ModEditorNotice(modManifestText(error), isError = true, placeOf(error))
        }
    }

    /** 清单写在入口开头。语言文件写坏时，说明里带着是哪一个 */
    private fun placeOf(error: ManifestException): ScriptPosition {
        val file = error.detail.substringBefore(": ").takeIf { error.problem == ManifestProblem.InvalidWords && it in files.content.paths }
        return ScriptPosition(file ?: PackPaths.ENTRY, HEADER_LINE)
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
        mutableSession.value = ModEditorSession(mod.id, mod.manifest.name, before.source, before.load, before.guided, path = before.path)
        files.rebase(saved)
        // 安装期间又改了几个字，那几个字仍然算没保存
        val unchanged = files.content.isSame(saved)
        mutableDirty.value = !unchanged
        if (unchanged) drafting?.cancel() else draftLater(mod.id)
        if (unchanged || before.draft != mod.id) deleteDraft(before.draft)
        watch(mod.id)
        mutableNotice.value = outcome(mod, seen)
    }

    private fun outcome(mod: InstalledMod, seen: Long): ModEditorNotice {
        val failure = manager.logs.of(mod.id).firstOrNull { it.sequence > seen && it.level == 'e' }?.message
        return when {
            failure != null -> ModEditorNotice(
                feedbackText(CoreCommonR.string.mod_editor_saved_with_error, failure.lineSequence().first()), isError = true, ScriptPosition.find(failure)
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
        val theirs = WorkingCopy.of(manager.code(modId))
        // 读文件的工夫可能又开始打字，或者关掉了这一页
        if (mutableSession.value?.draft != session.draft) return
        if (mutableDirty.value) {
            // 之后保存的仍然是自己这一份，草稿要改成和新装的比
            files.rebase(theirs)
            mutableNotice.value = ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_changed_elsewhere), isError = true)
            return
        }
        val path = withContext(Dispatchers.Default) { firstEditable(theirs, files.open) } ?: return
        start(ModOpening(ModEditorSession(modId, session.name, theirs.script, ++loads, session.guided), theirs, theirs, keepPlaces = true), path)
        mutableNotice.value = ModEditorNotice(feedbackText(CoreCommonR.string.mod_editor_reloaded), isError = false)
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

/** 压缩过的脚本整个是一行，手机上既看不了也改不动，排版一次就要卡上好几秒 */
internal fun isEditable(source: String): Boolean =
    source.length <= MAX_EDITABLE_CHARS && source.lineSequence().all { it.length <= MAX_LINE_CHARS }

/** 先打开哪一个：[wanted] 还在就是它，不然是入口。包里有压缩过的脚本时，换一个能改的。都不能改时为空 */
internal fun firstEditable(content: WorkingCopy, wanted: String? = null): String? {
    val scripts = content.paths.filter(PackPaths::isScript).sorted()
    return (listOfNotNull(wanted, PackPaths.ENTRY) + scripts).firstOrNull { path ->
        !ModCode.isBinary(path) && content.text(path)?.let(::isEditable) == true
    }
}

private const val MAX_EDITABLE_CHARS = 300_000
private const val MAX_LINE_CHARS = 4_000

private val NAME_TAG = Regex("""^\s*\*\s*@name\s+(.+)$""", RegexOption.MULTILINE)

/** 草稿不一定能通过检查，只把名字找出来，找不到就空着 */
internal fun nameOf(source: String): String = NAME_TAG.find(source)?.groupValues?.get(1)?.trim().orEmpty()
