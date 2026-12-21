package moe.ouom.neriplayer.platform.autoeq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqIndexTest {
    private val index = parseAutoEqIndex(
        """
        # Index

        - [Sony WH-1000XM4 (ANC On)](./A/over-ear/Sony%20WH-1000XM4%20(ANC%20On)) by A
        - [Sony WH-1000XM4](./B/over-ear/Sony%20WH-1000XM4) by B on GRAS
        - [Sony WH-1000XM4](./C/over-ear/Sony%20WH-1000XM4) by C
        - [AAW 4+2 (bass)](./Super%20Review/in-ear/AAW%204+2%20(bass)) by Super Review
        """.trimIndent()
    )

    @Test
    fun exactMatchFirstAndKeepSourcesAndModesSeparate() {
        assertEquals(4, index.size)
        assertEquals(listOf("B on GRAS", "C", "A"), index.search("SONY wh1000 xm4").map { it.source })
        assertEquals("Sony WH-1000XM4 (ANC On)", index.search("xm4 anc").single().name)
        assertTrue(index.search("missing").isEmpty())
        assertEquals(index, index.search(""))
    }

    @Test
    fun preserveEncodedPathsAndLiteralPlus() {
        assertEquals(
            "Super%20Review/in-ear/AAW%204+2%20(bass)/AAW%204+2%20(bass)%20ParametricEQ.txt",
            index.search("4+2").single().path
        )
    }

    @Test
    fun skipExternalOrMalformedEntries() {
        val bad = """
            - [X](https://example.com/X) by A
            - [X](./../a/X) by A
            - [X](./a/%2E%2E/X) by A
            - [X](./a/b/X?query) by A
            - [X](./a/b/%2fX) by A
            - [X](./a/b/Y) by A
            - [X](./a/b/X) by
        """.trimIndent()
        assertTrue(parseAutoEqIndex(bad).isEmpty())
    }
}
