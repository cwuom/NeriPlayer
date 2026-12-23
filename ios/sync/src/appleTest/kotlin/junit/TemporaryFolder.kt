@file:Suppress("PackageDirectoryMismatch")

package org.junit.rules

import java.io.File

/** 每个测试对象一个目录，都放在同一处，下一次运行开始时整个清掉 */
class TemporaryFolder {
    val root: File by lazy { File.createTempFile("junit", "", home).also { it.delete(); it.mkdirs() } }

    fun newFolder(): File = File.createTempFile("folder", "", root).also { it.delete(); it.mkdirs() }
    fun newFolder(vararg names: String): File = names.fold(root) { parent, name -> parent.resolve(name) }.also { check(it.mkdirs()) { "$it already exists" } }
    fun newFile(): File = File.createTempFile("file", "", root)
    fun newFile(name: String): File = root.resolve(name).also { check(it.createNewFile()) { "$it already exists" } }

    private companion object {
        /** 几组测试会同时跑，每个进程用自己的；上次留下的由下一次清掉 */
        val home: File = File(platform.Foundation.NSTemporaryDirectory(), "neri-sync-tests").let { all ->
            all.listFiles()?.filterNot { isRunning(it.name) }?.forEach { it.deleteRecursively() }
            File(all, platform.posix.getpid().toString()).also { it.deleteRecursively(); it.mkdirs() }
        }

        private fun isRunning(process: String) = process.toIntOrNull()?.let { platform.posix.kill(it, 0) == 0 } ?: false
    }
}
