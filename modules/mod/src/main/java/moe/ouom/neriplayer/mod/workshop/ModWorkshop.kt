package moe.ouom.neriplayer.mod.workshop

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.project.ScriptMoves
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.script.syntaxProblem
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.runtime.ModLogLine
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 交上来的时候手机上是什么样：装着的那份源码的摘要和给了哪些权限。没有装着时 [sha256] 为空 */
internal data class ModBase(val sha256: String?, val grants: Set<String>) {
    constructor(installed: InstalledMod?) : this(installed?.sha256, installed?.grants.orEmpty())
}

/** AI 工具交上来、还等用户点头的模组。装上之前手机上的情况要还和 [base] 一样，不然用户同意的就不是他看到的那个改动 */
class ModProposal internal constructor(val preview: ModInstallPreview, internal val base: ModBase) {
    val id: String get() = preview.manifest.id

    /** 用户拒绝时得到空，因为别的原因没装成时抛出 [WorkshopRefusal] */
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
    private val running: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var isOpen = true
    private val sequence = AtomicLong()
    private val mutableProposals = MutableStateFlow<List<ModProposal>>(emptyList())
    private val mutableActions = MutableStateFlow<List<WorkshopAction>>(emptyList())
    val proposals: StateFlow<List<ModProposal>> = mutableProposals.asStateFlow()

    /** 最近做过的事，新的在前面 */
    val actions: StateFlow<List<WorkshopAction>> = mutableActions.asStateFlow()

    fun shared(): List<InstalledMod> = manager.mods.value.filter(InstalledMod::assisted)

    /** 还有多少个装着但没有交给 AI 的模组。只说数量，不说是哪些 */
    fun hidden(): Int = manager.mods.value.count { !it.assisted && !it.bundled }

    suspend fun code(id: String): ModPackage = manager.code(open(id).id)

    suspend fun check(code: ModPackage): List<ScriptProblem> {
        val problems = withContext(Dispatchers.Default) { authoring.desk().review(ScriptProject.of(code)) }
        // 中文标点和写错的清单先改，语法检查只会把同一处再说一遍
        if (problems.any { it.kind == ScriptProblemKind.WidePunctuation }) return problems
        val failure = manager.checkSyntax(code) ?: return problems
        return listOf(syntaxProblem(failure)) + problems
    }

    suspend fun check(handed: HandedIn): List<ScriptProblem> = check(assemble(handed).code)

    /** 一处或几处一起改，全部对得上才会写进去 */
    suspend fun edit(id: String, changes: List<TextChange>): WorkshopWrite = change(id) { code ->
        changes.foldIndexed(code) { index, current, change ->
            change.apply(current, if (changes.size == 1) "old_text" else "old_text of edit ${index + 1}")
        }
    }

    /** 引用它的地方一起改 */
    suspend fun rename(id: String, from: String, to: String): WorkshopWrite = change(id) { code ->
        requireMovable(code, from)
        if (to in code.sizes) throw WorkshopRefusal("There is already a file $to. Delete it first or choose another name.")
        ScriptMoves.apply(code, from, to)
    }

    suspend fun delete(id: String, path: String): WorkshopWrite = change(id) { code ->
        requireMovable(code, path)
        code.without(path)
    }

    private suspend fun change(id: String, change: (ModPackage) -> ModPackage): WorkshopWrite {
        val current = code(id)
        return write(readable { change(current) }, id, current.sha256)
    }

    /** 换回上一次的源码。上一次之后加的权限不会留下，撤掉的权限要重新问用户 */
    suspend fun undo(id: String): WorkshopWrite {
        val current = open(id).sha256
        return write(manager.previousCode(id) ?: throw WorkshopRefusal("There is no earlier version of this mod."), id, current)
    }

    suspend fun write(handed: HandedIn): WorkshopWrite = assemble(handed).let { write(it.code, it.id, it.sha256) }

    /** [id] 和 [sha256] 是在哪一个模组的哪一份源码上改的，全新的没有 */
    private class Assembled(val code: ModPackage, val id: String? = null, val sha256: String? = null)

    /** 交上来的文件放到装着的那一份上，没有提到的文件留着不动。没有装着时交上来的就是全部 */
    private suspend fun assemble(handed: HandedIn): Assembled {
        val target = handed.id ?: handed.idInHeader?.takeIf { manager.find(it)?.assisted == true }
        if (target == null) return Assembled(readable { handed.alone() ?: throw WorkshopRefusal("A new mod needs ${PackPaths.ENTRY} with the header. To change a shared mod pass its id.") })
        val current = code(target)
        return Assembled(readable { handed.on(current) }, target, current.sha256)
    }

    /** 路径、种类和大小由包自己核对，这里只把原因说给对方听 */
    private fun readable(build: () -> ModPackage): ModPackage = try {
        build()
    } catch (error: ManifestException) {
        throw WorkshopRefusal("The files were not accepted: ${error.message}")
    }

    /** [sha256] 对应的源码已经不是装着的那份，或者标识变了，都不能写进去 */
    private suspend fun write(code: ModPackage, id: String?, sha256: String?): WorkshopWrite {
        val problems = check(code)
        // 明知跑不起来的不去打扰用户，直接让对方改好再交
        if (problems.any { it.kind.severity == ScriptProblemKind.Severity.Error }) return WorkshopWrite(WorkshopWrite.Status.Rejected, null, problems)
        val proposal = writing.withLock {
            val preview = preview(code)
            if (id != null && preview.manifest.id != id) throw WorkshopRefusal("An edit cannot change the @id. Call mod_write without id to make another mod.")
            if (preview.isUnchanged) return WorkshopWrite(WorkshopWrite.Status.Unchanged, preview.installed, problems)
            val base = ModBase(preview.installed).let { if (sha256 == null) it else it.copy(sha256 = sha256) }
            if (!preview.needsConsent) return install(preview, problems, base)
            propose(preview, base)
        }
        // 用户通常就在旁边，等一小会儿就不用 AI 反复来问
        val decided = withTimeoutOrNull(consentWaitMillis) { Decision(proposal.decision.await()) }
            ?: return WorkshopWrite(WorkshopWrite.Status.Waiting, preview(code).installed, problems)
        val mod = decided.mod ?: return WorkshopWrite(WorkshopWrite.Status.Declined, null, problems)
        return WorkshopWrite(WorkshopWrite.Status.Installed, mod, problems, manager.logs.of(mod.id))
    }

    private class Decision(val mod: InstalledMod?)

    private fun preview(code: ModPackage): ModInstallPreview = try {
        val manifest = ModManifestParser.parse(code.script)
        if (manifest.kind != ModKind.Neri) throw WorkshopRefusal("The file must start with a comment that contains \"@neri 1\". Call mod_guide first.")
        val installed = manager.find(manifest.id)
        when {
            installed == null -> manager.inspect(code)
            installed.assisted -> manager.inspectEdit(manifest.id, code)
            else -> throw WorkshopRefusal(
                "A mod with the id ${manifest.id} is installed and the user has not shared it with AI tools. " +
                    "Use another @id, or ask the user to share it on its page in NeriPlayer."
            )
        }
    } catch (error: ManifestException) {
        throw WorkshopRefusal("The header was not accepted: ${error.message}")
    }

    private suspend fun install(preview: ModInstallPreview, problems: List<ScriptProblem>, base: ModBase): WorkshopWrite {
        val seen = bench.lastLine(preview.manifest.id)
        currentCoroutineContext().ensureActive()
        // 已经开始写就写完，停在一半会留下没有启动过的模组。权限以写入那一刻手机上给了的为准，这里只说它想要哪些
        val mod = withContext(NonCancellable) {
            manager.install(preview, preview.manifest.requestedPermissions) { requireCurrent(it, base.sha256) }.also { trials.checkLooks(it) }
        }
        return WorkshopWrite(WorkshopWrite.Status.Installed, mod, problems, bench.newLines(mod.id, seen))
    }

    /** 写入前的最后一刻再看一次：检查语法和等用户点头的时候，用户可能关掉了开关、收回了它，或者自己改了代码 */
    private fun requireCurrent(installed: InstalledMod?, sha256: String?) {
        if (!isOpen) throw closed()
        if (installed?.assisted == false) throw WorkshopRefusal("The user no longer shares this mod with AI tools.")
        if (installed?.sha256 != sha256) throw WorkshopRefusal("The mod was changed in the meantime. Call mod_list, read its source again and repeat the edit.")
    }

    /** 同一个模组只留最新交上来的一份，前一份算作作废 */
    private fun propose(preview: ModInstallPreview, base: ModBase): ModProposal {
        mutableProposals.value.firstOrNull { it.preview.sha256 == preview.sha256 && it.base == base }?.let { return it }
        if (mutableProposals.value.count { it.id != preview.manifest.id } >= MAX_WAITING) throw WorkshopRefusal(
            "Too many mods are waiting for the user. Ask them to answer the requests on the phone first."
        )
        val proposal = ModProposal(preview, base)
        mutableProposals.update { waiting ->
            waiting.filter { it.id == proposal.id }.forEach { it.decision.completeExceptionally(WorkshopRefusal("A newer version of this mod was handed in, the user only sees that one.")) }
            waiting.filter { it.id != proposal.id } + proposal
        }
        return proposal
    }

    /** 只由界面调用。[grants] 是用户在确认页勾选的权限。已经作废的那份不会再装上，抛出 [WorkshopRefusal] */
    suspend fun approve(proposal: ModProposal, grants: Set<ModPermission>): InstalledMod {
        if (!remove(proposal)) throw WorkshopRefusal("The request was withdrawn.")
        val mod = try {
            manager.install(proposal.preview, grants, assisted = true) {
                requireCurrent(it, proposal.base.sha256)
                if (ModBase(it) != proposal.base) throw WorkshopRefusal("The permissions of the mod were changed in the meantime. Write it again.")
            }
        } catch (error: IOException) {
            val reason = error as? WorkshopRefusal ?: WorkshopRefusal("The user agreed, but the phone could not install it: ${error.message}. Call mod_list to see what is there now.")
            proposal.decision.completeExceptionally(reason)
            throw error
        }
        trials.checkLooks(mod)
        proposal.decision.complete(mod)
        return mod
    }

    /** 只由界面调用 */
    fun decline(proposal: ModProposal) {
        if (remove(proposal)) proposal.decision.complete(null)
    }

    /** 同意、作废和换成新的一份只有一个能成，返回是不是这一次拿走的 */
    private fun remove(proposal: ModProposal): Boolean = proposal in mutableProposals.getAndUpdate { waiting -> waiting.filter { it !== proposal } }

    /** 用户打开了开关 */
    fun reopen() {
        isOpen = true
    }

    /** 用户关掉了开关或停了服务：正在做的停下，没答复的作废。重新打开以后它们也不会接着做 */
    fun close() {
        isOpen = false
        running.forEach(Job::cancel)
        mutableProposals.value.forEach { if (remove(it)) it.decision.completeExceptionally(closed()) }
    }

    /** 工具都在这里面运行，[close] 才停得下来 */
    internal suspend fun <T> whileOpen(action: suspend () -> T): T = coroutineScope {
        val work = async(start = CoroutineStart.LAZY) { action() }
        running += work
        try {
            // 先登记再看开关，刚好同时关掉时至少有一边会发现
            if (!isOpen) work.cancel()
            work.await()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw closed()
        } finally {
            running -= work
        }
    }

    private fun closed() = WorkshopRefusal("The user has turned off mod development for AI tools.")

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

/** 交上来的文件，内容是 null 的要删掉。[id] 是要改的模组，不写时看清单里的标识。[single] 是只交了一个脚本，没有说它属于一个包 */
class HandedIn(val id: String?, private val files: Map<String, ByteArray?>, private val single: Boolean = false) {
    internal val idInHeader: String? by lazy { files[PackPaths.ENTRY]?.toString(Charsets.UTF_8)?.let(::idIn) }

    /** 没有入口时为空 */
    internal fun alone(): ModPackage? {
        val entry = files[PackPaths.ENTRY] ?: return null
        if (single) return ModPackage.ofScript(entry.toString(Charsets.UTF_8))
        return ModPackage.of(files.mapValues { (path, bytes) -> bytes ?: throw missing(path, files.keys - path) })
    }

    /** 先删再写，只换了大小写的名字才不会撞在一起 */
    internal fun on(code: ModPackage): ModPackage {
        val (gone, kept) = files.entries.partition { it.value == null }
        val left = gone.fold(code) { current, (path) -> requireMovable(current, path).let { current.without(path) } }
        return kept.fold(left) { current, (path, bytes) -> current.with(path, checkNotNull(bytes)) }
    }

    internal companion object {
        private val HEADER_ID = Regex("""@id\s+(\S+)""")

        fun idIn(script: String): String? = HEADER_ID.find(script)?.groupValues?.get(1)
    }
}

private fun requireMovable(code: ModPackage, path: String) {
    if (path == PackPaths.ENTRY) throw WorkshopRefusal("Every mod starts from ${PackPaths.ENTRY}, it cannot be renamed or deleted.")
    if (path !in code.sizes) throw missing(path, code.sizes.keys)
}

internal fun missing(path: String, present: Collection<String>) =
    WorkshopRefusal("There is no file $path in this mod. Its files: ${present.take(MAX_NAMED).joinToString()}${if (present.size > MAX_NAMED) ", …" else ""}")

private const val MAX_NAMED = 40

/** 把 [path] 里的一段换成另一段。[everywhere] 为 false 时必须只出现一次，免得改错地方 */
class TextChange(private val path: String, private val before: String, private val after: String, private val everywhere: Boolean) {
    internal fun apply(code: ModPackage, name: String): ModPackage {
        if (path !in code.sizes) throw missing(path, code.sizes.keys)
        if (ModCode.isBinary(path)) throw WorkshopRefusal("$path is not text and cannot be edited.")
        return code.with(path, apply(code.text(path).orEmpty(), name))
    }

    private fun apply(script: String, name: String): String {
        // Windows 上写的文件换行多一个字符，读出来交给对方时已经看不出来了
        val windows = "\r\n" in script && '\r' !in before
        val old = if (windows) before.replace("\n", "\r\n") else before
        val new = if (windows && '\r' !in after) after.replace("\n", "\r\n") else after
        if (old.isEmpty()) throw WorkshopRefusal("$name must not be empty.")
        val count = generateSequence(script.indexOf(old)) { script.indexOf(old, it + old.length) }.takeWhile { it >= 0 }.count()
        if (count == 0) throw WorkshopRefusal("$name was not found in $path. Read the file again and copy the text exactly.")
        if (count > 1 && !everywhere) throw WorkshopRefusal(
            "$name occurs $count times. Include more surrounding lines to make it unique, or set replace_all."
        )
        // 接连几处都是全部替换时，长度会成倍地涨，要在拼出来之前就拦下
        val length = script.length + count.toLong() * (new.length - old.length)
        if (length > ModManifestParser.MAX_SCRIPT_CHARS) throw WorkshopRefusal("The file would become too large.")
        return script.replace(old, new)
    }
}
