@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch", "UnusedReceiverParameter")

package moe.ouom.neriplayer.kmp.jdk

import java.io.File
import java.math.BigInteger
import java.nio.charset.Charset
import moe.ouom.neriplayer.mod.engine.NativeScriptEngine
import okio.Buffer

/** 引擎已经编进测试程序，共用的测试夹具却要先找到一个动态库文件才肯跑 */
private val engineDirectory: String by lazy {
    val directory = File(platform.Foundation.NSTemporaryDirectory(), "neri-mod-engine")
    directory.mkdirs()
    File(directory, "engine.dylib").createNewFile()
    directory.path
}

fun System.getProperty(name: String): String = when (name) {
    "neri.mod.hostEngineDirectory" -> engineDirectory
    "neri.mod.assets" -> checkNotNull(System.getenv("NERI_MOD_ASSETS"))
    "neri.mod.docs" -> checkNotNull(System.getenv("NERI_MOD_DOCS"))
    else -> error("unknown property $name")
}

fun System.load(path: String) = check(path.isNotEmpty())

var NativeScriptEngine.Companion.loadLibrary: () -> Unit
    get() = {}
    set(value) { value() }

fun Resource.readText(): String = toURI().readText()
fun File.walk(): Sequence<File> = walkTopDown()
fun File.appendText(text: String) = appendBytes(text.encodeToByteArray())
fun StringBuilder.replace(from: Int, to: Int, text: String): StringBuilder = deleteRange(from, to).insert(from, text)
fun Buffer.writeString(text: String, charset: Charset): Buffer = write(text.toByteArray(charset))

/** JVM 上参数是平台类型，可空的值也能直接传 */
@Suppress("FunctionName")
fun BigInteger(text: String?, radix: Int): BigInteger = BigInteger(checkNotNull(text), radix)

@Suppress("FunctionName")
fun Thread(task: () -> Unit): Thread = Thread(Runnable(task), "test")

fun Thread.Companion.sleep(millis: Long) {
    platform.posix.usleep((millis * 1_000).toUInt())
}
