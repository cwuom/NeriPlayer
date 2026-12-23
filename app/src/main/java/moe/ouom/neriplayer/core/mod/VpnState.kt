package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 当前网络是否经过 VPN。代理软件的虚拟地址只在这时出现 */
internal fun isVpnActive(context: Context): Boolean {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
}
