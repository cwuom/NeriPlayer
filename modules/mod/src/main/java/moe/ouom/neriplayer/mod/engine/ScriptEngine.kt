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

enum class ScriptFailure {
    Script, Interrupted, OutOfMemory,

    /** 隔离进程整个没了，或者因为这个脚本卡死马上就要没了 */
    Crashed
}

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

/** 模组里的一个位置，写成 `lib/api.js:12`。[line] 从 1 开始 */
data class ScriptPosition(val file: String, val line: Int) {
    override fun toString(): String = "$file:$line"

    companion object {
        /** 应用自己的脚本叫 `neri:core.js`，不算 */
        private val written = Regex("(?<![\\w:./-])([\\w./-]+\\.js):(\\d+)")

        /** 报错里第一个落在模组自己文件里的位置 */
        fun find(failure: String): ScriptPosition? =
            written.find(failure)?.let { ScriptPosition(it.groupValues[1], it.groupValues[2].toIntOrNull() ?: 1) }
    }
}

data class ScriptLimits(
    val memoryBytes: Long = 48L * 1024 * 1024,
    val stackBytes: Long = 512L * 1024
)

/** 除 [cancel] 外都只能在创建它的线程上调用 */
interface ScriptEngine : AutoCloseable {
    /** [isModule] 为 true 时可以用 import 引用别的文件，内容由 [ScriptHost.call] 的 `module` 给出 */
    fun evaluate(source: String, fileName: String, budgetMillis: Long, isModule: Boolean = false)

    /** 只检查语法，不执行任何代码。模块会连着它引用的文件一起检查 */
    fun check(source: String, fileName: String, budgetMillis: Long, isModule: Boolean = false)
    fun dispatch(type: String, payload: String?, budgetMillis: Long): String?
    fun cancel()
    fun collectGarbage()
    fun memoryUsedBytes(): Long
}
