import java.io.Serializable
import org.gradle.api.GradleException
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestOutputEvent
import org.gradle.api.tasks.testing.TestOutputListener
import org.gradle.api.tasks.testing.TestResult

/**
 * 后台线程里抛出的异常不会传给 JUnit：线程自己结束，断言写在里面也一样，测试照样算通过。
 * Java 只把它打印到标准错误，所以从那里认出来，跑完以后让任务失败
 */
internal class LostBackgroundFailures : TestListener, TestOutputListener, Serializable {
    private val found = LinkedHashMap<String, String>()

    /** CI 会把失败的测试再跑一次，再跑时不算上一轮留下的 */
    @Synchronized
    override fun beforeTest(test: TestDescriptor) {
        found.remove(nameOf(test))
    }

    @Synchronized
    override fun onOutput(test: TestDescriptor, event: TestOutputEvent) {
        if (event.destination != TestOutputEvent.Destination.StdErr) return
        event.message.lineSequence().firstOrNull { it.startsWith(UNCAUGHT) }?.let { found.putIfAbsent(nameOf(test), it.trim()) }
    }

    @Synchronized
    fun report(): List<String> = found.map { (test, failure) -> "- $test: $failure" }

    fun requireNone() {
        val report = report()
        if (report.isEmpty()) return
        throw GradleException(
            "A background thread failed while these tests ran, and JUnit did not notice:\n" + report.joinToString("\n") +
                "\nHand the exception to the test thread (FutureTask, async) or give the thread a handler when the test expects it."
        )
    }

    private fun nameOf(test: TestDescriptor): String =
        test.className?.let { if (test.isComposite) it else "$it > ${test.name}" } ?: test.name

    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun afterSuite(suite: TestDescriptor, result: TestResult) = Unit
    override fun afterTest(test: TestDescriptor, result: TestResult) = Unit

    private companion object {
        const val UNCAUGHT = "Exception in thread \""
        const val serialVersionUID = 1L
    }
}

internal fun Test.failOnLostBackgroundFailures() {
    val lost = LostBackgroundFailures()
    addTestListener(lost)
    addTestOutputListener(lost)
    doLast { lost.requireNone() }
}
