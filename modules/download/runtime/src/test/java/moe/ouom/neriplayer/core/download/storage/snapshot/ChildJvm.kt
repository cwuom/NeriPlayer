package moe.ouom.neriplayer.core.download.storage.snapshot

import java.io.File
import java.net.URLClassLoader
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** 堆上限只能在启动进程时指定，内存相关的场景放进单独的子进程里跑 */
internal fun runInChildJvm(
    vmOptions: List<String>,
    log: File,
    mainClass: Class<*>,
    vararg arguments: String
) {
    val command = listOf(
        File(System.getProperty("java.home"), "bin/java").absolutePath,
        *vmOptions.toTypedArray(),
        "-cp",
        childClassPath(mainClass.classLoader),
        mainClass.name
    ) + arguments
    val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start()
    try {
        assertTrue("Child process timed out", process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(log.readText(), 0, process.exitValue())
    } finally {
        if (process.isAlive) process.destroyForcibly()
        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
    }
}

private fun childClassPath(classLoader: ClassLoader?): String {
    val entries = linkedSetOf<String>()
    entries += requireNotNull(System.getProperty("java.class.path"))
        .split(File.pathSeparator)
        .filter(String::isNotBlank)
    generateSequence(classLoader) { it.parent }.filterIsInstance<URLClassLoader>().forEach { loader ->
        loader.urLs.filter { it.protocol == "file" }.forEach { entries += File(it.toURI()).absolutePath }
    }
    return entries.joinToString(File.pathSeparator)
}
