package moe.ouom.neriplayer.mod.runtime

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModTask
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val HOUR = 60 * 60 * 1000L

@OptIn(ExperimentalCoroutinesApi::class)
class ModTasksTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val start = 1_000 * HOUR
    private val ran = mutableListOf<String>()
    private val file get() = folder.root.resolve("tasks.json")

    private fun mod(id: String, vararg tasks: ModTask, enabled: Boolean = true, code: String = "") = InstalledMod(
        manifest = ModManifest(id = id, name = id, version = "1", kind = ModKind.Neri), sha256 = code, enabled = enabled,
        contributions = ModContributions(tasks = tasks.toList())
    )

    private fun TestScope.follow(mods: MutableStateFlow<List<InstalledMod>>, offset: Long = start) = backgroundScope.launch(
        start = CoroutineStart.UNDISPATCHED
    ) {
        val tasks = ModTasks(file) { offset + currentTime }
        tasks.load()
        tasks.follow(mods) { modId, task -> ran += "$modId/$task@${(offset + currentTime - start) / HOUR}" }
    }

    @Test
    fun aTaskRunsEveryFewHoursWhileTheAppIsOpen() = runTest {
        follow(MutableStateFlow(listOf(mod("a", ModTask("sync", 2f)), mod("b", ModTask("clean", 5f)))))
        advanceTimeBy(HOUR)
        assertEquals("installing a mod does not run it at once", emptyList<String>(), ran)
        advanceTimeBy(5 * HOUR)
        assertEquals(listOf("a/sync@2", "a/sync@4", "b/clean@5"), ran)
    }

    @Test
    fun modsDoNotWaitForEachOtherAndAChangeInterruptsNothing() = runTest {
        val slow = mod("slow", ModTask("sync", 1f), ModTask("later", 1f))
        val mods = MutableStateFlow(listOf(slow, mod("quick", ModTask("sync", 1f))))
        val started = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            ModTasks(file) { start + currentTime }.follow(mods) { modId, task ->
                started += "$modId/$task"
                if (modId == "slow") delay(10 * 60_000L)
                ran += "$modId/$task"
            }
        }
        advanceTimeBy(HOUR + 2 * 60_000)
        assertEquals("one thing at a time within a mod", listOf("slow/sync", "quick/sync"), started)
        assertEquals(listOf("quick/sync"), ran)
        mods.value = listOf(slow)
        advanceTimeBy(20 * 60_000L)
        assertEquals(listOf("quick/sync", "slow/sync", "slow/later"), ran)
    }

    @Test
    fun aTaskThatIsRunningOrWaitingIsNotQueuedAgain() = runTest {
        val slow = mod("slow", ModTask("first", 1f), ModTask("second", 1f))
        val mods = MutableStateFlow(listOf(slow, mod("quick", ModTask("sync", 1f))))
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            ModTasks(file) { start + currentTime }.follow(mods) { modId, task ->
                ran += "$modId/$task@${currentTime / HOUR}"
                if (task == "first" && currentTime < 2 * HOUR) delay(7 * HOUR / 2)
            }
        }
        fun of(mod: String) = ran.filter { it.startsWith(mod) }
        advanceTimeBy(5 * HOUR - 60_000)
        assertEquals("what came due in between is dropped", listOf("slow/first@1", "slow/second@4"), of("slow"))
        assertEquals("other mods keep their time", (1..4).map { "quick/sync@$it" }, of("quick"))
        advanceTimeBy(HOUR)
        assertEquals("then it goes on as before", listOf("slow/first@5", "slow/second@5"), of("slow").drop(2))
    }

    @Test
    fun whatIsNotDoneAsAskedIsSaid() {
        val tasks = List(11) { ModTask("t$it", if (it == 0) 0.1f else 5f) }
        assertEquals(
            listOf("task t0: hours must be from 0.5 to 720, 0.1 was changed to the nearest", "task t10 is ignored, a mod can have up to 10 tasks"),
            ModTasks.problems(tasks)
        )
    }

    @Test
    fun aMissedRunIsMadeUpOnceTheNextTimeTheAppOpens() = runTest {
        val mods = MutableStateFlow(listOf(mod("a", ModTask("sync", 2f))))
        val first = follow(mods)
        advanceTimeBy(HOUR)
        first.cancel()
        follow(mods, start + 30 * HOUR)
        advanceTimeBy(10_000)
        assertEquals("the app gets some time to start", emptyList<String>(), ran)
        advanceTimeBy(HOUR)
        assertEquals("once, not fifteen times", listOf("a/sync@31"), ran)
    }

    @Test
    fun aModThatIsOffRunsNothing() = runTest {
        val task = ModTask("sync", 2f)
        val mods = MutableStateFlow(listOf(mod("a", task)))
        follow(mods)
        advanceTimeBy(HOUR)
        mods.value = listOf(mod("a", task, enabled = false))
        advanceTimeBy(10 * HOUR)
        assertEquals(emptyList<String>(), ran)
    }

    @Test
    fun withoutTasksNothingIsWritten() = runTest {
        follow(MutableStateFlow(listOf(mod("a"))))
        advanceTimeBy(10 * HOUR)
        runCurrent()
        assertFalse(file.exists())
    }

    @Test
    fun aClockSetBackAndADamagedFileStartOver() = runTest {
        file.writeText("""{"a/sync":${start + 900 * HOUR}}""")
        val mods = MutableStateFlow(listOf(mod("a", ModTask("sync", 1f))))
        val first = follow(mods)
        advanceTimeBy(HOUR + 60_000)
        assertEquals(listOf("a/sync@1"), ran)
        first.cancel()
        file.writeText("not json")
        ran.clear()
        follow(mods)
        advanceTimeBy(HOUR + 60_000)
        assertEquals(1, ran.size)
    }

    @Test
    fun aClockSetBackWhileTheAppIsOpenDoesNotStopTheTasks() = runTest {
        var back = 0L
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            ModTasks(file) { start + currentTime - back }.follow(MutableStateFlow(listOf(mod("a", ModTask("sync", 1f))))) { _, _ ->
                ran += "${currentTime / HOUR}"
            }
        }
        advanceTimeBy(HOUR / 2)
        back = 500 * HOUR
        advanceTimeBy(3 * HOUR)
        assertEquals("it counts anew from the time it noticed", listOf("2", "3"), ran)
    }

    @Test
    fun whatWaitedWhileTheModWasUpdatedIsNotDoneByTheOldPlan() = runTest {
        val tasks = arrayOf(ModTask("first", 1f), ModTask("second", 1f))
        val mods = MutableStateFlow(listOf(mod("a", *tasks, code = "old")))
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            ModTasks(file) { start + currentTime }.follow(mods) { _, task ->
                ran += "$task@${currentTime / HOUR}"
                if (currentTime < 2 * HOUR) delay(10 * 60_000L)
            }
        }
        advanceTimeBy(HOUR + 60_000)
        mods.value = listOf(mod("a", *tasks, code = "new"))
        advanceTimeBy(HOUR / 2)
        assertEquals("what runs is finished, what waited is dropped", listOf("first@1"), ran)
        advanceTimeBy(HOUR / 2 + 60_000)
        assertEquals("the new code keeps the same times", listOf("first@1", "first@2", "second@2"), ran)
    }

}
