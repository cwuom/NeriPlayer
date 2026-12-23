package moe.ouom.neriplayer.lanltw.session

import android.net.ConnectivityManager

/** JVM 这边只用来在本机和原生实现对跑 */
@Suppress("RedundantSuspendModifier")
suspend fun lanHostAddress(@Suppress("UNUSED_PARAMETER") connectivity: ConnectivityManager?): String = "127.0.0.1"

fun isLanAddress(local: java.net.InetAddress): Boolean = local.isSiteLocalAddress
