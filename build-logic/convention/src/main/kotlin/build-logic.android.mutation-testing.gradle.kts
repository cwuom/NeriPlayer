import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.tasks.Jar

val mutationTesting = extensions.create<MutationTestingExtension>("mutationTesting")
val pitest = configurations.create("pitest") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val libraries = extensions.getByType<VersionCatalogsExtension>().named("libs")
dependencies {
    pitest(libraries.findLibrary("pitest-command-line").get())
}

val unitTests = providers.provider { tasks.named<Test>("testDebugUnitTest").get() }
val productionClasses = tasks.named<Jar>("coverageClassesJar").flatMap { it.archiveFile }
val reportDirectory = layout.buildDirectory.dir("reports/mutation")
// 平时只想看刚改的几个类时用 -PmutationClasses 缩小范围，这时不检查下限
val requestedClasses = providers.gradleProperty("mutationClasses").map { it.split(',') }

val mutationAnalysis = tasks.register<JavaExec>("mutationAnalysis") {
    description = "Change scoped production code in small ways and rerun the unit tests that cover each change."
    dependsOn(unitTests.map { it.taskDependencies.getDependencies(it) }, productionClasses)
    classpath = pitest
    mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
    javaLauncher.set(unitTests.flatMap { it.javaLauncher })
    maxHeapSize = "1g"
    val classpathFile = temporaryDir.resolve("classpath.txt")
    val testTemporaryDirectory = temporaryDir.resolve("tmp")
    doFirst {
        // 这次中途失败时不能留下上次的摘要
        reportDirectory.get().asFile.deleteRecursively()
        testTemporaryDirectory.mkdirs()
        val entries = listOf(productionClasses.get().asFile) + unitTests.get().testClassesDirs + unitTests.get().classpath
        classpathFile.writeText(entries.filter { it.exists() }.joinToString("\n") { it.absolutePath })
    }
    argumentProviders.add {
        listOf(
            "--classPathFile=$classpathFile",
            "--mutableCodePaths=${productionClasses.get().asFile}",
            "--useClasspathJar=true",
            "--targetClasses=${requestedClasses.orElse(mutationTesting.targetClasses).get().joinToString(",")}",
            "--targetTests=moe.ouom.neriplayer.*",
            // 性能和大数据量测试本来就慢，改动后反复跑它们只会超时
            "--excludedTestClasses=*PerformanceTest,*ScaleTest,*BenchmarkTest",
            "--sourceDirs=${layout.projectDirectory.dir("src/main/java").asFile}",
            "--reportDir=${reportDirectory.get().asFile}",
            "--outputFormats=XML,HTML",
            "--timestampedReports=false",
            "--threads=${providers.gradleProperty("mutationThreads").getOrElse("4")}",
            "--jvmArgs=-Xmx1g,-Djava.io.tmpdir=$testTemporaryDirectory"
        )
    }
}

tasks.register<Exec>("mutationTest") {
    group = "verification"
    description = "List small changes to the scoped production code that no unit test notices."
    dependsOn(mutationAnalysis)
    workingDir(rootProject.projectDir)
    argumentProviders.add {
        val floor = if (requestedClasses.isPresent) 0 else mutationTesting.minimumDetected.get()
        val scope = requestedClasses.map { " (only `${it.joinToString()}`)" }.getOrElse("")
        listOf("--title", "${project.path}$scope", "--minimum-detected", "$floor")
    }
    commandLine(
        "python3", "-B", "tools_pub/quality/mutation_report.py",
        "--xml", reportDirectory.get().file("mutations.xml").asFile,
        "--source-root", layout.projectDirectory.dir("src/main/java").asFile,
        "--output", reportDirectory.get().file("summary.md").asFile,
    )
}
