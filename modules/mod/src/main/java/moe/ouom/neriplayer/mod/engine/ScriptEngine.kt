package moe.ouom.neriplayer.mod.engine

/** 脚本能直接调用到的宿主入口，方法名与签名被 script_jni.cpp 按名字查找，改动时要同步 consumer-rules.pro */
interface ScriptHost {
    fun call(method: String, payload: String?): String?

    fun transform(
        operation: String,
        text: String?,
        first: ByteArray?,
        second: ByteArray?,
        third: ByteArray?
    ): ByteArray?
}

enum class ScriptFailure { Script, Interrupted, OutOfMemory }

/** 由 JNI 构造，[outcome] 对应 script_engine.h 里的 Outcome */
class ScriptException(outcome: Int, message: String) : RuntimeException(message) {
    val failure: ScriptFailure = when (outcome) {
        OUTCOME_INTERRUPTED -> ScriptFailure.Interrupted
        OUTCOME_OUT_OF_MEMORY -> ScriptFailure.OutOfMemory
        else -> ScriptFailure.Script
    }

    private companion object {
        const val OUTCOME_INTERRUPTED = 2
        const val OUTCOME_OUT_OF_MEMORY = 3
    }
}

data class ScriptLimits(
    val memoryBytes: Long = 48L * 1024 * 1024,
    val stackBytes: Long = 512L * 1024
)

/** 除 [cancel] 外都只能在创建它的线程上调用 */
interface ScriptEngine : AutoCloseable {
    fun evaluate(source: String, fileName: String, budgetMillis: Long)

    /** 只检查语法，不执行任何代码 */
    fun check(source: String, fileName: String, budgetMillis: Long)
    fun dispatch(type: String, payload: String?, budgetMillis: Long): String?
    fun cancel()
    fun collectGarbage()
    fun memoryUsedBytes(): Long
}
