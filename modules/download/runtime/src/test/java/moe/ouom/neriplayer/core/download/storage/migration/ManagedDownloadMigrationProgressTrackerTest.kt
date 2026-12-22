package moe.ouom.neriplayer.core.download.storage.migration

import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressTracker
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedMigrationProgressEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.core.download.MigrationCleanupStep
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationStage
import moe.ouom.neriplayer.core.download.storage.migration.progress.mergeMigrationProgressFloor
import moe.ouom.neriplayer.core.download.storage.migration.progress.selectMigrationProgressCheckpoint
import moe.ouom.neriplayer.core.download.storage.migration.progress.shouldPublishMigrationProgress
import moe.ouom.neriplayer.core.download.storage.migration.progress.updateMigrationProgressThrottleState

class ManagedDownloadMigrationProgressTrackerTest {
    @Test
    fun `durable copy seeds are not counted twice when resumed`() {
        val updates = mutableListOf<MigrationProgress>()
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 3,
            totalBytes = 30L,
            metadataFilesTotal = 0,
            onProgress = updates::add
        )
        val first = entry("first.mp3", 10L)
        val second = entry("second.mp3", 10L)
        val third = entry("third.mp3", 10L)

        tracker.seedCompletedCopies(listOf(first, second))
        tracker.startCopy(first)
        tracker.onCopyProgress(first, first.sizeBytes)
        tracker.completeCopy(first)

        assertEquals(2, updates.last().copiedFiles)
        assertEquals(20L, updates.last().copiedBytes)

        tracker.startCopy(third)
        tracker.completeCopy(third)
        tracker.finishAll()

        assertEquals(3, updates.last().copiedFiles)
        assertEquals(30L, updates.last().copiedBytes)
    }

    @Test
    fun `durable verification seeds are not counted twice when resumed`() {
        val updates = mutableListOf<MigrationProgress>()
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 2,
            totalBytes = 20L,
            metadataFilesTotal = 0,
            onProgress = updates::add
        )
        val first = entry("first.mp3", 10L)
        val second = entry("second.mp3", 10L)

        tracker.startVerification(listOf(first, second))
        tracker.seedVerifiedEntries(listOf(first))
        tracker.startVerificationEntry(first)
        tracker.finishVerification(first)

        assertEquals(1, updates.last().verificationFilesProcessed)
        assertEquals(10L, updates.last().verifiedBytes)

        tracker.startVerificationEntry(second)
        tracker.finishVerification(second)

        assertEquals(2, updates.last().verificationFilesProcessed)
        assertEquals(20L, updates.last().verifiedBytes)
    }

    @Test
    fun `new cleanup batch resets processed count even when totals match`() {
        val updates = mutableListOf<MigrationProgress>()
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 4,
            totalBytes = 40L,
            metadataFilesTotal = 0,
            onProgress = updates::add
        )

        tracker.startCleanup(totalEntries = 2, fileName = "backup-a")
        tracker.finishCleanup("backup-a")
        tracker.startCleanup(totalEntries = 2, fileName = "backup-b")
        tracker.finishCleanup("backup-b")
        assertEquals(2, updates.last().cleanupFilesProcessed)

        // null is the cleanup-batch marker used before source cleanup
        tracker.startCleanup(totalEntries = 2, fileName = null)
        assertEquals(0, updates.last().cleanupFilesProcessed)
        tracker.finishCleanup("source-a")
        tracker.finishCleanup("source-b")

        assertEquals(2, updates.last().cleanupFilesProcessed)
        assertEquals(2, updates.last().cleanupFilesTotal)
    }

    @Test
    fun `processed files does not double count metadata across later stages`() {
        val updates = mutableListOf<MigrationProgress>()
        var nowMs = 0L
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 4,
            totalBytes = 40L,
            metadataFilesTotal = 1,
            onProgress = updates::add,
            nowMs = { nowMs }
        )
        val copiedEntries = listOf(
            entry("audio.mp3", 10L),
            entry("audio.npmeta.json", 10L),
            entry("cover.jpg", 10L)
        )

        copiedEntries.forEach { copied ->
            nowMs += 1_000L
            tracker.startCopy(copied)
            nowMs += 1_000L
            tracker.completeCopy(copied)
        }
        assertEquals(3, updates.last().processedFiles)

        nowMs += 1_000L
        tracker.startRewrite("audio.npmeta.json")
        nowMs += 1_000L
        tracker.finishRewrite("audio.npmeta.json")
        assertEquals(3, updates.last().processedFiles)
        assertEquals(1, updates.last().stageProcessed)
        assertEquals(1, updates.last().stageTotal)

        nowMs += 1_000L
        tracker.startVerification(copiedEntries)
        assertEquals(3, updates.last().processedFiles)
        assertEquals(0, updates.last().stageProcessed)
        assertEquals(3, updates.last().stageTotal)

        nowMs += 1_000L
        tracker.startCleanup(totalEntries = copiedEntries.size, fileName = null)
        assertEquals(3, updates.last().processedFiles)
        assertEquals(0, updates.last().stageProcessed)
        assertEquals(3, updates.last().stageTotal)
    }

    @Test
    fun `finishing a step and starting the next never moves the bar back`() {
        val updates = mutableListOf<MigrationProgress>()
        var clock = 0L
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 100,
            totalBytes = 0L,
            metadataFilesTotal = 0,
            onProgress = updates::add,
            nowMs = { clock += 1_000L; clock }
        )
        listOf(
            MigrationCleanupStep.CHECKING_TARGETS,
            MigrationCleanupStep.REPAIRING_METADATA,
            MigrationCleanupStep.RECHECKING_TARGETS,
            MigrationCleanupStep.DELETING_SOURCES
        ).forEach { step ->
            tracker.startCleanupStep(step, totalEntries = 100)
            repeat(100) { tracker.advanceCleanupStep("f$it") }
        }
        updates.zipWithNext().forEach { (before, after) ->
            assertTrue("${before.fraction} -> ${after.fraction}", after.fraction >= before.fraction)
        }
    }

    @Test
    fun `resumed cleanup steps move past an older cleanup floor`() {
        val updates = mutableListOf<MigrationProgress>()
        val floor = cleanupProgress(step = null, pass = 0, processed = 17, total = 4500)
        var clock = 0L
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 4500,
            totalBytes = 0L,
            metadataFilesTotal = 1000,
            onProgress = updates::add,
            nowMs = { clock += 1_000L; clock },
            initialProgress = floor
        )

        tracker.startCleanupStep(MigrationCleanupStep.CHECKING_TARGETS, totalEntries = 3500)
        tracker.advanceCleanupStep("a.mp3")
        tracker.advanceCleanupStep("b.mp3")
        assertEquals(MigrationCleanupStep.CHECKING_TARGETS, updates.last().cleanupStep)
        assertEquals(2, updates.last().stageProcessed)
        assertEquals(3500, updates.last().stageTotal)

        tracker.startCleanupStep(MigrationCleanupStep.REPAIRING_METADATA, totalEntries = 235)
        repeat(235) { tracker.advanceCleanupStep("song$it.npmeta.json") }
        assertEquals(MigrationCleanupStep.REPAIRING_METADATA, updates.last().cleanupStep)
        assertEquals(235, updates.last().stageProcessed)
        assertEquals(235, updates.last().stageTotal)

        tracker.startCleanupStep(MigrationCleanupStep.DELETING_SOURCES, totalEntries = 2970)
        tracker.startCleanup(totalEntries = 2970, fileName = null)
        tracker.finishCleanup("a.mp3")
        assertEquals(MigrationCleanupStep.DELETING_SOURCES, updates.last().cleanupStep)
        assertEquals(1, updates.last().stageProcessed)
        assertEquals(2970, updates.last().stageTotal)
        val fractions = updates.filter { it.cleanupPass == 1 }.map { it.fraction }
        assertEquals(fractions.sorted(), fractions)
    }

    @Test
    fun `a newer resume pass is not held back by the previous pass`() {
        val older = cleanupProgress(MigrationCleanupStep.DELETING_SOURCES, pass = 1, processed = 900, total = 1000)
        val newer = cleanupProgress(MigrationCleanupStep.CHECKING_TARGETS, pass = 2, processed = 5, total = 3500)

        val merged = mergeMigrationProgressFloor(floor = older, current = newer)

        assertEquals(2, merged.cleanupPass)
        assertEquals(MigrationCleanupStep.CHECKING_TARGETS, merged.cleanupStep)
        assertEquals(5, merged.cleanupFilesProcessed)
        assertEquals(3500, merged.cleanupFilesTotal)
        // 旧一轮的进度晚到时不能把新一轮的显示拉回去
        assertEquals(newer.cleanupStep, mergeMigrationProgressFloor(floor = newer, current = older).cleanupStep)
        assertEquals(2, mergeMigrationProgressFloor(floor = newer, current = older).cleanupPass)
    }

    @Test
    fun `a later run's plain cleanup replaces an earlier stepped floor and not the reverse`() {
        val stepped = cleanupProgress(MigrationCleanupStep.DELETING_SOURCES, pass = 1, processed = 900, total = 1000)
        val laterPlain = cleanupProgress(step = null, pass = 2, processed = 3, total = 4500)
        val stalePlain = cleanupProgress(step = null, pass = 0, processed = 17, total = 4500)

        val merged = mergeMigrationProgressFloor(floor = stepped, current = laterPlain)
        assertEquals(null, merged.cleanupStep)
        assertEquals(3, merged.cleanupFilesProcessed)
        assertEquals(4500, merged.cleanupFilesTotal)

        // 上一个 Worker 晚到的普通清理进度不能顶掉新一轮的步骤进度
        val kept = mergeMigrationProgressFloor(floor = stepped, current = stalePlain)
        assertEquals(MigrationCleanupStep.DELETING_SOURCES, kept.cleanupStep)
        assertEquals(900, kept.cleanupFilesProcessed)
        assertEquals(1, kept.cleanupPass)
    }

    @Test
    fun `a restart never moves the bar backwards`() {
        val updates = mutableListOf<MigrationProgress>()
        val floor = cleanupProgress(MigrationCleanupStep.DELETING_SOURCES, pass = 1, processed = 900, total = 1000)
        var clock = 0L
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 4500,
            totalBytes = 0L,
            metadataFilesTotal = 1000,
            onProgress = updates::add,
            nowMs = { clock += 1_000L; clock },
            initialProgress = floor
        )

        tracker.startCleanupStep(MigrationCleanupStep.CHECKING_TARGETS, totalEntries = 3500)
        tracker.advanceCleanupStep("a.mp3")

        assertEquals(2, updates.last().cleanupPass)
        assertEquals(MigrationCleanupStep.CHECKING_TARGETS, updates.last().cleanupStep)
        assertEquals(1, updates.last().stageProcessed)
        updates.forEach { assertTrue(it.fraction >= floor.fraction) }
    }

    @Test
    fun `a finished floor from a failed cleanup does not hold back the retry`() {
        val finished = cleanupProgress(step = null, pass = 1, processed = 0, total = 0)
            .copy(stage = MigrationStage.FINALIZING)
        var clock = 0L
        val updates = mutableListOf<MigrationProgress>()
        val tracker = ManagedDownloadMigrationProgressTracker(
            totalFiles = 4500,
            totalBytes = 0L,
            metadataFilesTotal = 1000,
            onProgress = updates::add,
            nowMs = { clock += 1_000L; clock },
            initialProgress = finished
        )

        tracker.startCleanupStep(MigrationCleanupStep.CHECKING_TARGETS, totalEntries = 3500)
        tracker.advanceCleanupStep("a.mp3")

        assertEquals(MigrationStage.CLEANING_UP, updates.last().stage)
        assertEquals(1, updates.last().stageProcessed)
        assertTrue(updates.last().fraction < 1f)
    }

    @Test
    fun `checkpoint selection prefers the newer run whatever the read order`() {
        val finishedA = cleanupProgress(step = null, pass = 1, processed = 0, total = 0)
            .copy(stage = MigrationStage.FINALIZING)
        val deletingB = cleanupProgress(MigrationCleanupStep.DELETING_SOURCES, pass = 2, processed = 900, total = 1000)

        listOf(listOf(finishedA, deletingB), listOf(deletingB, finishedA), listOf(null, deletingB, finishedA))
            .forEach { order ->
                val selected = checkNotNull(
                    selectMigrationProgressCheckpoint(order.indices.map(Int::toString)) { order[it.toInt()] }
                )
                assertEquals(MigrationStage.CLEANING_UP, selected.stage)
                assertEquals(2, selected.cleanupPass)
                assertTrue(selected.fraction < 1f)
            }
    }

    @Test
    fun `an older finished run never relabels a newer copying run as done`() {
        val finishedA = cleanupProgress(step = null, pass = 1, processed = 0, total = 0)
            .copy(stage = MigrationStage.FINALIZING, fractionFloor = 0.5f)
        val copyingB = cleanupProgress(step = null, pass = 2, processed = 0, total = 0)
            .copy(stage = MigrationStage.COPYING, copiedFiles = 400, copiedBytes = 0L)

        listOf(listOf(finishedA, copyingB), listOf(copyingB, finishedA)).forEach { order ->
            val selected = checkNotNull(
                selectMigrationProgressCheckpoint(order.indices.map(Int::toString)) { order[it.toInt()] }
            )
            assertEquals(MigrationStage.COPYING, selected.stage)
            assertEquals(2, selected.cleanupPass)
            assertEquals(0.5f, selected.fractionFloor)
        }
        // 同样的两份进度直接合并，也不能让旧一轮的"已完成"顶掉新一轮
        assertEquals(MigrationStage.COPYING, mergeMigrationProgressFloor(floor = copyingB, current = finishedA).stage)
    }

    @Test
    fun `within one run the finished state wins whatever order the checkpoints come in`() {
        val cleaning = cleanupProgress(step = MigrationCleanupStep.DELETING_SOURCES, pass = 0, processed = 3, total = 5)
        val finished = cleaning.copy(stage = MigrationStage.FINALIZING)
        listOf(listOf(cleaning, finished), listOf(finished, cleaning)).forEach { order ->
            val selected = checkNotNull(
                selectMigrationProgressCheckpoint(order.indices.map(Int::toString)) { order[it.toInt()] }
            )
            assertEquals(MigrationStage.FINALIZING, selected.stage)
        }
        assertEquals(MigrationStage.FINALIZING, mergeMigrationProgressFloor(floor = finished, current = cleaning).stage)
    }

    @Test
    fun `a newer run copying again is shown instead of the older run's cleanup step`() {
        val olderCleanup = cleanupProgress(step = MigrationCleanupStep.DELETING_SOURCES, pass = 1, processed = 2, total = 2)
        val newerCopy = cleanupProgress(step = null, pass = 2, processed = 0, total = 0)
            .copy(stage = MigrationStage.COPYING, copiedFiles = 1)
        val merged = mergeMigrationProgressFloor(floor = olderCleanup, current = newerCopy)
        assertEquals(MigrationStage.COPYING, merged.stage)
        assertEquals(2, merged.cleanupPass)
        assertTrue(merged.fraction >= olderCleanup.fraction)
    }

    @Test
    fun `the next run is numbered after every checkpoint`() {
        val copying = cleanupProgress(step = null, pass = 1, processed = 0, total = 0)
            .copy(stage = MigrationStage.COPYING)
        val oldCleanup = cleanupProgress(MigrationCleanupStep.DELETING_SOURCES, pass = 3, processed = 1, total = 10)

        val selected = checkNotNull(
            selectMigrationProgressCheckpoint(listOf("a", "b")) { if (it == "a") oldCleanup else copying }
        )

        assertEquals(3, selected.cleanupPass)
    }

    @Test
    fun `a cleanup step switch is never throttled away`() {
        val checking = cleanupProgress(MigrationCleanupStep.CHECKING_TARGETS, pass = 1, processed = 3500, total = 3500)
        val repairing = cleanupProgress(MigrationCleanupStep.REPAIRING_METADATA, pass = 1, processed = 0, total = 235)
        val state = updateMigrationProgressThrottleState(checking, nowMs = 1_000L)

        assertTrue(
            shouldPublishMigrationProgress(
                progress = repairing,
                nowMs = 1_100L,
                state = state,
                minIntervalMs = 5_000L,
                percentDelta = 1
            )
        )
    }

    @Test
    fun `cleanup step survives the work data round trip`() {
        val progress = cleanupProgress(MigrationCleanupStep.RECHECKING_TARGETS, pass = 3, processed = 7, total = 3500)

            .copy(fractionFloor = 0.985f)
        val restored = checkNotNull(migrationProgressFromWorkData(migrationProgressToWorkData(progress)))

        assertEquals(0.985f, restored.fractionFloor)
        assertEquals(MigrationCleanupStep.RECHECKING_TARGETS, restored.cleanupStep)
        assertEquals(3, restored.cleanupPass)
        assertEquals(7, restored.stageProcessed)
        assertEquals(3500, restored.stageTotal)
    }

    private fun cleanupProgress(
        step: MigrationCleanupStep?,
        pass: Int,
        processed: Int,
        total: Int
    ) = MigrationProgress(
        stage = MigrationStage.CLEANING_UP,
        totalFiles = 4500,
        processedFiles = 4500,
        copiedFiles = 4500,
        copiedBytes = 0L,
        totalBytes = 0L,
        metadataFilesProcessed = 0,
        metadataFilesTotal = 1000,
        cleanupFilesProcessed = processed,
        cleanupFilesTotal = total,
        cleanupStep = step,
        cleanupPass = pass
    )

    private fun entry(name: String, sizeBytes: Long): ManagedMigrationProgressEntry {
        return ManagedMigrationProgressEntry(
            reference = "content://source/$name",
            name = name,
            sizeBytes = sizeBytes
        )
    }
}
