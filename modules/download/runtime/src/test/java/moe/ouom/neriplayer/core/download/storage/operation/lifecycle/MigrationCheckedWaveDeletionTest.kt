package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationCheckedWaveDeletionTest {

    private class Files(
        val quick: (String) -> SourceRecheck? = { SourceRecheck.UNCHANGED },
        val delete: (String, Int) -> Boolean = { _, _ -> true },
        val batchable: (String) -> Boolean = { false },
        val batchDelete: (List<String>) -> Set<String> = { it.toSet() },
        val full: (String, Int) -> SourceRecheck = { _, _ -> SourceRecheck.UNCHANGED }
    ) {
        val fullChecks = ConcurrentHashMap<String, AtomicInteger>()
        val deletes = ConcurrentHashMap<String, AtomicInteger>()
        val events = ConcurrentLinkedQueue<String>()
        val retained = ConcurrentHashMap.newKeySet<String>()
        val finished = ConcurrentLinkedQueue<String>()

        val batches = ConcurrentLinkedQueue<List<String>>()

        fun run(names: List<String>, waveSize: Int) = runBlocking {
            deleteInCheckedWaves(
                items = names,
                parallelism = 4,
                waveSize = waveSize,
                prepareBatchDelete = { name -> batchable(name) },
                deleteBatch = { batch ->
                    batches += batch
                    batch.forEach { events += "delete $it" }
                    batchDelete(batch)
                },
                fullCheck = { name ->
                    events += "check $name"
                    full(name, fullChecks.getOrPut(name) { AtomicInteger() }.incrementAndGet())
                },
                quickCheck = { name -> quick(name) },
                onChanged = { name -> retained += name },
                onDeleteStarted = {},
                deleteOnce = { name ->
                    events += "delete $name"
                    delete(name, deletes.getOrPut(name) { AtomicInteger() }.incrementAndGet())
                },
                onFinished = { name -> finished += name }
            )
        }
    }

    private val names = (0 until 20).map { "f$it" }

    @Test
    fun `a wave is fully checked before any of it is deleted`() {
        val files = Files()
        val outcomes = files.run(names, waveSize = 8)

        assertTrue(outcomes.values.all { it == GuardedDeleteOutcome.DELETED })
        assertEquals(names.toSet(), outcomes.keys)
        assertEquals(names.sorted(), files.finished.sorted())
        val events = files.events.toList()
        names.chunked(8).forEach { wave ->
            val lastCheck = wave.maxOf { events.indexOf("check $it") }
            val firstDelete = wave.minOf { events.indexOf("delete $it") }
            assertTrue(lastCheck < firstDelete)
        }
        assertTrue(files.fullChecks.values.all { it.get() == 1 })
    }

    @Test
    fun `a source changed after its content check is kept`() {
        val files = Files(quick = { if (it == "f3") SourceRecheck.CHANGED else SourceRecheck.UNCHANGED })
        val outcomes = files.run(names, waveSize = 8)

        assertEquals(GuardedDeleteOutcome.CHANGED, outcomes["f3"])
        assertEquals(setOf("f3"), files.retained.toSet())
        assertFalse(files.deletes.containsKey("f3"))
        assertEquals(19, files.deletes.size)
    }

    @Test
    fun `an inconclusive attribute check repeats the content check`() {
        val files = Files(
            quick = { if (it == "f3") null else SourceRecheck.UNCHANGED },
            full = { name, n -> if (name == "f3" && n == 2) SourceRecheck.UNAVAILABLE else SourceRecheck.UNCHANGED }
        )
        val outcomes = files.run(names, waveSize = 8)

        assertEquals(2, files.fullChecks.getValue("f3").get())
        assertEquals(GuardedDeleteOutcome.UNAVAILABLE, outcomes["f3"])
        assertFalse(files.deletes.containsKey("f3"))
    }

    @Test
    fun `a retry checks the content again and never reuses the first result`() {
        val files = Files(
            delete = { name, _ -> name != "f3" && name != "f5" },
            full = { name, n -> if (name == "f3" && n == 2) SourceRecheck.CHANGED else SourceRecheck.UNCHANGED }
        )
        val outcomes = files.run(names, waveSize = 8)

        assertEquals(GuardedDeleteOutcome.CHANGED, outcomes["f3"])
        assertEquals(1, files.deletes.getValue("f3").get())
        assertEquals(GuardedDeleteOutcome.DELETE_FAILED, outcomes["f5"])
        assertEquals(3, files.deletes.getValue("f5").get())
        assertEquals(3, files.fullChecks.getValue("f5").get())
    }

    @Test
    fun `a wave goes in one batch call and only unchanged files are in it`() {
        val files = Files(
            batchable = { it != "f1" },
            quick = {
                when (it) {
                    "f3" -> SourceRecheck.CHANGED
                    "f4" -> null
                    else -> SourceRecheck.UNCHANGED
                }
            },
            full = { name, n -> if (name == "f4" && n == 2) SourceRecheck.CHANGED else SourceRecheck.UNCHANGED }
        )
        val outcomes = files.run(names, waveSize = 8)

        assertEquals(3, files.batches.size)
        val batched = files.batches.flatten().toSet()
        assertEquals(names.toSet() - setOf("f1", "f3", "f4"), batched)
        assertEquals(GuardedDeleteOutcome.DELETED, outcomes["f1"])
        assertEquals(setOf("f1"), files.deletes.keys.toSet())
        assertEquals(setOf("f3", "f4"), files.retained.toSet())
        assertEquals(names.sorted(), files.finished.sorted())
    }

    @Test
    fun `a file the batch did not delete is fully checked again before any retry`() {
        val files = Files(
            batchable = { true },
            batchDelete = { batch -> batch.toSet() - setOf("f3", "f5") },
            full = { name, n -> if (name == "f3" && n == 2) SourceRecheck.CHANGED else SourceRecheck.UNCHANGED }
        )
        val outcomes = files.run(names, waveSize = 8)

        assertEquals(GuardedDeleteOutcome.CHANGED, outcomes["f3"])
        assertFalse(files.deletes.containsKey("f3"))
        assertEquals(GuardedDeleteOutcome.DELETED, outcomes["f5"])
        assertEquals(2, files.fullChecks.getValue("f5").get())
        assertEquals(names.sorted(), files.finished.sorted())
    }

    @Test
    fun `a change seen before the batch is final even if the file looks unchanged later`() {
        val quickCalls = ConcurrentHashMap<String, AtomicInteger>()
        val files = Files(
            batchable = { true },
            quick = { name ->
                val call = quickCalls.getOrPut(name) { AtomicInteger() }.incrementAndGet()
                when {
                    name == "f3" && call == 1 -> SourceRecheck.CHANGED
                    name == "f5" && call == 1 -> SourceRecheck.UNAVAILABLE
                    else -> SourceRecheck.UNCHANGED
                }
            }
        )
        val outcomes = files.run(names, waveSize = 8)

        assertEquals(GuardedDeleteOutcome.CHANGED, outcomes["f3"])
        assertEquals(setOf("f3"), files.retained.toSet())
        assertEquals(GuardedDeleteOutcome.UNAVAILABLE, outcomes["f5"])
        assertTrue(files.deletes.isEmpty())
        assertFalse(files.batches.flatten().any { it == "f3" || it == "f5" })
    }

    private fun target(size: Long, modified: Long) = MigrationTargetLookup.Found(
        moe.ouom.neriplayer.core.download.StoredEntry(
            name = "song.mp3", reference = "/t/song.mp3", mediaUri = "/t/song.mp3", localFilePath = "/t/song.mp3",
            sizeBytes = size, lastModifiedMs = modified, isDirectory = false
        )
    )

    private fun checkContent(
        lookups: List<MigrationTargetLookup>,
        targetDigest: String = "a",
        sourceDigest: String = "a",
        expectedSource: String? = "a"
    ): Pair<MigrationSourceContentCheck, Int> = runBlocking {
        val remaining = lookups.toMutableList()
        var confirmed = 0
        checkSourceAgainstTarget(
            expectedTargetDigest = "A",
            expectedSourceDigest = expectedSource,
            lookupTarget = { remaining.removeAt(0) },
            targetDigest = { targetDigest },
            sourceDigest = { sourceDigest },
            onTargetConfirmed = { confirmed++ }
        ) to confirmed
    }

    @Test
    fun `a target that vanishes or changes while the source is read keeps the source`() {
        val present = target(10, 100)
        assertEquals(MigrationSourceContentCheck.UNCHANGED to 1, checkContent(listOf(present, present)))
        listOf(
            MigrationTargetLookup.Missing,
            MigrationTargetLookup.Unavailable,
            target(11, 100),
            target(10, 101)
        ).forEach { after ->
            assertEquals(MigrationSourceContentCheck.UNVERIFIED to 0, checkContent(listOf(present, after)))
        }
        assertEquals(
            MigrationSourceContentCheck.UNVERIFIED to 0,
            checkContent(listOf(MigrationTargetLookup.Unavailable))
        )
    }

    @Test
    fun `content check tells a changed target from a changed source`() {
        val present = target(10, 100)
        assertEquals(
            MigrationSourceContentCheck.UNVERIFIED to 0,
            checkContent(listOf(present), targetDigest = "b")
        )
        assertEquals(
            MigrationSourceContentCheck.SOURCE_CHANGED to 0,
            checkContent(listOf(present), sourceDigest = "b")
        )
        assertEquals(
            MigrationSourceContentCheck.SOURCE_CHANGED to 0,
            checkContent(listOf(present), expectedSource = null)
        )
    }

    @Test
    fun `source attributes are compared again after its content was read`() = runBlocking {
        suspend fun recheck(content: MigrationSourceContentCheck?, vararg attributes: SourceRecheck): SourceRecheck {
            val remaining = attributes.toMutableList()
            return recheckSourceAroundContent(
                attributes = { remaining.removeAt(0) },
                content = content?.let { result -> { result } }
            ).also { assertTrue(remaining.isEmpty()) }
        }
        val same = SourceRecheck.UNCHANGED
        assertEquals(same, recheck(MigrationSourceContentCheck.UNCHANGED, same, same))
        assertEquals(SourceRecheck.CHANGED, recheck(MigrationSourceContentCheck.UNCHANGED, same, SourceRecheck.CHANGED))
        assertEquals(
            SourceRecheck.UNAVAILABLE,
            recheck(MigrationSourceContentCheck.UNCHANGED, same, SourceRecheck.UNAVAILABLE)
        )
        assertEquals(SourceRecheck.CHANGED, recheck(MigrationSourceContentCheck.SOURCE_CHANGED, same))
        assertEquals(SourceRecheck.UNAVAILABLE, recheck(MigrationSourceContentCheck.UNVERIFIED, same))
        assertEquals(SourceRecheck.CHANGED, recheck(MigrationSourceContentCheck.UNCHANGED, SourceRecheck.CHANGED))
        assertEquals(same, recheck(null, same))
    }

    /** 返回是否确认，以及读了几次目标内容 */
    private fun confirmTarget(
        verified: MigrationTargetLookup.Found?,
        lookups: List<MigrationTargetLookup>,
        digest: String = "a"
    ): Pair<Boolean, Int> = runBlocking {
        val remaining = lookups.toMutableList()
        var reads = 0
        confirmVerifiedTarget(
            verified = verified?.entry,
            expectedTargetDigest = "A",
            lookupTarget = { remaining.removeAt(0) },
            targetDigest = { reads++; digest },
            onTargetConfirmed = {}
        ).also { assertTrue(remaining.isEmpty()) } to reads
    }

    @Test
    fun `an ordinary resume keeps the source when its target vanished after verification`() {
        val verified = target(10, 100)
        assertEquals(true to 0, confirmTarget(verified, listOf(target(10, 100))))
        assertEquals(false to 0, confirmTarget(verified, listOf(MigrationTargetLookup.Missing)))
        assertEquals(false to 0, confirmTarget(verified, listOf(MigrationTargetLookup.Unavailable)))
    }

    @Test
    fun `a target whose attributes moved is read again before its source is deleted`() {
        val touched = target(10, 101)
        assertEquals(true to 1, confirmTarget(target(10, 100), listOf(touched, touched)))
        assertEquals(false to 1, confirmTarget(target(10, 100), listOf(touched), digest = "b"))
        assertEquals(false to 1, confirmTarget(target(10, 100), listOf(touched, target(10, 102))))
        assertEquals(false to 1, confirmTarget(target(10, 100), listOf(touched, MigrationTargetLookup.Missing)))
        // 没有记录或拿不到修改时间时不凭属性下结论
        assertEquals(true to 1, confirmTarget(null, listOf(touched, touched)))
        assertEquals(true to 1, confirmTarget(target(10, 0), listOf(target(10, 0), target(10, 0))))
    }

    @Test
    fun `the source is not even queried when its target cannot be confirmed`() = runBlocking {
        var sourceChecks = 0
        suspend fun recheck(confirm: (suspend () -> Boolean)?) = recheckTargetThenSource(confirm) {
            sourceChecks++
            SourceRecheck.UNCHANGED
        }
        assertEquals(SourceRecheck.UNAVAILABLE, recheck { false })
        assertEquals(0, sourceChecks)
        assertEquals(SourceRecheck.UNCHANGED, recheck { true })
        assertEquals(SourceRecheck.UNCHANGED, recheck(null))
        assertEquals(2, sourceChecks)
    }
}
