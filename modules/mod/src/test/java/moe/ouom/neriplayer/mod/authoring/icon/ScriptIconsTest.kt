package moe.ouom.neriplayer.mod.authoring.icon

import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptIconsTest {
    private val house = ModIconChoice(listOf(IconShape("M4 4H20V20H4Z")), listOf(IconShape("M2 2H22V22H2Z")))
    private val line = ModIconChoice(listOf(IconShape("M4 12H20", stroke = 2.0)))

    /** 改完的源码，`|` 是光标 */
    private fun ScriptChange.on(text: String): String {
        val changed = text.replaceRange(from, to, this.text)
        return changed.substring(0, selectionStart) + "|" + changed.substring(selectionStart)
    }

    private fun own(text: String, value: String) = ScriptIcons.own(text, value)?.on(text)
    private fun slot(text: String, slot: String, choice: ModIconChoice) = ScriptIcons.slot(text, slot, choice).on(text)

    @Test
    fun theModsOwnIconGoesIntoTheHeader() {
        assertEquals("/**\n * @neri 1\n * @name a\n * |@icon M1 1\n */\n", own("/**\n * @neri 1\n * @name a\n */\n", "M1 1"))
        assertEquals("/**\n * @icon |M1 1\n * @name a\n */\n", own("/**\n * @icon M9 9H3\n * @name a\n */\n", "M1 1"))
        assertEquals("the line below stays", "/**\n * @icon |M1 1\n * @permission ui.menu\n */\n", own("/**\n * @icon\n * @permission ui.menu\n */\n", "M1 1"))
        assertEquals("/**\n * @icon |M1 1\n */\n", own("/**\n * @icon \n */\n", "M1 1"))
        assertEquals("/**\n * @icon |M1 1 */\n", own("/**\n * @icon */\n", "M1 1"))
        assertEquals("/**\n * @icon |M1 1 */\n", own("/**\n * @icon M9 9H3 */\n", "M1 1"))
        assertEquals("/**\r\n * @icon |M1 1\r\n * @name a\r\n */\r\n", own("/**\r\n * @icon M9 9H3\r\n * @name a\r\n */\r\n", "M1 1"))
        assertNull("nowhere to put it", own("const a = 1\n", "M1 1"))
        assertNull(own("/** @neri 1 */\n", "M1 1"))
    }

    @Test
    fun aNewSlotIsAddedWithItsPermission() {
        val code = "/**\n * @neri 1\n */\nconst a = 1\n\n\n"
        assertEquals(
            "/**\n * @neri 1\n * @permission ui.icon\n */\nconst a = 1\n\n|neri.ui.icon('nav.home', {\n  layers: 'M4 4H20V20H4Z',\n  selected: 'M2 2H22V22H2Z',\n})\n",
            slot(code, "nav.home", house)
        )
        assertTrue("without a header the code is still added", "|neri.ui.icon('nav.home'" in slot("const a = 1", "nav.home", line))
    }

    @Test
    fun anIconWrittenBeforeIsReplacedWhereItIs() {
        val header = "/**\n * @neri 1\n * @permission ui.icon\n */\n"
        val code = header + "// neri.ui.icon('nav.home', 'example')\nif (a) {\n  neri.ui.icon('nav.home', { layers: [')', b(1)] })\n}\nneri.ui.icon('nav.library', 'M0 0')\n"
        assertEquals(
            header + "// neri.ui.icon('nav.home', 'example')\nif (a) {\n  |neri.ui.icon('nav.home', {\n    layers: { path: 'M4 12H20', stroke: 2 },\n  })\n}\nneri.ui.icon('nav.library', 'M0 0')\n",
            slot(code, "nav.home", line)
        )
    }
}
