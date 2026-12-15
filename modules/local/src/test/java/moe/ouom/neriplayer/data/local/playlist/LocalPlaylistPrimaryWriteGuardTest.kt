package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistLegacyStorage
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistNormalization
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistWritePolicy
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class LocalPlaylistPrimaryWriteGuardTest : LocalPlaylistRepositoryTestSupport() {

    private val storage: LocalPlaylistStorage = mock(LocalPlaylistStorage::class.java)

    @Test
    fun `a corrupt primary that cannot be quarantined is never overwritten`() {
        val policy = LocalPlaylistWritePolicy(roomAvailable = false)
        val legacyStorage = legacyStorage(policy)
        policy.requirePrimaryQuarantine()
        doAnswer { throw IOException("quarantine directory is read-only") }.`when`(storage).quarantinePrimary()

        val failure = assertThrows(IOException::class.java) {
            legacyStorage.persistToDisk(emptyList(), serialized = "[]")
        }

        assertEquals("Corrupt playlist storage could not be quarantined", failure.message)
        verify(storage, never()).commit(anyString(), anyBoolean(), anyBoolean())
        assertTrue(policy.corruptPrimaryNeedsQuarantine)
        assertTrue(policy.preserveBackupOnNextWrite)
    }

    @Test
    fun `a quarantined corrupt primary is replaced while the backup is preserved`() {
        val policy = LocalPlaylistWritePolicy(roomAvailable = false)
        val legacyStorage = legacyStorage(policy)
        policy.requirePrimaryQuarantine()
        policy.preserveBackup()
        doReturn(File(tempFolder.root, "local_playlists.json.corrupt")).`when`(storage).quarantinePrimary()

        legacyStorage.persistToDisk(emptyList(), serialized = "[]")

        val order = inOrder(storage)
        order.verify(storage).quarantinePrimary()
        order.verify(storage).commit("[]", false, false)
        assertFalse(policy.corruptPrimaryNeedsQuarantine)
        assertFalse(policy.preserveBackupOnNextWrite)
    }

    @Test
    fun `a pending backup replacement applies to the next write only`() {
        val policy = LocalPlaylistWritePolicy(roomAvailable = false)
        val legacyStorage = legacyStorage(policy)
        policy.replaceBackup()

        legacyStorage.persistToDisk(emptyList(), serialized = "[\"first\"]")
        legacyStorage.persistToDisk(emptyList(), serialized = "[\"second\"]")

        verify(storage).commit("[\"first\"]", true, true)
        verify(storage).commit("[\"second\"]", true, false)
        verify(storage, never()).quarantinePrimary()
        assertFalse(policy.replaceBackupOnNextWrite)
    }

    private fun legacyStorage(policy: LocalPlaylistWritePolicy) = LocalPlaylistLegacyStorage(
        storage = storage,
        gson = Gson(),
        writePolicy = policy,
        normalization = LocalPlaylistNormalization(mockContext()) { it }
    )
}
