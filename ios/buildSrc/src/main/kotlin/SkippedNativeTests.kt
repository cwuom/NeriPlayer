import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestOutputEvent
import org.gradle.api.tasks.testing.TestOutputListener
import org.gradle.api.tasks.testing.TestResult

/**
 * 苹果平台的测试框架没有“跳过”：要外部服务的测试没拿到地址时只写一行字就结束，结果和通过的一样。
 * 跑完把它们列出来，报告里那一行字也跟着各自的测试走
 */
fun AbstractTestTask.listSkippedTests() {
    reports.junitXml.isOutputPerTestCase = true
    doFirst {
        val skipped = SkippedTests()
        (this as AbstractTestTask).addTestOutputListener(skipped)
        addTestListener(skipped)
    }
}

private class SkippedTests : TestOutputListener, TestListener {
    private val names = sortedMapOf<String, String>()

    override fun onOutput(test: TestDescriptor, event: TestOutputEvent) {
        val reason = event.message.lineSequence().firstOrNull { it.startsWith("skipped: ") } ?: return
        names["${test.className.orEmpty().substringAfterLast('.')}.${test.name}"] = reason.removePrefix("skipped: ")
    }

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent != null || names.isEmpty()) return
        println("${names.size} of ${result.testCount} tests checked nothing:")
        names.forEach { (name, reason) -> println("  $name: $reason") }
    }

    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun beforeTest(test: TestDescriptor) = Unit
    override fun afterTest(test: TestDescriptor, result: TestResult) = Unit
}
