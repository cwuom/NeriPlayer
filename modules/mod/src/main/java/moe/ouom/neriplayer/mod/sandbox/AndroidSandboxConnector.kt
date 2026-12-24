package moe.ouom.neriplayer.mod.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.engine.ScriptFailure

internal class AndroidSandboxConnector(private val context: Context) : SandboxConnector {
    override suspend fun connect(onDied: (running: Set<String>) -> Unit): Sandbox {
        val connected = CompletableDeferred<IModSandbox>()
        val board = TurnBoard.create()
        val died = AtomicBoolean(false)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) lost() else connected.complete(IModSandbox.Stub.asInterface(service))
            }

            override fun onServiceDisconnected(name: ComponentName?) = lost()
            override fun onBindingDied(name: ComponentName?) = lost()
            override fun onNullBinding(name: ComponentName?) = lost()

            private fun lost() {
                connected.completeExceptionally(IOException("mod sandbox died"))
                if (died.compareAndSet(false, true)) onDied(board.running())
            }
        }
        val bound = context.bindService(
            Intent(context, ModSandboxService::class.java),
            connection,
            Context.BIND_AUTO_CREATE
        )
        if (!bound) {
            context.unbindService(connection)
            board.close()
            throw IOException("mod sandbox could not be bound")
        }
        try {
            return BoundSandbox(context, connection, connected.await(), board)
        } catch (error: Throwable) {
            board.close()
            runCatching { context.unbindService(connection) }
            throw error
        }
    }
}

private class BoundSandbox(
    private val context: Context,
    private val connection: ServiceConnection,
    private val remote: IModSandbox,
    private val board: TurnBoard
) : Sandbox {
    private val hosts = ConcurrentHashMap<String, InboundHost>()

    init {
        board.memory?.let { send { remote.watch(it) } }
    }

    override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
        val host = InboundHost(inbox)
        hosts.put(modId, host)?.close()
        // 文件可能有几百个，合成一份走共享内存，不会撑破一次 Binder 传输的上限
        val files = boot.files?.let { ParcelText("files", Json.encodeToString(it)) }
        send {
            remote.start(modId, board.slotOf(modId), ParcelText("boot", boot.bootJson), boot.scripts.map { ParcelText(it.fileName, it.source) }, files, host)
        }
    }

    override fun deliver(modId: String, type: String, payload: String?) = send {
        remote.deliver(modId, type, payload?.let { ParcelText(type, it) })
    }

    override fun stop(modId: String) {
        hosts.remove(modId)?.close()
        send { remote.stop(modId) }
    }

    override fun close() {
        hosts.values.forEach(InboundHost::close)
        hosts.clear()
        runCatching { context.unbindService(connection) }
        board.close()
    }

    /** 对端已死时系统会通过 ServiceConnection 通知，这里不重复处理 */
    private inline fun send(call: () -> Unit) {
        try {
            call()
        } catch (_: RemoteException) {
        }
    }
}

/** 只认这个 Binder 对象对应的模组；模组停止后仍留在对端手里的旧对象不再有任何作用 */
internal class InboundHost(private val inbox: IsolateOutbox) : IModHost.Stub() {
    private val partial = StringBuilder()

    @Volatile
    private var closed = false

    @Synchronized
    override fun message(method: String, payload: String?, more: Boolean) {
        if (closed) return
        if (partial.length + (payload?.length ?: 0) > MAX_MESSAGE_CHARS) {
            closed = true
            inbox.fault(ScriptFailure.OutOfMemory, "message is too large")
            return
        }
        if (more) {
            partial.append(payload)
            return
        }
        val complete = if (partial.isEmpty()) payload else partial.append(payload).toString()
        partial.setLength(0)
        inbox.message(method, complete)
    }

    override fun fault(failure: Int, message: String?) {
        if (closed) return
        inbox.fault(ScriptFailure.entries.getOrElse(failure) { ScriptFailure.Script }, message.orEmpty())
    }

    fun close() {
        closed = true
    }

    private companion object {
        const val MAX_MESSAGE_CHARS = 8 * 1024 * 1024
    }
}
