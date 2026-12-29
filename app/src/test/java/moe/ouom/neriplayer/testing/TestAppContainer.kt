package moe.ouom.neriplayer.testing

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.history.PlayHistoryRepository

/**
 * AppContainer 在一个测试进程里只建一次，后面的类都接着用先到的那个应用对象
 *
 * 数据库等到第一次用才打开，而且只肯在主进程里开，所以两个应用对象都要有进程名，否则能不能过要看谁先跑
 */
internal fun startTestContainer(application: Application) {
    application.applicationInfo.processName = Application.getProcessName()
    if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    AppContainer.applicationContext.applicationInfo.processName = Application.getProcessName()
    // 容器启动后在后台取它们，撞上临时换数据库的测试就会一直攥着那个后来关掉的库，后面的类全都出错
    AppContainer.playlistSourceSyncRepo
    AppContainer.playHistoryRepo
}

/** 历史在后台改，不等它清完就接着记，刚记下的可能一起被清掉 */
internal fun emptyPlayHistory(): PlayHistoryRepository = runBlocking {
    AppContainer.playHistoryRepo.also { history ->
        check(history.awaitInitialized())
        history.clear()
        withTimeout(5_000L) { history.historyFlow.first { it.isEmpty() } }
    }
}
