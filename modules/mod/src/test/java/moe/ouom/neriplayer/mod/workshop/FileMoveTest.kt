package moe.ouom.neriplayer.mod.workshop

import moe.ouom.neriplayer.mod.authoring.manual.CodeBlocks
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.pack.ModPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileMoveTest {
    private fun pack(vararg files: Pair<String, String>) = ModPackage.of(files.associate { (path, text) -> path to text.toByteArray() })

    private val code = pack(
        "mod.js" to "import { a } from './lib/a.js'\nimport './lib/deep/b.js'\nconst later = () => import(\"/lib/a.js\")\nneri.assets.text('data/x.csv')\n// './lib/a.js'",
        "lib/a.js" to "import { b } from './deep/b.js'\nimport words from '../data/words.json'\nexport const a = b",
        "lib/deep/b.js" to "import { a } from '../a.js'\nexport const b = 1",
        "data/words.json" to "[]", "data/x.csv" to "1"
    )

    @Test
    fun everyPathThatPointsToAFileFollowsIt() {
        val moved = FileMove.apply(code, "lib/a.js", "parts/new/a2.js")
        assertFalse("lib/a.js" in moved.sizes)
        assertEquals(
            "import { a } from './parts/new/a2.js'\nimport './lib/deep/b.js'\nconst later = () => import(\"/parts/new/a2.js\")\nneri.assets.text('data/x.csv')\n// './lib/a.js'",
            moved.text("mod.js")
        )
        assertEquals("import { a } from '../../parts/new/a2.js'\nexport const b = 1", moved.text("lib/deep/b.js"))
        assertEquals("what it imports itself is still found", "import { b } from '../../lib/deep/b.js'\nimport words from '../../data/words.json'\nexport const a = b", moved.text("parts/new/a2.js"))
    }

    @Test
    fun thePathsOfDataFollowToo() {
        val moved = FileMove.apply(FileMove.apply(code, "data/x.csv", "assets/y.csv"), "data/words.json", "assets/words.json")
        assertTrue(moved.script, "neri.assets.text('assets/y.csv')" in moved.script)
        assertTrue("import words from '../assets/words.json'" in checkNotNull(moved.text("lib/a.js")))
    }

    @Test
    fun aPathThatCannotBeUsedChangesNothing() {
        assertThrows(ManifestException::class.java) { FileMove.apply(code, "lib/a.js", "../a.js") }
        assertThrows(ManifestException::class.java) { FileMove.apply(code, "lib/a.js", "lib/文件.js") }
        assertThrows(ManifestException::class.java) { FileMove.apply(code, "lib/a.js", "lib/a.exe") }
    }

    @Test
    fun aFileIsWrittenAsABlockThatNamesIt() {
        assertEquals("```js lib/a.js\nlet a\n```", CodeBlocks.block("lib/a.js", "\nlet a\n"))
        assertEquals("a block inside gets more marks around it", "````md README.md\n```\nx\n```\n````", CodeBlocks.block("README.md", "```\nx\n```"))
        val written = CodeBlocks.of(pack("assets/a.png" to "123", "mod.js" to "1"))
        assertEquals("the entry comes first", "```js mod.js\n1\n```\n\n`assets/a.png` (3 bytes)", written)
    }
}
