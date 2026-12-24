package moe.ouom.neriplayer.kmp.library

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual fun createDatabaseDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
