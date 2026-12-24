@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.io

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SEEK_CUR
import platform.posix.SEEK_SET
import platform.posix.errno
import platform.posix.fstat
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.mkdir
import platform.posix.rename
import platform.posix.stat
import platform.posix.strerror
import platform.posix.timeval
import platform.posix.utimes

internal const val FILE_MODE = 0x180 // 0600
internal const val DIRECTORY_MODE = 0x1C0 // 0700

internal fun posixFailure(action: String, path: String): IOException {
    val code = errno
    val message = "$action failed for ${path.substringAfterLast('/')}: ${strerror(code)?.toKString() ?: code}"
    return if (code == platform.posix.ENOENT) FileNotFoundException(message) else IOException(message)
}

/** Kotlin 自带的随机数在苹果平台上不能多线程用，会给出一样的值，所以直接问系统要 */
internal fun randomName(): String = (platform.posix.arc4random().toULong() shl 32 or platform.posix.arc4random().toULong()).toString(36)

/** 一个打开的文件；关闭后再用会报错，不会碰到被系统重复分配的编号 */
internal class FileHandle(private var descriptor: Int, private val path: String) : Closeable {
    val fd: Int get() = descriptor.also { if (it < 0) throw IOException("file is closed: ${path.substringAfterLast('/')}") }

    fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (length == 0) return 0
        bytes.usePinned { pinned ->
            while (true) {
                val count = platform.posix.read(fd, pinned.addressOf(offset), length.convert())
                if (count > 0) return count.toInt()
                if (count == 0L) return -1
                if (errno != EINTR) throw posixFailure("read", path)
            }
        }
        @Suppress("UNREACHABLE_CODE") return -1
    }

    fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        if (length == 0) return
        bytes.usePinned { pinned ->
            var done = 0
            while (done < length) {
                val count = platform.posix.write(fd, pinned.addressOf(offset + done), (length - done).convert())
                if (count < 0) {
                    if (errno == EINTR) continue
                    throw posixFailure("write", path)
                }
                done += count.toInt()
            }
        }
    }

    fun seek(position: Long) { if (lseek(fd, position, SEEK_SET) < 0) throw posixFailure("seek", path) }
    fun position(): Long = lseek(fd, 0, SEEK_CUR).also { if (it < 0) throw posixFailure("seek", path) }
    fun truncate(size: Long) { if (ftruncate(fd, size) != 0) throw posixFailure("truncate", path) }
    fun sync() { if (fsync(fd) != 0) throw posixFailure("sync", path) }

    fun size(): Long = memScoped {
        val info = alloc<stat>()
        if (fstat(fd, info.ptr) != 0) throw posixFailure("stat", path)
        info.st_size
    }

    override fun close() {
        val current = descriptor
        descriptor = -1
        if (current >= 0) platform.posix.close(current)
    }

    companion object {
        fun open(path: String, flags: Int): FileHandle {
            while (true) {
                val fd = platform.posix.open(path, flags or platform.posix.O_CLOEXEC, FILE_MODE)
                if (fd >= 0) return FileHandle(fd, path)
                if (errno != EINTR) throw posixFailure("open", path)
            }
        }

        /** 文件流不论为什么打不开，JDK 都报“找不到文件” */
        fun openStream(path: String, flags: Int): FileHandle = try {
            open(path, flags)
        } catch (error: IOException) {
            throw error as? FileNotFoundException ?: FileNotFoundException(error.message)
        }
    }
}

open class File(path: String) : Comparable<File> {
    constructor(parent: File, child: String) : this("${parent.path}/$child")
    constructor(parent: String, child: String) : this("$parent/$child")

    val path: String = normalize(path)
    val name: String get() = path.substringAfterLast('/')
    val parentFile: File? get() = path.substringBeforeLast('/', "").ifEmpty { if (path.startsWith('/') && path.length > 1) "/" else null }?.let(::File)
    val absolutePath: String get() = if (path.startsWith('/')) path else "${workingDirectory()}/$path"
    val extension: String get() = name.substringAfterLast('.', "")
    val nameWithoutExtension: String get() = name.substringBeforeLast('.')

    fun toPath(): Path = Path.of(path)
    fun resolve(child: String): File = File(this, child)
    fun exists(): Boolean = Files.attributes(path, followLinks = true) != null
    val isFile: Boolean get() = Files.attributes(path, followLinks = true)?.isRegularFile == true
    val isDirectory: Boolean get() = Files.attributes(path, followLinks = true)?.isDirectory == true
    fun length(): Long = Files.attributes(path, followLinks = true)?.size ?: 0L
    fun lastModified(): Long = Files.attributes(path, followLinks = true)?.modifiedMs ?: 0L
    fun mkdir(): Boolean = mkdir(path, DIRECTORY_MODE.convert()) == 0

    fun mkdirs(): Boolean {
        if (exists()) return false
        if (mkdir()) return true
        val parent = parentFile ?: return false
        return (parent.mkdirs() || parent.isDirectory) && mkdir()
    }

    fun delete(): Boolean = platform.posix.remove(path) == 0

    fun createNewFile(): Boolean {
        val fd = platform.posix.open(path, O_WRONLY or O_CREAT or platform.posix.O_EXCL or platform.posix.O_CLOEXEC, FILE_MODE)
        if (fd < 0) {
            if (errno == platform.posix.EEXIST) return false
            throw posixFailure("create", path)
        }
        platform.posix.close(fd)
        return true
    }

    fun renameTo(target: File): Boolean = rename(path, target.path) == 0
    fun list(): Array<String>? = Files.names(path)?.toTypedArray()
    fun listFiles(): Array<File>? = Files.names(path)?.map { File(this, it) }?.toTypedArray()
    fun listFiles(filter: (File) -> Boolean): Array<File>? = Files.names(path)?.map { File(this, it) }?.filter(filter)?.toTypedArray()

    open val usableSpace: Long get() = Files.freeSpace(path)

    fun setLastModified(time: Long): Boolean = memScoped {
        val times = allocArray<timeval>(2)
        for (index in 0 until 2) {
            times[index].tv_sec = time / 1000
            times[index].tv_usec = ((time % 1000) * 1000).toInt()
        }
        utimes(path, times) == 0
    }

    fun deleteRecursively(): Boolean {
        if (Files.attributes(path, followLinks = false)?.isDirectory == true) listFiles()?.forEach { it.deleteRecursively() }
        return delete() || !exists()
    }

    /** 自己在最前面，然后一层一层往下 */
    fun walk(): Sequence<File> = sequence {
        yield(this@File)
        if (isDirectory) listFiles().orEmpty().forEach { yieldAll(it.walk()) }
    }

    fun relativeTo(base: File): File = File(path.removePrefix(base.path).removePrefix("/"))
    val invariantSeparatorsPath: String get() = path

    fun inputStream(): FileInputStream = FileInputStream(this)
    fun outputStream(): FileOutputStream = FileOutputStream(this)
    fun readBytes(): ByteArray = inputStream().use { it.readBytes() }
    fun writeBytes(bytes: ByteArray) = outputStream().use { it.write(bytes) }

    override fun compareTo(other: File): Int = path.compareTo(other.path)
    override fun equals(other: Any?): Boolean = other is File && other.path == path
    override fun hashCode(): Int = path.hashCode()
    override fun toString(): String = path

    companion object {
        const val separatorChar: Char = '/'
        /** 名字里带随机数，并且只允许新建，不会覆盖已有文件 */
        fun createTempFile(prefix: String, suffix: String?, directory: File? = null): File {
            val parent = directory ?: File(platform.Foundation.NSTemporaryDirectory())
            while (true) {
                val file = File(parent, prefix + randomName() + (suffix ?: ".tmp"))
                if (file.createNewFile()) return file
            }
        }

        private fun normalize(raw: String): String {
            val collapsed = if ("//" in raw) raw.replace(Regex("/+"), "/") else raw
            return if (collapsed.length > 1) collapsed.removeSuffix("/") else collapsed
        }

        private fun workingDirectory(): String = platform.Foundation.NSFileManager.defaultManager.currentDirectoryPath
    }
}

open class FileInputStream(file: File) : InputStream() {
    constructor(path: String) : this(File(path))

    private val handle = FileHandle.openStream(file.path, O_RDONLY)
    private val single = ByteArray(1)

    override fun read(): Int = if (handle.read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = handle.read(bytes, offset, length)
    override fun available(): Int = (handle.size() - handle.position()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    override fun close() = handle.close()
}

open class FileOutputStream(file: File, append: Boolean = false) : OutputStream() {
    constructor(path: String) : this(File(path))

    private val handle = FileHandle.openStream(file.path, O_WRONLY or O_CREAT or if (append) platform.posix.O_APPEND else O_TRUNC)
    private val single = ByteArray(1)

    /** 只为了 `stream.fd.sync()` 和 `stream.channel.force(true)` 这类落盘调用 */
    val fd: FileDescriptor = FileDescriptor(handle)
    val channel: java.nio.channels.FileChannel get() = java.nio.channels.FileChannel(handle)

    override fun write(value: Int) {
        single[0] = value.toByte()
        handle.write(single, 0, 1)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) = handle.write(bytes, offset, length)
    override fun close() = handle.close()
}

class FileDescriptor internal constructor(private val handle: FileHandle) {
    fun sync() = handle.sync()
}

class RandomAccessFile(file: File, mode: String) : Closeable, DataInput {
    private val handle = FileHandle.openStream(file.path, if (mode == "r") O_RDONLY else O_RDWR or O_CREAT)
    private val scratch = ByteArray(8)

    val filePointer: Long get() = handle.position()

    fun length(): Long = handle.size()
    fun seek(position: Long) = handle.seek(position)
    fun setLength(size: Long) = handle.truncate(size)
    fun read(): Int = if (handle.read(scratch, 0, 1) < 0) -1 else scratch[0].toInt() and 0xff
    fun read(bytes: ByteArray): Int = handle.read(bytes, 0, bytes.size)
    fun read(bytes: ByteArray, offset: Int, length: Int): Int = handle.read(bytes, offset, length)
    override fun readFully(bytes: ByteArray) = readFully(bytes, 0, bytes.size)

    override fun readFully(bytes: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val count = handle.read(bytes, offset + done, length - done)
            if (count < 0) throw EOFException()
            done += count
        }
    }

    override fun readUnsignedByte(): Int = read().also { if (it < 0) throw EOFException() }
    override fun readByte(): Byte = readUnsignedByte().toByte()
    override fun readInt(): Int { readFully(scratch, 0, 4); return scratch.bigEndian(0, 4).toInt() }
    override fun readLong(): Long { readFully(scratch, 0, 8); return scratch.bigEndian(0, 8) }
    fun write(value: Int) { scratch[0] = value.toByte(); handle.write(scratch, 0, 1) }
    fun write(bytes: ByteArray) = handle.write(bytes, 0, bytes.size)
    fun write(bytes: ByteArray, offset: Int, length: Int) = handle.write(bytes, offset, length)
    fun writeInt(value: Int) { scratch.putBigEndian(0, value.toLong(), 4); handle.write(scratch, 0, 4) }
    fun writeLong(value: Long) { scratch.putBigEndian(0, value, 8); handle.write(scratch, 0, 8) }
    override fun close() = handle.close()
}
