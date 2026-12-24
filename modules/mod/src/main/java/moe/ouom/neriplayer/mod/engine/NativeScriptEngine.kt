package moe.ouom.neriplayer.mod.engine

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** QuickJS 的薄封装，每个实例拥有独立的堆 */
class NativeScriptEngine(host: ScriptHost, limits: ScriptLimits = ScriptLimits()) : ScriptEngine {
    // cancel 会从别的线程进来，读写锁保证它不会碰到已经释放的指针
    private val lifetime = ReentrantReadWriteLock()
    private var handle: Long

    init {
        initializeOnce
        handle = nativeCreate(host, limits.memoryBytes, limits.stackBytes)
        check(handle != 0L) { "script engine could not be created" }
    }

    override fun evaluate(source: String, fileName: String, budgetMillis: Long, isModule: Boolean) =
        nativeEvaluate(requireHandle(), source, fileName, budgetMillis, compileOnly = false, isModule)

    override fun check(source: String, fileName: String, budgetMillis: Long, isModule: Boolean) =
        nativeEvaluate(requireHandle(), source, fileName, budgetMillis, compileOnly = true, isModule)

    override fun dispatch(type: String, payload: String?, budgetMillis: Long): String? =
        nativeDispatch(requireHandle(), type, payload, budgetMillis)

    override fun cancel() = lifetime.read {
        if (handle != 0L) nativeCancel(handle)
    }

    override fun collectGarbage() = nativeCollectGarbage(requireHandle())

    override fun memoryUsedBytes(): Long = nativeMemoryUsed(requireHandle())

    override fun close() = lifetime.write {
        val current = handle
        handle = 0L
        if (current != 0L) nativeDestroy(current)
    }

    private fun requireHandle(): Long = handle.also { check(it != 0L) { "script engine is closed" } }

    companion object {
        @Volatile
        internal var loadLibrary: () -> Unit = { System.loadLibrary("neri_mod") }

        private val initializeOnce: Unit by lazy {
            loadLibrary()
            nativeInitialize(ScriptHost::class.java, ScriptException::class.java)
        }

        @JvmStatic
        private external fun nativeInitialize(host: Class<*>, exception: Class<*>)

        @JvmStatic
        private external fun nativeCreate(host: ScriptHost, memoryLimit: Long, stackLimit: Long): Long

        @JvmStatic
        private external fun nativeEvaluate(
            handle: Long,
            source: String,
            fileName: String,
            budgetMillis: Long,
            compileOnly: Boolean,
            isModule: Boolean
        )

        @JvmStatic
        private external fun nativeDispatch(
            handle: Long,
            type: String,
            payload: String?,
            budgetMillis: Long
        ): String?

        @JvmStatic
        private external fun nativeCancel(handle: Long)

        @JvmStatic
        private external fun nativeCollectGarbage(handle: Long)

        @JvmStatic
        private external fun nativeMemoryUsed(handle: Long): Long

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
