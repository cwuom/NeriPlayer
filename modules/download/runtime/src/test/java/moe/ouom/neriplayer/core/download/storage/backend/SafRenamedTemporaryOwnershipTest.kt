package moe.ouom.neriplayer.core.download.storage.backend

import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend.OwnedRenamedTemporary
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 临时文件改名到目标名的调用失败后，回滚只能删除 URI 证明是自己的文件；
 * 目标名空着时才把备份改回原名，被占时什么都不动
 */
class SafRenamedTemporaryOwnershipTest {
    @Test
    fun `temporary uri already carrying the target name is ours`() {
        assertEquals(
            OwnedRenamedTemporary.RenamedInPlace,
            classifyUnconfirmedSafRename("song.npmeta.json", "song.npmeta.json", targetNameTaken = true)
        )
    }

    @Test
    fun `temporary uri still carrying its own name means nothing was renamed`() {
        assertEquals(
            OwnedRenamedTemporary.NotRenamed,
            classifyUnconfirmedSafRename(".npdl_tmp_v2_abc", "song.npmeta.json", targetNameTaken = true)
        )
    }

    @Test
    fun `a free target name lets the backup come back`() {
        assertEquals(
            OwnedRenamedTemporary.NameFree,
            classifyUnconfirmedSafRename(null, "song.npmeta.json", targetNameTaken = false)
        )
    }

    @Test
    fun `a taken target name with a vanished temporary uri is never deleted`() {
        assertEquals(
            OwnedRenamedTemporary.NameTakenUnproven,
            classifyUnconfirmedSafRename(null, "song.npmeta.json", targetNameTaken = true)
        )
    }
}
