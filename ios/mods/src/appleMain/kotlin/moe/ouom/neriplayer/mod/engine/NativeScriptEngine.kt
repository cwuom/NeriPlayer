@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.mod.engine

import cnames.structs.NeriScript
import cnames.structs.NeriScriptReply
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import moe.ouom.neriplayer.mod.engine.native.neri_script_abandon
import moe.ouom.neriplayer.mod.engine.native.neri_script_cancel
import moe.ouom.neriplayer.mod.engine.native.neri_script_collect_garbage
import moe.ouom.neriplayer.mod.engine.native.neri_script_create
import moe.ouom.neriplayer.mod.engine.native.neri_script_destroy
import moe.ouom.neriplayer.mod.engine.native.neri_script_dispatch
import moe.ouom.neriplayer.mod.engine.native.neri_script_error
import moe.ouom.neriplayer.mod.engine.native.neri_script_evaluate
import moe.ouom.neriplayer.mod.engine.native.neri_script_memory_used
import moe.ouom.neriplayer.mod.engine.native.neri_script_reply_bytes
import moe.ouom.neriplayer.mod.engine.native.neri_script_reply_error
import moe.ouom.neriplayer.mod.engine.native.neri_script_reply_text
import moe.ouom.neriplayer.mod.engine.native.neri_script_value
import platform.Foundation.NSLock
import platform.posix.memcpy

/** 与安卓同一份 QuickJS 和 C++ 外壳，只把 JNI 换成 C 接口。每个实例拥有独立的堆 */
class NativeScriptEngine(host: ScriptHost, limits: ScriptLimits = ScriptLimits()) : ScriptEngine {
    // cancel 和 abandon 会从别的线程进来，这把锁保证它们不会碰到已经释放的指针
    private val lifetime = NSLock()
    private val reference = StableRef.create(host)
    private var handle: CPointer<NeriScript>? =
        neri_script_create(reference.asCPointer(), staticCFunction(::onCall), staticCFunction(::onTransform), limits.memoryBytes, limits.stackBytes)

    init {
        if (handle == null) reference.dispose()
        check(handle != null) { "script engine could not be created" }
    }

    override fun evaluate(source: String, fileName: String, budgetMillis: Long, isModule: Boolean) =
        run(source, fileName, budgetMillis, compileOnly = false, isModule)

    override fun check(source: String, fileName: String, budgetMillis: Long, isModule: Boolean) =
        run(source, fileName, budgetMillis, compileOnly = true, isModule)

    private fun run(source: String, fileName: String, budgetMillis: Long, compileOnly: Boolean, isModule: Boolean) {
        val script = requireHandle()
        val outcome = source.utf16 { text, length -> neri_script_evaluate(script, text, length, fileName, budgetMillis, compileOnly, isModule) }
        if (outcome != 0) throw failure(script, outcome)
    }

    override fun dispatch(type: String, payload: String?, budgetMillis: Long): String? {
        val script = requireHandle()
        val outcome = type.utf16 { name, nameLength ->
            if (payload == null) neri_script_dispatch(script, name, nameLength, null, 0u, budgetMillis)
            else payload.utf16 { text, length -> neri_script_dispatch(script, name, nameLength, text, length, budgetMillis) }
        }
        if (outcome != 0) throw failure(script, outcome)
        return memScoped {
            val length = alloc<ULongVar>()
            neri_script_value(script, length.ptr)?.readText(length.value)
        }
    }

    private fun failure(script: CPointer<NeriScript>, outcome: Int): ScriptException = memScoped {
        val size = alloc<ULongVar>()
        val message = neri_script_error(script, size.ptr)?.copyOut(size.value)?.decodeToString().orEmpty()
        ScriptException(outcome, message)
    }

    override fun cancel() = locked { handle?.let(::neri_script_cancel) }

    /**
     * 脚本卡在不响应中断的内建函数里时的最后手段。安卓此时结束整个隔离进程，这里只把那条线程从引擎里拽出来
     *
     * 成功后正在进行的调用以“被中断”结束，这个引擎不能再用
     */
    fun abandon(): Boolean {
        lifetime.lock()
        try {
            return handle?.let(::neri_script_abandon) ?: true
        } finally {
            lifetime.unlock()
        }
    }

    override fun collectGarbage() = neri_script_collect_garbage(requireHandle())
    override fun memoryUsedBytes(): Long = neri_script_memory_used(requireHandle())

    override fun close() = locked {
        val current = handle ?: return@locked
        handle = null
        neri_script_destroy(current)
        reference.dispose()
    }

    private inline fun locked(block: () -> Unit) {
        lifetime.lock()
        try {
            block()
        } finally {
            lifetime.unlock()
        }
    }

    private fun requireHandle(): CPointer<NeriScript> = checkNotNull(handle) { "script engine is closed" }

    companion object
}

/** 多留一个位置，空字符串也有地址可用 */
private inline fun <T> String.utf16(block: (CPointer<UShortVar>, ULong) -> T): T =
    toCharArray(CharArray(length + 1)).usePinned { block(it.addressOf(0).reinterpret(), length.toULong()) }

private fun CPointer<UShortVar>.readText(length: ULong): String {
    if (length == 0uL) return ""
    val chars = CharArray(length.toInt())
    chars.usePinned { memcpy(it.addressOf(0), this, length * 2u) }
    return chars.concatToString()
}

/** 自带的 readBytes 是一个字节一个字节抄的，几兆的封面要抄半秒 */
private fun CPointer<*>.copyOut(length: ULong): ByteArray {
    val bytes = ByteArray(length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this, length) }
    return bytes
}

/** 异常不能穿过 C 的栈帧，在这里变成脚本能接住的错误 */
private inline fun answer(reply: CPointer<NeriScriptReply>?, block: () -> Unit): Boolean = try {
    block()
    true
} catch (error: Throwable) {
    error.message?.encodeToByteArray()?.takeIf { it.isNotEmpty() }?.usePinned { neri_script_reply_error(reply, it.addressOf(0), it.get().size.convert()) }
    false
}

private fun onCall(
    host: COpaquePointer?, method: CPointer<UShortVar>?, methodLength: ULong, payload: CPointer<UShortVar>?, payloadLength: ULong,
    reply: CPointer<NeriScriptReply>?
): Boolean = answer(reply) {
    val result = host!!.asStableRef<ScriptHost>().get().call(method!!.readText(methodLength), payload?.readText(payloadLength))
    result?.utf16 { text, length -> neri_script_reply_text(reply, text, length) }
}

private fun onTransform(
    host: COpaquePointer?, operation: CPointer<UShortVar>?, operationLength: ULong, text: CPointer<UShortVar>?, textLength: ULong,
    inputs: CPointer<moe.ouom.neriplayer.mod.engine.native.NeriScriptBytes>?, reply: CPointer<NeriScriptReply>?
): Boolean = answer(reply) {
    val (first, second, third) = List(3) { index ->
        val input = inputs!![index]
        if (!input.present) null else if (input.size == 0uL) ByteArray(0) else input.data!!.copyOut(input.size)
    }
    val result = host!!.asStableRef<ScriptHost>().get()
        .transform(operation!!.readText(operationLength), text?.readText(textLength), first, second, third)
    if (result != null) result.copyOf(result.size + 1).usePinned { neri_script_reply_bytes(reply, it.addressOf(0).reinterpret(), result.size.convert()) }
}
