package moe.ouom.neriplayer.kmp.library

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal actual fun createDatabaseDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
