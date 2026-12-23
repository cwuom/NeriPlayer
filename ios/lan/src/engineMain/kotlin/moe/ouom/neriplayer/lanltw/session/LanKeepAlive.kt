package moe.ouom.neriplayer.lanltw.session

import android.content.Context

/** iOS 没有唤醒锁和 Wi-Fi 锁：有声音就能一直在后台，没声音时由应用向系统申请一小段时间 */
class LanKeepAlive(@Suppress("UNUSED_PARAMETER") context: Context) {
    fun acquire() = Unit
    fun renew() = Unit
    fun release() = Unit
}
