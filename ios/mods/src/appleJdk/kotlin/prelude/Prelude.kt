@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.File
import platform.Foundation.NSThread

/* 只有模组用到的那几个不用 import 的名字，其余在同步模块里 */

fun interface Runnable {
    fun run()
}

class Thread(@Suppress("UNUSED_PARAMETER") group: Nothing?, private val task: Runnable, private val name: String, private val stackBytes: Long) {
    constructor(task: Runnable, name: String) : this(null, task, name, 0)

    /** 应用退出时系统会结束所有线程，这个开关没有区别 */
    var isDaemon: Boolean = false

    fun start() {
        val native = NSThread { task.run() }
        native.name = name
        if (stackBytes > 0) native.stackSize = stackBytes.toULong()
        native.start()
    }

    companion object
}

/**
 * 可以按最近使用排序、也可以在放进新的一条之后淘汰最旧的一条。标准库自带的那个在苹果平台上不能继承
 *
 * 两个 [removeEldestEntry] 是同一个方法：JVM 上参数是平台类型，共用代码里两种写法都有
 */
open class LinkedHashMap<K, V>(capacity: Int = 16, @Suppress("UNUSED_PARAMETER") loadFactor: Float = 0.75f, private val byAccess: Boolean = false) :
    AbstractMutableMap<K, V>() {
    private val table = kotlin.collections.LinkedHashMap<K, V>(capacity)

    constructor(values: Map<K, V>) : this() { putAll(values) }

    protected open fun removeEldestEntry(eldest: Map.Entry<K, V>): Boolean = false
    protected open fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = false

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = table.entries
    override val size: Int get() = table.size
    override fun containsKey(key: K): Boolean = table.containsKey(key)
    override fun clear() = table.clear()
    override fun remove(key: K): V? = table.remove(key)

    @Suppress("UNCHECKED_CAST")
    override fun get(key: K): V? {
        if (!byAccess || key !in table) return table[key]
        val value = table.remove(key) as V
        table[key] = value
        return value
    }

    override fun put(key: K, value: V): V? {
        val previous = if (byAccess) table.remove(key) else null
        val replaced = table.put(key, value) ?: previous
        val eldest = table.entries.first()
        if (removeEldestEntry(eldest as Map.Entry<K, V>) || removeEldestEntry(eldest as MutableMap.MutableEntry<K, V>?)) table.remove(eldest.key)
        return replaced
    }
}

/** 值也对得上才删 */
fun <K, V> MutableMap<K, V>.remove(key: K, value: V): Boolean = (containsKey(key) && this[key] == value).also { if (it) remove(key) }

private val identifierStarts = setOf(CharCategory.LETTER_NUMBER, CharCategory.CURRENCY_SYMBOL, CharCategory.CONNECTOR_PUNCTUATION)
private val identifierParts = setOf(CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.COMBINING_SPACING_MARK, CharCategory.NON_SPACING_MARK, CharCategory.FORMAT)

fun Char.isJavaIdentifierStart(): Boolean = isLetter() || category in identifierStarts

fun Char.isJavaIdentifierPart(): Boolean =
    isJavaIdentifierStart() || category in identifierParts || code in 0..8 || code in 0x0e..0x1b || code in 0x7f..0x9f

fun File.copyTo(target: File, overwrite: Boolean): File {
    if (!overwrite && target.exists()) throw java.nio.file.FileAlreadyExistsException(target.path)
    return target.also { it.writeBytes(readBytes()) }
}

fun Double.toBigDecimal(): java.math.BigDecimal = java.math.BigDecimal.parse(toString())
fun Long.toBigDecimal(): java.math.BigDecimal = java.math.BigDecimal.parse(toString())

fun java.io.OutputStream.bufferedWriter(@Suppress("UNUSED_PARAMETER") charset: java.nio.charset.Charset): java.io.Writer = java.io.Writer(this)
