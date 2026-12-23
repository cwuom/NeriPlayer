@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.File
import java.io.InputStream
import kotlin.reflect.KClass
import kotlinx.cinterop.toKString

class Resource(private val file: File) {
    fun toURI(): File = file
}

private fun resource(path: String): File = File(requireNotNull(platform.posix.getenv("NERI_SYNC_FIXTURES")).toKString() + path)

@Suppress("UnusedReceiverParameter")
fun KClass<*>.getResource(path: String): Resource? = resource(path).takeIf(File::exists)?.let(::Resource)

@Suppress("UnusedReceiverParameter")
fun KClass<*>.getResourceAsStream(path: String): InputStream? = resource(path).takeIf(File::exists)?.inputStream()

@Suppress("FunctionName")
fun File(file: File): File = file

/** 期待抛错的测试在 Kotlin/Native 上没有对应写法，先不跑 */
typealias ExpectedFailure = Skipped

annotation class Skipped(val type: KClass<out Throwable>)

val Throwable.suppressed: Array<Throwable> get() = suppressedExceptions.toTypedArray()
fun ByteArray.clone(): ByteArray = copyOf()

fun File.readText(charset: java.nio.charset.Charset = Charsets.UTF_8): String = readBytes().toString(charset)
fun File.writeText(text: String, charset: java.nio.charset.Charset = Charsets.UTF_8) = writeBytes(text.toByteArray(charset))
fun File.appendBytes(bytes: ByteArray) = java.io.FileOutputStream(this, append = true).use { it.write(bytes) }
fun File.canWrite(): Boolean = platform.posix.access(path, platform.posix.W_OK) == 0
fun File.setWritable(writable: Boolean, @Suppress("UNUSED_PARAMETER") ownerOnly: Boolean = true): Boolean {
    val execute = if (isDirectory) 0x40 else 0
    return platform.posix.chmod(path, ((if (writable) 0x180 else 0x100) or execute).toUShort()) == 0
}
fun File.walkTopDown(): Sequence<File> = sequence {
    yield(this@walkTopDown)
    if (isDirectory) for (child in listFiles().orEmpty()) yieldAll(child.walkTopDown())
}

fun java.io.RandomAccessFile.writeByte(value: Int) = write(value)
fun createTempDirectory(prefix: String): java.nio.file.Path = createTempDirectory(File(platform.Foundation.NSTemporaryDirectory()).toPath(), prefix)

@Suppress("UnusedReceiverParameter")
fun System.getenv(name: String): String? = platform.posix.getenv(name)?.toKString()

@Suppress("UnusedReceiverParameter")
fun java.nio.file.Files.createSymbolicLink(link: java.nio.file.Path, target: java.nio.file.Path): java.nio.file.Path =
    link.also { check(platform.posix.symlink(target.toString(), link.toString()) == 0) }

@Suppress("UnusedReceiverParameter")
fun java.nio.file.Files.isSymbolicLink(path: java.nio.file.Path): Boolean =
    java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
        !java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
        !java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)

@Suppress("UnusedReceiverParameter")
fun <T> java.util.concurrent.ConcurrentHashMap.Companion.newKeySet(): MutableSet<T> = LockedSet()

private class LockedSet<T> : AbstractMutableSet<T>() {
    private val values = LinkedHashSet<T>()
    override val size: Int get() = synchronized(this) { values.size }
    override fun add(element: T): Boolean = synchronized(this) { values.add(element) }
    override fun iterator(): MutableIterator<T> = synchronized(this) { values.toMutableSet() }.iterator()
}


@Suppress("UnusedReceiverParameter")
fun <T> java.util.Collections.enumeration(values: Collection<T>): Iterator<T> = values.iterator()

@Suppress("UnusedReceiverParameter")
fun <T> java.util.Collections.synchronizedList(values: MutableList<T>): MutableList<T> = java.util.LockedList(values)
