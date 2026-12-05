package moe.ouom.neriplayer.core.player.host

import android.app.Application
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

class PlayerEnvironment(
    val application: Application,
    val repositories: PlayerRepositoryDependencies,
    val downloads: PlayerDownloadAccess,
    val listenTogether: PlayerListenTogetherAccess,
    val presentation: PlayerPresentationHost,
    val isReady: () -> Boolean,
    val launchBackgroundIo: (suspend CoroutineScope.() -> Unit) -> Job,
)

object PlayerDependencies {
    private val registry = PlayerDependencyRegistry()

    fun install(environment: PlayerEnvironment) = registry.install(environment)

    /**
     * 测试用：跳过“同一 Application”检查直接换掉环境，返回旧值。
     * 测试结束时把返回值传回来还原，`null` 表示清空。
     */
    @VisibleForTesting
    fun replaceForTest(environment: PlayerEnvironment?): PlayerEnvironment? = registry.replace(environment)

    private fun requireEnvironment(): PlayerEnvironment = registry.requireEnvironment()

    val applicationContext get() = requireEnvironment().application
    val repositories get() = requireEnvironment().repositories
    val downloads get() = requireEnvironment().downloads
    val listenTogether get() = requireEnvironment().listenTogether
    val presentation get() = requireEnvironment().presentation
    fun isInitialized(): Boolean = registry.isReady()
    fun launchBackgroundIo(block: suspend CoroutineScope.() -> Unit): Job =
        requireEnvironment().launchBackgroundIo(block)
}
