import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

/** 用 Xcode 自带的编译器把几个 C 和 C++ 文件编成一个静态库 */
@CacheableTask
abstract class NativeLibraryTask @Inject constructor(private val processes: ExecOperations) : DefaultTask() {
    @get:Input abstract val sdk: Property<String>
    @get:Input abstract val triple: Property<String>
    @get:Input abstract val cFlags: ListProperty<String>
    @get:Input abstract val cppFlags: ListProperty<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val cSources: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val cppSources: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val headers: ConfigurableFileCollection
    @get:Internal abstract val includes: ConfigurableFileCollection
    @get:OutputFile abstract val archive: RegularFileProperty

    @TaskAction
    fun build() {
        val common = listOf("-target", triple.get(), "-O2", "-ffunction-sections", "-fdata-sections") + includes.map { "-I$it" }
        val objects = cSources.map { compile("clang", it.path, common + cFlags.get()) } + cppSources.map { compile("clang++", it.path, common + cppFlags.get()) }
        archive.get().asFile.delete()
        run(listOf("libtool", "-static", "-no_warning_for_no_symbols", "-o", archive.get().asFile.path) + objects)
    }

    private fun compile(compiler: String, source: String, flags: List<String>): String {
        val target = temporaryDir.resolve(source.substringAfterLast('/') + ".o").path
        run(listOf(compiler) + flags + listOf("-c", source, "-o", target))
        return target
    }

    private fun run(command: List<String>) {
        processes.exec { commandLine(listOf("xcrun", "--sdk", sdk.get()) + command) }
    }
}
