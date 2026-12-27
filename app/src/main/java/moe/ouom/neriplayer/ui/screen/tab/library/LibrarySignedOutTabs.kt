package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.bilibili.auth.BiliAuthBundle
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAuthBundle

/** 上次读到的结果，再次进入页面时先用它，免得标签先多出来再消失 */
@Volatile
private var lastSignedOutTabs: Set<LibraryTab>? = null

/**
 * 没有登录、对海外用户来说只会是空页的标签，null 表示登录状态还没读出来
 *
 * 只在海外模式下用来隐藏标签；国内用户没登录也照样显示，点进去可以登录
 */
@Composable
internal fun rememberSignedOutLibraryTabs(): State<Set<LibraryTab>?> {
    // 加密的登录信息首次读取要访问磁盘，留在 IO 线程
    val signedOut = remember {
        signedOutLibraryTabs(
            netease = flow { emitAll(AppContainer.neteaseCookieRepo.cookieFlow) },
            bili = flow { emitAll(AppContainer.biliCookieRepo.cookieFlow) }
        ).onEach { lastSignedOutTabs = it }.flowOn(Dispatchers.IO)
    }
    return signedOut.collectAsStateWithLifecycle(initialValue = remember { lastSignedOutTabs })
}

internal fun signedOutLibraryTabs(
    netease: Flow<Map<String, String>>,
    bili: Flow<Map<String, String>>
): Flow<Set<LibraryTab>> = combine(netease, bili) { neteaseCookies, biliCookies ->
    buildSet {
        // 旧数据或备份里可能只剩设备信息之类的 Cookie，那也算没登录
        if (!NeteaseAuthBundle(neteaseCookies).hasLoginCookies()) addAll(listOf(LibraryTab.NETEASE, LibraryTab.PODCAST))
        if (!BiliAuthBundle(biliCookies).hasLoginCookies()) add(LibraryTab.BILI)
    }
}.distinctUntilChanged()
