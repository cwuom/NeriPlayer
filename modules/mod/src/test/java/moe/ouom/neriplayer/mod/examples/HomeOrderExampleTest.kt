package moe.ouom.neriplayer.mod.examples

import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.page.ModHomes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** home-order.js 原样跑一遍 */
class HomeOrderExampleTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        runBlocking { harness.install(File(System.getProperty("neri.mod.docs"), "examples/home-order.js").readText()) }
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private val home get() = harness.manager.find(ID)?.contributions?.home

    /** 现在算不算晚上，和脚本里一样 */
    private fun evening(from: Int): Boolean = LocalTime.now().hour.let { it >= from || it < 5 }

    @Test
    fun theOrderFollowsTheTimeAndTheSettings() = runBlocking {
        assertEquals("", harness.log(ID))
        for (from in listOf(17, 24)) {
            harness.manager.setSetting(ID, "from", JsonPrimitive(from))
            harness.waitFor("the evening from $from") { (home != null) == evening(from) }
            home?.let { spec ->
                assertEquals(listOf("continue"), ModHomes.arrange(listOf("radar", "continue", "bilibili"), spec))
                assertEquals("nothing is left without it", listOf("radar", "bilibili"), ModHomes.arrange(listOf("radar", "bilibili"), spec))
            }
        }
    }

    @Test
    fun theButtonListsTheSections() = runBlocking {
        harness.manager.pressSetting(ID, "list")
        val rows = harness.services.dialogs.single().items
        assertEquals(listOf("继续播放" to "continue", "私人雷达" to "radar，已经关掉"), rows.map { it.title to it.detail })
    }

    private companion object {
        const val ID = "com.example.home-order"
    }
}
