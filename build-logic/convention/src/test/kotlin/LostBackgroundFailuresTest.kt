import org.gradle.api.GradleException
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestOutputEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LostBackgroundFailuresTest {
    private val lost = LostBackgroundFailures()

    @Test
    fun `an exception nobody caught names the test and its reason`() {
        lost.onOutput(case("writes"), error("Exception in thread \"Thread-0\" java.lang.IllegalStateException: negative\n"))
        lost.onOutput(case("writes"), error("\tat sample.Gate.exit(Gate.kt:1)\n"))
        lost.onOutput(case("reads"), error("java.io.IOException: only logged\n"))

        val message = requireNotNull(assertThrows(GradleException::class.java, lost::requireNone).message)
        assertTrue(message, "- sample.GateTest > writes: Exception in thread \"Thread-0\" java.lang.IllegalStateException: negative" in message)
        assertEquals(1, message.lines().count { it.startsWith("- ") })
    }

    @Test
    fun `text a test prints on purpose does not count`() {
        lost.onOutput(case("prints"), output("Exception in thread \"Thread-0\" copied from a log\n", TestOutputEvent.Destination.StdOut))
        lost.onOutput(case("prints"), error("log: Exception in thread \"Thread-0\"\n"))

        assertEquals(emptyList<String>(), lost.report())
    }

    @Test
    fun `a second run of the same test starts clean`() {
        lost.onOutput(case("flaky"), error("Exception in thread \"Thread-0\" java.lang.AssertionError\n"))
        lost.beforeTest(case("flaky"))
        assertEquals(emptyList<String>(), lost.report())

        lost.onOutput(case("flaky"), error("Exception in thread \"Thread-1\" java.lang.AssertionError\n"))
        lost.beforeTest(case("another"))
        assertThrows(GradleException::class.java, lost::requireNone)
    }

    private fun error(text: String) = output(text, TestOutputEvent.Destination.StdErr)

    private fun output(text: String, to: TestOutputEvent.Destination) = object : TestOutputEvent {
        override fun getLogTime() = 0L
        override fun getDestination() = to
        override fun getMessage() = text
    }

    private fun case(name: String) = object : TestDescriptor {
        override fun getName() = name
        override fun getDisplayName() = name
        override fun getClassName() = "sample.GateTest"
        override fun isComposite() = false
        override fun getParent(): TestDescriptor? = null
    }
}
