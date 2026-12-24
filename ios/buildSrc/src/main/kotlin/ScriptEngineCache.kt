import org.gradle.api.Project

/**
 * 增量编译给每个依赖存一份编好的副本, 却看不出里面的 C++ 静态库换过, 开发版会一直连着旧引擎。
 * 链接前先丢掉脚本引擎那一份, 重做只要一秒左右。正式版不用这层缓存
 */
fun Project.refreshScriptEngineBeforeLinking() {
    val caches = layout.buildDirectory.dir("kotlin-native-ic-cache").get().asFile
    tasks.matching { it.name.startsWith("link") }.configureEach {
        doFirst {
            caches.walkTopDown().maxDepth(3).filter { it.name.endsWith("cinterop-script-cache") }.toList().forEach { it.deleteRecursively() }
        }
    }
}
