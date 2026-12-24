package moe.ouom.neriplayer.mod.authoring.manual

import moe.ouom.neriplayer.mod.pack.ModPackage
import org.junit.Assert.assertEquals
import org.junit.Test

class CodeBlocksTest {
    @Test
    fun aFileIsWrittenAsABlockThatNamesIt() {
        assertEquals("```js lib/a.js\nlet a\n```", CodeBlocks.block("lib/a.js", "\nlet a\n"))
        assertEquals("a block inside gets more marks around it", "````md README.md\n```\nx\n```\n````", CodeBlocks.block("README.md", "```\nx\n```"))
        val written = CodeBlocks.of(ModPackage.of(mapOf("assets/a.png" to "123".toByteArray(), "mod.js" to "1".toByteArray())))
        assertEquals("the entry comes first", "```js mod.js\n1\n```\n\n`assets/a.png` (3 bytes)", written)
    }
}
