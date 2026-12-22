package moe.ouom.neriplayer.core.download.storage.tree

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedDownloadTreeMutationLocksTest {
    private val executor = Executors.newFixedThreadPool(2)
    private val folder = "com.android.externalstorage.documents|primary:Music|primary:Music/${System.nanoTime()}"

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    @Test
    fun `commits of different names in one folder run at the same time`() {
        val bothInside = CountDownLatch(2)
        val first = "a.flac"
        val second = distinctStripeName(first)

        val tasks = listOf(first, second).map { name ->
            executor.submit<Boolean> {
                ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, name) {
                    bothInside.countDown()
                    bothInside.await(2, TimeUnit.SECONDS)
                }
            }
        }

        assertTrue(tasks.all { it.get(5, TimeUnit.SECONDS) })
    }

    @Test
    fun `names that differ only in case or unicode form share one lock`() {
        val composed = "Caf\u00e9.flac"
        val decomposed = "cafe\u0301.FLAC"

        assertEquals(
            ManagedDownloadTreeMutationLocks.entryName(composed),
            ManagedDownloadTreeMutationLocks.entryName(decomposed)
        )
        assertEquals(
            ManagedDownloadTreeMutationLocks.entryStripe(folder, composed),
            ManagedDownloadTreeMutationLocks.entryStripe(folder, decomposed)
        )
        assertWaitsWhileHeld(
            hold = { block -> ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, composed, block) },
            contender = { ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, decomposed) { true } }
        )
    }

    @Test
    fun `a whole-folder operation waits for a running commit`() {
        assertWaitsWhileHeld(
            hold = { block -> ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, "song.flac", block) },
            contender = { ManagedDownloadTreeMutationLocks.withFolderKeyLock(folder) { true } }
        )
    }

    @Test
    fun `a commit waits for a running whole-folder operation`() {
        assertWaitsWhileHeld(
            hold = { block -> ManagedDownloadTreeMutationLocks.withFolderKeyLock(folder, block) },
            contender = { ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, "song.flac") { true } }
        )
    }

    @Test
    fun `the folder lock holder can still commit inside the same folder`() {
        val committed = ManagedDownloadTreeMutationLocks.withFolderKeyLock(folder) {
            ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, "song.flac") {
                ManagedDownloadTreeMutationLocks.isFolderWriteLocked(folder)
            }
        }

        assertTrue(committed)
        assertFalse(ManagedDownloadTreeMutationLocks.isFolderWriteLocked(folder))
        assertEquals(0, ManagedDownloadTreeMutationLocks.folderReadLockCount(folder))
    }

    @Test
    fun `asking for the folder lock inside a commit fails instead of hanging`() {
        val error = assertThrows(IllegalStateException::class.java) {
            ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, "song.flac") {
                ManagedDownloadTreeMutationLocks.withFolderKeyLock(folder) { Unit }
            }
        }

        assertTrue(error.message.orEmpty().contains(folder))
        assertEquals(0, ManagedDownloadTreeMutationLocks.folderReadLockCount(folder))
    }

    @Test
    fun `locks are released when the block throws`() {
        assertThrows(IllegalArgumentException::class.java) {
            ManagedDownloadTreeMutationLocks.withEntryKeyLock(folder, "song.flac") {
                throw IllegalArgumentException("boom")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManagedDownloadTreeMutationLocks.withFolderKeyLock(folder) {
                throw IllegalArgumentException("boom")
            }
        }

        assertEquals(0, ManagedDownloadTreeMutationLocks.folderReadLockCount(folder))
        assertFalse(ManagedDownloadTreeMutationLocks.isFolderWriteLocked(folder))
        assertTrue(
            executor.submit<Boolean> {
                ManagedDownloadTreeMutationLocks.withFolderKeyLock(folder) { true }
            }.get(2, TimeUnit.SECONDS)
        )
    }

    @Test
    fun `only names the provider keeps unchanged may commit in parallel`() {
        listOf(
            "Bench Song 0001 - Bench Artist 01 - Bench Album 01 - netease.flac",
            "Song.flac.npmeta.json",
            "晴天 - 周杰伦 - 叶惠美 - netease.lrc",
            "Song (live).flac",
            "Song (2024 Remaster) - Artist.flac"
        ).forEach { name ->
            assertTrue(name, ManagedDownloadTreeMutationLocks.isConcurrentCommitSafeName(name))
        }
        listOf(
            "",
            " song.flac",
            "song.flac ",
            "song.",
            ".song.flac.0f8fad5b-d9cb-469f-a165-70867728950e.backup",
            ".nomedia",
            "x?.lrc",
            "a:b.flac",
            "a|b.flac",
            "tab\tname.flac",
            "song (1).lrc",
            "song (12)",
            "song\u0001.flac",
            "\uD83C.flac",
            "x\u2028t (1).lrc",
            "x\u2029t.lrc",
            "x\u0085t.lrc",
            "zero\u200Bwidth.flac",
            "rtl\u202Eflac.txt",
            "song\u115F.flac",
            "song (1)\uFE0F.flac",
            "hangul\u3164filler.flac",
            "soft\u00ADhyphen.flac",
            "mongolian\u180Bvs.flac",
            "长".repeat(67) + ".flac"
        ).forEach { name ->
            assertFalse(name, ManagedDownloadTreeMutationLocks.isConcurrentCommitSafeName(name))
        }
    }

    @Test
    fun `a commit whose final name may change holds the whole folder`() {
        listOf(
            "song (1).lrc" to true,
            "x?.lrc" to true,
            "song.lrc" to false
        ).forEach { (name, targetStateKnown) ->
            val exclusive = ManagedDownloadTreeMutationLocks.withCommitKeyLock(folder, name, targetStateKnown) {
                ManagedDownloadTreeMutationLocks.isFolderWriteLocked(folder)
            }
            assertTrue("$name known=$targetStateKnown", exclusive)
        }
        val shared = ManagedDownloadTreeMutationLocks.withCommitKeyLock(folder, "song.lrc", true) {
            ManagedDownloadTreeMutationLocks.isFolderWriteLocked(folder) to
                ManagedDownloadTreeMutationLocks.folderReadLockCount(folder)
        }
        assertEquals(false to 1, shared)
    }

    @Test
    fun `a provider numbered name waits for a parallel commit to finish`() {
        assertWaitsWhileHeld(
            hold = { block -> ManagedDownloadTreeMutationLocks.withCommitKeyLock(folder, "x.lrc", true, block) },
            contender = {
                ManagedDownloadTreeMutationLocks.withCommitKeyLock(folder, "x (1).lrc", true) { true }
            }
        )
    }

    @Test
    fun `names the file system folds together share one lock`() {
        listOf(
            "Stra\u00dfe.flac" to "STRASSE.flac",
            "\u212Aelvin.flac" to "kelvin.flac",
            "\u0130stanbul.flac" to "istanbul.flac",
            "\u03a3\u03bf\u03c6\u03b9\u03b1.flac" to "\u03c3\u03bf\u03c6\u03b9\u03b1.FLAC",
            "\uFB00.flac" to "ff.flac",
            "\u1E9E.flac" to "ss.flac",
            "\u1FB3.flac" to "\u03b1\u03b9.flac",
            "song\u115F.flac" to "song.flac",
            "song (1)\uFE0F.flac" to "song (1).flac",
            "Caf\u00e9.flac" to "cafe\u0301.flac"
        ).forEach { (first, second) ->
            assertEquals(
                "$first / $second",
                ManagedDownloadTreeMutationLocks.entryName(first),
                ManagedDownloadTreeMutationLocks.entryName(second)
            )
        }
    }

    @Test
    fun `every character keeps the same lock as its file system case fold`() {
        val table = requireNotNull(javaClass.classLoader?.getResource("casefold/nfd-casefold.tsv")).readText()
        val mismatches = table.lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val (source, folded) = line.split('\t')
                val original = String(Character.toChars(source.toInt(16)))
                val fsName = folded.split(' ').joinToString("") { String(Character.toChars(it.toInt(16))) }
                val key = ManagedDownloadTreeMutationLocks.entryName("a${original}b.flac")
                val fsKey = ManagedDownloadTreeMutationLocks.entryName("a${fsName}b.flac")
                if (key == fsKey) null else source
            }
            .toList()
        assertEquals(emptyList<String>(), mismatches)
    }

    private fun assertWaitsWhileHeld(
        hold: (() -> Unit) -> Unit,
        contender: () -> Boolean
    ) {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = executor.submit {
            hold {
                held.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue(held.await(2, TimeUnit.SECONDS))
        val waiting = executor.submit<Boolean> { contender() }

        assertThrows(TimeoutException::class.java) { waiting.get(200, TimeUnit.MILLISECONDS) }
        release.countDown()
        holder.get(2, TimeUnit.SECONDS)
        assertTrue(waiting.get(2, TimeUnit.SECONDS))
    }

    private fun distinctStripeName(first: String): String {
        val stripe = ManagedDownloadTreeMutationLocks.entryStripe(folder, first)
        return (0 until 1_000).asSequence()
            .map { index -> "song-$index.flac" }
            .first { name -> ManagedDownloadTreeMutationLocks.entryStripe(folder, name) != stripe }
    }
}
