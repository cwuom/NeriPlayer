@file:Suppress("PackageDirectoryMismatch")

package java.nio.file.attribute

class BasicFileAttributes internal constructor(val isRegularFile: Boolean, val isDirectory: Boolean, val size: Long, internal val modifiedMs: Long)
