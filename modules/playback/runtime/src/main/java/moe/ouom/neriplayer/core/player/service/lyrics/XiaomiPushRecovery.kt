package moe.ouom.neriplayer.core.player.service.lyrics

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * 显示超级岛歌词时会暂时切断小米推送的网络，进程这时被杀，规则会一直留到下次恢复或手机重启
 * 平时由超级岛歌词启动时恢复；安全模式不启动播放器，要靠这里
 */
object XiaomiPushRecovery {
    private const val TAG = "NeriPlayerXmsf"

    fun restoreInBackground(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { restore(appContext) }
    }

    internal suspend fun restore(context: Context) {
        if (!ShizukuXmsfNetworkHelper.isMarkedBlocked(context)) return
        val restored = ShizukuXmsfNetworkHelper.setXmsfNetworkingEnabled(context, true)
        NPLogger.i(TAG, "Xiaomi push left offline by a previous process, restored=$restored")
    }
}
