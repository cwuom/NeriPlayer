package moe.ouom.neriplayer.kmp

import java.nio.file.Files
import org.junit.Assume.assumeTrue

internal actual fun temporaryDatabasePath(): String =
    Files.createTempDirectory("neri-core").resolve("test.db").also { it.parent.toFile().deleteOnExit() }.toString()

internal actual fun testEnvironment(name: String): String? = System.getenv(name)

internal actual fun markSkipped(name: String) = assumeTrue("没有设置 $name", false)

internal actual fun currentThreadId(): Long = Thread.currentThread().threadId()

internal actual fun keepRoomsPrivate() = Unit
