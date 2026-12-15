package moe.ouom.neriplayer.core.player.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/** 端口方法与顶层实现同名，回归保护：转发必须落到顶层实现，不能递归调用自己 */
class AudioDownloadManagerTransferPortTest {
    @Test
    fun `working file bytes are read from the file instead of recursing`() {
        val directory = Files.createTempDirectory("transfer-port").toFile()
        try {
            val file = File(directory, "song.part").apply { writeBytes(ByteArray(7)) }

            assertEquals(7L, AudioDownloadManagerTransferPort.resolveWorkingFileBytes(file))
            assertEquals(0L, AudioDownloadManagerTransferPort.resolveWorkingFileBytes(null))
            assertEquals(0L, AudioDownloadManagerTransferPort.resolveWorkingFileBytes(File(directory, "missing")))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `storage space owner key is built by the top level implementation`() {
        val file = File("/tmp/neri/song.part")

        assertEquals(
            "download-output:op-1#3:netease:42:${file.absolutePath}",
            AudioDownloadManagerTransferPort.storageSpaceOwnerKey(
                operationId = " op-1 ",
                attemptId = 3L,
                songKey = "netease:42",
                file = file
            )
        )
        assertEquals(
            "download-output:anonymous#0:netease:42:${file.absolutePath}",
            AudioDownloadManagerTransferPort.storageSpaceOwnerKey(
                operationId = null,
                attemptId = null,
                songKey = "netease:42",
                file = file
            )
        )
    }
}
