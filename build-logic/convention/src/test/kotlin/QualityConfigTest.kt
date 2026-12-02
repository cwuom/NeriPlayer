import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QualityConfigTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `merges domain files in file name order and ignores other files`() {
        val directory = temporary.newFolder("domains")
        directory.resolve("b.json").writeText("""[{"name": "b"}]""")
        directory.resolve("a.json").writeText("""[{"name": "a1"}, {"name": "a2"}]""")
        directory.resolve("notes.txt").writeText("ignored")
        assertEquals(listOf("a1", "a2", "b"), readDomainDependencyConfig(directory).map { it["name"] })
    }

    @Test
    fun `merges scope lists and tolerates files that omit a key`() {
        val directory = temporary.newFolder("scope")
        directory.resolve("app.json").writeText("""{"source_patterns": ["a/**/*.kt"]}""")
        directory.resolve("lib.json").writeText(
            """{"source_patterns": ["b/*.kt"], "method_scopes": [{"source": "b/B.kt"}]}"""
        )
        val scope = readCrapScopeConfig(directory)
        assertEquals(listOf("a/**/*.kt", "b/*.kt"), scope["source_patterns"])
        assertEquals(1, scope["method_scopes"]?.size)
    }

    @Test
    fun `rejects empty directories and unexpected shapes`() {
        val empty = temporary.newFolder("empty")
        assertThrows(GradleException::class.java) { readDomainDependencyConfig(empty) }
        val invalid = temporary.newFolder("invalid")
        invalid.resolve("a.json").writeText("""{"source_patterns": [], "extra": []}""")
        assertThrows(GradleException::class.java) { readCrapScopeConfig(invalid) }
        invalid.resolve("a.json").writeText("""{"name": "not a list"}""")
        assertThrows(GradleException::class.java) { readDomainDependencyConfig(invalid) }
    }
}
