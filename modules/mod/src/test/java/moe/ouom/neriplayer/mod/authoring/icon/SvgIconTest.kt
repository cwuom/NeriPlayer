package moe.ouom.neriplayer.mod.authoring.icon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SvgIconTest {
    private fun problem(source: String) = assertThrows(SvgException::class.java) { SvgIcon.read(source) }.problem

    @Test
    fun aBarePathIsTakenAsItIs() {
        assertEquals("M4 4H20V20H4Z", SvgIcon.read(" M4,4 H20 V20 H4 Z ").manifestText)
        assertEquals("numbers may touch", "M1.5 0.5L-1 -2l0.1 0.2", SvgIcon.read("M1.5.5-1-2l.1.2").manifestText)
    }

    @Test
    fun otherCanvasesAreScaledToTwentyFour() {
        val google = """<svg xmlns="http://www.w3.org/2000/svg" height="24px" viewBox="0 -960 960 960" width="24px" fill="#5f6368"><path d="M480-80q-83 0-156-31.5L480-880Z"/></svg>"""
        assertEquals("M12 22q-2.08 0 -3.9 -0.79L12 2Z", SvgIcon.read(google).manifestText)
        val iconfont = """<svg viewBox="0 0 1024 1024"><path d="M512 0h512v1024H0z" fill="#d81e06" p-id="1"></path></svg>"""
        assertEquals("M12 0h12v24H0z", SvgIcon.read(iconfont).manifestText)
        assertEquals("a wide canvas stays centred", "M0 6H24", SvgIcon.read("<svg viewBox='0 0 48 24'><path d='M0 0H48'/></svg>").manifestText)
        assertEquals("M12 12H24", SvgIcon.read("<svg width='48px' height='48'><path d='M24 24H48'/></svg>").manifestText)
    }

    @Test
    fun arcsKeepTheirAngleAndFlags() {
        assertEquals("M0 0a2 1 30 0 1 4 6", SvgIcon.read("<svg viewBox='0 0 12 12'><path d='M0 0a1 .5 30 012 3'/></svg>").manifestText)
        assertEquals("M1 1l2 2", SvgIcon.read("m1 1 2 2").manifestText)
    }

    @Test
    fun lineIconsKeepTheirWidth() {
        val icon = SvgIcon.read(
            """<svg viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="4"><!-- <path d="x"/> --><path d="M0 0h48v48H0z" stroke="none"/>
            <line x1="0" y1="0" x2="48" y2="48"/><circle cx="24" cy="24" r="12"/></svg>"""
        )
        assertEquals(
            listOf(IconShape("M0 0L24 24", 2.0), IconShape("M6 12a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z", 2.0)), icon.shapes
        )
        assertEquals("stroke=2 M0 0L24 24M6 12a6 6 0 1 0 12 0a6 6 0 1 0 -12 0Z", icon.manifestText)
    }

    @Test
    fun definitionsAreNotDrawnAndLinesNeedNoFill() {
        val icon = SvgIcon.read("<svg><defs><rect width='24' height='24'/></defs><Defs/><line x1='2' y1='2' x2='22' y2='22' stroke='black'/></svg>")
        assertEquals(listOf(IconShape("M2 2L22 22", 1.0)), icon.shapes)
    }

    @Test
    fun basicShapesBecomePaths() {
        fun shape(text: String) = SvgIcon.read("<svg viewBox='0 0 24 24'>$text</svg>").manifestText
        assertEquals("M2 3h4v5h-4Z", shape("<rect x='2' y='3' width='4' height='5'/>"))
        assertEquals("M3 2h2a1 1 0 0 1 1 1v2a1 1 0 0 1 -1 1h-2a1 1 0 0 1 -1 -1v-2a1 1 0 0 1 1 -1Z", shape("<rect x='2' y='2' width='4' height='4' rx='1'/>"))
        assertEquals("M4 2h2a2 1 0 0 1 2 1v2a2 1 0 0 1 -2 1h-2a2 1 0 0 1 -2 -1v-2a2 1 0 0 1 2 -1Z", shape("<rect x='2' y='2' width='6' height='4' rx='2' ry='1'/>"))
        assertEquals("M1 1L5 1L5 5Z", shape("<polygon points='1,1 5,1 5,5'/>"))
        assertEquals("M1 1L5 1", shape("<polyline points='1 1 5 1'/>"))
        assertEquals("M1 5a4 2 0 1 0 8 0a4 2 0 1 0 -8 0Z", shape("<ellipse cx='5' cy='5' rx='4' ry='2'/>"))
        assertEquals("styles count and end with their group", "M1 1H2", shape("<g style='fill: none'><path d='M9 9H1'/></g><path d='M1 1H2'/>"))
    }

    @Test
    fun whatCannotBeUsedSaysWhy() {
        for (text in listOf("", "hello", "M4", "M4 4 X", "L1 1", "Z 1", "M0 0A1 1 0 2 0 1 1", "<html></html>", "<svg viewBox='0 0 24'><path d='M0 0'/></svg>", "<svg viewBox='0 0 24 24'></svg>")) {
            assertEquals(text, SvgProblem.NotAnIcon, problem(text))
        }
        for (text in listOf(
            "<image href='a.png'/>", "<text>A</text>", "<path d='M0 0H1' transform='rotate(4)'/>", "<path fill='url(#a)' d='M0 0H1'/>", "<path/>"
        )) assertEquals(text, SvgProblem.Unsupported, problem("<svg viewBox='0 0 24 24'>$text</svg>"))
        assertEquals(SvgProblem.TooDetailed, problem("M0 0" + "L1 1".repeat(2000)))
        assertEquals("more layers than a mod may have", SvgProblem.TooDetailed, problem("<svg viewBox='0 0 24 24'>${"<path d='M0 0H1'/>".repeat(65)}</svg>"))
        assertEquals(SvgProblem.NotAnIcon, problem("<svg viewBox='0 0 1e-300 1e-300'><path d='M0 0H1e300'/></svg>"))
        assertEquals(SvgProblem.TooDetailed, problem("<svg>" + " ".repeat(70_000) + "</svg>"))
    }
}
