@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.nio.file

import java.io.DIRECTORY_MODE
import java.io.File
import java.io.FileHandle
import java.io.IOException
import java.io.posixFailure
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.PATH_MAX
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.closedir
import platform.posix.lstat
import platform.posix.mkdir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.realpath
import platform.posix.remove
import platform.posix.stat

interface OpenOption
interface CopyOption

enum class StandardOpenOption : OpenOption { READ, WRITE, CREATE, CREATE_NEW, TRUNCATE_EXISTING, APPEND }
enum class StandardCopyOption : CopyOption { REPLACE_EXISTING, ATOMIC_MOVE }
enum class LinkOption : OpenOption, CopyOption { NOFOLLOW_LINKS }
enum class FileVisitResult { CONTINUE, TERMINATE }

class NoSuchFileException(file: String) : IOException("no such file: $file")
class FileAlreadyExistsException(file: String) : IOException("file already exists: $file")
class AtomicMoveNotSupportedException(message: String) : IOException(message)

internal fun openFlags(options: Array<out OpenOption>): Int {
    val writes = StandardOpenOption.WRITE in options || StandardOpenOption.APPEND in options
    var flags = if (!writes) O_RDONLY else if (StandardOpenOption.READ in options) O_RDWR else O_WRONLY
    if (writes && StandardOpenOption.CREATE_NEW in options) flags = flags or O_CREAT or O_EXCL
    if (writes && StandardOpenOption.CREATE in options) flags = flags or O_CREAT
    if (writes && StandardOpenOption.TRUNCATE_EXISTING in options) flags = flags or O_TRUNC
    if (StandardOpenOption.APPEND in options) flags = flags or platform.posix.O_APPEND
    if (LinkOption.NOFOLLOW_LINKS in options) flags = flags or O_NOFOLLOW
    return flags
}

class Path private constructor(private val text: String) : Comparable<Path> {
    val fileName: Path? get() = Path(text.substringAfterLast('/'))
    val parent: Path? get() = text.substringBeforeLast('/', "").ifEmpty { if (text.startsWith('/') && text.length > 1) "/" else null }?.let(::Path)

    fun resolve(other: String): Path = if (other.startsWith('/')) Path(other) else Path("${text.removeSuffix("/")}/$other")
    fun resolve(other: Path): Path = resolve(other.text)
    fun resolveSibling(other: String): Path = parent?.resolve(other) ?: Path(other)
    fun toFile(): File = File(text)

    fun toRealPath(): Path = memScoped {
        val buffer = allocArray<ByteVar>(PATH_MAX + 1)
        Path(realpath(text, buffer)?.toKString() ?: throw posixFailure("resolve", text))
    }

    override fun compareTo(other: Path): Int = text.compareTo(other.text)
    override fun equals(other: Any?): Boolean = other is Path && other.text == text
    override fun hashCode(): Int = text.hashCode()
    override fun toString(): String = text

    companion object {
        fun of(path: String): Path = Path(File(path).path)
    }
}

class DirectoryStream internal constructor(private val entries: List<Path>) : Iterable<Path>, java.io.Closeable {
    override fun iterator(): Iterator<Path> = entries.iterator()
    override fun close() = Unit
}

abstract class SimpleFileVisitor<T> {
    open fun preVisitDirectory(directory: T, attrs: BasicFileAttributes): FileVisitResult = FileVisitResult.CONTINUE
    open fun visitFile(file: T, attrs: BasicFileAttributes): FileVisitResult = FileVisitResult.CONTINUE
    open fun visitFileFailed(file: T, failure: IOException): FileVisitResult = throw failure

    open fun postVisitDirectory(directory: T, failure: IOException?): FileVisitResult {
        if (failure != null) throw failure
        return FileVisitResult.CONTINUE
    }
}

object Files {
    private fun follows(options: Array<out LinkOption>) = LinkOption.NOFOLLOW_LINKS !in options

    internal fun attributes(path: String, followLinks: Boolean): BasicFileAttributes? = memScoped {
        val info = alloc<stat>()
        val result = if (followLinks) stat(path, info.ptr) else lstat(path, info.ptr)
        if (result != 0) return null
        val type = info.st_mode.toInt() and S_IFMT
        BasicFileAttributes(type == S_IFREG, type == S_IFDIR, info.st_size, info.st_mtimespec.tv_sec * 1000 + info.st_mtimespec.tv_nsec / 1_000_000)
    }

    internal fun names(path: String): List<String>? {
        val directory = opendir(path) ?: return null
        try {
            return buildList {
                while (true) {
                    val name = readdir(directory)?.pointed?.d_name?.toKString() ?: break
                    if (name != "." && name != "..") add(name)
                }
            }
        } finally {
            closedir(directory)
        }
    }

    internal fun freeSpace(path: String): Long {
        val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(path, null)
        return (attributes?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L
    }

    fun exists(path: Path, vararg options: LinkOption): Boolean = attributes(path.toString(), follows(options)) != null
    fun isDirectory(path: Path, vararg options: LinkOption): Boolean = attributes(path.toString(), follows(options))?.isDirectory == true
    fun isRegularFile(path: Path, vararg options: LinkOption): Boolean = attributes(path.toString(), follows(options))?.isRegularFile == true
    fun size(path: Path): Long = attributes(path.toString(), followLinks = true)?.size ?: throw NoSuchFileException(path.toString())

    fun createDirectory(path: Path): Path = path.also { if (mkdir(it.toString(), DIRECTORY_MODE.convert()) != 0) throw posixFailure("create", it.toString()) }

    fun createDirectories(path: Path): Path {
        if (!path.toFile().mkdirs() && !isDirectory(path)) throw posixFailure("create", path.toString())
        return path
    }

    fun createFile(path: Path): Path = path.also { FileHandle.open(it.toString(), O_WRONLY or O_CREAT or O_EXCL).close() }

    fun delete(path: Path) { if (remove(path.toString()) != 0) throw posixFailure("delete", path.toString()) }

    fun deleteIfExists(path: Path): Boolean {
        if (remove(path.toString()) == 0) return true
        if (platform.posix.errno == platform.posix.ENOENT) return false
        throw posixFailure("delete", path.toString())
    }

    /** 同一目录里的替换由系统保证原子 */
    fun move(source: Path, target: Path, vararg options: CopyOption): Path {
        if (StandardCopyOption.REPLACE_EXISTING !in options && StandardCopyOption.ATOMIC_MOVE !in options && exists(target)) {
            throw FileAlreadyExistsException(target.toString())
        }
        if (platform.posix.rename(source.toString(), target.toString()) != 0) throw posixFailure("move", source.toString())
        return target
    }

    fun newDirectoryStream(path: Path, glob: String = "*"): DirectoryStream {
        val names = names(path.toString()) ?: throw posixFailure("list", path.toString())
        val parts = glob.split('*')
        val pattern = Regex(parts.joinToString(".*") { Regex.escape(it) })
        return DirectoryStream(names.filter(pattern::matches).sorted().map(path::resolve))
    }

    fun newByteChannel(path: Path, vararg options: OpenOption): SeekableByteChannel = FileChannel.open(path, *options)

    fun walkFileTree(start: Path, visitor: SimpleFileVisitor<Path>): Path = start.also { walk(it, visitor) }

    private fun walk(path: Path, visitor: SimpleFileVisitor<Path>): Boolean {
        val attributes = attributes(path.toString(), followLinks = false)
        val result = when {
            attributes == null -> visitor.visitFileFailed(path, NoSuchFileException(path.toString()))
            !attributes.isDirectory -> visitor.visitFile(path, attributes)
            visitor.preVisitDirectory(path, attributes) == FileVisitResult.TERMINATE -> FileVisitResult.TERMINATE
            else -> {
                for (child in newDirectoryStream(path)) if (!walk(child, visitor)) return false
                visitor.postVisitDirectory(path, null)
            }
        }
        return result == FileVisitResult.CONTINUE
    }
}
