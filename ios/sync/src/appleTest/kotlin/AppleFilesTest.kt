package moe.ouom.neriplayer.kmp.jdk

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class AppleFilesTest {
    private fun folder() = File(platform.Foundation.NSTemporaryDirectory(), "files-" + java.io.randomName()).also { it.mkdirs() }

    /** 同步会同时写很多临时文件，名字撞了就会读到别人的内容 */
    @Test
    fun parallelTemporaryFilesNeverShareAName() = runTest {
        val folder = folder()
        val names = List(8) {
            async(Dispatchers.Default) { List(400) { File.createTempFile("t-", ".tmp", folder).name } }
        }.awaitAll().flatten()
        assertEquals(names.size, names.toSet().size)
        assertEquals(names.size, folder.list()?.size)
        folder.deleteRecursively()
    }

    @Test
    fun creatingAnExistingFileSaysNoInsteadOfFailing() {
        val folder = folder()
        val file = File(folder, "a")
        assertTrue(file.createNewFile())
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertFalse(file.createNewFile())
        assertEquals(3, file.length())
        assertFailsWith<IOException> { File(folder, "missing/a").createNewFile() }
        folder.deleteRecursively()
    }
}
