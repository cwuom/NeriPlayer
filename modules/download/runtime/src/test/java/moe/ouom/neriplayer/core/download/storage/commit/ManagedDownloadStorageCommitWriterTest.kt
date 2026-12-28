package moe.ouom.neriplayer.core.download.storage.commit

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementPlan
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Answers.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verifyNoInteractions
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import org.junit.Assert.assertThrows

class ManagedDownloadStorageCommitWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `reuses existing lowercase directory without creating canonical duplicate`() {
        val root = tempFolder.newFolder("download")
        val lowercaseDirectory = File(root, "covers").apply { mkdirs() }

        val resolved = resolveManagedFileSubdirectory(root, "Covers")

        assertEquals(lowercaseDirectory.canonicalFile, resolved.canonicalFile)
        assertEquals(
            1,
            root.listFiles()
                ?.count { it.isDirectory && it.name.equals("Covers", ignoreCase = true) }
        )
    }

    @Test
    fun `prefers exact directory when case variants both exist`() {
        val root = tempFolder.newFolder("download")
        val exactDirectory = File(root, "Covers").apply { mkdirs() }
        File(root, "covers").mkdirs()

        val resolved = resolveManagedFileSubdirectory(root, "Covers")

        assertEquals(exactDirectory.canonicalFile, resolved.canonicalFile)
    }

    @Test
    fun `creates standard directory when no case variant exists`() {
        val root = tempFolder.newFolder("download")

        val resolved = resolveManagedFileSubdirectory(root, "Covers")

        assertTrue(resolved.isDirectory)
        assertEquals(File(root, "Covers").canonicalFile, resolved.canonicalFile)
    }

    @Test
    fun `planned absent SAF migration target does not enumerate the directory again`() {
        val registry = mock(ManagedDownloadTreeChildRegistry::class.java)
        val resolver = ManagedDownloadCommitMigrationTargetResolver(
            treeChildRegistry = registry,
            tag = "ManagedDownloadStorageCommitWriterTest"
        )
        val source = StoredEntry(
            name = "song.mp3",
            reference = "/source/song.mp3",
            mediaUri = "file:///source/song.mp3",
            localFilePath = "/source/song.mp3",
            sizeBytes = 42L,
            lastModifiedMs = 1L
        )

        val resolved = resolver.resolveTreeTarget(
            context = mock(Context::class.java),
            parent = mock(DocumentFile::class.java),
            displayName = source.name,
            sourceEntry = source,
            targetNames = emptySet(),
            targetEntry = null
        )

        assertTrue(resolved.createdNew)
        assertEquals(source.name, resolved.entry.name)
        verifyNoInteractions(registry)
    }

    @Test
    fun `known SAF target entry avoids a second child enumeration`() {
        val registry = mock(ManagedDownloadTreeChildRegistry::class.java)
        val resolver = ManagedDownloadCommitMigrationTargetResolver(
            treeChildRegistry = registry,
            tag = "ManagedDownloadStorageCommitWriterTest"
        )
        val source = StoredEntry(
            name = "song.mp3",
            reference = "content://source/song.mp3",
            mediaUri = "content://source/song.mp3",
            localFilePath = null,
            sizeBytes = 42L,
            lastModifiedMs = 1L
        )
        // 迁移重试时目标索引可能复用同一受信引用, 不需要再次查询目录
        val knownTarget = source.copy()

        val resolved = resolver.resolveTreeTarget(
            context = mock(Context::class.java),
            parent = mock(DocumentFile::class.java),
            displayName = source.name,
            sourceEntry = source,
            targetNames = setOf(source.name),
            targetEntry = knownTarget
        )

        assertTrue(!resolved.createdNew)
        assertEquals(source.name, resolved.entry.name)
        verifyNoInteractions(registry)
    }

    @Test
    fun `cached SAF write hint selects only exact non directory child`() {
        val directory = QueriedTreeChild(
            name = "song.mp3.npmeta.json",
            documentUri = mock(Uri::class.java),
            sizeBytes = null,
            lastModifiedMs = 1L,
            isDirectory = true
        )
        val target = directory.copy(
            documentUri = mock(Uri::class.java),
            sizeBytes = 12L,
            isDirectory = false
        )

        assertEquals(
            target,
            selectCachedSafWriteChild(
                displayName = target.name,
                cachedChildren = listOf(directory, target)
            )
        )
        assertNull(selectCachedSafWriteChild("missing.json", listOf(target)))
        assertNull(selectCachedSafWriteChild(target.name, null))
        assertTrue(isSafWriteTargetKnownAbsent("missing.json", listOf(target)))
        assertTrue(!isSafWriteTargetKnownAbsent(target.name, listOf(directory)))
        assertTrue(!isSafWriteTargetKnownAbsent("missing.json", null))
    }

    @Test
    fun `cached SAF absence remains an optimistic hint with a safe fallback`() {
        val target = QueriedTreeChild(
            name = "other.json",
            documentUri = mock(Uri::class.java),
            sizeBytes = 12L,
            lastModifiedMs = 1L,
            isDirectory = false
        )

        val hint = resolveCachedSafWriteHint("song.json", listOf(target))

        assertNull(hint.child)
        assertTrue(hint.targetKnownAbsent)
        assertTrue(hint.fallbackOnOptimisticCommitFailure)
    }

    @Test
    fun `provider size drift is accepted only when copied bytes read back`() {
        assertTrue(
            isSafProviderSizeDriftRecoverable(
                copiedBytes = 128L,
                reportedBytes = 64L,
                countedBytes = 128L
            )
        )
        assertTrue(
            isSafProviderSizeDriftRecoverable(
                copiedBytes = 128L,
                reportedBytes = null,
                countedBytes = null
            )
        )
        assertFalse(
            isSafProviderSizeDriftRecoverable(
                copiedBytes = 128L,
                reportedBytes = 64L,
                countedBytes = 127L
            )
        )
        assertFalse(
            isSafProviderSizeDriftRecoverable(
                copiedBytes = -1L,
                reportedBytes = 64L,
                countedBytes = 64L
            )
        )
    }

    @Test
    fun `restored SAF replacement requires the backup document identity`() {
        val expectedTarget = safEntry(
            name = "song.mp3",
            documentId = "new"
        )
        val backup = safEntry(
            name = ".np-migration-backup-song",
            documentId = "old"
        )
        val restored = safEntry(
            name = "song.mp3",
            documentId = "old",
            treeUri = false
        )

        assertTrue(
            isRestoredMigrationReplacementTarget(
                expectedTarget = expectedTarget,
                replacementBackup = backup,
                actualTarget = restored
            )
        )
    }

    @Test
    fun `restored SAF replacement rejects an unrelated document with matching metadata`() {
        val expectedTarget = safEntry(name = "song.mp3", documentId = "new")
        val backup = safEntry(
            name = ".np-migration-backup-song",
            documentId = "old",
            sizeBytes = 42L,
            lastModifiedMs = 7L
        )
        val unrelated = safEntry(
            name = "song.mp3",
            documentId = "other",
            sizeBytes = 42L,
            lastModifiedMs = 7L
        )

        assertFalse(
            isRestoredMigrationReplacementTarget(
                expectedTarget = expectedTarget,
                replacementBackup = backup,
                actualTarget = unrelated
            )
        )
    }

    @Test
    fun `file replacement backup keeps the original target fingerprint after rename`() {
        val expectedTarget = StoredEntry(
            name = "song.mp3",
            reference = "/target/song.mp3",
            mediaUri = "file:///target/song.mp3",
            localFilePath = "/target/song.mp3",
            sizeBytes = 42L,
            lastModifiedMs = 7L
        )
        val renamedBackup = expectedTarget.copy(
            name = ".np-migration-backup-song",
            reference = "/target/.np-migration-backup-song",
            mediaUri = "file:///target/.np-migration-backup-song",
            localFilePath = "/target/.np-migration-backup-song"
        )

        assertTrue(sameMigrationReplacementBackupIdentity(expectedTarget, renamedBackup))
    }

    @Test
    fun `file replacement backup rejects changed fingerprint after rename`() {
        val expectedTarget = StoredEntry(
            name = "song.mp3",
            reference = "/target/song.mp3",
            mediaUri = "file:///target/song.mp3",
            localFilePath = "/target/song.mp3",
            sizeBytes = 42L,
            lastModifiedMs = 7L
        )
        val changedBackup = expectedTarget.copy(
            name = ".np-migration-backup-song",
            reference = "/target/.np-migration-backup-song",
            mediaUri = "file:///target/.np-migration-backup-song",
            localFilePath = "/target/.np-migration-backup-song",
            lastModifiedMs = 8L
        )

        assertFalse(sameMigrationReplacementBackupIdentity(expectedTarget, changedBackup))
    }

    @Test
    fun `SAF replacement backup rejects a non intersecting document identity`() {
        val expectedTarget = safEntry(
            name = "song.mp3",
            documentId = "target"
        )
        val unrelatedBackup = safEntry(
            name = ".np-migration-backup-song",
            documentId = "other"
        )

        assertFalse(
            sameMigrationReplacementBackupIdentity(
                expectedTarget = expectedTarget,
                actualBackup = unrelatedBackup,
                expectedBackupName = unrelatedBackup.name
            )
        )
    }

    @Test
    fun `an interrupted exclusive create is cleaned up only when the leftover is provably ours`() {
        val root = tempFolder.newFolder("interrupted-create")
        val target = File(root, "song.npmeta.json")
        val marker = exclusiveCreateMarker(target)
        val content = "{\"title\":\"song\"}"
        fun key() = java.nio.file.Files.readAttributes(
            target.toPath(),
            java.nio.file.attribute.BasicFileAttributes::class.java
        ).fileKey().toString()

        // 身份已记下、内容写到一半：是自己的，删掉，名字空出来
        target.writeText("{\"title\":")
        marker.writeText(key() + "\n" + content)
        assertTrue(recoverInterruptedExclusiveCreate(target))
        assertFalse(target.exists())
        assertFalse(marker.exists())

        // 还没记身份就被杀：空文件也可能是别的应用建的，不删，改名挪开，正式名字空出来
        target.writeText("")
        val emptyFileKey = key()
        marker.writeText("\n" + content)
        // 刚被动过：可能还有应用开着在写，先不挪
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertTrue(target.exists() && marker.exists())
        target.setLastModified(System.currentTimeMillis() - 2 * SET_ASIDE_QUIET_MS)
        assertTrue(recoverInterruptedExclusiveCreate(target))
        assertFalse(target.exists())
        assertFalse(marker.exists())
        val aside = root.listFiles().orEmpty().single()
        assertTrue(aside.name.startsWith(".np-") && aside.name.endsWith(".unclaimed"))
        assertEquals(
            emptyFileKey,
            java.nio.file.Files.readAttributes(
                aside.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java
            ).fileKey().toString()
        )

        // 没有标记的空文件和这次写入无关：不动它
        target.writeText("")
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertTrue(target.exists())

        // 已经写完整（只是标记没删掉）：保留
        target.writeText(content)
        marker.writeText(key() + "\n" + content)
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertEquals(content, target.readText())
        assertFalse(marker.exists())

        // 同一个文件被原地写成别的内容：不是这次写入的半截，不动它
        target.writeText("{\"other\":1}")
        marker.writeText(key() + "\n" + content)
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertEquals("{\"other\":1}", target.readText())

        // 还没记身份而名字下是有内容的文件：不动它
        target.writeText("{\"title\":")
        marker.writeText("\n" + content)
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertTrue(target.exists())

        // 记下的身份对不上：不动它
        marker.writeText("(dev=1,ino=1)\n" + content)
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertTrue(target.exists())
    }

    @Test
    fun `a file set aside before a kill is settled on the next recovery without replacing anything`() {
        val root = tempFolder.newFolder("set-aside")
        val target = File(root, "song.npmeta.json")
        val marker = exclusiveCreateMarker(target)
        val record = SetAsideRecord(listOf(java.util.UUID.randomUUID().toString()))
        val aside = record.files(target).single()
        fun remember() = marker.writeText(record.firstLine() + "\n{\"title\":\"song\"}")
        fun settleOld(): Boolean {
            target.setLastModified(System.currentTimeMillis() - 2 * SET_ASIDE_QUIET_MS)
            return recoverInterruptedExclusiveCreate(target)
        }

        // 改名后、放回前被杀，而别的应用已经写进了内容：原名空着就放回去
        aside.writeText("theirs")
        remember()
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertEquals("theirs", target.readText())
        assertEquals("theirs", aside.readText())
        assertFalse(marker.exists())

        // 已经放回完整、只是标记没删掉：到此为止
        remember()
        assertFalse(settleOld())
        assertEquals(setOf(target.name, aside.name), root.list().orEmpty().toSet())

        // 放回时刚占住原名或写到一半就被杀：再挪开一次，接着放回，哪份都不删
        listOf("", "the").forEach { unfinished ->
            target.writeText(unfinished)
            remember()
            assertFalse(recoverInterruptedExclusiveCreate(target))
            assertEquals(unfinished, target.readText())
            assertTrue(marker.exists())
            assertFalse(settleOld())
            assertEquals("theirs", target.readText())
            assertEquals("theirs", aside.readText())
            assertFalse(marker.exists())
            val again = root.listFiles().orEmpty().single { it != target && it != aside }
            assertEquals(unfinished, again.readText())
            assertTrue(again.delete())
        }

        // 原名被别的内容占着，不论长短都不动它，要放回的内容也留着
        listOf("new", "newer content").forEach { occupant ->
            target.writeText(occupant)
            remember()
            assertFalse(settleOld())
            assertEquals(occupant, target.readText())
            assertEquals("theirs", aside.readText())
            assertFalse(marker.exists())
        }

        // 应用内别的写入正拿着这个名字的锁：什么都不动，记录留给下次
        assertTrue(target.delete())
        remember()
        moe.ouom.neriplayer.core.download.storage.backend.FileStorageMutationLocks.withTargetLockBlocking(target) {
            assertFalse(recoverInterruptedExclusiveCreate(target))
        }
        assertFalse(target.exists())
        assertTrue(marker.exists())

        // 挪开的文件一直是空的：名字空出来，空文件留着
        aside.writeText("")
        assertTrue(recoverInterruptedExclusiveCreate(target))
        assertFalse(target.exists())
        assertTrue(aside.exists())
        assertFalse(marker.exists())
        assertTrue(aside.delete())
    }

    @Test
    fun `an empty leftover is set aside again when the kill came before the rename`() {
        val root = tempFolder.newFolder("set-aside-retry")
        val target = File(root, "song.npmeta.json")
        val marker = exclusiveCreateMarker(target)
        val record = SetAsideRecord(List(2) { java.util.UUID.randomUUID().toString() })
        val (first, second) = record.files(target)
        fun remember() = marker.writeText(record.firstLine() + "\ncontent")

        // 挪了两次，后一次挪开的是前一次内容的一部分：放回完整的那份
        first.writeText("theirs")
        second.writeText("the")
        remember()
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertEquals("theirs", target.readText())

        // 后一次挪开的是别的内容：放回较新的那份
        assertTrue(target.delete())
        second.writeText("newer")
        remember()
        assertFalse(recoverInterruptedExclusiveCreate(target))
        assertEquals("newer", target.readText())
        assertTrue(first.delete() && second.delete())

        // 记了去向、还没改名就被杀，原名下的空文件还在：重新挪一次，名字空出来
        target.writeText("")
        target.setLastModified(System.currentTimeMillis() - 2 * SET_ASIDE_QUIET_MS)
        remember()
        assertTrue(recoverInterruptedExclusiveCreate(target))
        assertFalse(target.exists())
        assertFalse(marker.exists())
        assertTrue(root.list().orEmpty().single().endsWith(".unclaimed"))
    }

    @Test
    fun `set aside record survives the marker format and rejects anything else`() {
        val tokens = List(2) { java.util.UUID.randomUUID().toString() }
        listOf(tokens.take(1), tokens).map(::SetAsideRecord).forEach { record ->
            assertEquals(record, SetAsideRecord.parse(record.firstLine()))
        }
        listOf("", "(dev=1,ino=2)", "unclaimed", "unclaimed ", "unclaimed ../other").forEach { line ->
            assertNull(SetAsideRecord.parse(line))
        }
    }

    @Test
    fun `temporary names stay within the file name limit for the longest legal target`() {
        val root = tempFolder.newFolder("long-names")
        val target = File(root, "歌".repeat(85))
        assertEquals(255, target.name.toByteArray().size)
        val names = listOf(
            shortTemporaryFile(target, "${java.util.UUID.randomUUID()}.create"),
            shortTemporaryFile(target, "${java.util.UUID.randomUUID()}.replace"),
            File(exclusiveCreateMarker(target).path + ".tmp")
        )
        names.forEach { file ->
            assertTrue(file.name.startsWith("."))
            assertTrue(file.name.toByteArray().size <= 255)
            file.writeText("x")
        }
        assertEquals(exclusiveCreateMarker(target), exclusiveCreateMarker(target))
        assertFalse(exclusiveCreateMarker(target) == exclusiveCreateMarker(File(root, "other")))
    }

    @Test
    fun `guarded file replace keeps a target that changed before the swap`() {
        val root = tempFolder.newFolder("guarded-replace")
        val target = File(root, "song.npmeta.json").apply { writeText("old") }
        val known = StoredEntry(
            name = target.name,
            reference = target.absolutePath,
            mediaUri = "file://${target.absolutePath}",
            localFilePath = target.absolutePath,
            sizeBytes = target.length(),
            lastModifiedMs = target.lastModified()
        )
        val writer = ManagedDownloadStorageCommitWriter(
            mock(ManagedDownloadTreeChildRegistry::class.java),
            mock(ManagedDownloadTreeDirectories::class.java),
            "test"
        )
        val fileRoot = ManagedDownloadRootHandle.FileRoot(root)

        mockStatic(Uri::class.java, CALLS_REAL_METHODS).use { uriMock ->
            uriMock.`when`<Uri> { Uri.fromFile(org.mockito.ArgumentMatchers.any(File::class.java)) }
                .thenReturn(mock(Uri::class.java))
            try {
                writer.writeRootText(
                    mock(Context::class.java), fileRoot, target.name, "new",
                    knownTargetEntry = known,
                    existingContentGuard = { input -> input.readBytes().toString(Charsets.UTF_8) == "something else" }
                )
                fail("expected the changed target to stop the replace")
            } catch (expected: java.io.IOException) {
            }
            assertEquals("old", target.readText())
            assertEquals(listOf(target.name), root.list()!!.toList())

            writer.writeRootText(
                mock(Context::class.java), fileRoot, target.name, "new",
                knownTargetEntry = known,
                existingContentGuard = { input -> input.readBytes().toString(Charsets.UTF_8) == "old" }
            )
            assertEquals("new", target.readText())
            assertEquals(listOf(target.name), root.list()!!.toList())
        }
    }

    @Test
    fun `file create-only write never replaces an existing file and leaves no temporary`() {
        val root = tempFolder.newFolder("create-only")
        val target = File(root, "song.npmeta.json")
        val writer = ManagedDownloadStorageCommitWriter(
            mock(ManagedDownloadTreeChildRegistry::class.java),
            mock(ManagedDownloadTreeDirectories::class.java),
            "test"
        )
        val fileRoot = ManagedDownloadRootHandle.FileRoot(root)

        mockStatic(Uri::class.java, CALLS_REAL_METHODS).use { uriMock ->
            uriMock.`when`<Uri> { Uri.fromFile(org.mockito.ArgumentMatchers.any(File::class.java)) }
                .thenReturn(mock(Uri::class.java))
            writer.writeRootText(mock(Context::class.java), fileRoot, target.name, "first", expectedAbsent = true)
            assertEquals("first", target.readText())

            try {
                writer.writeRootText(mock(Context::class.java), fileRoot, target.name, "second", expectedAbsent = true)
                fail("expected the existing file to stop the create-only write")
            } catch (expected: java.io.IOException) {
            }
            assertEquals("first", target.readText())
            assertEquals(listOf(target.name), root.list()!!.toList())
        }
    }

    @Test
    fun `file text write refuses to recreate a known target that vanished`() {
        val root = tempFolder.newFolder("known-target")
        val target = File(root, "song.npmeta.json").apply { writeText("old") }
        val known = StoredEntry(
            name = target.name,
            reference = target.absolutePath,
            mediaUri = "file://${target.absolutePath}",
            localFilePath = target.absolutePath,
            sizeBytes = target.length(),
            lastModifiedMs = target.lastModified()
        )
        val writer = ManagedDownloadStorageCommitWriter(
            mock(ManagedDownloadTreeChildRegistry::class.java),
            mock(ManagedDownloadTreeDirectories::class.java),
            "test"
        )
        val fileRoot = ManagedDownloadRootHandle.FileRoot(root)

        mockStatic(Uri::class.java, CALLS_REAL_METHODS).use { uriMock ->
            uriMock.`when`<Uri> { Uri.fromFile(org.mockito.ArgumentMatchers.any(File::class.java)) }
                .thenReturn(mock(Uri::class.java))
            writer.writeRootText(mock(Context::class.java), fileRoot, target.name, "new", knownTargetEntry = known)
            assertEquals("new", target.readText())

            // 已知目标是别名文件时照旧按名字写，不能让旧版本的别名元数据写不进去
            val alias = File(root, "song.npmeta (1).json").apply { writeText("alias") }
            val aliasKnown = known.copy(
                name = alias.name,
                reference = alias.absolutePath,
                localFilePath = alias.absolutePath
            )
            writer.writeRootText(mock(Context::class.java), fileRoot, target.name, "again", knownTargetEntry = aliasKnown)
            assertEquals("again", target.readText())
            assertEquals("alias", alias.readText())

            target.delete()
            val vanished = runCatching {
                writer.writeRootText(mock(Context::class.java), fileRoot, target.name, "bad", knownTargetEntry = known)
            }.exceptionOrNull()
            assertTrue(vanished is IOException)
            assertFalse(target.exists())
        }
    }

    @Test
    fun `an interrupted lyric stream leaves the previous file intact and no temporary file`() {
        val root = tempFolder.newFolder("download")
        val lyrics = File(root, LYRIC_SUBDIRECTORY).apply { mkdirs() }
        val target = File(lyrics, "song.lrc").apply { writeText("original") }
        val writer = ManagedDownloadStorageCommitWriter(
            mock(ManagedDownloadTreeChildRegistry::class.java),
            mock(ManagedDownloadTreeDirectories::class.java),
            "test"
        )
        val input = object : ByteArrayInputStream("partial".toByteArray()) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (available() == 0) throw IOException("interrupted lyric stream")
                return super.read(buffer, offset, length)
            }
        }

        assertThrows(IOException::class.java) {
            writer.writeSubdirectoryStream(
                mock(Context::class.java), ManagedDownloadRootHandle.FileRoot(root),
                LYRIC_SUBDIRECTORY, target.name, "text/plain", input
            )
        }

        assertEquals(0, input.available())
        assertEquals("original", target.readText())
        assertEquals(listOf(target.name), lyrics.list().orEmpty().toList())
    }

    @Test
    fun `failed migration copy releases the reserved target for retry`() {
        val root = tempFolder.newFolder("target")
        val registry = ManagedDownloadTreeChildRegistry(Long.MIN_VALUE, 0L, 0L) {}
        val writer = ManagedDownloadStorageCommitWriter(
            registry, mock(ManagedDownloadTreeDirectories::class.java), "test"
        )
        val input = object : InputStream() {
            override fun read(): Int = throw IOException("interrupted copy")
        }
        val failure = runCatching {
            writer.writeMigrationRootStream(
                context = mock(Context::class.java),
                root = ManagedDownloadRootHandle.FileRoot(root),
                displayName = "song.mp3",
                mimeType = "audio/mpeg",
                input = input,
                sourceEntry = StoredEntry("song.mp3", "/old/song.mp3", "/old/song.mp3", null, 4L, 0L),
                targetNames = emptySet()
            )
        }.exceptionOrNull()

        assertEquals("interrupted copy", failure?.message)
        assertFalse(File(root, "song.mp3").exists())
        assertEquals("song.mp3", registry.reserveUniqueFileChildName(root, "song.mp3"))
    }

    @Test
    fun `file replacement retry accepts an existing backup after target was replaced`() {
        val root = tempFolder.newFolder("target")
        val targetFile = File(root, "song.mp3").apply {
            writeBytes("old".toByteArray())
            setLastModified(7L)
        }
        val originalTarget = StoredEntry(
            name = targetFile.name,
            reference = targetFile.absolutePath,
            mediaUri = "file://${targetFile.absolutePath}",
            localFilePath = targetFile.absolutePath,
            sizeBytes = targetFile.length(),
            lastModifiedMs = targetFile.lastModified()
        )
        val replacementPlan = ManagedMigrationReplacementPlan(
            sourceReference = "/source/song.mp3",
            groupIdentity = "stable:song",
            subdirectory = null,
            targetName = targetFile.name,
            targetEntry = originalTarget,
            backupName = ".np-migration-backup-song"
        )
        val backupFile = File(root, replacementPlan.backupName)
        val targetUri = Uri.parse("file://${targetFile.absolutePath}")
        val backupUri = Uri.parse("file://${backupFile.absolutePath}")
        val sourceEntry = StoredEntry(
            name = targetFile.name,
            reference = "/source/song.mp3",
            mediaUri = "file:///source/song.mp3",
            localFilePath = "/source/song.mp3",
            sizeBytes = 4L,
            lastModifiedMs = 11L
        )
        val writer = ManagedDownloadStorageCommitWriter(
            treeChildRegistry = mock(ManagedDownloadTreeChildRegistry::class.java),
            treeDirectories = mock(ManagedDownloadTreeDirectories::class.java),
            tag = "ManagedDownloadStorageCommitWriterTest"
        )
        val context = mock(Context::class.java)

        mockStatic(Uri::class.java, CALLS_REAL_METHODS).use { uriMock ->
            uriMock.`when`<Uri> { Uri.fromFile(targetFile) }
                .thenReturn(targetUri)
            uriMock.`when`<Uri> { Uri.fromFile(backupFile) }
                .thenReturn(backupUri)
            writer.writeMigrationRootStream(
                context = context,
                root = ManagedDownloadRootHandle.FileRoot(root),
                displayName = targetFile.name,
                mimeType = "audio/mpeg",
                input = ByteArrayInputStream("new!".toByteArray()),
                sourceEntry = sourceEntry,
                targetNames = setOf(targetFile.name),
                targetEntry = originalTarget,
                replacementPlan = replacementPlan
            )

            val currentTarget = StoredEntry(
                name = targetFile.name,
                reference = targetFile.absolutePath,
                mediaUri = "file://${targetFile.absolutePath}",
                localFilePath = targetFile.absolutePath,
                sizeBytes = targetFile.length(),
                lastModifiedMs = targetFile.lastModified()
            )
            val retry = writer.writeMigrationRootStream(
                context = context,
                root = ManagedDownloadRootHandle.FileRoot(root),
                displayName = targetFile.name,
                mimeType = "audio/mpeg",
                input = ByteArrayInputStream("new!".toByteArray()),
                sourceEntry = sourceEntry,
                targetNames = setOf(targetFile.name),
                targetEntry = currentTarget,
                replacementPlan = replacementPlan
            )

            assertFalse(retry.createdNew)
            assertTrue(retry.replacementBackup != null)
            assertEquals("new!", targetFile.readText())
            assertEquals(
                "old",
                backupFile.readText()
            )
        }
    }

    @Test
    fun `SAF restore never bypasses target identity when a backup is present`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/commit/" +
                "ManagedDownloadStorageCommitWriter.kt"
        ).readText()
        val restoreBody = source
            .substringAfter("fun restoreMigrationReplacement(")
            .substringBefore("private fun safDocumentUri(")
        val normalizedBody = restoreBody.replace(Regex("\\s+"), " ")

        assertTrue(
            normalizedBody.contains(
                "isSafeReplacementTargetIdentity("
            )
        )
        assertTrue(
            normalizedBody.contains(
                "expectedBackupName = backup.name"
            )
        )
        assertTrue(normalizedBody.contains("if (targetDocument == null) return null"))
    }

    @Test
    fun `replacement backup name mismatch is never accepted by an identical document`() {
        val target = safEntry(name = "song.mp3", documentId = "same")
        val renamed = target.copy(name = "foreign.mp3")

        assertFalse(
            sameMigrationReplacementBackupIdentity(
                expectedTarget = target,
                actualBackup = renamed,
                expectedBackupName = ".np-migration-backup-song"
            )
        )
    }

    private fun safEntry(
        name: String,
        documentId: String,
        sizeBytes: Long = 42L,
        lastModifiedMs: Long = 7L,
        treeUri: Boolean = true
    ): StoredEntry {
        val reference = if (treeUri) {
            "content://provider/tree/root/document/$documentId"
        } else {
            "content://provider/document/$documentId"
        }
        return StoredEntry(
            name = name,
            reference = reference,
            mediaUri = reference,
            localFilePath = null,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs
        )
    }
}
