package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageEditsTest {
    private val edits = PageEdits()
    private fun input(value: String?) = InputBlock("a", "input", value = value)
    private fun drawn(value: String?) = (edits.kept(input(value)) as InputBlock).value

    @Test
    fun whatTheUserTypedLastStaysWhileOlderAnswersArrive() {
        val first = edits.begin(input(""), JsonPrimitive("a"))
        val second = edits.begin(input("a"), JsonPrimitive("ab"))
        assertEquals("ab", drawn("a"))
        assertEquals("ab", drawn(""))
        assertNull("only the last change counts", edits.end(first, done = false))
        assertEquals("ab", drawn("ab"))
        assertNull(edits.end(second, done = true))
        assertNull("the script agreed in the meantime", edits.refused(second))
        assertEquals("later the script is free to go back", "a", drawn("a"))
        assertEquals("", drawn(""))
    }

    @Test
    fun aRefusedOrFailedChangeGoesBack() {
        val refused = edits.begin(input("old"), JsonPrimitive("new"))
        assertEquals("new", drawn("old"))
        assertNull(edits.end(refused, done = true))
        assertEquals(JsonPrimitive("old"), edits.refused(refused))
        assertNull(edits.refused(refused))
        val failed = edits.begin(input("old"), JsonPrimitive("new"))
        assertEquals(JsonPrimitive("old"), edits.end(failed, done = false))
        assertEquals("old", drawn("old"))
    }

    @Test
    fun aControlWithoutAValueBelongsToTheUser() {
        val edit = edits.begin(input(null), JsonPrimitive("mine"))
        edits.end(edit, done = true)
        assertEquals("mine", drawn(null))
        assertEquals("mine", drawn(null))
        assertEquals("a value from the script ends that", "theirs", drawn("theirs"))
        assertNull(drawn(null))
        edits.begin(input(null), JsonPrimitive("mine"))
        edits.forget("a")
        assertNull(drawn(null))
        edits.begin(input(null), JsonPrimitive("mine"))
        assertEquals("another kind of block took the id", DividerBlock("a"), edits.kept(DividerBlock("a")))
        val slider = SliderBlock("s", value = 0.5f)
        assertEquals("numbers compare by what the control can show", 1f, (slider.with(edits.begin(slider, JsonPrimitive(9)).value) as SliderBlock).value)
    }

    /** 本来什么也没选，失败以后不能停在没有成功的那一项上 */
    @Test
    fun aFailedChoiceGoesBackToNothing() {
        val options = listOf(ModPageOption(JsonPrimitive("x"), "X"), ModPageOption(JsonPrimitive("y"), "Y"))
        val select = SelectBlock("s", options = options)
        val edit = edits.begin(select, JsonPrimitive("y"))
        val chosen = select.with(edit.value) as SelectBlock
        assertEquals(JsonPrimitive("y"), chosen.value)
        val before = checkNotNull(edits.end(edit, done = false))
        assertNull((chosen.with(before) as SelectBlock).value)
        assertNull("not the word null", (input("typed").with(before) as InputBlock).value)
        assertEquals("the first tab is shown again", JsonPrimitive("x"), (TabsBlock("t", options, JsonPrimitive("y")).with(before) as TabsBlock).shown)
    }
}
