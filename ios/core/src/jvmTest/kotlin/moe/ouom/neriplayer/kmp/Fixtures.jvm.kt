package moe.ouom.neriplayer.kmp

import java.nio.file.Files

internal actual fun temporaryDatabasePath(): String =
    Files.createTempDirectory("neri-core").resolve("test.db").also { it.parent.toFile().deleteOnExit() }.toString()

internal actual fun testEnvironment(name: String): String? = System.getenv(name)

internal actual fun currentThreadId(): Long = Thread.currentThread().threadId()

internal actual fun keepRoomsPrivate() = Unit
