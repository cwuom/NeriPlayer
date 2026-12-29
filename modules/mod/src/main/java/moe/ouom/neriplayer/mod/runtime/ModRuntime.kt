package moe.ouom.neriplayer.mod.runtime

import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.broker.MAX_REQUESTS_PER_HOST
import moe.ouom.neriplayer.mod.broker.ModBroker
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModRefusedException
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.networkCodeOf
import moe.ouom.neriplayer.mod.broker.data.ModRehearsal
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateOutbox
import moe.ouom.neriplayer.mod.sandbox.Sandbox
import moe.ouom.neriplayer.mod.sandbox.SandboxConnector
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceCause
import moe.ouom.neriplayer.mod.trace.TraceTrial

/** 模组代码自身报告的失败，[message] 来自脚本，只能当普通文本展示 */
class ModCallException(
    message: String,
    /** 脚本里 error.code 的值。应用自己给出的那几种由界面换成用户看得懂的话 */
    val code: String? = null,
    /** 出错的是哪个文件的第几行，从 1 开始 */
    val at: ScriptPosition? = null
) : IOException(message) {
    /** 写进日志时跟在说明后面，编辑器认得这种写法 */
    internal val place: String get() = at?.let { "\n    at $it" }.orEmpty()

    /** 缺的是哪项权限 */
    val missing: ModPermission? get() = after(DENIED)?.let(ModPermission::find)

    /** 哪个内置平台还没有登录 */
    val signedOut: String? get() = after(SIGNED_OUT)

    private fun after(prefix: String): String? = code?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)

    companion object {
        internal const val DENIED = "denied:"
        internal const val SIGNED_OUT = "signed-out:"

        // 下面几个和 neri.js 里的一致
        const val EXPIRED = "account-expired"
        const val RENEWED = "account-renewed"
        const val DECLINED = "declined"

        /** 没有连上对方的服务器，过一会儿可能就好了 */
        const val NETWORK = "network"

        /** 对方太久没有回答。再试很可能还是要等这么久 */
        const val TIMEOUT = "timeout"

        /** 模组没有写明原因时的说明，写了的话照它写的显示 */
        const val EXPIRED_MESSAGE = "the sign-in has expired, please sign in again"
    }
}

/** 模组没有在运行：被关掉、卸载了，或者隔离进程没了 */
class ModStoppedException(message: String = "mod is not running") : IOException(message)

/** 模组没有按时回答 */
class ModTimeoutException(message: String) : InterruptedIOException(message)

internal interface ModRuntimeEvents {
    /** 模组声明的接入点，启动完成或运行中变化时触发 */
    fun onContributions(modId: String, declared: JsonElement)
    fun onUpdateNotice(modId: String, notice: JsonElement)
    fun onLog(modId: String, level: Char, message: String)
    fun onFault(modId: String, failure: ScriptFailure, message: String)
}

/**
 * 管理隔离进程里的脚本会话
 *
 * 会话按需启动、闲置后关闭；没有任何会话时连隔离进程也一起释放。
 * 没装模组或者模组没被用到时，这里不持有线程、连接和定时任务
 */
internal class ModRuntime(
    private val scope: CoroutineScope,
    private val connector: SandboxConnector,
    private val broker: ModBroker,
    private val events: ModRuntimeEvents,
    private val traces: ModTraces,
    private val loadBoot: suspend (modId: String) -> IsolateBoot,
    private val idleMillis: (modId: String) -> Long,
    /** 试运行时要不要和平时分开。只有真的试运行过才会问 */
    private val readsHistory: (modId: String) -> Boolean,
    private val now: () -> Long
) {
    private val sessions = ConcurrentHashMap<String, Session>()
    private val lifecycle = Mutex()

    /** 检查都用同一个沙箱，后一次会顶掉前一次，所以排队 */
    private val checking = Mutex()
    private var sandbox: Sandbox? = null
    private var reaper: Job? = null

    @Volatile
    private var checkedAt = Long.MIN_VALUE

    /** 检查 [boot] 里代码的语法，返回错误说明，没有错误或者没查成时为空。写代码时会反复调用，沙箱留一会儿再关 */
    suspend fun check(boot: IsolateBoot): String? = checking.withLock {
        val answer = CompletableDeferred<String?>()
        val inbox = object : IsolateOutbox {
            override fun message(method: String, payload: String?) {
                answer.complete(null)
            }

            override fun fault(failure: ScriptFailure, message: String) {
                answer.complete(message)
            }
        }
        var owner: Sandbox? = null
        try {
            lifecycle.withLock {
                checkedAt = now()
                val target = connected()
                owner = target
                // 即使启动中途断开，也要让空闲连接按时回收
                watchIdle()
                target.start(CHECK_ID, boot, inbox)
            }
            withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) { answer.await() }
        } finally {
            // 只保温连接，下一次检查会复用标识，取消时也要在放锁前停掉原沙箱里的实例
            withContext(NonCancellable) {
                runCatching { owner?.stop(CHECK_ID) }
                    .onFailure { NPLogger.w(TAG, "could not stop syntax check", it) }
            }
        }
    }

    /**
     * [caller] 是正等着结果的人，没有人等时为空，这次调用引出的请求就不会弹出询问。
     * [ownRequests] 为 true 时，等不到结果就把这次调用发出的请求一起停掉
     */
    suspend fun invoke(
        modId: String, name: String, value: JsonElement, timeoutMillis: Long, caller: ModCaller? = null, ownRequests: Boolean = false
    ): JsonElement {
        val cause = TraceCause(name, trial = currentCoroutineContext()[TraceTrial] != null)
        return traces.call(modId, cause, value) {
            withTimeoutOrNull(timeoutMillis) { ready(modId).invoke(name, value, Call(cause, caller), ownRequests) }
                ?: throw ModTimeoutException("no answer within ${timeoutMillis / 1000} s")
        }
    }

    suspend fun emit(modId: String, name: String, value: JsonElement) {
        ready(modId).emit(name, value)
        traces.event(modId, name, value)
    }

    /** 只通知已经在运行的会话；没在运行的下次启动时自然会读到新值 */
    fun emitIfRunning(modId: String, name: String, value: JsonElement) {
        sessions[modId]?.takeIf { it.started.isCompleted }?.emit(name, value) ?: return
        traces.event(modId, name, value)
    }

    suspend fun start(modId: String) {
        ready(modId)
    }

    suspend fun stop(modId: String, reason: String) = lifecycle.withLock {
        sessions[modId]?.let { retire(it, reason) }
        releaseIfUnused()
    }

    /**
     * 停掉旧代码并完成 [change]，期间没有人能再启动这个模组，新的授权不会落到旧代码手里
     *
     * [check] 不同意时抛出，这时旧代码还在运行，正在等它回答的人不受影响
     */
    suspend fun <T> replace(modId: String, check: () -> Unit, change: suspend () -> T): T = lifecycle.withLock {
        check()
        sessions[modId]?.let { retire(it, "updating") }
        change()
    }

    /** 权限被收回时，已经发出去的请求也要停下 */
    fun cancelRequests(modId: String) {
        sessions[modId]?.cancelRequests()
    }

    // 不用 toSet：它先看数量再取，唯一的一个正好在这中间关掉时会抛出异常
    val activeModIds: Set<String> get() = HashSet(sessions.keys)

    private suspend fun ready(modId: String): Session {
        val trial = currentCoroutineContext()[ModRehearsal] != null
        val session = sessions[modId]?.takeIf { it.suits(trial) } ?: sessionFor(modId, trial)
        session.touch()
        withTimeoutOrNull(START_TIMEOUT_MILLIS) { session.started.await() }
            ?: throw ModTimeoutException("mod did not finish starting")
        return session
    }

    /**
     * 能读收听记录的模组，试运行和平时各用各的会话：平时读到的留在脚本的变量里，试运行会把它交给 AI；
     * 试运行里定好时间以后才做的事，也不能等到平时去读真的。脚本怎么说都不算，只看是谁启动的这一次
     */
    private suspend fun sessionFor(modId: String, trial: Boolean): Session {
        if (trial) withTimeoutOrNull(TRIAL_WAIT_MILLIS) {
            while (sessions[modId]?.let { it.suits(true) || it.isQuiet } == false) delay(TRIAL_POLL_MILLIS)
        }
        return lifecycle.withLock {
            val current = sessions[modId] ?: return@withLock launchSession(modId, trial)
            if (current.suits(trial)) return@withLock current
            // 收到通知以后自己在做的事也算，不能为了试运行把它停掉
            if (trial && !current.isQuiet) throw IOException("the mod is in use right now, try again when it is done")
            // 试运行到一半时来了别的事，只能跟着用编出来的记录
            if (current.isBusy) return@withLock current
            retire(current, "a trial run starts over")
            launchSession(modId, trial, resume = trial)
        }
    }

    private suspend fun launchSession(modId: String, trial: Boolean, resume: Boolean = false): Session {
        val boot = loadBoot(modId)
        val connected = connected()
        val session = Session(modId, connected, trial && readsHistory(modId), resume)
        sessions[modId] = session
        // 没交过去也要让空闲连接按时回收
        watchIdle()
        try {
            connected.start(modId, boot, session)
        } catch (error: Exception) {
            // 对面不知道有它，永远不会说自己启动好了。留着的话，以后每次调用都要白等到超时
            throw IOException("mod could not be started: ${error.message}", error).also { retire(session, it) }
        }
        return session
    }

    private suspend fun connected(): Sandbox {
        sandbox?.let { return it }
        var opened: Sandbox? = null
        return connector.connect { running -> onSandboxDied(running) { opened } }.also {
            opened = it
            sandbox = it
        }
    }

    private fun watchIdle() {
        if (reaper?.isActive != true) reaper = scope.launch { reapIdleSessions() }
    }

    private suspend fun reapIdleSessions() {
        while (true) {
            delay(REAP_INTERVAL_MILLIS)
            val finished = lifecycle.withLock {
                val current = now()
                sessions.values.filter { it.isIdle(current, idleMillis(it.modId)) }
                    .forEach { retire(it, "idle") }
                sessions.values.filter { it.isLeft(current) }.forEach { leaveTrial(it) }
                releaseIfUnused()
                sandbox == null
            }
            if (finished) return
        }
    }

    /** 试完了就换回平时的那一次，不然它自己定时更新的内容会一直是编出来的 */
    private suspend fun leaveTrial(session: Session) {
        retire(session, "the trial run is over")
        if (session.resume) try {
            launchSession(session.modId, trial = false)
        } catch (error: IOException) {
            events.onLog(session.modId, 'e', "could not start again after a trial run: ${error.message}")
        }
    }

    private fun retire(session: Session, reason: String) = retire(session, ModStoppedException("mod was stopped: $reason"))

    private fun retire(session: Session, cause: IOException) {
        if (!sessions.remove(session.modId, session)) return
        session.close(cause)
        session.sandbox.stop(session.modId)
    }

    /** 出错的会话已经摘掉。期间同一个模组可能又启动了新会话，那时旧的已被沙箱顶替，不能再按标识去停 */
    private suspend fun discard(session: Session) = lifecycle.withLock {
        if (!sessions.containsKey(session.modId)) session.sandbox.stop(session.modId)
        releaseIfUnused()
    }

    private fun releaseIfUnused() {
        if (sessions.isNotEmpty() || now() - CHECK_KEEP_MILLIS < checkedAt) return
        sandbox?.close()
        sandbox = null
    }

    /** [died] 是没了的那一个，要拿到锁以后再看：连上的那一刻就断开时，它还没有记下来 */
    private fun onSandboxDied(running: Set<String>, died: () -> Sandbox?) {
        scope.launch {
            lifecycle.withLock {
                // 等锁的时候它可能已经没人用、换成新的了，新的进程和里面的会话都和这次无关
                if (died() !== sandbox) return@withLock
                // 只记正在执行代码的，闲着的和在等应用回话的不会让它出事。几个同时在运行时说不清是谁，这次就都不记
                val culprit = running.singleOrNull()?.takeIf(sessions::containsKey)
                val ended = ArrayList(sessions.values)
                sessions.clear()
                sandbox?.close()
                sandbox = null
                // 摘干净再说：知道以后马上又调用它的，用的就已经是新的进程
                culprit?.let { events.onFault(it, ScriptFailure.Crashed, "the script process crashed while this mod was running") }
                // 最后才告诉正在等的人，他们一收到就会接着叫：不能又碰到已经关掉的，也不能抢在停用之前把它再启动起来
                ended.forEach(Session::lose)
            }
        }
    }

    /** [trial] 是为试运行启动的，它提出的请求都算试运行。[resume] 表示试完以后要换回平时的 */
    private inner class Session(val modId: String, val sandbox: Sandbox, val trial: Boolean, val resume: Boolean) : IsolateOutbox {
        val started = CompletableDeferred<Unit>()
        private val calls = ConcurrentHashMap<Int, Call>()
        private val requests = ConcurrentHashMap<Long, Request>()

        /** 最近的试运行。它们定时以后才做的事也要记成试运行，不能混进平时的里面 */
        private val tried = Collections.synchronizedMap(object : LinkedHashMap<Int, TraceCause>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, TraceCause>?) = size > MAX_TRIED
        })
        private val nextCall = AtomicInteger(1)
        private val lastUsed = AtomicLong(now())

        @Volatile
        private var lastCall = now()

        /** 整个进程因为它卡住才没的，那时说的原因 */
        @Volatile
        private var stuck: String? = null

        /** 关掉以后同一个模组可能马上又启动了，晚到的内容不能送进新的那一个 */
        private val gate = Any()
        private var closed = false

        /** 有人在等它 */
        val isBusy: Boolean get() = !started.isCompleted || calls.isNotEmpty()

        /** 收到通知以后做的事没有人等，但也还没做完 */
        val isQuiet: Boolean get() = !isBusy && requests.isEmpty()

        fun suits(trial: Boolean): Boolean = this.trial == trial || !readsHistory(modId)

        /** 试运行过了一会儿。它自己定时做的事不算，不然就一直换不回来 */
        fun isLeft(current: Long): Boolean = trial && !isBusy && current - lastCall >= TRIAL_KEEP_MILLIS

        fun touch() = lastUsed.set(now())

        fun isIdle(current: Long, limit: Long): Boolean =
            calls.isEmpty() && requests.isEmpty() && current - lastUsed.get() >= limit

        fun seal() = synchronized(gate) { closed = true }

        private fun deliver(type: String, payload: JsonObject): Boolean = synchronized(gate) {
            if (!closed) sandbox.deliver(modId, type, payload.toString())
            !closed
        }

        fun close(cause: IOException) {
            seal()
            started.completeExceptionally(cause)
            calls.values.forEach { it.answer.completeExceptionally(cause) }
            calls.clear()
            cancelRequests()
            traces.sessionEnded(modId)
        }

        /** 它所在的进程没了。卡住的那一个听到的是自己的原因 */
        fun lose() {
            val reason = stuck ?: return close(ModStoppedException("mod sandbox died"))
            started.completeExceptionally(ModCallException(reason))
            close(IOException(reason))
        }

        fun cancelRequests() {
            requests.values.forEach { it.job.cancel() }
        }

        fun emit(name: String, value: JsonElement) {
            touch()
            deliver("event", buildJsonObject { put("name", name); put("value", value) })
        }

        suspend fun invoke(name: String, value: JsonElement, call: Call, ownRequests: Boolean): JsonElement {
            val id = nextCall.getAndIncrement()
            calls[id] = call
            if (call.cause.trial) tried[id] = call.cause
            try {
                val sent = deliver("invoke", buildJsonObject {
                    put("id", id)
                    put("name", name)
                    put("value", value)
                })
                if (!sent) throw ModStoppedException()
                return call.answer.await()
            } catch (left: CancellationException) {
                call.caller?.left = true
                if (ownRequests) requests.values.forEach { if (it.call == id) it.job.cancel() }
                throw left
            } finally {
                calls.remove(id)
                makeRoom(::isCrowded)
                lastCall = now()
                touch()
            }
        }

        override fun fault(failure: ScriptFailure, message: String) {
            // 先记日志再告诉等它启动的人，他们收到以后马上就会去看原因
            events.onFault(modId, failure, message)
            if (failure == ScriptFailure.Crashed) {
                // 整个进程马上跟着它结束。等它的人一知道就会去叫别的模组，要先把这个进程上的全都摘掉再说
                stuck = message
                onSandboxDied(emptySet()) { sandbox }
                return
            }
            started.completeExceptionally(ModCallException(message))
            if (failure == ScriptFailure.Script) return
            // 超时或内存耗尽后脚本内部状态已不可信，关掉这一个。先摘掉再清理，下一次调用才不会落到它上面
            seal()
            sessions.remove(modId, this)
            close(IOException(message))
            scope.launch { discard(this@Session) }
        }

        /** 运行在 Binder 线程上，内容完全不可信，解析失败只记日志 */
        override fun message(method: String, payload: String?) {
            // 已经结束的会话只剩日志有用，它迟到的声明和回答不能算到后来启动的那一个头上
            if (method != "log" && !isCurrent()) return
            touch()
            try {
                receive(method, payload)
            } catch (error: SerializationException) {
                events.onLog(modId, 'e', "malformed $method message: ${error.message}")
            } catch (error: IllegalArgumentException) {
                events.onLog(modId, 'e', "malformed $method message: ${error.message}")
            }
        }

        private fun receive(method: String, payload: String?) {
            when (method) {
                "ready", "contribute" -> {
                    events.onContributions(modId, parse(payload))
                    started.complete(Unit)
                }
                "reply" -> reply(parse(payload))
                "request" -> request(parse(payload))
                "abort" -> payload?.toLongOrNull()?.let(requests::remove)?.job?.cancel()
                "log" -> payload?.takeIf(String::isNotEmpty)?.let { events.onLog(modId, it[0], it.substring(1)) }
                "rejection" -> events.onLog(modId, 'e', "unhandled rejection: ${payload.orEmpty()}")
                "update" -> events.onUpdateNotice(modId, parse(payload))
                else -> events.onLog(modId, 'e', "unknown message: ${method.take(64)}")
            }
        }

        private fun reply(message: JsonObject) {
            val answer = calls.remove(message.long("id")?.toInt() ?: return)?.answer ?: return
            if (message.primitive("ok")?.booleanOrNull == true) {
                answer.complete(message["value"] ?: JsonNull)
            } else {
                // 脚本没有处理的错误会原样传回来，界面据此告诉用户该打开哪一项、登录哪个平台
                val code = message.primitive("code")?.contentOrNull?.takeIf(String::isNotEmpty)
                val at = message.long("line")?.toInt()?.takeIf { it > 0 }
                    ?.let { ScriptPosition(message.primitive("file")?.contentOrNull ?: PackPaths.ENTRY, it) }
                answer.completeExceptionally(ModCallException(message.primitive("error")?.contentOrNull ?: "failed", code, at))
            }
        }

        private fun request(message: JsonObject) {
            val id = message.long("id") ?: return
            val operation = message.primitive("operation")?.contentOrNull ?: return
            makeRoom { requests.size >= MAX_CONCURRENT_REQUESTS }
            if (requests.size >= MAX_CONCURRENT_REQUESTS) {
                settle(id, null, IOException("too many concurrent requests"))
                return
            }
            val input = message["value"] ?: JsonNull
            val cause = causeOf(message)
            // 编号由脚本带回来，它最多只能指向这个模组自己还没答完的调用
            val call = message.long("call")?.toInt() ?: 0
            val caller = calls[call]?.caller
            val context = (caller ?: EmptyCoroutineContext) + if (trial) ModRehearsal else EmptyCoroutineContext
            val job = scope.launch(context, start = CoroutineStart.LAZY) {
                try {
                    val permission = broker.permissionOf(operation)
                    settle(id, traces.request(modId, operation, permission, input, cause) { broker.handle(modId, operation, input, it) }, null)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // 应用这边出的差错也只算这一次请求失败，不能因为一个模组就整个退出
                    if (error !is IOException) NPLogger.w(TAG, "$operation failed", error)
                    settle(id, null, error)
                }
            }
            requests[id] = Request(job, call, online = operation == ModTraces.FETCH)
            // 还没开始执行就被取消时，协程体一行都不会运行，收尾只能放在这里
            job.invokeOnCompletion { cause ->
                requests.remove(id)
                if (cause is CancellationException) settle(id, null, IOException("cancelled"))
            }
            // 定时器到了时间才发出来的，原来那次调用往往早就结束了。它自己排队就好，不为它停掉别的，也不能刚登记就轮到它被停掉
            if (call == 0 || calls.containsKey(call)) makeRoom(::isCrowded)
            job.start()
        }

        /**
         * [full] 时从最早的开始停掉没人等的联网请求：发起它的那次调用已经有别的来源答上了，或者用户切走了。
         * 读写存储、改页面这些不占名额，停掉反而会丢掉用户的改动，所以从来不停
         *
         * 登记了新的请求、有一次调用结束，这两件事之后都要看一次：切歌时它们几乎同时发生，
         * 只看一边的话，新的请求先到就找不到能停的，之后一直排队到超时
         */
        private fun makeRoom(full: () -> Boolean) {
            while (true) {
                // 几次调用可能同时结束，每停一个都重新数，不能各停各的停过了头
                val oldest = synchronized(requests) {
                    if (!full()) return
                    val left = requests.entries.filter { (_, request) -> request.online && request.call != 0 && !calls.containsKey(request.call) }
                    left.minByOrNull { it.key }?.let { requests.remove(it.key) } ?: return
                }
                oldest.job.cancel()
            }
        }

        /**
         * 同一台服务器的名额用完了，后来的在排队
         *
         * 脚本常常让几次调用共用一个请求，例如登录只续一次，这里却只知道是谁先发出来的。
         * 所以有一次还在等的调用自己一个请求也没有时先不算：它多半在等别人发出的那一个。
         * 它接着提出请求或者结束时，会再看一次
         */
        private fun isCrowded(): Boolean {
            if (requests.values.count { it.online } <= MAX_REQUESTS_PER_HOST) return false
            val asking = requests.values.mapTo(HashSet()) { it.call }
            return calls.keys.all(asking::contains)
        }

        /** 脚本说了是哪一次调用就按它说的，没说而又只有一次正在进行时就是那一次，其余的说不准 */
        private fun causeOf(message: JsonObject): TraceCause? {
            val call = message.long("call") ?: return calls.values.singleOrNull()?.cause
            return calls[call.toInt()]?.cause ?: tried[call.toInt()]
        }

        private fun isCurrent(): Boolean = sessions[modId] === this

        /** 请求的编号每次启动都从头数，旧会话的结果不能交给新会话里同号的请求 */
        private fun settle(id: Long, value: JsonElement?, error: Throwable?) {
            if (isCurrent()) deliver("settle", buildJsonObject {
                put("id", id)
                put("ok", error == null)
                if (error == null) put("value", value ?: JsonNull)
                else put("error", error.message ?: error.javaClass.simpleName)
                codeOf(error)?.let { put("code", it) }
            })
        }
    }

    /** [call] 是发出这个请求的那次调用，0 表示不属于任何一次。[online] 的才占着连接服务器的名额 */
    private class Request(val job: Job, val call: Int, val online: Boolean)

    /** 还没有答完的一次调用 */
    private class Call(val cause: TraceCause, val caller: ModCaller?) {
        val answer = CompletableDeferred<JsonElement>()
    }

    private companion object {
        const val TAG = "ModRuntime"
        const val MAX_TRIED = 64
        const val START_TIMEOUT_MILLIS = 20_000L
        const val REAP_INTERVAL_MILLIS = 30_000L

        /** 模组的标识至少有一个点，不会和它重名 */
        const val CHECK_ID = "check"
        const val CHECK_TIMEOUT_MILLIS = 10_000L
        const val CHECK_KEEP_MILLIS = 60_000L

        /** 正在做别的事时，试运行等它这么久，还没做完就请用户稍后再试 */
        const val TRIAL_WAIT_MILLIS = 5_000L
        const val TRIAL_POLL_MILLIS = 20L

        /** 试完以后留一会儿，接着试不用再启动，定时做的事也看得到结果 */
        const val TRIAL_KEEP_MILLIS = 60_000L
        const val MAX_CONCURRENT_REQUESTS = 32
        val json = Json { ignoreUnknownKeys = true }

        fun parse(payload: String?): JsonObject =
            json.parseToJsonElement(payload ?: "{}") as? JsonObject
                ?: throw IllegalArgumentException("expected an object")

        fun JsonObject.primitive(name: String): JsonPrimitive? = this[name] as? JsonPrimitive

        fun JsonObject.long(name: String): Long? = primitive(name)?.longOrNull

        fun codeOf(error: Throwable?): String? = when (error) {
            is ModDeniedException -> ModCallException.DENIED + error.permission.id
            is ModSignedOutException -> ModCallException.SIGNED_OUT + error.platform
            is ModRefusedException -> ModCallException.DECLINED.takeIf { error.byUser }
            is IOException -> networkCodeOf(error)
            else -> null
        }
    }
}
