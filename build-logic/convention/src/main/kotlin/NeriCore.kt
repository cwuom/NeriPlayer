import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.kotlin.dsl.configure

/** 与桌面端共用的内容在子模块 NeriPlayer-Core，各模块都从这里取路径 */
fun Project.neriCore(path: String): Directory =
    rootProject.layout.projectDirectory.dir("np-submodule/NeriPlayer-Core/$path")

/** 把共用仓库里的一个目录打包进应用的 assets */
fun Project.neriCoreAssets(path: String) = extensions.configure<LibraryExtension> {
    sourceSets.getByName("main").assets.directories.add(neriCore(path).asFile.path)
}

/** 让 JVM 测试能从 classpath 读到共用仓库里的一个目录 */
fun Project.neriCoreTestResources(path: String) = extensions.configure<LibraryExtension> {
    sourceSets.getByName("test").resources.directories.add(neriCore(path).asFile.path)
}
