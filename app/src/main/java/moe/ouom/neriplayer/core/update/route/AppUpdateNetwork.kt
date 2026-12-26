package moe.ouom.neriplayer.core.update.route

import android.content.Context
import java.security.cert.CertPathValidatorException
import java.security.cert.CertPathValidatorException.BasicReason
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.data.traffic.hasConfirmedInternetAccess
import moe.ouom.neriplayer.data.traffic.hasLikelyInternetAccess

internal interface AppUpdateNetwork {
    /** 手机有没有连着网 */
    fun isConnected(): Boolean

    /** 系统已确认这个网络能上网；弱网和要登录的 Wi-Fi 不算 */
    fun isConfirmed(): Boolean
}

internal class DeviceUpdateNetwork(private val context: Context) : AppUpdateNetwork {
    override fun isConnected(): Boolean = context.hasLikelyInternetAccess()

    override fun isConfirmed(): Boolean = context.hasConfirmedInternetAccess()
}

/** 没连网、系统时间不对都会表现为“连不上 GitHub”，但换代理没有用，要单独告诉用户 */
internal fun AppUpdateError.refine(cause: Throwable, isConnected: Boolean): AppUpdateError = when {
    this != AppUpdateError.Network && this != AppUpdateError.ProxyUnreachable -> this
    !isConnected -> AppUpdateError.Offline
    cause.isClockProblem() -> AppUpdateError.Clock
    else -> this
}

internal fun Throwable.isClockProblem(): Boolean = generateSequence(this) { it.cause }.take(MAX_CAUSES).any {
    it is CertificateExpiredException || it is CertificateNotYetValidException ||
        it is CertPathValidatorException && it.reason in CLOCK_REASONS
}

private const val MAX_CAUSES = 10
private val CLOCK_REASONS = setOf(BasicReason.EXPIRED, BasicReason.NOT_YET_VALID)
