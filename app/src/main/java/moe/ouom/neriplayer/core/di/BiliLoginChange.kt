package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/**
 * 登录成功或换了账号时发一次
 *
 * [cookies] 一开始给的是上次存下来的，那不是重新登录，同步来源上“登录已失效”的提示要留着
 */
internal fun biliLogins(cookies: Flow<Map<String, String>>): Flow<String> = cookies
    .map { it["SESSDATA"].orEmpty() }
    .distinctUntilChanged()
    .drop(1)
    .filter(String::isNotBlank)
