package moe.ouom.neriplayer.data.local.storage.source

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackMediaCacheStorageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun oldCacheMovesAsOneStoreWithoutChangingUidOrSpanNames() {
        val storage = storage()
        write(storage.legacyDirectory, "a.uid", "identity")
        write(storage.legacyDirectory, "0/4.0.15.v3.exo", "old audio")
        write(storage.legacyDirectory, "cached_content_index.exi", "legacy index")

        val prepared = storage.prepare()

        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertFalse(prepared.migrationDeferred)
        assertFalse(storage.legacyDirectory.exists())
        assertEquals("identity", File(storage.primaryDirectory, "a.uid").readText())
        assertEquals("old audio", File(storage.primaryDirectory, "0/4.0.15.v3.exo").readText())
        assertEquals("legacy index", File(storage.primaryDirectory, "cached_content_index.exi").readText())
    }

    @Test
    fun emptyDestinationDoesNotPreventAtomicStoreMigration() {
        val storage = storage()
        assertTrue(storage.primaryDirectory.mkdirs())
        write(storage.legacyDirectory, "a.uid", "identity")

        val prepared = storage.prepare()

        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertEquals("identity", File(storage.primaryDirectory, "a.uid").readText())
        assertFalse(storage.legacyDirectory.exists())
    }

    @Test
    fun failedMoveKeepsTheOldStoreReadableAndCanBeRetried() {
        val files = temporary.newFolder("files")
        val cache = temporary.newFolder("cache")
        val storage = PlaybackMediaCacheStorage(files, cache) { _, _ -> false }
        write(storage.legacyDirectory, "a.uid", "identity")
        write(storage.legacyDirectory, "0/4.0.15.v3.exo", "old audio")

        val deferred = storage.prepare()

        assertEquals(storage.legacyDirectory, deferred.activeDirectory)
        assertTrue(deferred.migrationDeferred)
        assertEquals("old audio", File(storage.legacyDirectory, "0/4.0.15.v3.exo").readText())
        assertFalse(storage.primaryDirectory.exists())

        val retried = PlaybackMediaCacheStorage(files, cache).prepare()
        assertEquals(File(files, "media_cache"), retried.activeDirectory)
        assertEquals("identity", File(retried.activeDirectory, "a.uid").readText())
        assertFalse(storage.legacyDirectory.exists())
    }

    @Test
    fun twoPopulatedStoresAreKeptSeparateAndRecoverable() {
        val storage = storage()
        write(storage.primaryDirectory, "a.uid", "new identity")
        write(storage.primaryDirectory, "0/4.0.15.v3.exo", "new audio")
        write(storage.legacyDirectory, "b.uid", "old identity")
        write(storage.legacyDirectory, "0/4.0.15.v3.exo", "old audio")

        val prepared = storage.prepare()
        val retained = prepared.retainedDirectories.single()

        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertEquals(storage.retainedLegacyRoot, retained.parentFile)
        assertEquals("new audio", File(storage.primaryDirectory, "0/4.0.15.v3.exo").readText())
        assertEquals("old identity", File(retained, "b.uid").readText())
        assertEquals("old audio", File(retained, "0/4.0.15.v3.exo").readText())
        assertFalse(storage.legacyDirectory.exists())
        assertEquals(listOf(retained), storage.prepare().retainedDirectories)
    }

    @Test
    fun anotherOldVersionStoreDoesNotOverwritePreviouslyRetainedAudio() {
        val storage = storage()
        write(storage.primaryDirectory, "a.uid", "primary")
        write(storage.legacyDirectory, "b.uid", "first")
        val first = storage.prepare().retainedDirectories.single()
        write(storage.legacyDirectory, "b.uid", "second")

        val prepared = storage.prepare()

        assertEquals(2, prepared.retainedDirectories.size)
        assertEquals("first", File(first, "b.uid").readText())
        assertEquals(setOf("first", "second"), prepared.retainedDirectories.map { File(it, "b.uid").readText() }.toSet())
    }

    @Test
    fun failedParkingPreservesBothPopulatedStores() {
        val storage = storage(failMove = true)
        write(storage.primaryDirectory, "a.uid", "primary")
        write(storage.legacyDirectory, "b.uid", "legacy")

        val prepared = storage.prepare()

        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertEquals(listOf(storage.legacyDirectory), prepared.retainedDirectories)
        assertTrue(prepared.migrationDeferred)
        assertEquals("primary", File(storage.primaryDirectory, "a.uid").readText())
        assertEquals("legacy", File(storage.legacyDirectory, "b.uid").readText())
    }

    @Test
    fun aFileAtTheDestinationIsPreservedWhileTheLegacyDirectoryStaysActive() {
        val storage = storage()
        storage.primaryDirectory.writeText("unrelated")
        write(storage.legacyDirectory, "a.uid", "identity")

        val prepared = storage.prepare()

        assertEquals(storage.legacyDirectory, prepared.activeDirectory)
        assertTrue(prepared.migrationDeferred)
        assertEquals("unrelated", storage.primaryDirectory.readText())
        assertEquals("identity", File(storage.legacyDirectory, "a.uid").readText())
    }

    @Test
    fun aLinkedLegacyDirectoryIsNotMovedOrOpened() {
        val storage = storage()
        val outside = temporary.newFolder("outside")
        write(outside, "keep", "unrelated")
        Files.createSymbolicLink(storage.legacyDirectory.toPath(), outside.toPath())

        val prepared = storage.prepare()

        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertTrue(prepared.retainedDirectories.isEmpty())
        assertTrue(Files.isSymbolicLink(storage.legacyDirectory.toPath()))
        assertEquals("unrelated", File(outside, "keep").readText())
    }

    @Test
    fun anExistingRecoveryStoreIsRetainedForNonDestructiveImport() {
        val storage = storage()
        write(storage.primaryDirectory, "a.uid", "primary")
        write(storage.recoveryDirectory, "b.uid", "recovery")

        val prepared = storage.prepare()

        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertEquals(listOf(storage.recoveryDirectory), prepared.retainedDirectories)
        assertEquals("recovery", File(storage.recoveryDirectory, "b.uid").readText())
    }

    @Test
    fun aLinkedArchiveRootCannotRedirectMigrationOutsidePrivateStorage() {
        val storage = storage()
        val outside = temporary.newFolder("outside")
        write(storage.primaryDirectory, "a.uid", "primary")
        write(storage.legacyDirectory, "b.uid", "legacy")
        Files.createSymbolicLink(storage.retainedLegacyRoot.toPath(), outside.toPath())

        val prepared = storage.prepare()

        assertTrue(prepared.migrationDeferred)
        assertEquals(listOf(storage.legacyDirectory), prepared.retainedDirectories)
        assertTrue(outside.listFiles().orEmpty().isEmpty())
        assertEquals("legacy", File(storage.legacyDirectory, "b.uid").readText())
    }

    private fun storage(failMove: Boolean = false): PlaybackMediaCacheStorage {
        val root = temporary.newFolder()
        val files = File(root, "files").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        return if (failMove) PlaybackMediaCacheStorage(files, cache) { _, _ -> false }
        else PlaybackMediaCacheStorage(files, cache)
    }

    private fun write(directory: File, name: String, content: String) {
        val file = File(directory, name)
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        file.writeText(content)
    }
}
