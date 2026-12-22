package moe.ouom.neriplayer.mod.workshop

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.scriptLine
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModLogLine
import moe.ouom.neriplayer.mod.store.InstalledMod

/** AI 工具交上来、还等用户点头的模组 */
class ModProposal internal constructor(val preview: ModInstallPreview) {
    val id: String get() = preview.manifest.id
    internal val decision = CompletableDeferred<InstalledMod?>()
}

/** 做过的一件事，给用户看。[id] 是递增的编号，[mod] 没有对应的模组时为空 */
class WorkshopAction(val id: Long, val time: Long, val tool: String, val mod: String, val failed: Boolean)

/** 不能照办，[message] 会原样告诉 AI，所以要写清楚接下来该怎么做 */
class WorkshopRefusal(message: String) : IOException(message)

/** 一次写入的结果。[mod] 为空表示没有装上 */
class WorkshopWrite internal constructor(
    val status: Status, val mod: InstalledMod?, val problems: List<ScriptProblem>, val logs: List<ModLogLine> = emptyList()
) {
    enum class Status { Installed, Unchanged, Rejected, Waiting, Declined }
}

/**
 * 连进来的 AI 工具能做的全部事情
 *
 * 只碰得到用户交给它的模组和它自己写的模组。新模组、新权限、新主机都要用户在手机上同意，
 * 这里没有替用户同意的办法；权限被关掉的，也不会因为改了代码就重新打开
 */
class ModWorkshop(
    private val manager: ModManager,
    private val authoring: ModAuthoring,
    private val trials: ModTrials,
    private val consentWaitMillis: Long = WAIT_MILLIS,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** 说明、例子和图标，不涉及任何装着的模组 */
    val library = WorkshopLibrary(authoring)
    val bench = WorkshopBench(manager, trials, WAIT_MILLIS, ::open)
    private val writing = Mutex()
    private val sequence = AtomicLong()
    private val mutableProposals = MutableStateFlow<List<ModProposal>>(emptyList())
    private val mutableActions = MutableStateFlow<List<WorkshopAction>>(emptyList())
    val proposals: StateFlow<List<ModProposal>> = mutableProposals.asStateFlow()

    /** 最近做过的事，新的在前面 */
    val actions: StateFlow<List<WorkshopAction>> = mutableActions.asStateFlow()

    fun shared(): List<InstalledMod> = manager.mods.value.filter(InstalledMod::assisted)

    /** 还有多少个装着但没有交给 AI 的模组。只说数量，不说是哪些 */
    fun hidden(): Int = manager.mods.value.count { !it.assisted && !it.bundled }

    suspend fun source(id: String): String = manager.source(open(id).id)

    suspend fun check(script: String): List<ScriptProblem> {
        val problems = withContext(Dispatchers.Default) {
            val desk = authoring.desk()
            desk.review(desk.glance(script)).problems
        }
        // 中文标点和写错的清单先改，语法检查只会把同一处再说一遍
        if (problems.any { it.kind == ScriptProblemKind.WidePunctuation }) return problems
        val failure = manager.checkSyntax(script) ?: return problems
        return listOf(ScriptProblem(ScriptProblemKind.Syntax, failure.lineSequence().first(), scriptLine(failure) ?: 1)) + problems
    }

    /** 一处或几处一起改，全部对得上才会写进去 */
    suspend fun edit(id: String, changes: List<TextChange>): WorkshopWrite = write(changes.foldIndexed(source(id)) { index, script, change ->
        change.apply(script, if (changes.size == 1) "old_text" else "old_text of edit ${index + 1}")
    })

    /** 换回上一次的源码。上一次之后加的权限不会留下，撤掉的权限要重新问用户 */
    suspend fun undo(id: String): WorkshopWrite =
        write(manager.previousSource(open(id).id) ?: throw WorkshopRefusal("There is no earlier version of this mod."))

    suspend fun write(script: String): WorkshopWrite {
        val problems = check(script)
        // 明知跑不起来的不去打扰用户，直接让对方改好再交
        if (problems.any { it.kind.severity == ScriptProblemKind.Severity.Error }) return WorkshopWrite(WorkshopWrite.Status.Rejected, null, problems)
        val proposal = writing.withLock {
            val preview = preview(script)
            if (preview.isUnchanged) return WorkshopWrite(WorkshopWrite.Status.Unchanged, preview.installed, problems)
            if (!preview.needsConsent) return install(preview, problems)
            propose(preview)
        }
        // 用户通常就在旁边，等一小会儿就不用 AI 反复来问
        val decided = withTimeoutOrNull(consentWaitMillis) { Decision(proposal.decision.await()) }
            ?: return WorkshopWrite(WorkshopWrite.Status.Waiting, preview(script).installed, problems)
        val mod = decided.mod ?: return WorkshopWrite(WorkshopWrite.Status.Declined, null, problems)
        return WorkshopWrite(WorkshopWrite.Status.Installed, mod, problems, manager.logs.of(mod.id))
    }

    private class Decision(val mod: InstalledMod?)

    private fun preview(script: String): ModInstallPreview = try {
        val manifest = ModManifestParser.parse(script)
        if (manifest.kind != ModKind.Neri) throw WorkshopRefusal("The file must start with a comment that contains \"@neri 1\". Call mod_guide first.")
        val installed = manager.find(manifest.id)
        when {
            installed == null -> manager.inspect(script)
            installed.assisted -> manager.inspectEdit(manifest.id, script)
            else -> throw WorkshopRefusal(
                "A mod with the id ${manifest.id} is installed and the user has not shared it with AI tools. " +
                    "Use another @id, or ask the user to share it on its page in NeriPlayer."
            )
        }
    } catch (error: ManifestException) {
        throw WorkshopRefusal("The header was not accepted: ${error.message}")
    }

    private suspend fun install(preview: ModInstallPreview, problems: List<ScriptProblem>): WorkshopWrite {
        val seen = bench.lastLine(preview.manifest.id)
        val installed = checkNotNull(preview.installed)
        val mod = manager.install(preview, preview.manifest.requestedPermissions.filterTo(HashSet(), installed::isGranted))
        trials.checkLooks(mod)
        return WorkshopWrite(WorkshopWrite.Status.Installed, mod, problems, bench.newLines(mod.id, seen))
    }

    /** 同一个模组只留最新交上来的一份，前一份算作作废 */
    private fun propose(preview: ModInstallPreview): ModProposal {
        mutableProposals.value.firstOrNull { it.preview.sha256 == preview.sha256 }?.let { return it }
        if (mutableProposals.value.count { it.id != preview.manifest.id } >= MAX_WAITING) throw WorkshopRefusal(
            "Too many mods are waiting for the user. Ask them to answer the requests on the phone first."
        )
        val proposal = ModProposal(preview)
        mutableProposals.update { waiting ->
            waiting.filter { it.id == proposal.id }.forEach { it.decision.complete(null) }
            waiting.filter { it.id != proposal.id } + proposal
        }
        return proposal
    }

    /** 只由界面调用。[grants] 是用户在确认页勾选的权限 */
    suspend fun approve(proposal: ModProposal, grants: Set<ModPermission>): InstalledMod {
        remove(proposal)
        val mod = try {
            manager.install(proposal.preview, grants, assisted = true).also { trials.checkLooks(it) }
        } catch (error: IOException) {
            proposal.decision.complete(null)
            throw error
        }
        proposal.decision.complete(mod)
        return mod
    }

    /** 只由界面调用 */
    fun decline(proposal: ModProposal) {
        remove(proposal)
        proposal.decision.complete(null)
    }

    private fun remove(proposal: ModProposal) = mutableProposals.update { waiting -> waiting.filter { it !== proposal } }

    /** 用户关掉了开关或停了服务，没答复的都作废 */
    fun close() = mutableProposals.value.forEach(::decline)

    private fun open(id: String): InstalledMod = manager.find(id)?.takeIf(InstalledMod::assisted) ?: throw WorkshopRefusal(
        "No mod \"$id\" is shared with AI tools. Call mod_list to see the ones that are. " +
            "The user can share one on its page in NeriPlayer."
    )

    internal fun record(tool: String, id: String, failed: Boolean) {
        val name = manager.find(id)?.manifest?.name ?: mutableProposals.value.firstOrNull { it.id == id }?.preview?.manifest?.name ?: id
        val action = WorkshopAction(sequence.incrementAndGet(), now(), tool, name, failed)
        mutableActions.update { (listOf(action) + it).take(MAX_ACTIONS) }
    }

    private companion object {
        /** 连接最多保持 30 秒，要留出安装和回复的时间 */
        const val WAIT_MILLIS = 20_000L
        const val MAX_WAITING = 5
        const val MAX_ACTIONS = 50
    }
}

/** 把源码里的一段换成另一段。[everywhere] 为 false 时必须只出现一次，免得改错地方 */
class TextChange(private val old: String, private val new: String, private val everywhere: Boolean) {
    internal fun apply(script: String, name: String): String {
        val count = if (old.isEmpty()) throw WorkshopRefusal("$name must not be empty.") else script.split(old).size - 1
        if (count == 0) throw WorkshopRefusal("$name was not found in the current source. Read the mod again and copy the text exactly.")
        if (count > 1 && !everywhere) throw WorkshopRefusal(
            "$name occurs $count times. Include more surrounding lines to make it unique, or set replace_all."
        )
        return script.replace(old, new)
    }
}
