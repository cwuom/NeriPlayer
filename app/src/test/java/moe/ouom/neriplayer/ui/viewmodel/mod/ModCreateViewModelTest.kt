package moe.ouom.neriplayer.ui.viewmodel.mod

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModCreateViewModelTest {
    private val authoring = ModAuthoring({ File("../np-submodule/NeriPlayer-Core/mod/assets/mod", it).readText() }, { "zh-CN" })
    private val create = ModCreateViewModel(authoring, Dispatchers.Unconfined) { 1_800_000_000_000 }

    @Before
    fun useOneThread() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun restore() = Dispatchers.resetMain()

    private fun open(key: String): ModStarter = authoring.starter(key).also {
        create.show()
        create.choose(it)
    }

    @Test
    fun stepsFollowTheStarter() {
        fun steps(key: String) = modCreateSteps(authoring.starter(key))
        assertEquals(listOf(ModCreateStep.About, ModCreateStep.Name, ModCreateStep.Look, ModCreateStep.Review), steps("menu"))
        assertTrue(ModCreateStep.Site in steps("source") && ModCreateStep.Icons !in steps("source"))
        assertTrue(ModCreateStep.Icons in steps("icons"))
        assertFalse("an LX script has no place for an icon", ModCreateStep.Look in steps("lx"))
    }

    @Test
    fun nextAndBackWalkThroughEveryStep() {
        val steps = modCreateSteps(open("source"))
        for (step in steps) {
            assertEquals(step, create.step)
            create.next()
        }
        assertEquals("the last step stays", steps.last(), create.step)
        create.goTo(ModCreateStep.Name)
        assertEquals(ModCreateStep.Name, create.step)
        create.goTo(ModCreateStep.Review)
        assertEquals("a step ahead cannot be skipped to", ModCreateStep.Name, create.step)
        create.back()
        create.back()
        assertEquals(ModCreateStep.Start, create.step)
        assertTrue(create.open)
        create.back()
        assertFalse(create.open)
    }

    @Test
    fun nothingHasToBeFilledIn() {
        open("menu")
        val (name, code) = checkNotNull(create.build())
        val source = code.script
        assertEquals(authoring.starter("menu").manifest.name, name)
        assertEquals("my.mod-tro8w0", ModManifestParser.parse(source).id)
        assertTrue(create.todos().isNotEmpty())
        create.form = create.form.copy(hosts = "not a site!")
        assertNull(create.build())
        assertEquals(emptyList<Any>(), create.todos())
    }

    @Test
    fun whatIsLeftToDoIsFoundInEveryFile() {
        val starter = open("source")
        create.form = create.form.copy(hosts = "music.example.org")
        val (_, code) = checkNotNull(create.build())
        assertTrue(code.isPackage)
        assertEquals("the address of the API and the field names", 2, create.todos().size)
        assertTrue(starter.asksForHosts)
        assertEquals("a web page has its own way of writing comments", 2, open("server").let { create.todos().size })
        assertTrue(create.todos().none { "-->" in it.name })
    }

    @Test
    fun anotherStarterBringsItsOwnIcon() {
        open("menu")
        create.form = create.form.copy(name = "我的", icon = "M0 0H1", color = "#112233", icons = mapOf("nav.home" to ModIconChoice(emptyList())))
        create.back()
        create.choose(authoring.starter("menu"))
        assertEquals("the same one keeps it", "M0 0H1", create.form.icon)
        create.choose(authoring.starter("lyrics"))
        assertEquals(ModCreateForm(create.form.id, "我的"), create.form)
    }

    @Test
    fun theAuthorIsRemembered() {
        open("menu")
        create.form = create.form.copy(author = "Neri", name = "x")
        create.show()
        assertEquals(ModCreateForm(create.form.id, author = "Neri"), create.form)
        assertEquals(ModCreateStep.Start, create.step)
    }

    @Test
    fun aReadableIdIsSuggestedWhenTheAuthorFits() {
        val starter = authoring.starter("menu")
        fun suggested(author: String, name: String) = ModCreateForm("a.b", name, author).suggestedId(starter)
        assertEquals("io.github.neri-dev.my-first-mod", suggested(" Neri Dev ", "My first mod!"))
        assertEquals("io.github.neri.menu", suggested("neri", "我的模组"))
        assertNull(suggested("音理", "Mod"))
        assertNull(suggested("", "Mod"))
    }

    @Test
    fun previewShowsWhatWasTypedSoFar() {
        val starter = authoring.starter("menu")
        val empty = ModCreateForm("a.b").manifest(starter)
        assertEquals(starter.manifest.name to starter.manifest.icon, empty.name to empty.icon)
        val filled = ModCreateForm("a.b", "名字", "作者", "说明", icon = "", color = "#112233").manifest(starter)
        assertEquals(listOf("名字", "作者", "说明", "", "#112233"), listOf(filled.name, filled.author, filled.description, filled.icon, filled.color))
    }
}
